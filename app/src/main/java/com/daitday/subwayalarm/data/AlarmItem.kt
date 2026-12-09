package com.daitday.subwayalarm.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 알람 하나 = "이 경로로 이 시각에 도착해야 함" + 어떤 알림을 울릴지.
 * [offsetSec](이동 + 여유), [routineMin](아침 준비), [summary]는 저장·경로 변경 때 앱이 다시 계산해 넣는 값입니다.
 */
data class AlarmItem(
    val id: Long,
    val enabled: Boolean = true,
    val name: String = "",
    /** 약속(도착) 시각, 하루 중 분 */
    val targetMinute: Int = 9 * 60,
    /** 반복 요일 비트(월=bit0 … 일=bit6). 0 = 한 번만 */
    val days: Int = Favorite.WEEKDAYS,
    val wakeOn: Boolean = true,
    val departOn: Boolean = true,
    val sound: String = "builtin:wake_chime",
    val soundName: String = "",
    val bufferMin: Int = 5,
    /** 저장한 경로(즐겨찾기) id. null = 지금 '내 경로' */
    val favoriteId: Long? = null,
    val offsetSec: Int = 0,
    val routineMin: Int = 0,
    val summary: String = "",
    /** 경로에 약속 시각이 정해져 있는지 (없으면 울리지 않음) */
    val hasTarget: Boolean = true,
    /** 집 → 첫 정류장/역 걷기(초) */
    val homeWalkSec: Int = 0,
    /** 첫 탑승 대기(초) */
    val firstWaitSec: Int = 0,
    /** 첫 수단 이름 (예: 구로11번 버스, 지하철 2호선) */
    val firstRide: String = "",
    /** 첫 승차 정류장/역 */
    val firstStop: String = "",
) {
    /** 첫 정류장/역에 도착할 시각(하루 중 분) */
    val atStopMinute: Int get() = Math.floorMod(leaveMinute + (homeWalkSec + 59) / 60, 24 * 60)
    /** 첫 수단을 탈 시각(하루 중 분) */
    val boardMinute: Int get() = Math.floorMod(atStopMinute + (firstWaitSec + 59) / 60, 24 * 60)

    /** 나갈 시각(하루 중 분, 0~1439) */
    val leaveMinute: Int get() = Math.floorMod(targetMinute - bufferMin - (offsetSec + 59) / 60, 24 * 60)
    /** 일어날 시각(하루 중 분) */
    val wakeMinute: Int get() = Math.floorMod(leaveMinute - routineMin, 24 * 60)

    fun repeatText(): String = when (days) {
        0 -> "한 번"
        Favorite.EVERYDAY -> "매일"
        Favorite.WEEKDAYS -> "평일"
        Favorite.WEEKEND -> "주말"
        else -> Favorite.DAY_LABELS.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString(",")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("enabled", enabled).put("name", name).put("target", targetMinute).put("days", days)
        .put("wake", wakeOn).put("depart", departOn).put("sound", sound).put("soundName", soundName)
        .put("buffer", bufferMin).put("fav", favoriteId ?: JSONObject.NULL)
        .put("offset", offsetSec).put("routine", routineMin).put("summary", summary)

    companion object {
        fun fromJson(o: JSONObject) = AlarmItem(
            id = o.getLong("id"),
            enabled = o.optBoolean("enabled", true),
            name = o.optString("name"),
            targetMinute = o.optInt("target", 540),
            days = o.optInt("days", Favorite.WEEKDAYS),
            wakeOn = o.optBoolean("wake", true),
            departOn = o.optBoolean("depart", true),
            sound = o.optString("sound", "builtin:wake_chime"),
            soundName = o.optString("soundName"),
            bufferMin = o.optInt("buffer", 5),
            favoriteId = if (o.isNull("fav")) null else o.optLong("fav"),
            offsetSec = o.optInt("offset"),
            routineMin = o.optInt("routine"),
            summary = o.optString("summary"),
        )

        fun listToJson(list: List<AlarmItem>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
        fun listFromJson(text: String?): List<AlarmItem>? = text?.let {
            runCatching { JSONArray(it).let { a -> (0 until a.length()).map { i -> fromJson(a.getJSONObject(i)) } } }.getOrNull()
        }

        fun hhmm(minuteOfDay: Int): String = "%02d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)
    }
}
