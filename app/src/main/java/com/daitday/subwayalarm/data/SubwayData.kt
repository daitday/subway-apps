package com.daitday.subwayalarm.data

import android.content.Context
import org.json.JSONObject
import java.util.PriorityQueue
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class Line(
    val id: String,
    val name: String,
    val short: String,
    val color: Long,
)

data class Station(
    val id: Int,
    val name: String,
    val lat: Double,
    val lon: Double,
    val lineIds: List<String>,
    /** 버스 정류장이면 true (지하철역보다 좁은 반경으로 위치를 판단) */
    val isBus: Boolean = false,
)

/** 경로 위의 한 역. [transferFrom]이 있으면 이 역에서 [line]으로 갈아탑니다. */
data class RouteStop(
    val station: Station,
    val line: Line,
    val transferFrom: Line? = null,
    /** 이 역/정류장 직전이 걸어서 갈아타는 구간이면 true (계획의 새 탑승 구간 시작) */
    val walkBefore: Boolean = false,
)

data class Route(val stops: List<RouteStop>) {
    val transfers: Int get() = stops.count { it.transferFrom != null }
    val stationCount: Int get() = stops.size - 1
    val from: Station get() = stops.first().station
    val to: Station get() = stops.last().station

    /** i → i+1 구간을 달리는 노선 */
    fun segmentLine(i: Int): Line = stops[i + 1].transferFrom ?: stops[i + 1].line

    /** i → i+1 구간이 지하철역 ↔ 버스 정류장 사이의 도보 이동인지 */
    /** i → i+1 이 걷기 구간인지 (범위 밖이면 false: 마지막 역 다음 구간은 없음) */
    fun isWalk(i: Int): Boolean = i in 0 until stops.lastIndex &&
        (stops[i + 1].walkBefore || stops[i].station.isBus != stops[i + 1].station.isBus)

    val subwayHops: Int get() = (0 until stops.lastIndex).count { !isWalk(it) && !stops[it + 1].station.isBus }
    val busHops: Int get() = (0 until stops.lastIndex).count { !isWalk(it) && stops[it + 1].station.isBus }
    val hasBus: Boolean get() = stops.any { it.station.isBus }

    /** 같은 수단으로 이어서 타는 구간 (버스 한 노선 또는 지하철 전체) */
    data class Leg(val start: Int, val end: Int, val isBus: Boolean, val key: String, val label: String)

    /** 경로를 수단별 구간으로 나눕니다. 구간 사이(end → 다음 start)는 걷기·환승 대기입니다. */
    fun legs(): List<Leg> {
        val out = ArrayList<Leg>()
        var s = 0
        fun close(e: Int) {
            val isBus = stops[s].station.isBus
            val a = stops[s].station.name
            val b = stops[e].station.name
            out += if (isBus) {
                val line = stops[s].line
                Leg(s, e, true, "${line.id}:$a|$b", "${line.short}번 버스")
            } else Leg(s, e, false, "subway:$a|$b", "지하철")
        }
        for (i in 0 until stops.lastIndex) {
            val boundary = isWalk(i) || (stops[i + 1].station.isBus && stops[i + 1].transferFrom != null)
            if (boundary) { close(i); s = i + 1 }
        }
        close(stops.lastIndex)
        return out
    }

    /**
     * i → i+1 한 구간의 추정 시간(초). 실제 운행과 다를 수 있는 어림값입니다.
     * 지하철: 거리 ÷ 약 43km/h + 정차 30초, 지하철 환승 +5분
     * 버스: 거리 ÷ 약 18km/h + 정차 30초
     * 걷기: 거리×1.3 ÷ 1.2m/s + 역 출입 2분, 버스로 갈아탈 땐 대기 5분
     */
    fun segmentSeconds(i: Int): Double {
        val a = stops[i].station
        val next = stops[i + 1]
        val b = next.station
        val d = SubwayData.distanceMeters(a.lat, a.lon, b.lat, b.lon)
        var sec = when {
            // 걷기만 (대기는 다음 구간의 '대기' 단계로 따로 계산)
            isWalk(i) -> d * 1.3 / 1.2 + 120
            b.isBus && next.transferFrom != null -> d * 1.3 / 1.2
            b.isBus -> d / 5.0 + 30
            else -> d / 12.0 + 30
        }
        if (!b.isBus && !isWalk(i) && next.transferFrom != null && !next.transferFrom.id.startsWith("bus:")) sec += 300
        return sec
    }

