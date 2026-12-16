package com.daitday.subwayalarm.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * 🛡 지각 방지 조건 (AI가 스스로 만드는 변수)
 *
 * 저장 경로로 도착했는데 🎯 목표(약속 − 여유)보다 늦었으면, 왜 늦었는지(어느 구간·출발·날씨·요일) 따져서
 * '다음부터 이만큼 일찍'이라는 조건을 경로에 붙여요. 조건은 알람·자동 추적·나설 시각에 바로 더해지고,
 * 경로 카드에 '🛡 구로11번 정체 대비 +3분'처럼 보여요.
 *
 * 조건 종류 (상황에 따라 자동으로 골라 만듦):
 *  - 구간 정체: 측정된 구간 중 계획보다 가장 많이 늦은 곳 (예: 구로11번 +4분)
 *  - 늦게 나섬: 안내보다 늦게 출발 → 준비 여유
 *  - 환승·걷기: 측정 구간으로 설명이 안 되는 나머지
 *  - 범위: 월요일에 늦었으면 '월요일만', 비·눈 오는 날 늦었으면 '비 오는 날만', 아니면 '매일'
 *
 * 줄이기: 목표보다 여유 있게 도착한 날이 이어지면 조건을 1분씩 줄이고 0이 되면 없애요(알려줌).
 * 사용자는 경로 카드에서 언제든 [해제]할 수 있어요.
 */
object Guard {
    const val MAX_MIN = 20

