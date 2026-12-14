package com.daitday.subwayalarm.data

import org.json.JSONArray
import org.json.JSONObject

/** 사용자가 구성하는 이동 계획의 한 구간 */
sealed class PlanLeg {
    abstract val id: Long

    /** 걷기: 사용자가 정한 시간(분) */
    data class Walk(override val id: Long, val label: String, val minutes: Int) : PlanLeg()

    /** 지하철: 출발역 → 도착역 (환승은 경로 탐색이 알아서) */
    data class Subway(override val id: Long, val from: String, val to: String) : PlanLeg()

    /** 버스: 승차 ~ 하차 정류장 */
    data class Bus(override val id: Long, val leg: BusLeg) : PlanLeg()

    fun toJson(): JSONObject = when (this) {
        is Walk -> JSONObject().put("type", "walk").put("id", id).put("label", label).put("minutes", minutes)
        is Subway -> JSONObject().put("type", "subway").put("id", id).put("from", from).put("to", to)
        is Bus -> JSONObject().put("type", "bus").put("id", id).put("bus", leg.toJson())
    }

    /** id를 뺀 내용 비교용 */
    fun signature(): String = when (this) {
        is Walk -> "W:$label:$minutes"
        is Subway -> "S:$from>$to"
        is Bus -> "B:${leg.routeId}:${leg.board.name}>${leg.alight.name}:${leg.stops.size}"
    }

    companion object {
        fun fromJson(o: JSONObject): PlanLeg? = runCatching {
            val id = o.optLong("id", newId())
            when (o.getString("type")) {
                "walk" -> Walk(id, o.optString("label"), o.optInt("minutes", 5))
                "subway" -> Subway(id, o.getString("from"), o.getString("to"))
                "bus" -> BusLeg.fromJson(o.getJSONObject("bus"))?.let { Bus(id, it) }
                else -> null
            }
        }.getOrNull()

        private var seq = 0L
        fun newId(): Long = System.currentTimeMillis() * 100 + (seq++ % 100)
    }
}

/** 소요 시간 표의 한 줄 */
data class TimeItem(
    val kind: Kind,
    /** 사용자 기록(분)을 찾는 키. 걷기 구간은 계획에 직접 저장되므로 legId로 수정 */
    val key: String,
    val label: String,
    val detail: String,
    val estimateSec: Int,
    /** 경로(Route)에서의 위치: 탑승은 start..end, 나머지는 start=end=그 일이 일어나는 정류장 위치(-1 = 첫 탑승 전) */
    val start: Int,
    val end: Int,
    val isBus: Boolean = false,
    val walkLegId: Long? = null,
) {
    enum class Kind { WALK, WAIT, RIDE, TRANSFER }
}

/** 계획을 경로 + 소요 시간 표로 만든 결과 */
class BuiltPlan(val route: Route?, val items: List<TimeItem>, val problems: List<String>) {

    fun itemSeconds(item: TimeItem, overrides: Map<String, Int>): Int =
        if (item.kind == TimeItem.Kind.WALK) item.estimateSec
        else overrides[item.key]?.let { it * 60 } ?: item.estimateSec

    fun totalSeconds(overrides: Map<String, Int>): Int = items.sumOf { itemSeconds(it, overrides) }

    /** i 지점에서 탈 때 기다리는 시간(초). 탑승 시작 지점만 0보다 큼 */
    fun waitSecondsByIndex(overrides: Map<String, Int>): DoubleArray {
        val r = route ?: return DoubleArray(0)
        val out = DoubleArray(r.stops.size)
        for (it in items) if (it.kind == TimeItem.Kind.WAIT && it.start in out.indices) out[it.start] += itemSeconds(it, overrides).toDouble()
        return out
    }

    /** 첫 탑승 전 걷기(집 → 정류장) 시간(초) */
    fun homeWalkSeconds(overrides: Map<String, Int>): Int =
        items.filter { it.start < 0 }.sumOf { itemSeconds(it, overrides) }

    /**
     * 추적 중 시간 추정에 쓰는 i → i+1 구간별 예상 시간(초).
     * - 탑승 구간: 거리 추정값, 내 기록이 있으면 그 비율로 늘이거나 줄임
     * - 각 탑승의 첫 구간에는 그 탑승의 대기 시간을 더함 (승차 지점에서 기다린 뒤 출발하므로)
     * - 갈아타는 구간(걷기): 계획의 걷기/환승 걷기 시간
     */
    fun expectedSegmentSeconds(overrides: Map<String, Int>): DoubleArray {
        val r = route ?: return DoubleArray(0)
        val out = DoubleArray(r.stops.lastIndex) { r.segmentSeconds(it) }
        for (it in items) {
            if (it.kind != TimeItem.Kind.RIDE) continue
            val custom = overrides[it.key] ?: continue
            val all = (it.start until it.end).sumOf { i -> out[i] }
            if (all <= 0) continue
            val k = custom * 60.0 / all
            for (i in it.start until it.end) out[i] *= k
        }
        val walkTotals = HashMap<Int, Double>()
        for (it in items) {
            if ((it.kind == TimeItem.Kind.WALK || it.kind == TimeItem.Kind.TRANSFER) && it.start in out.indices && r.isWalk(it.start)) {
                walkTotals[it.start] = (walkTotals[it.start] ?: 0.0) + itemSeconds(it, overrides)
            }
        }
        for ((i, sec) in walkTotals) out[i] = sec
        for (it in items) {
            if (it.kind == TimeItem.Kind.WAIT && it.start in out.indices) out[it.start] += itemSeconds(it, overrides)
        }
        return out
    }

