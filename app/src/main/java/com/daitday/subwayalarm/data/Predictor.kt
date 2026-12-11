package com.daitday.subwayalarm.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * 🤖 AI 예측: 경로마다 '오늘은 평소보다 몇 분 일찍 나서야 지각하지 않는지'를 예측해요.
 *
 * 휴대폰 안에서만 학습하는 작은 예측 모델이에요 (서버·외부 AI 없음).
 *  - 학습 데이터: 그 경로로 추적해서 도착할 때마다 '🎯 도착 목표보다 몇 분 늦었/빨랐는지'를 기록
 *    (그날 예측으로 이미 일찍 나선 만큼은 되돌려서, 예측이 없었다면 얼마나 늦었을지를 배움)
 *  - 모델: 최근일수록 무게를 둔 평균(추세) + 요일 효과 + 날씨(비·눈) 효과.
 *    요일·날씨 효과는 기록이 적을 때 과하게 믿지 않도록 줄여서 반영(수축 추정).
 *  - 결과: 늦을 것으로 예측되면 그만큼(최대 [MAX_MIN]분) 나서는 시각·기상 알람을 앞당김. 3번 이상 기록부터.
 */
object Predictor {
    const val MIN_TRIPS = 3
    const val MAX_MIN = 20
    private const val KEEP = 30
    private const val RECENCY = 0.85
    private const val SHRINK = 2.0

    /** 탈것 구간 하나의 계획 vs 실제 (분): 타는 곳 도착 → 내리는 곳 도착 = 대기 + 타고 가는 시간 */
    data class Seg(val key: String, val label: String, val waitKey: String, val planned: Int, val actual: Int, val plannedWait: Int)

    data class Trip(
        val day: Long,
        val dow: Int,
        val weather: String,
        val leaveDelay: Int,
        val arriveDelay: Int,
        /** 그날 예측으로 이미 앞당긴 분 */
        val applied: Int,
        /** 구간별 계획 vs 실제 */
        val segs: List<Seg> = emptyList(),
        /** 나선 뒤 도착까지 계획 소요 / 실제 소요 (분, -1 = 모름) */
        val plannedTotal: Int = -1,
        val actualTotal: Int = -1,
    ) {
        /** 예측이 없었다면 도착 목표보다 몇 분 늦었을지 */
        val y: Int get() = arriveDelay + applied
    }

