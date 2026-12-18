package com.daitday.subwayalarm.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * 🚪 출발 습관 학습: 지각을 안 하려면 '나서는 것'부터 늦지 않아야 해요.
 *
 * 저장 경로로 이동할 때마다 '안내한 나설 시각 vs 실제로 나선 시각'(위치로 측정)과,
 * 기상 알람 뒤 실제로 일어난 시각(일어났어요/알림 지움)을 모아요.
 *  - 평소 늦게 나서는 만큼 기상·준비·5분 전·나서기 알람을 그만큼 먼저 울려요 (나설 시각 자체는 그대로).
 *    → 알람에 맞춰 움직이면 실제로는 제때 나서게 돼요.
 *  - 첫 기록부터 조금씩(1번 2/3, 2번 4/5), 3번부터는 최근 5번 중앙값 그대로. 최대 15분.
 *  - 제때 나서는 날이 이어지면 중앙값이 내려가서 저절로 줄어요.
 *  - 원인: 늦게 일어남(다시 알림) / 준비가 길어짐 을 나눠서 알려줘요.
 */
object Habit {
    const val MAX_SHIFT = 15
    private const val USE_LAST = 5

    data class Entry(val day: Long, val leaveDelay: Int, val wakeLate: Int?)

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)

    fun entries(c: Context, favId: Long): List<Entry> {
        val arr = runCatching { JSONArray(sp(c).getString("habit_$favId", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { Entry(it.optLong("d"), it.optInt("l"), if (it.has("w")) it.optInt("w") else null) }
        }
    }

    fun clear(c: Context, favId: Long) = sp(c).edit().remove("habit_$favId").remove("wakePlan_$favId").remove("wokeAt_$favId").apply()

    /** 기상 알람이 처음 울린 시각 (그날) */
    fun noteWakeAlarm(c: Context, favId: Long, atMs: Long) =
        sp(c).edit().putString("wakePlan_$favId", "${LocalDate.now()}@$atMs").apply()

    /** 일어났어요 / 알림 지움 시각 */
    fun noteWoke(c: Context, favId: Long, atMs: Long) =
        sp(c).edit().putString("wokeAt_$favId", "${LocalDate.now()}@$atMs").apply()

    /** 오늘 기상 알람보다 몇 분 늦게 일어났는지 (기록 없으면 null) */
    fun wakeLateToday(c: Context, favId: Long): Int? {
        val today = LocalDate.now().toString()
        fun read(k: String) = sp(c).getString(k, null)?.split("@")?.takeIf { it.size == 2 && it[0] == today }?.get(1)?.toLongOrNull()
        val plan = read("wakePlan_$favId") ?: return null
        val woke = read("wokeAt_$favId") ?: return null
        return Math.round((woke - plan) / 60_000.0).toInt().coerceAtLeast(0)
    }

    /** 이번 이동의 출발 기록 (위치로 나선 시각을 잰 날만) */
    fun record(c: Context, favId: Long, date: LocalDate, leaveDelay: Int, wakeLate: Int?) {
        val list = entries(c, favId).filterNot { it.day == date.toEpochDay() } + Entry(date.toEpochDay(), leaveDelay, wakeLate)
        val arr = JSONArray()
        list.takeLast(20).forEach { e -> arr.put(JSONObject().put("d", e.day).put("l", e.leaveDelay).also { o -> e.wakeLate?.let { o.put("w", it) } }) }
        sp(c).edit().putString("habit_$favId", arr.toString()).apply()
    }

    /** 알람을 먼저 울릴 분 (평소 늦게 나서는 만큼) */
    fun shiftMin(c: Context, favId: Long): Int {
        if (favId < 0) return 0
        val last = entries(c, favId).filter { it.leaveDelay in -30..60 }.takeLast(USE_LAST)
        if (last.isEmpty()) return 0
        val v = last.map { it.leaveDelay.coerceAtLeast(0) }.sorted()
        val med = if (v.size % 2 == 1) v[v.size / 2].toDouble() else (v[v.size / 2 - 1] + v[v.size / 2]) / 2.0
        val n = last.size
        val w = if (n >= 3) 1.0 else n / (n + 0.5)
        return Math.round(med * w).toInt().coerceIn(0, MAX_SHIFT)
    }

    /**
     * 🏢 퇴근형(나설 수 있는 시각이 정해진 경로): 퇴근 시각 뒤 실제로 몇 분 뒤에 나서는지 (최근 5번 중앙값, 0~40분).
     * 알람을 당기는 대신 '도착 예정'을 그만큼 늦게 잡는 데 써요.
     */
    fun fixedDelay(c: Context, favId: Long): Int {
        if (favId < 0) return 0
        val last = entries(c, favId).filter { it.leaveDelay in -30..90 }.takeLast(USE_LAST)
        if (last.isEmpty()) return 0
        val v = last.map { it.leaveDelay.coerceAtLeast(0) }.sorted()
        val med = if (v.size % 2 == 1) v[v.size / 2] else (v[v.size / 2 - 1] + v[v.size / 2]) / 2
        return med.coerceIn(0, 40)
    }

    /** 늦게 나선 원인 한 줄 */
    fun cause(leaveDelay: Int, wakeLate: Int?): String = when {
        wakeLate == null -> "준비하다 늦어졌어요"
        wakeLate >= leaveDelay - 1 -> "늦게 일어났어요 (기상 알람보다 ${wakeLate}분 늦게)"
        wakeLate >= 2 -> "늦게 일어남 ${wakeLate}분 + 준비가 ${leaveDelay - wakeLate}분 더 걸림"
        else -> "제때 일어났지만 준비가 ${leaveDelay}분 더 걸렸어요"
    }
}