    /**
     * 추적 중 현재 위치([index])부터 도착까지 남은 시간(초).
     * 첫 탑승 전 걷기(집 → 정류장)는 이미 끝난 것으로 봅니다.
     */
    /**
     * 남은 시간의 구성: 지금 위치([index])부터 남은 줄마다 (줄, 초).
     * 탈것은 남은 구간만, 걷기·대기·환승은 아직 안 지난 것만. 오늘 속도[pace]는 지금 타고 있는 탈것에만 반영
     * (버스가 막힌다고 그 뒤 지하철·걷기까지 느려지는 건 아니라서).
     */
    fun remainingParts(index: Int, overrides: Map<String, Int>, pace: Double = 1.0, paceFrom: Int = -1): List<Pair<TimeItem, Int>> {
        val r = route ?: return emptyList()
        val out = ArrayList<Pair<TimeItem, Int>>()
        for (it in items) {
            when (it.kind) {
                TimeItem.Kind.WALK, TimeItem.Kind.TRANSFER, TimeItem.Kind.WAIT ->
                    if (it.start >= 0 && index <= it.start) out += it to itemSeconds(it, overrides)
                TimeItem.Kind.RIDE -> {
                    val from = index.coerceAtLeast(it.start)
                    if (from < it.end) {
                        val all = (it.start until it.end).sumOf { i -> r.segmentSeconds(i) }
                        val rest = (from until it.end).sumOf { i -> r.segmentSeconds(i) }
                        val custom = overrides[it.key]
                        var sec = if (custom != null && all > 0) custom * 60.0 * rest / all else rest
                        if (pace != 1.0 && paceFrom >= it.start && paceFrom < it.end && index >= it.start) sec *= pace
                        out += it to sec.toInt()
                    }
                }
            }
        }
        return out
    }

    fun remainingSeconds(index: Int, overrides: Map<String, Int>, pace: Double, paceFrom: Int): Int =
        remainingParts(index, overrides, pace, paceFrom).sumOf { it.second }

    fun remainingSeconds(index: Int, overrides: Map<String, Int>): Int = remainingParts(index, overrides).sumOf { it.second }
}

data class Plan(val legs: List<PlanLeg>) {

    val isEmpty: Boolean get() = legs.none { it !is PlanLeg.Walk }
    fun signature(): String = legs.joinToString("|") { it.signature() }

    fun toJson(): JSONArray = JSONArray().apply { legs.forEach { put(it.toJson()) } }

    /** 즐겨찾기 등에 보여줄 한 줄 요약 */
    fun summary(): String = legs.filter { it !is PlanLeg.Walk }.joinToString(" → ") {
        when (it) {
            is PlanLeg.Subway -> "${it.from}→${it.to}"
            is PlanLeg.Bus -> "${it.leg.routeName}번 ${it.leg.alight.name}"
            else -> ""
        }
    } + ((legs.lastOrNull() as? PlanLeg.Walk)?.takeIf { legs.size > 1 }?.let { " → 🚶${it.minutes}분" } ?: "")

    /** 마지막 탈것에서 내린 뒤 걷는 구간 (목적지까지) */
    fun endWalks(): List<PlanLeg.Walk> {
        val lastRide = legs.indexOfLast { it !is PlanLeg.Walk }
        if (lastRide < 0) return emptyList()
        return legs.drop(lastRide + 1).filterIsInstance<PlanLeg.Walk>()
    }

