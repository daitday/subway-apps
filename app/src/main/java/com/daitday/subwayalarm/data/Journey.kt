package com.daitday.subwayalarm.data

import org.json.JSONArray
import org.json.JSONObject

/** 지하철 경로(없어도 됨) + 버스 구간(없어도 됨)을 하나의 경로로 합칩니다. */
object Journey {

    fun busLine(leg: BusLeg) = Line(
        id = "bus:${leg.region}:${leg.routeId}",
        name = "${leg.routeName}번 버스",
        short = leg.routeName,
        color = leg.color,
    )

    /**
     * [before] 버스 → [subway] 지하철 → [after] 버스 순서로 이어 붙입니다. 어느 것이든 없어도 됩니다.
     * 구간이 바뀌는 첫 정류장/역에는 transferFrom(이전 구간의 노선)을 표시합니다.
     */
    fun build(subway: Route?, after: BusLeg?, before: BusLeg? = null): Route? {
        val stops = ArrayList<RouteStop>()
        // 직전 구간에서 타고 온 노선
        fun prevLine(): Line? = stops.lastOrNull()?.let { it.transferFrom ?: it.line }

        fun addBus(leg: BusLeg?, idBase: Int) {
            if (leg == null || leg.stops.size < 2) return
            val line = busLine(leg)
            val from = prevLine()
            leg.stops.forEachIndexed { i, st ->
                stops += RouteStop(
                    station = Station(idBase - i, st.name, st.lat, st.lon, listOf(line.id), isBus = true),
                    line = line,
                    transferFrom = if (i == 0) from else null,
                )
            }
        }

        addBus(before, -10_000)
        if (subway != null) {
            val from = prevLine()
            subway.stops.forEachIndexed { i, s ->
                stops += if (i == 0 && from != null) s.copy(transferFrom = from) else s
            }
        }
        addBus(after, -1)
        return if (stops.size >= 2) Route(stops) else null
    }

    // ---- 서비스로 넘기기 위한 직렬화 ----

    private fun lineJson(l: Line) = JSONObject().put("id", l.id).put("name", l.name).put("short", l.short).put("color", l.color)
    private fun lineFrom(o: JSONObject) = Line(o.getString("id"), o.getString("name"), o.getString("short"), o.getLong("color"))

    fun encode(route: Route): String = JSONArray().apply {
        route.stops.forEach { s ->
            put(
                JSONObject()
                    .put("id", s.station.id).put("name", s.station.name)
                    .put("lat", s.station.lat).put("lon", s.station.lon)
                    .put("bus", s.station.isBus)
                    .put("line", lineJson(s.line))
                    .put("from", s.transferFrom?.let { lineJson(it) } ?: JSONObject.NULL)
                    .put("walk", s.walkBefore)
            )
        }
    }.toString()

    fun decode(text: String?): Route? = runCatching {
        val arr = JSONArray(text ?: return null)
        val stops = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val line = lineFrom(o.getJSONObject("line"))
            RouteStop(
                station = Station(o.getInt("id"), o.getString("name"), o.getDouble("lat"), o.getDouble("lon"), listOf(line.id), o.optBoolean("bus")),
                line = line,
                transferFrom = o.optJSONObject("from")?.let { lineFrom(it) },
                walkBefore = o.optBoolean("walk", false),
            )
        }
        if (stops.size < 2) null else Route(stops)
    }.getOrNull()
}
