package com.daitday.subwayalarm.data

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

const val REGION_SEOUL = "seoul"
const val REGION_GYEONGGI = "gyeonggi"

data class BusStop(
    val name: String,
    val lat: Double,
    val lon: Double,
    val no: String? = null,
    /** 이 정류장부터 반대 방향(회차 이후) */
    val turn: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("n", name).put("la", lat).put("lo", lon).put("no", no ?: "").put("t", turn)

    companion object {
        fun fromJson(o: JSONObject) = BusStop(
            o.getString("n"), o.getDouble("la"), o.getDouble("lo"),
            o.optString("no").ifEmpty { null }, o.optBoolean("t", false),
        )
    }
}

data class BusRouteInfo(
    val region: String,
    val routeId: String,
    val name: String,
    val typeName: String,
    val description: String,
    val color: Long,
) {
    val regionLabel: String get() = if (region == REGION_SEOUL) "서울" else "경기"
}

/** 지하철 다음에 탈 버스 구간: 승차 정류장부터 하차 정류장까지 */
data class BusLeg(
    val region: String,
    val routeId: String,
    val routeName: String,
    val typeName: String,
    val color: Long,
    val stops: List<BusStop>,
) {
    val board: BusStop get() = stops.first()
    val alight: BusStop get() = stops.last()

    fun toJson(): JSONObject = JSONObject()
        .put("region", region).put("routeId", routeId).put("routeName", routeName)
        .put("typeName", typeName).put("color", color)
        .put("stops", JSONArray().apply { stops.forEach { put(it.toJson()) } })

    fun sameAs(other: BusLeg?) = other != null && other.routeId == routeId &&
        other.board.name == board.name && other.alight.name == alight.name && other.stops.size == stops.size

    companion object {
        fun fromJson(o: JSONObject?): BusLeg? = o?.let {
            runCatching {
                val arr = it.getJSONArray("stops")
                BusLeg(
                    it.getString("region"), it.getString("routeId"), it.getString("routeName"),
                    it.optString("typeName"), it.getLong("color"),
                    (0 until arr.length()).map { i -> BusStop.fromJson(arr.getJSONObject(i)) },
                )
            }.getOrNull()
        }
    }
}

class BusApiException(message: String) : Exception(message)

/**
 * 서울(ws.bus.go.kr)·경기(apis.data.go.kr) 버스 노선 API.
 * 응답이 JSON이든 XML이든 같은 방식으로 읽도록 트리로 바꿔서 필요한 항목만 꺼냅니다.
 */
object BusApi {
    private const val SEOUL = "http://ws.bus.go.kr/api/rest/busRouteInfo"
    private const val GYEONGGI = "https://apis.data.go.kr/6410000/busrouteservice/v2"

    /** 서울 키와 경기 키. 한쪽이 비어 있으면 다른 쪽 키를 씁니다(공공데이터포털 키는 보통 하나로 둘 다 됨). */
    data class Keys(val seoul: String, val gyeonggi: String) {
        val forSeoul: String get() = seoul.ifBlank { gyeonggi }
        val forGyeonggi: String get() = gyeonggi.ifBlank { seoul }
        val isEmpty: Boolean get() = seoul.isBlank() && gyeonggi.isBlank()
    }

    suspend fun searchRoutes(keys: Keys, query: String): List<BusRouteInfo> = coroutineScope {
        val q = query.trim()
        if (q.isEmpty()) return@coroutineScope emptyList()
        val seoul = async { runCatching { searchSeoul(keys.forSeoul, q) } }
        val gg = async { runCatching { searchGyeonggi(keys.forGyeonggi, q) } }
        val s = seoul.await()
        val g = gg.await()
        val list = s.getOrDefault(emptyList()) + g.getOrDefault(emptyList())
        if (list.isEmpty()) {
            val errors = listOfNotNull(
                s.exceptionOrNull()?.let { "서울: ${it.message}" },
                g.exceptionOrNull()?.let { "경기: ${it.message}" },
            )
            if (errors.isNotEmpty()) throw BusApiException(errors.joinToString("\n"))
        }
        // 번호가 정확히 같은 노선을 먼저
        list.sortedWith(compareBy<BusRouteInfo>({ it.name != q }, { !it.name.startsWith(q) }, { it.name.length }, { it.name }))
    }