    fun legEstimateSeconds(leg: Leg): Int = (leg.start until leg.end).sumOf { segmentSeconds(it) }.toInt()

    /** 이 구간 뒤에 이어지는 걷기·대기 시간(초). 마지막 구간이면 0 */
    fun transferAfterSeconds(leg: Leg): Int = if (leg.end < stops.lastIndex) segmentSeconds(leg.end).toInt() else 0

    /** 타기 전 기다리는 시간 추정(초): 버스 5분, 지하철 3분 */
    fun waitEstimateSeconds(leg: Leg): Int = if (leg.isBus) 300 else 180

    enum class StepKind { HOME_WALK, WAIT, RIDE, TRANSFER_WALK, END_WALK }

    /** 문에서 문까지 한 단계. [key]로 사용자가 입력한 분을 찾습니다. */
    data class Step(
        val kind: StepKind,
        val key: String,
        val label: String,
        val detail: String,
        val estimateSeconds: Int,
        val leg: Leg? = null,
    )

    /** 집 → 대기 → 탑승 → (걷기 → 대기 → 탑승)… → 목적지까지 걷기 */
    fun steps(): List<Step> {
        val legs = legs()
        val out = ArrayList<Step>()
        val first = stops.first().station
        val last = stops.last().station
        out += Step(StepKind.HOME_WALK, "home:${first.name}", "출발지 → ${first.name}", "집 등에서 첫 정류장/역까지 걷기", 0)
        legs.forEachIndexed { k, leg ->
            val board = stops[leg.start].station.name
            out += Step(
                StepKind.WAIT, "wait:${leg.key}",
                if (leg.isBus) "${leg.label} 대기" else "지하철 대기",
                "$board 에서 기다리는 시간", waitEstimateSeconds(leg), leg,
            )
            out += Step(
                StepKind.RIDE, leg.key, leg.label,
                "$board → ${stops[leg.end].station.name}", legEstimateSeconds(leg), leg,
            )
            if (k < legs.lastIndex) {
                val next = legs[k + 1]
                out += Step(
                    StepKind.TRANSFER_WALK, "walk:${leg.key}>${next.key}", "환승 걷기",
                    "${stops[leg.end].station.name} → ${stops[next.start].station.name}", transferAfterSeconds(leg), leg,
                )
            }
        }
        out += Step(StepKind.END_WALK, "end:${last.name}", "${last.name} → 목적지", "내려서 회사 등까지 걷기", 0)
        return out
    }

    /**
     * [fromIndex]부터 도착까지 예상 시간(초). [overrides]에 사용자가 입력한 분이 있으면 그 값을 씁니다.
     * [includeHome]: 출발 전 계산이면 true (집 → 첫 정류장 걷기 포함). 추적 중이면 false.
     * 대기 시간은 아직 그 구간을 타기 전(현재 위치가 승차 지점이거나 그 앞)일 때만 더합니다.
     */
    fun estimateSeconds(fromIndex: Int = 0, overrides: Map<String, Int> = emptyMap(), includeHome: Boolean = false): Int {
        fun ov(key: String): Double? = overrides[key]?.let { it * 60.0 }
        var total = 0.0
        val first = stops.first().station
        if (includeHome) total += ov("home:${first.name}") ?: 0.0
        val legs = legs()
        legs.forEachIndexed { k, leg ->
            if (fromIndex <= leg.start) total += ov("wait:${leg.key}") ?: waitEstimateSeconds(leg).toDouble()
            val from = fromIndex.coerceAtLeast(leg.start)
            if (from < leg.end) {
                val legDefault = (leg.start until leg.end).sumOf { segmentSeconds(it) }
                val remainDefault = (from until leg.end).sumOf { segmentSeconds(it) }
                val custom = ov(leg.key)
                total += if (custom != null && legDefault > 0) custom * (remainDefault / legDefault) else remainDefault
            }
            if (k < legs.lastIndex && fromIndex <= leg.end) {
                total += ov("walk:${leg.key}>${legs[k + 1].key}") ?: transferAfterSeconds(leg).toDouble()
            }
        }
        total += ov("end:${stops.last().station.name}") ?: 0.0
        return total.toInt()
    }