    data class Prediction(
        /** 앞당길 분 (0 = 계획대로) */
        val minutes: Int,
        val raw: Double,
        val trips: Int,
        val reasons: List<String>,
    )

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)

    fun trips(c: Context, favId: Long): List<Trip> {
        val arr = runCatching { JSONArray(sp(c).getString("trips_$favId", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                val sa = it.optJSONArray("segs")
                val segs = if (sa == null) emptyList() else (0 until sa.length()).mapNotNull { j ->
                    sa.optJSONObject(j)?.let { g -> Seg(g.optString("k"), g.optString("l"), g.optString("wk"), g.optInt("p"), g.optInt("a"), g.optInt("pw")) }
                }
                Trip(it.optLong("d"), it.optInt("w"), it.optString("wx"), it.optInt("ld"), it.optInt("ad"), it.optInt("ap"),
                    segs, it.optInt("pt", -1), it.optInt("at", -1))
            }
        }
    }

    /** 도착할 때마다 기록 (같은 날 같은 경로는 마지막 것으로) */
    fun record(c: Context, favId: Long, t: Trip) {
        val list = trips(c, favId).filterNot { it.day == t.day } + t
        val arr = JSONArray()
        list.sortedBy { it.day }.takeLast(KEEP).forEach {
            val sa = JSONArray()
            it.segs.forEach { g -> sa.put(JSONObject().put("k", g.key).put("l", g.label).put("wk", g.waitKey).put("p", g.planned).put("a", g.actual).put("pw", g.plannedWait)) }
            arr.put(
                JSONObject().put("d", it.day).put("w", it.dow).put("wx", it.weather).put("ld", it.leaveDelay).put("ad", it.arriveDelay).put("ap", it.applied)
                    .put("segs", sa).put("pt", it.plannedTotal).put("at", it.actualTotal)
            )
        }
        sp(c).edit().putString("trips_$favId", arr.toString()).apply()
    }

    fun clear(c: Context, favId: Long) = sp(c).edit().remove("trips_$favId").apply()

    fun enabled(c: Context): Boolean = sp(c).getBoolean("aiPredict", true)
    fun setEnabled(c: Context, on: Boolean) = sp(c).edit().putBoolean("aiPredict", on).apply()

    private val dowName = mapOf(1 to "월", 2 to "화", 3 to "수", 4 to "목", 5 to "금", 6 to "토", 7 to "일")

    /**
     * [date]에 [weather]("" / rain / snow)일 때 예측. 기록이 [MIN_TRIPS]번 미만이면 null.
     */
    fun predict(c: Context, favId: Long, date: LocalDate, weather: String): Prediction? {
        val all = trips(c, favId).filter { date.toEpochDay() - it.day in 0..90 }
        if (all.size < MIN_TRIPS) return null
        // 1) 추세: 최근일수록 무게
        val sorted = all.sortedBy { it.day }
        var wsum = 0.0; var ysum = 0.0
        sorted.reversed().forEachIndexed { i, t ->
            val w = Math.pow(RECENCY, i.toDouble())
            wsum += w; ysum += w * t.y
        }
        val base = ysum / wsum
        // 2) 요일 효과 (같은 요일의 남는 차이, 기록 수가 적으면 줄여서)
        val dow = date.dayOfWeek.value
        val same = all.filter { it.dow == dow }
        val dowAdj = if (same.isEmpty()) 0.0 else same.map { it.y - base }.average() * same.size / (same.size + SHRINK)
        // 3) 날씨 효과 (비·눈 온 날과 맑은 날 차이)
        val wet = all.filter { it.weather.isNotEmpty() }
        val dry = all.filter { it.weather.isEmpty() }
        val wetGap = if (wet.isNotEmpty() && dry.isNotEmpty()) (wet.map { it.y }.average() - dry.map { it.y }.average()) * wet.size / (wet.size + SHRINK) else 0.0
        val weatherAdj = when {
            weather.isEmpty() -> 0.0
            weather == RoutineItem.COND_SNOW -> wetGap * 1.3
            else -> wetGap
        }
        val raw = base + dowAdj + weatherAdj
        val minutes = Math.round(raw).toInt().coerceIn(0, MAX_MIN)
        val reasons = buildList {
            add(
                when {
                    base >= 0.5 -> "최근 ${all.size}번 평균 🎯 목표보다 ${fmt(base)}분 늦음"
                    base <= -0.5 -> "최근 ${all.size}번 평균 🎯 목표보다 ${fmt(-base)}분 일찍 도착"
                    else -> "최근 ${all.size}번 대부분 🎯 목표에 맞춰 도착"
                }
            )
            if (kotlin.math.abs(dowAdj) >= 0.5) add("${dowName[dow]}요일 ${sign(dowAdj)}${fmt(kotlin.math.abs(dowAdj))}분 (${same.size}번)")
            if (kotlin.math.abs(weatherAdj) >= 0.5) add("${if (weather == RoutineItem.COND_SNOW) "눈" else "비"} 오는 날 ${sign(weatherAdj)}${fmt(kotlin.math.abs(weatherAdj))}분")
        }
        return Prediction(minutes, raw, all.size, reasons)
    }

    private fun fmt(d: Double) = if (d >= 9.5) Math.round(d).toString() else "%.0f".format(d).let { if (it == "0") "1" else it }
    private fun sign(d: Double) = if (d >= 0) "+" else "−"
}