    suspend fun stops(keys: Keys, route: BusRouteInfo): List<BusStop> =
        if (route.region == REGION_SEOUL) seoulStops(keys.forSeoul, route.routeId)
        else gyeonggiStops(keys.forGyeonggi, route.routeId)

    // ---------- 서울 ----------

    private suspend fun searchSeoul(key: String, q: String): List<BusRouteInfo> {
        val tree = fetch("$SEOUL/getBusRouteList?serviceKey=${encKey(key)}&strSrch=${enc(q)}&resultType=json")
        val items = collect(tree, "busRouteNm")
        if (items.isEmpty()) checkError(tree, seoul = true)
        return items.mapNotNull { m ->
            val id = m.str("busRouteId") ?: return@mapNotNull null
            val type = m.str("routeType") ?: ""
            BusRouteInfo(
                region = REGION_SEOUL,
                routeId = id,
                name = m.str("busRouteNm") ?: return@mapNotNull null,
                typeName = SEOUL_TYPES[type] ?: "서울버스",
                description = listOfNotNull(m.str("stStationNm"), m.str("edStationNm")).joinToString(" ↔ "),
                color = SEOUL_COLORS[type] ?: 0xFF3D5BABL,
            )
        }
    }

    private suspend fun seoulStops(key: String, routeId: String): List<BusStop> {
        val tree = fetch("$SEOUL/getStaionByRoute?serviceKey=${encKey(key)}&busRouteId=${enc(routeId)}&resultType=json")
        val items = collect(tree, "stationNm").sortedBy { it.str("seq")?.toIntOrNull() ?: 0 }
        if (items.isEmpty()) checkError(tree, seoul = true)
        var prevDir: String? = null
        return items.mapNotNull { m ->
            val lat = m.str("gpsY")?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = m.str("gpsX")?.toDoubleOrNull() ?: return@mapNotNull null
            val dir = m.str("direction")
            val turn = prevDir != null && dir != null && dir != prevDir
            prevDir = dir
            BusStop(m.str("stationNm")!!, lat, lon, m.str("arsId")?.takeIf { it != "0" }, turn)
        }
    }

    // ---------- 경기 ----------

    private suspend fun searchGyeonggi(key: String, q: String): List<BusRouteInfo> {
        val tree = fetch("$GYEONGGI/getBusRouteListv2?serviceKey=${encKey(key)}&keyword=${enc(q)}&format=json")
        val items = collect(tree, "routeName")
        if (items.isEmpty()) checkError(tree, seoul = false)
        return items.mapNotNull { m ->
            val id = m.str("routeId") ?: return@mapNotNull null
            val typeName = m.str("routeTypeName") ?: "경기버스"
            val region = m.str("regionName")
            val ends = listOfNotNull(m.str("startStationName"), m.str("endStationName")).joinToString(" ↔ ")
            BusRouteInfo(
                region = REGION_GYEONGGI,
                routeId = id,
                name = m.str("routeName")!!,
                typeName = typeName,
                description = listOfNotNull(region, ends.ifEmpty { null }).joinToString(" · "),
                color = gyeonggiColor(typeName),
            )
        }
    }

    private suspend fun gyeonggiStops(key: String, routeId: String): List<BusStop> {
        val tree = fetch("$GYEONGGI/getBusRouteStationListv2?serviceKey=${encKey(key)}&routeId=${enc(routeId)}&format=json")
        val items = collect(tree, "stationName").sortedBy { it.str("stationSeq")?.toDoubleOrNull()?.toInt() ?: 0 }
        if (items.isEmpty()) checkError(tree, seoul = false)
        var turnSeen = false
        return items.mapNotNull { m ->
            val lat = m.str("y")?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = m.str("x")?.toDoubleOrNull() ?: return@mapNotNull null
            // turnYn=Y 인 정류장이 회차 지점: 그 다음 정류장부터 반대 방향
            val turn = turnSeen
            turnSeen = false
            if (m.str("turnYn") == "Y") turnSeen = true
            BusStop(m.str("stationName")!!, lat, lon, m.str("mobileNo")?.takeIf { it != "0" }, turn)
        }
    }