    data class Cond(
        val id: Long,
        val createdDay: Long,
        /** 0 = 매일, 1~7 = 그 요일만 */
        val dow: Int,
        /** "" = 날씨 상관없음, "rain"/"snow" = 그 날씨만 */
        val weather: String,
        val minutes: Int,
        /** 원인 한 줄 (예: '구로11번 버스 정체') */
        val cause: String,
        /** 생긴 이유 (예: '12/16(수) 목표보다 5분 늦음') */
        val why: String,
    ) {
        fun appliesTo(date: LocalDate, weatherKind: String): Boolean =
            (dow == 0 || dow == date.dayOfWeek.value) && (weather.isEmpty() || weather == weatherKind)

        fun scopeText(): String = listOfNotNull(
            if (dow == 0) null else Calibrator.dowName(dow) + "요일",
            when (weather) { "rain" -> "비 오는 날"; "snow" -> "눈 오는 날"; else -> null },
        ).joinToString(" ").ifEmpty { "매일" }
    }

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)

    fun list(c: Context, favId: Long): List<Cond> {
        val arr = runCatching { JSONArray(sp(c).getString("guard_$favId", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                Cond(it.optLong("id"), it.optLong("d"), it.optInt("w"), it.optString("wx"), it.optInt("m"), it.optString("c"), it.optString("y"))
            }
        }
    }

    private fun save(c: Context, favId: Long, list: List<Cond>) {
        val arr = JSONArray()
        list.filter { it.minutes > 0 }.forEach {
            arr.put(JSONObject().put("id", it.id).put("d", it.createdDay).put("w", it.dow).put("wx", it.weather).put("m", it.minutes).put("c", it.cause).put("y", it.why))
        }
        sp(c).edit().putString("guard_$favId", arr.toString()).apply()
    }

    fun remove(c: Context, favId: Long, id: Long) {
        save(c, favId, list(c, favId).filterNot { it.id == id })
        AppLog.i(c, "조건", "경로 $favId 조건 해제 (사용자)")
    }

    fun clear(c: Context, favId: Long) = sp(c).edit().remove("guard_$favId").apply()

    /** 그날 더 일찍 나설 분 (조건 합계, 최대 20분) */
    fun extraMin(c: Context, favId: Long, date: LocalDate, weatherKind: String): Int =
        list(c, favId).filter { it.appliesTo(date, weatherKind) }.sumOf { it.minutes }.coerceAtMost(MAX_MIN)

    data class Outcome(val title: String, val text: String)

    /**
     * 도착할 때마다: 늦었으면 원인을 따져 조건을 만들거나 키우고, 넉넉했으면 조금 줄임.
     * @param late 🎯 목표 대비 분 (+ = 늦음)
     * @param leaveDelay 안내보다 늦게 나선 분
     * @param segOver 측정 구간별 (이름, 계획보다 더 걸린 분)
     * @param calibratedMin 이번에 구간 시간 보정으로 이미 늘린 분 (겹쳐 세지 않게)
     * @return 알릴 내용 (없으면 null)
     */
    fun learn(
        c: Context, favId: Long, routeName: String, date: LocalDate, weatherKind: String,
        late: Int, leaveDelay: Int, segOver: List<Pair<String, Int>>, calibratedMin: Int,
    ): Outcome? {
        val all = list(c, favId).toMutableList()
        val dayText = "${date.monthValue}/${date.dayOfMonth}(${Calibrator.dowName(date.dayOfWeek.value)})"
        if (late <= 0) {
            // 넉넉히 도착: 여유가 3분 넘게 남았으면 오늘 적용된 조건을 1분씩 줄임
            val slack = -late
            val applied = all.filter { it.appliesTo(date, weatherKind) }
            if (slack < 3 || applied.isEmpty()) return null
            val shrunk = all.map { if (it in applied) it.copy(minutes = it.minutes - 1) else it }
            save(c, favId, shrunk)
            val gone = shrunk.filter { it.minutes <= 0 }
            AppLog.i(c, "조건", "'$routeName' 여유 ${slack}분 도착 → 조건 1분씩 줄임, 해제 ${gone.size}개")
            return if (gone.isNotEmpty()) Outcome(
                "🛡 '$routeName' 조건을 풀었어요",
                gone.joinToString(" · ") { it.cause } + " — 요즘 여유 있게 도착하고 있어서 더 일찍 나설 필요가 없어졌어요",
            ) else null
        }

        // 왜 늦었나: 늦게 나섬 / 가장 많이 늦은 구간 / 나머지(환승·걷기)
        val reasons = mutableListOf<Pair<String, Int>>()
        if (leaveDelay >= 2) reasons += "늦게 나섬" to leaveDelay
        segOver.filter { it.second >= 2 }.sortedByDescending { it.second }.take(2).forEach { (n, m) -> reasons += "$n 정체" to m }
        val explained = reasons.sumOf { it.second }
        if (late - explained >= 2) reasons += "환승·걷기 등" to (late - explained)
        val main = reasons.maxByOrNull { it.second }?.first ?: "예상보다 오래 걸림"

        // 이번에 구간 보정으로 이미 늘린 만큼은 빼고, 1분 더 넉넉히
        val need = (late + 1 - calibratedMin).coerceAtLeast(0)
        val dow = if (date.dayOfWeek.value == 1) 1 else 0          // 월요일은 따로 (출근길 정체)
        val wx = weatherKind.takeIf { it == "rain" || it == "snow" }.orEmpty()
        val cause = (if (wx == "rain") "비 오는 날 " else if (wx == "snow") "눈 오는 날 " else if (dow == 1) "월요일 " else "") + "$main 대비"
        var added: Cond? = null
        if (need > 0) {
            val same = all.indexOfFirst { it.dow == dow && it.weather == wx && it.cause == cause }
            if (same >= 0) {
                val cur = all[same]
                all[same] = cur.copy(minutes = (cur.minutes + need).coerceAtMost(MAX_MIN), why = "$dayText 목표보다 ${late}분 늦음 (누적)")
                added = all[same]
            } else {
                added = Cond(System.currentTimeMillis(), date.toEpochDay(), dow, wx, need.coerceAtMost(MAX_MIN), cause, "$dayText 목표보다 ${late}분 늦음")
                all += added
            }
            save(c, favId, all)
        }
        AppLog.i(c, "조건", "'$routeName' ${late}분 늦음 · 원인 ${reasons.joinToString { "${it.first} ${it.second}분" }} · 보정 ${calibratedMin}분 · 조건 +${need}분")

        val why = reasons.joinToString(", ") { "${it.first} +${it.second}분" }.ifEmpty { "예상보다 오래 걸림" }
        val fix = buildList {
            if (calibratedMin > 0) add("구간 시간 +${calibratedMin}분 보정")
            added?.let { add("🛡 ${it.scopeText()} '${it.cause}' +${need}분 (총 ${it.minutes}분)") }
        }.joinToString(" · ")
        return Outcome(
            "🛡 '$routeName' 목표보다 ${late}분 늦었어요",
            "원인: $why. " + if (fix.isNotEmpty()) "다음부터 변수를 추가해 미연에 방지할게요 → $fix · 알람·나설 시각에 반영했어요" else "이미 반영돼 있어요",
        )
    }
}