    /**
     * 경로와 소요 시간 표를 만듭니다.
     * - 탑승 구간마다 '대기' + '탑승' 줄
     * - 탑승 구간 사이에 걷기 구간이 없으면 거리로 추정한 '환승 걷기' 줄을 자동으로 넣음
     */
    fun build(data: SubwayData): BuiltPlan {
        val stops = ArrayList<RouteStop>()
        val items = ArrayList<TimeItem>()
        val problems = ArrayList<String>()
        // 경로가 다 만들어진 뒤에 추정값을 계산할 탑승/환승 줄
        data class Pending(val itemIndex: Int, val start: Int, val end: Int)
        val pending = ArrayList<Pending>()

        var prevRideKey: String? = null
        var walkedSinceRide = false

        fun addRide(key: String, label: String, newStops: List<RouteStop>, isBus: Boolean) {
            if (newStops.size < 2) return
            val prevLine = stops.lastOrNull()?.let { it.transferFrom ?: it.line }
            val startIdx = stops.size
            // 이전 탑승과 이어지는 곳: 자동 환승 걷기 줄
            if (prevRideKey != null && !walkedSinceRide) {
                items += TimeItem(
                    TimeItem.Kind.TRANSFER, "walk:$prevRideKey>$key", "환승 걷기",
                    "${stops.last().station.name} → ${newStops.first().station.name}", 0, startIdx - 1, startIdx - 1,
                )
                pending += Pending(items.lastIndex, startIdx - 1, startIdx)
            }
            newStops.forEachIndexed { i, s ->
                stops += if (i == 0 && startIdx > 0) s.copy(transferFrom = prevLine ?: s.transferFrom, walkBefore = true) else s
            }
            val endIdx = stops.lastIndex
            val board = newStops.first().station.name
            items += TimeItem(
                TimeItem.Kind.WAIT, "wait:$key", if (isBus) "$label 대기" else "지하철 대기",
                "$board 에서 기다리기", if (isBus) 300 else 180, startIdx, startIdx, isBus,
            )
            items += TimeItem(TimeItem.Kind.RIDE, key, label, "$board → ${newStops.last().station.name}", 0, startIdx, endIdx, isBus)
            pending += Pending(items.lastIndex, startIdx, endIdx)
            prevRideKey = key
            walkedSinceRide = false
        }

        legs.forEachIndexed { idx, leg ->
            when (leg) {
                is PlanLeg.Walk -> {
                    val pos = if (stops.isEmpty()) -1 else stops.lastIndex
                    val label = leg.label.ifBlank { defaultWalkLabel(idx) }
                    items += TimeItem(TimeItem.Kind.WALK, "walkleg:${leg.id}", label, "걷기", leg.minutes * 60, pos, pos, walkLegId = leg.id)
                    if (prevRideKey != null) walkedSinceRide = true
                }
                is PlanLeg.Subway -> {
                    val f = data.station(leg.from)
                    val t = data.station(leg.to)
                    val r = if (f != null && t != null) data.findRoute(f, t) else null
                    if (r == null) problems += "${leg.from} → ${leg.to} 지하철 경로를 찾지 못했어요"
                    else addRide("subway:${leg.from}|${leg.to}", "지하철", r.stops, isBus = false)
                }
                is PlanLeg.Bus -> {
                    val line = Journey.busLine(leg.leg)
                    val busStops = leg.leg.stops.mapIndexed { i, st ->
                        RouteStop(Station(-1000 * (idx + 1) - i, st.name, st.lat, st.lon, listOf(line.id), isBus = true), line)
                    }
                    addRide("${line.id}:${leg.leg.board.name}|${leg.leg.alight.name}", "${leg.leg.routeName}번 버스", busStops, isBus = true)
                }
            }
        }

        val route = if (stops.size >= 2) Route(stops) else null
        if (route != null) {
            for (p in pending) {
                val sec = (p.start until p.end).sumOf { route.segmentSeconds(it) }.toInt()
                items[p.itemIndex] = items[p.itemIndex].copy(estimateSec = sec)
            }
        }
        return BuiltPlan(route, items, problems)
    }

    fun defaultWalkLabel(index: Int): String = when (index) {
        0 -> "집 → 정류장"
        legs.lastIndex -> "목적지까지 걷기"
        else -> "걷기"
    }

    companion object {
        fun fromJson(text: String?): Plan? = runCatching {
            val arr = JSONArray(text ?: return null)
            Plan((0 until arr.length()).mapNotNull { PlanLeg.fromJson(arr.getJSONObject(it)) })
        }.getOrNull()

        /** 예전 방식(지하철 전 버스 / 지하철 / 지하철 후 버스 + 집·목적지 걷기 기록)을 계획으로 바꿉니다. */
        fun fromLegacy(
            from: String?, to: String?, busBefore: BusLeg?, busAfter: BusLeg?,
            homeMinutes: Int? = null, endMinutes: Int? = null,
        ): Plan {
            val legs = ArrayList<PlanLeg>()
            if (homeMinutes != null) legs += PlanLeg.Walk(PlanLeg.newId(), "집 → 정류장", homeMinutes)
            if (busBefore != null) legs += PlanLeg.Bus(PlanLeg.newId(), busBefore)
            if (!from.isNullOrEmpty() && !to.isNullOrEmpty()) legs += PlanLeg.Subway(PlanLeg.newId(), from, to)
            if (busAfter != null) legs += PlanLeg.Bus(PlanLeg.newId(), busAfter)
            if (endMinutes != null) legs += PlanLeg.Walk(PlanLeg.newId(), "목적지까지 걷기", endMinutes)
            return Plan(legs)
        }
    }
}