    // ---------- 공통 ----------

    private val SEOUL_TYPES = mapOf(
        "1" to "공항", "2" to "마을", "3" to "간선", "4" to "지선", "5" to "순환", "6" to "광역",
        "7" to "인천", "8" to "경기", "9" to "폐지", "0" to "공용",
    )
    private val SEOUL_COLORS = mapOf(
        "1" to 0xFF0095D9L, "2" to 0xFF53B332L, "3" to 0xFF3D5BABL, "4" to 0xFF53B332L,
        "5" to 0xFFF2B70AL, "6" to 0xFFE60012L, "7" to 0xFF3D5BABL, "8" to 0xFF33CC99L,
    )

    fun gyeonggiColor(typeName: String): Long = when {
        "광역급행" in typeName -> 0xFF0D3692L
        "직행" in typeName || "광역" in typeName -> 0xFFE60012L
        "좌석" in typeName -> 0xFF0075C8L
        "마을" in typeName -> 0xFFF2B70AL
        else -> 0xFF33CC99L
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Encoding 키(%가 들어간 키)를 붙여넣어도 동작하도록 한 번 풀었다가 다시 인코딩 */
    private fun encKey(key: String): String {
        val raw = if ('%' in key) runCatching { URLDecoder.decode(key, "UTF-8") }.getOrDefault(key) else key
        return URLEncoder.encode(raw.trim(), "UTF-8")
    }

    private fun Map<String, Any?>.str(key: String): String? =
        this[key]?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    private fun checkError(tree: Any?, seoul: Boolean) {
        val code = findValue(tree, if (seoul) "headerCd" else "resultCode")
        val msg = findValue(tree, if (seoul) "headerMsg" else "resultMessage")
            ?: findValue(tree, "returnAuthMsg") ?: findValue(tree, "errMsg")
        // 0 = 성공, 4 = 결과 없음
        if (code != null && code != "0" && code != "4") {
            throw BusApiException(friendly(msg ?: "오류 코드 $code"))
        }
        if (code == null && msg != null && ("KEY" in msg.uppercase() || "SERVICE" in msg.uppercase())) {
            throw BusApiException(friendly(msg))
        }
    }

    private fun friendly(msg: String): String = when {
        "NOT_REGISTERED" in msg || "등록되지" in msg -> "인증키가 등록되지 않았어요. 승인 직후라면 1~2시간 뒤 다시 시도해 보세요. ($msg)"
        "LIMITED" in msg -> "오늘 호출 한도를 넘었어요. ($msg)"
        else -> msg
    }

    private suspend fun fetch(url: String): Any? = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json, application/xml")
        }
        try {
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (text.isBlank()) throw BusApiException("서버 응답이 비어 있어요 (HTTP $code)")
            parse(text)
        } finally {
            conn.disconnect()
        }
    }

    // ---------- JSON/XML → 트리 ----------

    private fun parse(text: String): Any? {
        val t = text.trimStart()
        return when {
            t.startsWith("{") -> jsonToTree(JSONObject(t))
            t.startsWith("[") -> jsonToTree(JSONArray(t))
            t.startsWith("<") -> xmlToTree(t)
            else -> throw BusApiException(t.take(120))
        }
    }

    private fun jsonToTree(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().associateWith { jsonToTree(v.opt(it)) }
        is JSONArray -> (0 until v.length()).map { jsonToTree(v.opt(it)) }
        JSONObject.NULL -> null
        else -> v
    }

    private fun xmlToTree(text: String): Any? {
        val p = Xml.newPullParser()
        p.setInput(StringReader(text))
        val root = HashMap<String, Any?>()
        val stack = ArrayDeque<Pair<String, HashMap<String, Any?>>>()
        stack.addLast("" to root)
        val buf = StringBuilder()
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> { stack.addLast(p.name to HashMap()); buf.setLength(0) }
                XmlPullParser.TEXT -> buf.append(p.text)
                XmlPullParser.END_TAG -> {
                    val (name, map) = stack.removeLast()
                    val value: Any? = if (map.isEmpty()) buf.toString().trim() else map
                    buf.setLength(0)
                    val parent = stack.last().second
                    when (val existing = parent[name]) {
                        null -> parent[name] = value
                        is MutableList<*> -> addTo(existing, value)
                        else -> parent[name] = mutableListOf(existing, value)
                    }
                }
            }
            ev = p.next()
        }
        return root
    }

    @Suppress("UNCHECKED_CAST")
    private fun addTo(list: MutableList<*>, value: Any?) {
        (list as MutableList<Any?>).add(value)
    }

    /** 트리에서 [key]를 가진 객체를 모두 모읍니다. */
    @Suppress("UNCHECKED_CAST")
    private fun collect(tree: Any?, key: String): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        fun walk(n: Any?) {
            when (n) {
                is Map<*, *> -> {
                    if (n.containsKey(key)) out.add(n as Map<String, Any?>)
                    else n.values.forEach { walk(it) }
                }
                is List<*> -> n.forEach { walk(it) }
            }
        }
        walk(tree)
        return out
    }

    private fun findValue(tree: Any?, key: String): String? {
        when (tree) {
            is Map<*, *> -> {
                tree[key]?.let { if (it !is Map<*, *> && it !is List<*>) return it.toString() }
                tree.values.forEach { v -> findValue(v, key)?.let { return it } }
            }
            is List<*> -> tree.forEach { v -> findValue(v, key)?.let { return it } }
        }
        return null
    }
}

