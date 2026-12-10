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
    /** 이 알람의 아침 준비 항목 (씻기·식사·날씨…). null이면 예전처럼 공통 준비 항목 */
    val prep: List<RoutineItem>? = null,
    /** 첫 정류장/역 위치 (날씨 확인용) */
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    /** 첫 수단이 버스면 탑승 기록 키 (지하철이면 빈 값) */
    val boardKey: String = "",
    /** 탑승 기록으로 배운 평일/주말 버스 시각 (하루 중 분, -1 기록 없음, -2 기록된 버스로는 늦음) */
    val learnWd: Int = -1,
    val learnWdN: Int = 0,
    val learnWdS: Int = 0,
    val learnWe: Int = -1,
    val learnWeN: Int = 0,
    val learnWeS: Int = 0,
) {
    private fun ceilMin(sec: Int) = (sec + 59) / 60

    /** 기준표(대기 시간 추정)로 계산한 '늦어도 이때 타야 하는' 첫 탑승 시각 */
    val baseBoardMinute: Int get() =
        Math.floorMod(targetMinute - bufferMin - ceilMin(offsetSec) + ceilMin(homeWalkSec) + ceilMin(firstWaitSec), 24 * 60)

    fun learned(weekend: Boolean): Int = if (weekend) learnWe else learnWd
    /** 배운 버스를 실제로 쓰는지 */
    fun usesLearned(weekend: Boolean): Boolean = learned(weekend) >= 0

    /** 그날 쓸 '나간 뒤 약속(− 여유)까지' 초: 배운 버스가 있으면 그 버스에 맞춤 */
    fun offsetFor(weekend: Boolean): Int {
        val b = learned(weekend)
        if (b < 0) return offsetSec
        val leave = b - BoardLog.MARGIN_MIN - ceilMin(homeWalkSec)
        return Math.floorMod(targetMinute - bufferMin - leave, 24 * 60) * 60
    }

    fun leaveMinuteFor(weekend: Boolean): Int = Math.floorMod(targetMinute - bufferMin - ceilMin(offsetFor(weekend)), 24 * 60)
    fun boardMinuteFor(weekend: Boolean): Int = learned(weekend).takeIf { it >= 0 } ?: baseBoardMinute

    /** 화면 표시 기준: 주말만 반복하면 주말, 아니면 평일 */
    val primaryWeekend: Boolean get() = days != 0 && days and Favorite.WEEKDAYS == 0

    /** 첫 정류장/역에 도착할 시각(하루 중 분) */
    val atStopMinute: Int get() = Math.floorMod(leaveMinute + ceilMin(homeWalkSec), 24 * 60)
    /** 첫 수단을 탈 시각(하루 중 분) */
    val boardMinute: Int get() = boardMinuteFor(primaryWeekend)

    /** 비 오는 날 / 눈 오는 날 더 일찍 일어날 분 (준비 항목의 날씨 항목 합) */
    val rainMin: Int get() = prep.orEmpty().filter { it.cond == RoutineItem.COND_RAIN }.sumOf { it.minutes }
    val snowMin: Int get() = prep.orEmpty().filter { it.cond == RoutineItem.COND_SNOW }.sumOf { it.minutes }
    val hasWeather: Boolean get() = rainMin > 0 || snowMin > 0

    /** 날씨에 따라 더할 분: 눈이면 눈 항목(없으면 비 항목), 비면 비 항목 */
    fun weatherExtra(kind: String): Int = when (kind) {
        RoutineItem.COND_SNOW -> if (snowMin > 0) snowMin else rainMin
        RoutineItem.COND_RAIN -> rainMin
        else -> 0
    }

    /** 나갈 시각(하루 중 분, 0~1439) */
    val leaveMinute: Int get() = leaveMinuteFor(primaryWeekend)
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
        .put("hasTarget", hasTarget).put("homeWalk", homeWalkSec).put("firstWait", firstWaitSec)
        .put("firstRide", firstRide).put("firstStop", firstStop).put("boardKey", boardKey)
        .put("lat", lat).put("lon", lon)
        .apply { prep?.let { put("prep", org.json.JSONArray(RoutineItem.listToJson(it))) } }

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
            hasTarget = o.optBoolean("hasTarget", true),
            homeWalkSec = o.optInt("homeWalk"),
            firstWaitSec = o.optInt("firstWait"),
            firstRide = o.optString("firstRide"),
            firstStop = o.optString("firstStop"),
            boardKey = o.optString("boardKey"),
            lat = o.optDouble("lat", 0.0), lon = o.optDouble("lon", 0.0),
            prep = o.optJSONArray("prep")?.let { RoutineItem.listFromJson(it.toString()) },
        )

        fun listToJson(list: List<AlarmItem>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
        fun listFromJson(text: String?): List<AlarmItem>? = text?.let {
            runCatching { JSONArray(it).let { a -> (0 until a.length()).map { i -> fromJson(a.getJSONObject(i)) } } }.getOrNull()
        }

        /** 탑승 기록으로 배운 버스 시각을 붙임 (예약·화면 표시 직전에 항상 새로 계산) */
        fun withLearning(context: android.content.Context, a: AlarmItem): AlarmItem {
            if (a.boardKey.isEmpty()) return a.copy(learnWd = -1, learnWdN = 0, learnWdS = 0, learnWe = -1, learnWeN = 0, learnWeS = 0)
            val wd = BoardLog.learn(context, a.boardKey, false, a.baseBoardMinute)
            val we = BoardLog.learn(context, a.boardKey, true, a.baseBoardMinute)
            return a.copy(
                learnWd = wd.minute, learnWdN = wd.count, learnWdS = wd.samples,
                learnWe = we.minute, learnWeN = we.count, learnWeS = we.samples,
            )
        }

        fun hhmm(minuteOfDay: Int): String = "%02d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)
    }
}
