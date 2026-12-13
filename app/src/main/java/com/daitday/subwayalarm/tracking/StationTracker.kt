package com.daitday.subwayalarm.tracking

import com.daitday.subwayalarm.data.Route
import com.daitday.subwayalarm.data.SubwayData

/**
 * 경로 위의 현재 역/정류장을 여러 신호로 판단합니다. 사용자가 누를 버튼은 없습니다.
 *
 * 신호 우선순위
 *  1. GPS로 역/정류장 확인 (가장 확실) → 이 위치로 고정, 추정을 바로잡음
 *  2. 역 진입(기압 + GPS 끊김) → 그 역에 도착한 것으로 봄
 *  3. 탑승 감지(활동 인식 '차량', 버스 속도) → 이 시각에 출발한 것으로 시간 기준을 맞춤
 *  4. 지하철 정차 감지(가속도, 시험) → 한 역 진행
 *  5. 시간 계획(구간별 시간)으로 추정
 *  6. 아무 신호도 없으면 계획대로 탔다고 가정 ([fallbackAtMs])
 *
 * 기준점(anchor) = "어느 지점에 몇 시에 있었다". 시간 추정은 기준점부터 [segmentSeconds]를 따라갑니다.
 * 탑승 구간의 첫 구간 시간에는 대기 시간([waitSeconds])이 포함되어 있습니다.
 */