/**
 * 역순(돌아오는 길) 버스 구간 찾기.
 * 같은 노선의 전체 정류장 목록에서, 원래 '내린 곳' 근처(길 건너편 포함) 정류장에서 타서
 * 원래 '탄 곳' 근처 정류장에서 내리는 가장 짧은 구간을 찾습니다. 순환 노선이면 끝에서 처음으로 이어서 봅니다.
 */
object BusReverse {
    /** 같은 곳으로 볼 거리(m): 길 건너편 정류장까지 */
    private const val NEAR_M = 350.0

    fun segment(all: List<BusStop>, leg: BusLeg): List<BusStop>? {
        if (all.size < 2) return null
        fun near(a: BusStop, b: BusStop) = dist(a, b) <= NEAR_M
        val starts = all.indices.filter { near(all[it], leg.alight) }
        val ends = all.indices.filter { near(all[it], leg.board) }
        var best: Pair<Int, Int>? = null
        var bestScore = Double.MAX_VALUE
        for (i in starts) for (j in ends) {
            if (i == j) continue
            val hops = if (j > i) j - i else j + all.size - i   // j < i 는 순환으로 이어짐
            // 짧을수록, 원래 정류장에 가까울수록 좋고, 순환(넘어가기)은 조금 불리하게
            val score = hops + (dist(all[i], leg.alight) + dist(all[j], leg.board)) / 200.0 + (if (j < i) 3.0 else 0.0)
            if (score < bestScore) { bestScore = score; best = i to j }
        }
        val (i, j) = best ?: return null
        val seg = if (j > i) all.subList(i, j + 1) else all.subList(i, all.size) + all.subList(0, j + 1)
        // 원래 구간보다 터무니없이 길면(반대 방향을 못 찾음) 쓰지 않음
        if (seg.size > maxOf(leg.stops.size * 3, leg.stops.size + 15)) return null
        return seg
    }

    private fun dist(a: BusStop, b: BusStop): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val x = Math.sin(dLat / 2).let { it * it } +
            Math.cos(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat)) * Math.sin(dLon / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(x))
    }
}