    /** 내려야 하는 지점들: 버스↔지하철(또는 버스↔버스)로 갈아타는 곳, 그리고 최종 목적지 */
    fun legEnds(): List<Int> =
        (0 until stops.lastIndex).filter {
            isWalk(it) || (stops[it + 1].transferFrom != null && (stops[it].station.isBus || stops[it + 1].station.isBus))
        } + stops.lastIndex

    /** 출발역에서 처음 타는 노선의 진행 방향(첫 환승역 또는 도착역) */
    fun firstDirection(): Station {
        val firstTransfer = stops.indexOfFirst { it.transferFrom != null }
        return if (firstTransfer > 0) stops[firstTransfer].station else to
    }
}

class SubwayData private constructor(
    val lines: Map<String, Line>,
    val stations: List<Station>,
    private val lineIndex: Map<String, Int>,
    private val adjacency: Map<Int, List<Int>>,
) {
    private val byName = stations.associateBy { it.name }

    fun station(name: String): Station? = byName[name]
    fun line(id: String): Line? = lines[id]
    fun linesOf(station: Station): List<Line> = station.lineIds.mapNotNull { lines[it] }

    private fun node(stationId: Int, lineId: String) = stationId * NODE_STRIDE + lineIndex.getValue(lineId)
    private fun nodeStation(node: Int) = node / NODE_STRIDE
    private val lineByIndex = lineIndex.entries.associate { it.value to lines.getValue(it.key) }
    private fun nodeLine(node: Int) = lineByIndex.getValue(node % NODE_STRIDE)

    /** 역명 검색: 부분 일치 + 초성 검색(예: "ㄱㄴ" → 강남) */
    fun search(query: String, limit: Int = 40): List<Station> {
        val q = query.replace(" ", "").removeSuffix("역")
        if (q.isEmpty()) return emptyList()
        val isChosung = q.all { it in CHOSUNG }
        return stations.asSequence()
            .filter { st -> if (isChosung) chosung(st.name).contains(q) else st.name.contains(q) }
            .sortedWith(compareBy<Station>({ !(if (isChosung) chosung(it.name) else it.name).startsWith(q) }, { it.name.length }, { it.name }))
            .take(limit)
            .toList()
    }

    fun nearest(lat: Double, lon: Double, count: Int = 8): List<Pair<Station, Double>> =
        stations.map { it to distanceMeters(lat, lon, it.lat, it.lon) }
            .sortedBy { it.second }
            .take(count)

    /**
     * 다익스트라 최단 경로. 노드 = (역, 노선). 한 정거장 이동 비용 [RIDE_COST],
     * 환승 비용 [TRANSFER_COST] (환승을 약 5정거장과 같게 취급).
     */
    fun findRoute(from: Station, to: Station): Route? {
        if (from.id == to.id) return null
        val dist = HashMap<Int, Int>()
        val prev = HashMap<Int, Int>()
        val pq = PriorityQueue<IntArray>(compareBy<IntArray> { it[0] })
        for (l in from.lineIds) {
            if (l !in lineIndex) continue
            val n = node(from.id, l)
            dist[n] = 0
            pq.add(intArrayOf(0, n))
        }
        var end = -1
        while (pq.isNotEmpty()) {
            val (d, n) = pq.poll()!!.let { it[0] to it[1] }
            if (d > (dist[n] ?: Int.MAX_VALUE)) continue
            val st = nodeStation(n)
            if (st == to.id) { end = n; break }
            // 같은 노선으로 다음 역
            adjacency[n]?.forEach { m ->
                val nd = d + RIDE_COST
                if (nd < (dist[m] ?: Int.MAX_VALUE)) { dist[m] = nd; prev[m] = n; pq.add(intArrayOf(nd, m)) }
            }
            // 같은 역에서 환승
            for (l in stations[st].lineIds) {
                if (l !in lineIndex) continue
                val m = node(st, l)
                if (m == n) continue
                val nd = d + TRANSFER_COST
                if (nd < (dist[m] ?: Int.MAX_VALUE)) { dist[m] = nd; prev[m] = n; pq.add(intArrayOf(nd, m)) }
            }
        }
        if (end < 0) return null
        val path = ArrayList<Int>()
        var cur: Int? = end
        while (cur != null) { path.add(cur); cur = prev[cur] }
        path.reverse()

        val stops = ArrayList<RouteStop>()
        for (n in path) {
            val st = stations[nodeStation(n)]
            val line = nodeLine(n)
            val last = stops.lastOrNull()
            if (last != null && last.station.id == st.id) {
                stops[stops.lastIndex] = RouteStop(st, line, transferFrom = last.transferFrom ?: last.line)
            } else {
                stops.add(RouteStop(st, line))
            }
        }
        // 출발역의 노선은 실제로 처음 타는 노선으로 맞춤
        if (stops.size >= 2) stops[0] = RouteStop(stops[0].station, stops[1].transferFrom ?: stops[1].line)
        return Route(stops)
    }

    /** 저장해 둔 (역명, 노선, 환승 노선) 목록에서 경로를 복원합니다. */
    fun restoreRoute(names: List<String>, lineIds: List<String>, transferIds: List<String>): Route? {
        if (names.size < 2 || names.size != lineIds.size || names.size != transferIds.size) return null
        val stops = names.indices.map { i ->
            val st = station(names[i]) ?: return null
            val line = line(lineIds[i]) ?: return null
            RouteStop(st, line, transferIds[i].takeIf { it.isNotEmpty() }?.let { line(it) })
        }
        return Route(stops)
    }

    companion object {
        private const val NODE_STRIDE = 64
        const val RIDE_COST = 2
        const val TRANSFER_COST = 10

        @Volatile private var instance: SubwayData? = null

        fun get(context: Context): SubwayData =
            instance ?: synchronized(this) {
                instance ?: load(context.applicationContext).also { instance = it }
            }

        private fun load(context: Context): SubwayData {
            val text = context.assets.open("subway.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(text)

            val lines = LinkedHashMap<String, Line>()
            val lineIndex = HashMap<String, Int>()
            val la = root.getJSONArray("lines")
            for (i in 0 until la.length()) {
                val o = la.getJSONObject(i)
                val id = o.getString("id")
                lines[id] = Line(id, o.getString("name"), o.getString("short"), parseColor(o.getString("color")))
                lineIndex[id] = i
            }

            val sa = root.getJSONArray("stations")
            val stations = (0 until sa.length()).map { i ->
                val o = sa.getJSONObject(i)
                val ls = o.getJSONArray("l")
                Station(
                    id = i,
                    name = o.getString("n"),
                    lat = o.getDouble("la"),
                    lon = o.getDouble("lo"),
                    lineIds = (0 until ls.length()).map { ls.getString(it) }.filter { it in lines },
                )
            }

            val adjacency = HashMap<Int, MutableList<Int>>()
            val ea = root.getJSONArray("edges")
            for (i in 0 until ea.length()) {
                val e = ea.getJSONArray(i)
                val a = e.getInt(0)
                val b = e.getInt(1)
                val l = lineIndex[e.getString(2)] ?: continue
                adjacency.getOrPut(a * NODE_STRIDE + l) { ArrayList(2) }.add(b * NODE_STRIDE + l)
            }
            return SubwayData(lines, stations, lineIndex, adjacency)
        }

        private fun parseColor(hex: String): Long {
            val h = hex.removePrefix("#")
            return 0xFF000000L or (h.toLongOrNull(16) ?: 0x888888L)
        }

        private const val CHOSUNG = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"

        fun chosung(s: String): String = buildString {
            for (c in s) append(if (c in '가'..'힣') CHOSUNG[(c - '가') / 588] else c)
        }

        fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
            return 2 * r * asin(sqrt(a))
        }
    }
}
