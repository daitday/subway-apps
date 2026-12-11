package com.daitday.subwayalarm.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 🤖 AI 보정: 저장 경로마다 도착할 때 모은 '구간별 계획 vs 실제'를 분석해서,
 * 같은 구간을 3번 이상 다녀오면 실제(중앙값)와 2분 이상 차이 나는 구간 시간을 스스로 고쳐요.
 *  - 고친 내용은 경로별 보정 기록에 남고, 관리자 화면에서 되돌릴 수 있어요.
 *  - 사용자는 아무것도 입력하지 않아도 돼요: 다닐수록 계획이 실제 습관·노선 상황에 맞춰져요.
 *
 * 구간 측정: 타는 곳에 도착한 시각 → 내리는 곳에 도착한 시각 (= 기다린 시간 + 타고 간 시간).
 * 보정은 '타고 가는 시간'에 반영하고(실제 − 계획 대기), 대기 시간은 사용자가 정한 값을 존중해요.
 */
object Calibrator {
    const val MIN_SAMPLES = 3
    private const val USE_LAST = 5
    private const val MIN_DIFF = 2

    /** [from] = 보정 전 직접 입력값(null = 기본 추정값이었음), [fromShown] = 보정 전 분 */
    data class Change(val at: Long, val key: String, val label: String, val from: Int?, val fromShown: Int, val to: Int)

    data class SegStat(val key: String, val label: String, val planned: Int, val median: Int, val n: Int)

    data class Stats(
        val trips: Int,
        /** 🎯 목표보다 늦지 않게 도착한 횟수 */
        val onTime: Int,
        /** 소요 시간 예측 평균 오차(분, 실제 − 계획) */
        val avgTotalErr: Double?,
        /** 소요 시간 예측 평균 절대 오차(분) */
        val mae: Double?,
        val avgLeaveDelay: Double?,
        val segs: List<SegStat>,
    )

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)

    fun enabled(c: Context) = sp(c).getBoolean("aiCalibrate", true)
    fun setEnabled(c: Context, on: Boolean) = sp(c).edit().putBoolean("aiCalibrate", on).apply()

    fun log(c: Context, favId: Long): List<Change> {
        val arr = runCatching { JSONArray(sp(c).getString("calib_$favId", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                Change(it.optLong("t"), it.optString("k"), it.optString("l"), if (it.isNull("f")) null else it.optInt("f"), it.optInt("fs"), it.optInt("to"))
            }
        }
    }

    private fun saveLog(c: Context, favId: Long, list: List<Change>) {
        val arr = JSONArray()
        list.takeLast(30).forEach { arr.put(JSONObject().put("t", it.at).put("k", it.key).put("l", it.label).put("f", it.from ?: JSONObject.NULL).put("fs", it.fromShown).put("to", it.to)) }
        sp(c).edit().putString("calib_$favId", arr.toString()).apply()
    }

    fun stats(c: Context, favId: Long): Stats {
        val trips = Predictor.trips(c, favId)
        val withTotal = trips.filter { it.plannedTotal > 0 && it.actualTotal > 0 }
        val errs = withTotal.map { (it.actualTotal - it.plannedTotal).toDouble() }
        val bySeg = trips.flatMap { it.segs }.groupBy { it.key }
        val segs = bySeg.map { (k, list) ->
            val last = list.takeLast(USE_LAST)
            SegStat(k, last.last().label, last.last().planned, median(last.map { it.actual }), last.size)
        }
        return Stats(
            trips = trips.size,
            onTime = trips.count { it.arriveDelay <= 0 },
            avgTotalErr = errs.takeIf { it.isNotEmpty() }?.average(),
            mae = errs.takeIf { it.isNotEmpty() }?.map { kotlin.math.abs(it) }?.average(),
            avgLeaveDelay = trips.takeIf { it.isNotEmpty() }?.map { it.leaveDelay.toDouble() }?.average(),
            segs = segs,
        )
    }

    /**
     * 도착할 때마다 호출: 3번 이상 모인 구간 중 계획과 2분 이상 다른 구간의 '타고 가는 시간'을 실제에 맞춤.
     * @return 이번에 고친 내용 (없으면 빈 목록)
     */
    fun run(c: Context, favId: Long, legMinutes: Map<String, Int>, rideDefault: (String) -> Int?, save: (Map<String, Int>) -> Unit): List<Change> {
        if (!enabled(c)) return emptyList()
        val trips = Predictor.trips(c, favId)
        val bySeg = trips.flatMap { it.segs }.groupBy { it.key }
        val map = legMinutes.toMutableMap()
        val changes = mutableListOf<Change>()
        for ((key, list) in bySeg) {
            val last = list.takeLast(USE_LAST)
            if (last.size < MIN_SAMPLES) continue
            val med = median(last.map { it.actual })
            val latest = last.last()
            if (kotlin.math.abs(med - latest.planned) < MIN_DIFF) continue
            // 실제(대기+탑승) − 계획 대기 = 새 탑승 시간
            val ride = (med - latest.plannedWait).coerceAtLeast(1)
            val before = legMinutes[key] ?: rideDefault(key) ?: (latest.planned - latest.plannedWait)
            if (before == ride) continue
            map[key] = ride
            changes += Change(System.currentTimeMillis(), key, latest.label, legMinutes[key], before, ride)
        }
        if (changes.isNotEmpty()) {
            save(map)
            saveLog(c, favId, log(c, favId) + changes)
        }
        return changes
    }

    /** 보정 되돌리기: 그 구간을 보정 전 값으로 */
    fun undo(c: Context, favId: Long, change: Change, legMinutes: Map<String, Int>, save: (Map<String, Int>) -> Unit) {
        val map = legMinutes.toMutableMap()
        if (change.from == null) map.remove(change.key) else map[change.key] = change.from
        save(map)
        saveLog(c, favId, log(c, favId).filterNot { it.at == change.at && it.key == change.key })
    }

    fun clear(c: Context, favId: Long) = sp(c).edit().remove("calib_$favId").apply()

    private fun median(v: List<Int>): Int = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
}
