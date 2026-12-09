package com.daitday.subwayalarm.tracking

import com.daitday.subwayalarm.data.Route
import com.daitday.subwayalarm.data.SubwayData

/**
 * GPS 위치로 경로 위의 현재 역을 판단합니다.
 *
 * - 현재 역 이후(앞쪽)의 역들 중에서 위치 오차를 고려한 반경 안에 있는 가장 가까운 역을 현재 역으로 봅니다.
 *   (지나온 역으로 되돌아가지 않으므로 반대편 역에 잘못 붙는 일을 막습니다.)
 * - 지하 구간처럼 위치가 오래 잡히지 않으면, 마지막으로 확인된 역에서 흐른 시간으로 진행을 추정합니다.
 */
class StationTracker(
    private val route: Route,
    private val estimateWhenNoFix: Boolean,
    private val secondsPerStation: Int,
    startTimeMs: Long,
) {
    val lastIndex = route.stops.lastIndex

    var currentIndex = 0
        private set
    var estimated = false
        private set
    var lastAccuracy: Float? = null
        private set
    var lastDistanceToCurrent: Double? = null
        private set

    private var confirmedIndex = 0
    private var confirmedAt = startTimeMs

    /** @return 현재 역이 바뀌었으면 true */
    fun onLocation(lat: Double, lon: Double, accuracy: Float, nowMs: Long): Boolean {
        lastAccuracy = accuracy
        if (accuracy > MAX_USABLE_ACCURACY_M) return false

        // 추정 상태라면 실제로 확인된 역부터 다시 찾아 추정을 바로잡습니다.
        val searchFrom = if (estimated) confirmedIndex else currentIndex
        var best = -1
        var bestDist = Double.MAX_VALUE
        for (i in searchFrom..lastIndex) {
            val st = route.stops[i].station
            // 버스 정류장은 간격이 좁고 지상이라 GPS가 정확하므로 더 좁은 반경을 씁니다.
            val radius = if (st.isBus) accuracy.toDouble().coerceIn(BUS_MIN_RADIUS_M, BUS_MAX_RADIUS_M)
            else accuracy.toDouble().coerceIn(MIN_MATCH_RADIUS_M, MAX_MATCH_RADIUS_M)
            val d = SubwayData.distanceMeters(lat, lon, st.lat, st.lon)
            if (d <= radius && d < bestDist) { best = i; bestDist = d }
        }
        if (best < 0) return false

        val changed = best != currentIndex || estimated
        currentIndex = best
        confirmedIndex = best
        confirmedAt = nowMs
        estimated = false
        lastDistanceToCurrent = bestDist
        return changed
    }

    /** 주기적으로 호출. 위치가 오래 잡히지 않으면 시간으로 진행을 추정합니다. */
    fun onTick(nowMs: Long): Boolean {
        if (!estimateWhenNoFix || currentIndex >= lastIndex) return false
        val elapsed = nowMs - confirmedAt
        val perStation = secondsPerStation * 1000L
        if (elapsed < perStation) return false
        val est = (confirmedIndex + (elapsed / perStation).toInt()).coerceAtMost(lastIndex)
        if (est > currentIndex) {
            currentIndex = est
            estimated = true
            return true
        }
        return false
    }

    val remaining: Int get() = lastIndex - currentIndex

    companion object {
        const val MAX_USABLE_ACCURACY_M = 2000f
        const val MIN_MATCH_RADIUS_M = 350.0
        const val MAX_MATCH_RADIUS_M = 900.0
        const val BUS_MIN_RADIUS_M = 120.0
        const val BUS_MAX_RADIUS_M = 300.0
    }
}
