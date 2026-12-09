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

    fun build(subway: Route?, bus: BusLeg?): Route? {
        if (bus == null || bus.stops.size < 2) return subway
        val line = busLine(bus)
        val busStops = bus.stops.mapIndexed { i, st ->
            RouteStop(
                station = Station(-1 - i, st.name, st.lat, st.lon, listOf(line.id), isBus = true),
                line = line,
                transferFrom = if (i == 0 && subway != null) subway.segmentLine(subway.stops.lastIndex - 1) else null,
            )
        }
        return Route((subway?.stops ?: emptyList()) + busStops)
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
            )
        }
        if (stops.size < 2) null else Route(stops)
    }.getOrNull()
}