class StationTracker(
    private val route: Route,
    private val estimateWhenNoFix: Boolean,
    /** i → i+1 구간의 예상 시간(초). 크기 = 정류장 수 - 1 */
    private val segmentSeconds: DoubleArray,
    /** i 지점에서 탈 때 기다리는 시간(초) (탑승 시작 지점만 0보다 큼) */
    private val waitSeconds: DoubleArray,
    startTimeMs: Long,
    /** 계획상 첫 승차 지점에 도착할 시각 (집 → 정류장 걷기 후) */
    private val plannedArriveAtMs: Long,
    /** 이때까지 아무 신호가 없으면 계획대로 탔다고 가정 */
    private val fallbackAtMs: Long,
) {
    val lastIndex = route.stops.lastIndex

    var currentIndex = 0
        private set
    /** 현재 위치가 GPS/역 진입 확인이 아니라 추정이면 true */
    var estimated = false
        private set
    /** 아직 어떤 신호로도 출발을 확인하지 못함 (걷기·대기 중) */
    var awaitingFirstFix = true
        private set
    var lastAccuracy: Float? = null
        private set
    /** 마지막 GPS 확인 시각 */
    var lastFixAt = 0L
        private set

    private var confirmedIndex = 0
    private var anchorIndex = 0
    private var anchorAt = startTimeMs

    // 실제 속도 계산용: 이번 탑승의 출발 지점·시각
    private var rideIndex = -1
    private var rideAt = 0L
    /** 실제 걸린 시간 ÷ 계획 시간 (1.2 = 계획보다 20% 느림). GPS로 3구간 이상 확인돼야 계산 */
    var paceRatio: Double? = null
        private set

    private fun waitAt(i: Int) = waitSeconds.getOrElse(i) { 0.0 }
    private fun seg(i: Int) = segmentSeconds.getOrElse(i) { DEFAULT_SEGMENT_SEC }.coerceAtLeast(MIN_SEGMENT_SEC)
    /** 대기를 뺀 순수 이동 시간 */
    private fun rideSec(from: Int, to: Int): Double = (from until to).sumOf { (seg(it) - waitAt(it)).coerceAtLeast(0.0) }

    /** 탑승 구간 시작 지점인지 (그 지점에서 기다렸다가 탐) */
    fun isRideStart(i: Int) = waitAt(i) > 0.0

    /** i → i+1 이 지하철 탑승 구간인지 */
    fun isSubwayRide(i: Int) = i in 0 until lastIndex && !route.isWalk(i) && !route.stops[i + 1].station.isBus

    private fun setAnchor(index: Int, at: Long) { anchorIndex = index; anchorAt = at }

    /** 역·정류장에 실제로 도착한 것이 확인된 첫 시각(elapsedRealtime). 추정은 넣지 않음 → 구간별 실제 소요 분석용 */
    val firstSeen = mutableMapOf<Int, Long>()

    // ---------------- 첫 버스 탑승 시각 기록 (학습용) ----------------
    private var watchStart = -1
    private var watchEnd = -1
    /** 첫 버스에 실제로 탄 시각(elapsedRealtime). 직접 감지 또는 다음 정류장 GPS에서 역산 */
    var watchedBoardAt: Long? = null
        private set
    var watchedBoardInferred = false
        private set

    /** [start] 정류장에서 타서 [end]에서 내리는 첫 버스의 탑승 시각을 기록 */
    fun watchBoarding(start: Int, end: Int) { watchStart = start; watchEnd = end }

    private fun noteBoard(index: Int, at: Long, inferred: Boolean) {
        if (index != watchStart) return
        val prev = watchedBoardAt
        if (prev != null && (!watchedBoardInferred || inferred)) return
        watchedBoardAt = at; watchedBoardInferred = inferred
    }

    // ---------------- 1. GPS ----------------

    /** @return 현재 위치가 바뀌었으면 true */
    fun onLocation(lat: Double, lon: Double, accuracy: Float, nowMs: Long): Boolean {
        lastAccuracy = accuracy
        if (accuracy > MAX_USABLE_ACCURACY_M) return false

        val searchFrom = if (estimated) confirmedIndex else currentIndex
        var best = -1
        var bestDist = Double.MAX_VALUE
        for (i in searchFrom..lastIndex) {
            val st = route.stops[i].station
            val radius = if (st.isBus) accuracy.toDouble().coerceIn(BUS_MIN_RADIUS_M, BUS_MAX_RADIUS_M)
            else accuracy.toDouble().coerceIn(MIN_MATCH_RADIUS_M, MAX_MATCH_RADIUS_M)
            val d = SubwayData.distanceMeters(lat, lon, st.lat, st.lon)
            if (d <= radius && d < bestDist) { best = i; bestDist = d }
        }
        if (best < 0) return false
        lastFixAt = nowMs

        // 첫 버스를 탄 순간을 못 잡았는데 그 버스의 다음 정류장들에서 잡힘 → 탑승 시각 역산
        if (watchStart >= 0 && watchedBoardAt == null && best in (watchStart + 1)..minOf(watchEnd, watchStart + 4)) {
            noteBoard(watchStart, nowMs - (rideSec(watchStart, best) * 1000).toLong(), inferred = true)
        }

        // 출발 전 확인 없이 곧장 중간 정류장에서 잡혔다면: 탑승 시각을 거꾸로 계산
        if (awaitingFirstFix && best > 0) {
            val start = (best downTo 0).firstOrNull { isRideStart(it) } ?: 0
            if (start < best) { rideIndex = start; rideAt = nowMs - (rideSec(start, best) * 1000).toLong() }
        }
        updatePace(best, nowMs)

        val changed = best != currentIndex || estimated || awaitingFirstFix
        currentIndex = best
        confirmedIndex = best
        setAnchor(best, nowMs)
        firstSeen.putIfAbsent(best, nowMs)
        estimated = false
        awaitingFirstFix = false
        return changed
    }

    private fun updatePace(index: Int, nowMs: Long) {
        if (rideIndex < 0 || index <= rideIndex + 2) return
        // 같은 탑승 구간 안에서만 (중간에 갈아타는 곳이 있으면 계산 안 함)
        if ((rideIndex until index).any { route.isWalk(it) }) return
        val planned = rideSec(rideIndex, index)
        if (planned <= 0) return
        val raw = ((nowMs - rideAt) / 1000.0 / planned).coerceIn(0.6, 2.0)
        // 몇 정거장만 보고 단정하지 않게: 계획상 10분은 타 봐야 온전히 믿음 (그 전엔 1.0 쪽으로 당김)
        val w = (planned / 600.0).coerceIn(0.0, 1.0)
        paceRatio = (1.0 + (raw - 1.0) * w).coerceIn(0.7, 1.8)
        paceRideIndex = rideIndex
    }

    /** 속도를 잰 탑승이 시작된 지점 (그 탈것에만 속도 반영) */
    var paceRideIndex = -1
        private set

    /** [i] 구간에 쓸 속도: 속도를 잰 같은 탈것 안에서만, 갈아탄 뒤엔 계획대로 */
    fun paceAt(i: Int): Double {
        val p = paceRatio ?: return 1.0
        if (paceRideIndex < 0 || i < paceRideIndex) return 1.0
        if ((paceRideIndex until i).any { route.isWalk(it) } || route.isWalk(i)) return 1.0
        return p
    }

    /** 지금 위치에서 화면에 보여줄 속도 (지금 탈것에 적용 중일 때만) */
    val activePace: Double? get() = paceRatio?.takeIf { paceAt(currentIndex) != 1.0 }

    // ---------------- 2. 역 진입 ----------------

    /** 기압 상승 + GPS 끊김으로 [index] 역에 들어갔다고 판단 */
    fun onStationEntered(index: Int, nowMs: Long): Boolean {
        if (index < currentIndex || index > lastIndex) return false
        if (!awaitingFirstFix && index == currentIndex && !estimated) return false
        currentIndex = index
        confirmedIndex = index
        setAnchor(index, nowMs)   // 이 시각부터 대기 + 탑승
        firstSeen.putIfAbsent(index, nowMs)
        estimated = false
        awaitingFirstFix = false
        return true
    }

    // ---------------- 3. 탑승 감지 ----------------

    /** 차량에 탔다(활동 인식 '차량' / 버스 속도). 지금 위치가 승차 지점이면 지금 출발한 것으로 맞춤 */
    fun onBoarded(nowMs: Long): Boolean {
        if (awaitingFirstFix || (isRideStart(currentIndex) && anchorIndex == currentIndex)) noteBoard(currentIndex, nowMs, inferred = false)
        if (awaitingFirstFix) {
            awaitingFirstFix = false
            estimated = currentIndex != confirmedIndex
            setAnchor(currentIndex, nowMs - (waitAt(currentIndex) * 1000).toLong())
            rideIndex = currentIndex; rideAt = nowMs
            return true
        }
        // 승차 지점에서 기다리던 중이면(아직 출발 전) 대기 시간을 실제로 맞춤
        if (isRideStart(currentIndex) && anchorIndex == currentIndex) {
            setAnchor(currentIndex, nowMs - (waitAt(currentIndex) * 1000).toLong())
            rideIndex = currentIndex; rideAt = nowMs
            return true
        }
        return false
    }

    // ---------------- 4. 지하철 정차(가속도) ----------------

    /** 달리다 멈춤 = 역 정차로 보고 한 역(시간상 가장 그럴듯한 역)으로 진행 */
    fun onTrainStop(nowMs: Long): Boolean {
        if (awaitingFirstFix || anchorIndex >= lastIndex || !isSubwayRide(anchorIndex)) return false
        val elapsed = (nowMs - anchorAt) / 1000.0
        // 첫 구간의 절반도 안 지났으면 신호 대기 등으로 보고 무시
        if (elapsed < seg(anchorIndex) * 0.5) return false
        // 기준점부터 시간상 가장 가까운 역을 고름 (최소 한 역)
        var idx = anchorIndex + 1
        var acc = seg(anchorIndex)
        while (idx < lastIndex && isSubwayRide(idx) && acc + seg(idx) * 0.5 < elapsed) { acc += seg(idx); idx++ }
        currentIndex = idx
        setAnchor(idx, nowMs)
        estimated = true
        return true
    }

    // ---------------- 5·6. 시간 ----------------

    /** 주기적으로 호출. 신호가 없으면 계획대로 가정하고, 시간 계획에 맞춰 진행을 추정합니다. */
    fun onTick(nowMs: Long): Boolean {
        if (awaitingFirstFix) {
            if (nowMs < fallbackAtMs) return false
            // 아무 신호도 없이 시간이 지남 → 계획대로 승차 지점에 도착해 탔다고 가정
            awaitingFirstFix = false
            setAnchor(currentIndex, plannedArriveAtMs)
            estimated = true
        }
        if (!estimateWhenNoFix || currentIndex >= lastIndex) return false
        val elapsed = (nowMs - anchorAt) / 1000.0
        var idx = anchorIndex
        var acc = 0.0
        while (idx < lastIndex) {
            val s = seg(idx) * paceAt(idx)
            if (acc + s > elapsed) break
            acc += s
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
