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

    /** 정확한 GPS(정류장과 안 맞아도)를 마지막으로 받은 시각과 위치 — 'GPS가 살아 있는지' 판단용 */
    private var lastGoodFixAt = 0L
    private var lastLat = 0.0
    private var lastLon = 0.0

    /** GPS가 잘 잡히고 있음 = 실제 위치를 알 수 있음 → 버스·걷기는 시간으로 앞서 나가지 않음 */
    private fun gpsAlive(nowMs: Long) = lastGoodFixAt > 0 && nowMs - lastGoodFixAt < GPS_FRESH_MS

    /** 관리자 화면용: 시간 추정을 멈춘 이유 */
    var holdNote = ""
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
    fun isBusRide(i: Int) = i in 0 until lastIndex && !route.isWalk(i) && route.stops[i].station.isBus && route.stops[i + 1].station.isBus

    private fun setAnchor(index: Int, at: Long) { anchorIndex = index; anchorAt = at; currentAt = at }

    /** 확실한 신호(GPS·역 진입·탑승)로 마지막으로 확인한 지점과 시각 — 정차 신호가 섞여 틀어져도 안전 위치의 바닥 */
    private var hardIndex = 0
    private var hardAt = startTimeMs
    private fun setHard(index: Int, at: Long) { hardIndex = index; hardAt = at }

    /** 지금 지점([currentIndex])에 닿은 시각(확인 또는 추정). 남은 시간에서 '이미 지나온 만큼'을 빼는 데 씀 */
    private var currentAt = startTimeMs

    /**
     * 지금 구간에서 이미 지나온 초. 남은 시간 = (지금 지점부터 계획) − 이것.
     * 이걸 안 빼면 다음 역이 확인될 때까지 도착 예정이 시간 흐르는 만큼 계속 늦어져요(재시작하면 돌아오던 문제).
     * 계획 구간 시간의 90%까지만 빼서, 그보다 오래 걸리면(정체·대기) 그만큼은 실제로 늦어지는 것으로 봐요.
     */
    // ---------------- 🧭 경로 이탈 ----------------
    private var offCount = 0
    private var offSince = 0L
    /** 관리자·로그용: 마지막 이탈 판단 */
    var offRouteNote = ""
        private set

    /**
     * 경로를 벗어났는지 (다른 역·다른 방향·다른 버스를 탐).
     * 출발이 확인된 뒤(경로 위에서 한 번이라도 가까이 잡힌 뒤), 정확한 GPS(100m 이내)가
     *  - 경로선(정류장·역을 이은 선)에서 멀리 떨어졌거나 (버스 400m · 걷기 600m · 지하철 1.2km + 오차)
     *  - 이미 지난 역·정류장(2곳 이상 뒤) 바로 옆에 있으면 (반대 방향)
     * 3번 연속, 90초 넘게 이어질 때 true.
     */
    fun checkOffRoute(lat: Double, lon: Double, accuracy: Float, nowMs: Long): Boolean {
        if (awaitingFirstFix || firstSeen.isEmpty() || accuracy > 100f || currentIndex >= lastIndex) { offCount = 0; return false }
        val cosLat = Math.cos(Math.toRadians(lat))
        fun xy(la: Double, lo: Double) = Pair((lo - lon) * 111_320.0 * cosLat, (la - lat) * 110_540.0)
        var best = Double.MAX_VALUE
        var bestSeg = 0
        for (i in 0 until lastIndex) {
            val (ax, ay) = xy(route.stops[i].station.lat, route.stops[i].station.lon)
            val (bx, by) = xy(route.stops[i + 1].station.lat, route.stops[i + 1].station.lon)
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val px = ax + t * dx; val py = ay + t * dy
            val d = Math.sqrt(px * px + py * py)
            if (d < best) { best = d; bestSeg = i }
        }
        val a = route.stops[bestSeg].station; val b = route.stops[bestSeg + 1].station
        val limit = when {
            route.isWalk(bestSeg) -> 600.0
            a.isBus && b.isBus -> 400.0
            else -> 1200.0
        } + accuracy
        // 반대 방향: 확인된 곳보다 2곳 이상 뒤의 역·정류장 바로 옆
        val behind = (0 until (confirmedIndex - 1).coerceAtLeast(0)).firstOrNull { i ->
            val s = route.stops[i].station
            val (x, y) = xy(s.lat, s.lon)
            Math.sqrt(x * x + y * y) < (if (s.isBus) 120.0 else 300.0)
        }
        val off = best > limit || behind != null
        if (!off) { offCount = 0; return false }
        if (offCount == 0) offSince = nowMs
        offCount++
        offRouteNote = if (behind != null) "지난 곳(${route.stops[behind].station.name}) 옆 · 반대 방향"
        else "경로선에서 ${best.toInt()}m (허용 ${limit.toInt()}m, ${a.name}→${b.name} 구간)"
        return offCount >= 3 && nowMs - offSince >= 90_000L
    }

    /** 마지막 지점에 닿은 시각(확인 또는 시간 추정, elapsedRealtime) — 아직이면 null */
    val reachedLastAt: Long? get() = if (!awaitingFirstFix && currentIndex >= lastIndex) currentAt else null

    fun spentInCurrentSec(nowMs: Long): Double {
        if (awaitingFirstFix) return 0.0
        // 마지막 역(추정 포함)에 닿은 뒤: 내려서 걷는 시간도 흐른 만큼 줄어듦 (도착 예정이 계속 밀리지 않게)
        if (currentIndex >= lastIndex) return ((nowMs - currentAt) / 1000.0).coerceAtLeast(0.0)
        val planned = seg(currentIndex) * paceAt(currentIndex)
        return ((nowMs - currentAt) / 1000.0).coerceIn(0.0, planned * SPENT_CAP)
    }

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
        if (accuracy <= GOOD_FIX_ACCURACY_M) { lastGoodFixAt = nowMs; lastLat = lat; lastLon = lon }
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
        if (best < 0) {
            // 정류장 사이에서 잡힌 위치가 이미 다음 정류장(들)을 '지나친' 곳이면 그 정류장까지 지나간 것으로
            // (버스가 위치 간격 사이에 내릴 곳을 지나치면, 위치가 계속 와서 시간 추정도 멈춰 있어 알림이 영영 안 울리던 문제)
            val passed = passedIndex(lat, lon, accuracy, searchFrom)
            if (passed <= currentIndex) return false
            lastFixAt = nowMs
            currentIndex = passed
            confirmedIndex = passed
            setAnchor(passed, nowMs)
            setHard(passed, nowMs)
            estimated = false
            awaitingFirstFix = false
            lastStopNote = "위치가 ${route.stops[passed].station.name}을(를) 지난 곳 → 지나친 것으로 봄"
            return true
        }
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
        setHard(best, nowMs)
        // 학습용 '그곳에 닿은 시각'은 가까이서 잡힌 것만 (지하철역 900m 밖에서 잡혀도 위치 추적엔 쓰지만,
        // 시간 측정엔 쓰면 환승 걷기·출구 나오는 시간이 섞여서 구간 시간이 크게 부풀었음)
        val strict = if (route.stops[best].station.isBus) STRICT_BUS_M else STRICT_SUBWAY_M
        if (bestDist <= strict && accuracy <= strict) firstSeen.putIfAbsent(best, nowMs)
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
        if (paceRideIndex < 0 || i < paceRideIndex || i >= lastIndex) return 1.0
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
        setHard(index, nowMs)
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
            setHard(currentIndex, nowMs - (waitAt(currentIndex) * 1000).toLong())
            rideIndex = currentIndex; rideAt = nowMs
            return true
        }
        // 승차 지점에서 기다리던 중이면(아직 출발 전) 대기 시간을 실제로 맞춤
        if (isRideStart(currentIndex) && anchorIndex == currentIndex) {
            setAnchor(currentIndex, nowMs - (waitAt(currentIndex) * 1000).toLong())
            setHard(currentIndex, nowMs - (waitAt(currentIndex) * 1000).toLong())
            rideIndex = currentIndex; rideAt = nowMs
            return true
        }
        return false
    }

    // ---------------- 4. 지하철 정차(가속도) ----------------

    /** 가속도로 확인한 지하철 정차 횟수 (1번이라도 잡히면 정차 신호를 믿고, 시간만으로는 늦게 넘김) */
    var trainStops = 0
        private set
    /** 관리자 화면용: 마지막 정차 판단 */
    var lastStopNote = ""
        private set

    /**
     * 지하철 위치 (GPS 없음): 시간표 + '역마다 최대 1분 지연' 범위 + 가속도 정차.
     *
     * 지하철은 정해진 선로를 달려서 역 사이 시간이 거의 일정하고, 늦어지는 건 앞 열차 때문에 역·터널에서
     * 잠깐 서는 것뿐이에요(한 번에 최대 약 1분). 그래서 k번째 다음 역에 도착하는 시각은
     *   이르면  계획 − 12%(최소 20초)
     *   늦으면  계획 + 1분 × 지난 역 수(최대 3분)
     * 범위 안에 있어요. 정차가 잡히면 이 범위에 드는 역 중 '계획 + 보통 지연(역당 15초)'에 가장 가까운 역으로 정하고,
     * 범위보다 이른 정차는 터널에서 앞차를 기다린 것으로 보고 무시해요. 정차한 역을 새 기준점으로 삼아 오차가 쌓이지 않아요.
     */
    /**
     * 반경 안에 맞는 정류장이 없을 때: 위치가 정류장 j를 지나 j+1 쪽(또는 마지막 정류장 너머)에 있으면 j를 반환.
     * 판단: 경로를 따라 가장 가까운 구간(j-1→j 또는 j→j+1)에 투영했을 때 j를 넘어섰는지.
     */
    private fun passedIndex(lat: Double, lon: Double, accuracy: Float, from: Int): Int {
        if (accuracy > GOOD_FIX_ACCURACY_M * 2) return -1
        var bestJ = -1
        var bestOff = Double.MAX_VALUE
        for (j in maxOf(from, 1)..lastIndex) {
            val a = route.stops[j - 1].station; val b = route.stops[j].station
            if (!b.isBus) continue   // 지하철역은 지하라 위치로 '지나침'을 보지 않음
            val ab = SubwayData.distanceMeters(a.lat, a.lon, b.lat, b.lon).coerceAtLeast(1.0)
            val ap = SubwayData.distanceMeters(a.lat, a.lon, lat, lon)
            val bp = SubwayData.distanceMeters(b.lat, b.lon, lat, lon)
            // b를 넘어섰나: a에서 b보다 멀고, b 쪽이 더 가까움
            val beyond = ap > ab && bp < ap
            if (!beyond) continue
            // 다음 구간이 있으면 그 구간 위(=다음 정류장보다 가까움)일 때만, 마지막이면 1.5km 안
            val off = if (j < lastIndex) {
                val c = route.stops[j + 1].station
                val bc = SubwayData.distanceMeters(b.lat, b.lon, c.lat, c.lon)
                val cp = SubwayData.distanceMeters(c.lat, c.lon, lat, lon)
                if (bp + cp > bc * 1.4 + 100) continue   // 다음 구간에서 벗어난 곳
                bp + cp - bc
            } else {
                if (bp > 1500) continue
                bp
            }
            if (off < bestOff) { bestOff = off; bestJ = j }
        }
        return bestJ
    }

    fun onTrainStop(nowMs: Long): Boolean {
        if (awaitingFirstFix || anchorIndex >= lastIndex || !isSubwayRide(anchorIndex)) return false
        val stopAt = nowMs - STOP_CONFIRM_LAG_MS   // 멈춘 뒤 확인까지 걸린 시간만큼 앞당김
        val elapsed = (stopAt - anchorAt) / 1000.0
        // 이미 추정으로 넘긴 역이면 그 역에 정차한 것일 수 있음 (뒤로는 안 감)
        val minTarget = if (estimated && currentIndex > anchorIndex) currentIndex else currentIndex + 1
        // 열차는 모든 역에 섬 → 정차 = '지금까지 관찰한 속도(stopPace)'로 봤을 때 가장 가까운 역.
        // 첫 역 예상의 절반도 안 돼서 선 건 터널에서 앞차를 기다린 것으로 보고 무시.
        // (예전: 계획 속도 기준으로만 맞춰서, 계획보다 빠른 열차는 정차를 '너무 이르다'며 버리거나
        //  한 역 뒤로 잘못 붙여 도착 알림이 3~8분 늦게 울렸음)
        var k = anchorIndex
        var acc = 0.0
        var best = -1
        var bestErr = Double.MAX_VALUE
        var firstExp = -1.0
        while (k < lastIndex && isSubwayRide(k)) {
            acc += seg(k) * stopPace
            val target = k + 1
            if (firstExp < 0 && target >= minTarget) firstExp = acc
            if (target >= minTarget) {
                val err = kotlin.math.abs(elapsed - acc)
                if (err < bestErr) { best = target; bestErr = err }
            }
            if (acc > elapsed + seg(k) * stopPace) break
            k++
        }
        if (best < 0 || (firstExp > 0 && elapsed < firstExp * TUNNEL_HOLD_FRACTION)) {
            lastStopNote = "정차 무시: 역 사이(앞차 대기)로 봄 · 기준 ${route.stops[anchorIndex].station.name} +${elapsed.toInt()}초"
            return false
        }
        // 관찰 속도 갱신 (계획 대비 실제, 0.6~1.5)
        val planned = rideSec(anchorIndex, best).takeIf { it > 0 } ?: (anchorIndex until best).sumOf { seg(it) }
        if (planned > 0) stopPace = (stopPace * 0.6 + (elapsed / planned) * 0.4).coerceIn(0.6, 1.5)
        trainStops++
        lastStopNote = "정차 → ${route.stops[best].station.name} (기준 +${elapsed.toInt()}초 · 속도 x${"%.2f".format(stopPace)})"
        currentIndex = best
        setAnchor(best, stopAt)
        estimated = true
        return true
    }

    /** 정차 신호로 관찰한 지하철 속도 (계획 대비, 1.0 = 계획대로) */
    var stopPace = 1.0
        private set

    // ---------------- 5·6. 시간 ----------------

    /** 주기적으로 호출. 신호가 없으면 계획대로 가정하고, 시간 계획에 맞춰 진행을 추정합니다. */
    fun onTick(nowMs: Long): Boolean {
        if (awaitingFirstFix) {
            if (nowMs < fallbackAtMs) return false
            // GPS가 잘 잡히는데 승차 지점에 안 왔으면 아직 출발 안 한 것 (집에 있음) → '탔다고 가정' 안 함
            if (gpsAlive(nowMs)) { holdNote = "출발 전: GPS로 아직 승차 지점에 안 온 것을 확인"; return false }
            // 아무 신호도 없이 시간이 지남 → 계획대로 승차 지점에 도착해 탔다고 가정
            awaitingFirstFix = false
            setAnchor(currentIndex, plannedArriveAtMs)
            setHard(currentIndex, plannedArriveAtMs)
            estimated = true
        }
        if (!estimateWhenNoFix || currentIndex >= lastIndex) return false
        // 버스·걷기 구간은 GPS가 살아 있으면 GPS가 정답: 시간만 흘렀다고 다음 정류장으로 넘기지 않음
        // (버스를 아직 안 탔는데 시간표대로 진행되던 문제). 지하철은 지하라 GPS가 없어서 시간으로 추정.
        if (!isSubwayRide(currentIndex) && gpsAlive(nowMs)) {
            holdNote = if (isRideStart(currentIndex)) "${route.stops[currentIndex].station.name}에서 기다리는 중 (GPS로 아직 출발 안 함 확인)"
            else "GPS로 위치 확인 중 (시간 추정 안 함)"
            return false
        }
        holdNote = ""
        val elapsed = (nowMs - anchorAt) / 1000.0
        // 지하철 구간은 '역마다 보통 15초 지연'을 더해 넘김.
        // 정차 감지가 동작 중이면 정차 신호를 기다리고, '최대 지연(역당 1분, 최대 3분)'이 지나도 없을 때만 시간으로 넘김
        val trustStops = trainStops > 0
        var idx = anchorIndex
        var acc = 0.0
        var hold = 0.0
        var j = 0
        var reached = 0.0   // idx에 닿은 것으로 보는 시각(기준점 + 초)
        var reachedUsual = 0.0   // 같은 곳에 '보통 지연'으로 닿았을 시각 (정차 신호를 놓쳤을 때 기준점)
        val alive = gpsAlive(nowMs)
        while (idx < lastIndex) {
            // 지하철에서 내려 버스·걷기로 넘어가는 건 GPS가 살아 있으면 GPS로 확인
            if (alive && idx > currentIndex && !isSubwayRide(idx)) break
            acc += seg(idx) * paceAt(idx) * (if (isSubwayRide(idx)) stopPace else 1.0)
            if (isSubwayRide(idx)) {
                j++
                hold = if (trustStops) HOLD_MAX_SEC * minOf(j, HOLD_STACK) else EXP_HOLD_SEC * minOf(j, HOLD_STACK)
            }
            if (acc + hold > elapsed) break
            reached = acc + hold
            reachedUsual = acc + EXP_HOLD_SEC * minOf(j, HOLD_STACK)
            idx++
        }
        if (idx > currentIndex) {
            currentIndex = idx
            estimated = true
            // 정차 신호를 믿고 기다렸는데 최대 지연이 지나도 안 옴 = 이 폰에선 정차를 놓침
            // → 정차 신호 기다리기를 그만두고 보통 지연(역당 15초)으로 돌아감. 안 그러면 계속 3분씩 뒤처짐
            if (trustStops) {
                trainStops = 0
                lastStopNote = "정차 신호를 놓쳐 시간 추정으로 전환"
                // 기준점은 '지금'이 아니라 보통 속도로 그 역에 닿았을 시각 (최대 지연을 기다린 만큼 뒤처지지 않게)
                setAnchor(idx, anchorAt + (reachedUsual * 1000).toLong())
            } else {
                currentAt = anchorAt + (reached * 1000).toLong()
            }
            return true
        }
        return false
    }

    val remaining: Int get() = lastIndex - currentIndex

    /**
     * 🛏 하차 알림용 '빠를 수도 있는' 위치. 지하(GPS 없음)에서 시간으로만 추정할 때, 열차가 계획보다 빠르면
     * (급행·덜 붐비는 시간·보수적인 시간표) 추정이 실제보다 뒤처져 도착 알림이 내린 뒤에 울릴 수 있음
     * → 계획보다 [FAST_FACTOR]만큼 빠르게 달린다고 봤을 때의 역 (정차 대기 없이), 
     * 늦게 깨우면 못 내리지만 1~2역 일찍 깨우는 건 괜찮다는 원칙.
     */
    fun safeIndex(nowMs: Long): Int {
        if (awaitingFirstFix || currentIndex >= lastIndex) return currentIndex
        // 🚌 버스: 위치가 드문드문 오면(화면 꺼짐·절전) 다음 위치를 기다리는 사이 내릴 곳을 지나칠 수 있음
        //  → 마지막 위치에서 관찰한 속도의 80%로 앞서 본 정류장 (위치가 오면 그 위치로 바로 바로잡음)
        if (isBusRide(currentIndex)) {
            // 타는 정류장에서 기다리는 중이면 앞서 보지 않음 (버스가 늦게 와도 '도착' 오알림 없게) — 한 정류장이라도 지난 뒤부터
            if (isRideStart(currentIndex) || lastFixAt <= 0 || nowMs - lastFixAt < BUS_SAFE_AFTER_MS) return currentIndex
            val elapsed = (nowMs - lastFixAt) / 1000.0
            var idx = currentIndex
            var acc = 0.0
            while (idx < lastIndex && isBusRide(idx)) {
                acc += seg(idx) * paceAt(idx) * FAST_FACTOR
                if (acc > elapsed) break
                idx++
            }
            return idx.coerceIn(currentIndex, lastIndex)
        }
        if (!isSubwayRide(currentIndex)) return currentIndex
        if (!estimated && gpsAlive(nowMs)) return currentIndex
        // ① 마지막 기준점(정차 신호 포함)에서 관찰 속도의 80%로  ② 마지막 확실한 신호에서 계획 속도의 80%로 — 더 앞선 쪽
        fun ahead(fromIdx: Int, fromAt: Long, pace: Double): Int {
            val elapsed = (nowMs - fromAt) / 1000.0
            var idx = fromIdx
            var acc = 0.0
            while (idx < lastIndex && (idx == fromIdx || isSubwayRide(idx)) && isSubwayRide(idx)) {
                acc += seg(idx) * pace * FAST_FACTOR
                if (acc > elapsed) break
                idx++
            }
            return idx
        }
        val a = ahead(anchorIndex, anchorAt, stopPace)
        val h = if (hardIndex <= currentIndex && isSubwayRide(hardIndex)) ahead(hardIndex, hardAt, 1.0) else currentIndex
        return maxOf(a, h).coerceIn(currentIndex, lastIndex)
    }

    companion object {
        const val MAX_USABLE_ACCURACY_M = 2000f
        /** 이 정도 정확도면 '지금 어디 있는지' 믿을 수 있음 */
        const val GOOD_FIX_ACCURACY_M = 100f
        /** 마지막 정확한 GPS가 이 안이면 GPS가 살아 있다고 봄 */
        const val GPS_FRESH_MS = 90_000L
        /** 버스에서 마지막 위치 뒤 이만큼 지나면 안전 위치로 앞서 봄 */
        const val BUS_SAFE_AFTER_MS = 20_000L
        /** 남은 시간에서 지나온 시간을 뺄 때 구간 계획의 몇 %까지 */
        const val SPENT_CAP = 0.9
        /** 시간 측정에 쓸 만큼 가까이서 잡힌 것 */
        const val STRICT_BUS_M = 150.0
        const val STRICT_SUBWAY_M = 400.0
        const val MIN_MATCH_RADIUS_M = 350.0
        const val MAX_MATCH_RADIUS_M = 900.0
        const val BUS_MIN_RADIUS_M = 120.0
        const val BUS_MAX_RADIUS_M = 300.0
        const val DEFAULT_SEGMENT_SEC = 120.0
        const val MIN_SEGMENT_SEC = 30.0
        /** 앞 열차 때문에 한 번에 늦어지는 최대 시간 (역·터널 대기) */
        const val HOLD_MAX_SEC = 60.0
        /** 최대 지연을 몇 역까지 쌓을지 (연달아 모든 역에서 1분씩 서는 일은 드묾) */
        const val HOLD_STACK = 3
        /** 보통 지연 (역당) */
        const val EXP_HOLD_SEC = 15.0
        /** 정차가 계획보다 이만큼 일찍 와도 '그 역 정차'로 인정 (빠른 열차를 놓치지 않게, 0.12 → 0.3) */
        const val EARLY_FRACTION = 0.3
        /** 알림용 안전 위치: 계획보다 이 비율로 빨리 달린다고 가정 */
        const val FAST_FACTOR = 0.8
        /** 다음 역 예상 시간의 이 비율도 안 돼서 선 정차는 터널 대기로 봄 */
        const val TUNNEL_HOLD_FRACTION = 0.5
        const val EARLY_MIN_SEC = 20.0
        const val LATE_GRACE_SEC = 20.0
        /** 가속도: 조용해진 뒤 정차로 확인하기까지 (MotionSensors.STOP_CONFIRM_MS) */
        const val STOP_CONFIRM_LAG_MS = 8_000L
    }
}
