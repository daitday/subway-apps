package com.daitday.subwayalarm.tracking

import com.daitday.subwayalarm.data.Route
import com.daitday.subwayalarm.data.SubwayData

/**
 * GPS 위치로 경로 위의 현재 역/정류장을 판단합니다.
 *
 * - 현재 위치 이후(앞쪽)의 역들 중 위치 오차를 고려한 반경 안에서 가장 가까운 곳을 현재 위치로 봅니다.
 *   (지나온 역으로 되돌아가지 않으므로 반대편 정류장에 잘못 붙는 일을 막습니다.)
 * - GPS가 경로 위의 지점을 **처음 확인하기 전까지는 시간 추정을 하지 않습니다.**
 *   집에서 걷거나 정류장에서 기다리는 동안 '벌써 몇 정거장 갔다'고 잘못 판단하지 않게 하기 위해서예요.
 *   GPS가 끝내 못 잡으면 사용자가 '탔어요'로 직접 확인할 수 있습니다([confirmBoarding]).
 * - 지하 구간처럼 위치가 오래 잡히지 않으면, 마지막으로 확인된 지점부터 흐른 시간을
 *   [segmentSeconds](시간 계획의 구간별 시간: 내 기록·대기·환승 걷기 포함)에 맞춰 진행을 추정합니다.
 */
class StationTracker(
    private val route: Route,
    private val estimateWhenNoFix: Boolean,
    /** i → i+1 구간의 예상 시간(초). 크기 = 정류장 수 - 1 */
    private val segmentSeconds: DoubleArray,
    startTimeMs: Long,
) {
    val lastIndex = route.stops.lastIndex

    var currentIndex = 0
        private set
    /** 현재 위치가 GPS 확인이 아니라 시간 추정이면 true */
    var estimated = false
        private set
    /** 아직 GPS(또는 '탔어요')로 경로 위 지점을 한 번도 확인하지 못했으면 true */
    var awaitingFirstFix = true
        private set
    var lastAccuracy: Float? = null
        private set
    var lastDistanceToCurrent: Double? = null
        private set

    private var confirmedIndex = 0
    private var confirmedAt = startTimeMs

    /** @return 현재 위치가 바뀌었으면 true */
    fun onLocation(lat: Double, lon: Double, accuracy: Float, nowMs: Long): Boolean {
        lastAccuracy = accuracy
        if (accuracy > MAX_USABLE_ACCURACY_M) return false

        // 추정 상태라면 실제로 확인된 지점부터 다시 찾아 추정을 바로잡습니다.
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

        val changed = best != currentIndex || estimated || awaitingFirstFix
        currentIndex = best
        confirmedIndex = best
        confirmedAt = nowMs
        estimated = false
        awaitingFirstFix = false
        lastDistanceToCurrent = bestDist
        return changed
    }

    /** '탔어요': GPS 대신 사용자가 지금 승차했다고 확인 → 이 시각부터 시간 추정 시작 */
    fun confirmBoarding(nowMs: Long): Boolean {
        if (!awaitingFirstFix) return false
        awaitingFirstFix = false
        confirmedIndex = currentIndex
        confirmedAt = nowMs
        estimated = false
        return true
    }

    /** 주기적으로 호출. 위치가 오래 잡히지 않으면 시간 계획에 맞춰 진행을 추정합니다. */
    fun onTick(nowMs: Long): Boolean {
        if (!estimateWhenNoFix || awaitingFirstFix || currentIndex >= lastIndex) return false
        val elapsed = (nowMs - confirmedAt) / 1000.0
        var idx = confirmedIndex
        var acc = 0.0
        while (idx < lastIndex) {
            val seg = segmentSeconds.getOrElse(idx) { DEFAULT_SEGMENT_SEC }.coerceAtLeast(MIN_SEGMENT_SEC)
            if (acc + seg > elapsed) break
            acc += seg
            idx++
        }
        if (idx > currentIndex) {
            currentIndex = idx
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
        const val DEFAULT_SEGMENT_SEC = 120.0
        const val MIN_SEGMENT_SEC = 30.0
    }
}
