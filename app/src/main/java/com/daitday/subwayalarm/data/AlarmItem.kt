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
    /** 다시 알림 간격(분) */
    val snoozeMin: Int = 5,
    /** 다시 알림 횟수 (0 = 안 함) */
    val snoozeMax: Int = 3,
    /** 한 번 울릴 때 몇 분 동안 울릴지 (안 끄면 그 뒤 다시 알림으로 넘어감) */
    val ringMin: Int = 3,
    val bufferMin: Int = 5,
    /** ⏰ 기준 기상 시각(하루 중 분, -1 = 자동). 정하면 학습은 최대 10분만 당기고, 그보다 필요하면 물어봄 */
    val wakeAnchor: Int = -1,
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
    /** 첫 수단 이름 (예: ○○번 버스, 지하철 2호선) */
    val firstRide: String = "",
    /** 첫 승차 정류장/역 */
    val firstStop: String = "",
    /** 이 알람의 아침 준비 항목 (씻기·식사·날씨…). null이면 예전처럼 공통 준비 항목 */
    val prep: List<RoutineItem>? = null,
    /** 나설 수 있는 시각(-1 = 제한 없음): 계산상 나서야 할 시각이 이보다 이르면 이 시각에 '지금 나서세요' */
    val readyMinute: Int = -1,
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
    /** 계산상 '나서야 할' 시각까지의 초 (나설 수 있는 시각 제한 전) */
    fun baseOffsetFor(weekend: Boolean): Int {
        val b = learned(weekend)
        if (b < 0) return offsetSec
        val leave = b - BoardLog.MARGIN_MIN - ceilMin(homeWalkSec)
        return Math.floorMod(targetMinute - bufferMin - leave, 24 * 60) * 60
    }

    /** 실제로 쓸 '나설 수 있는 시각': 나서야 할 시각 앞 30분 ~ 뒤 3시간 안일 때만 (-1 = 없음) */
    fun readyNearLeave(weekend: Boolean = primaryWeekend): Int {
        if (readyMinute < 0) return -1
        val need = Math.floorMod(targetMinute - bufferMin - ceilMin(baseOffsetFor(weekend)), 24 * 60)
        var d = readyMinute - need
        if (d > 720) d -= 1440
        if (d < -720) d += 1440
        return if (d in -30..180) readyMinute else -1
    }

    /** 나서야 할 시각이 나설 수 있는 시각보다 이르면 몇 분 늦게 나서게 되는지 (0 = 문제 없음) */
    fun lateByReady(weekend: Boolean): Int {
        if (readyMinute < 0) return 0
        val need = Math.floorMod(targetMinute - bufferMin - ceilMin(baseOffsetFor(weekend)), 24 * 60)
        var d = readyMinute - need
        if (d > 720) d -= 1440
        if (d < -720) d += 1440
        // 나서야 할 시각 뒤 3시간 안의 값만 (출근 알람에 남은 퇴근 18:30 같은 엉뚱한 값 때문에
        //  나서기 09:10·버스 18:37로 계산되던 문제)
        return if (d in 1..180) d else 0
    }

    /** 그날 실제로 쓸 오프셋: 나설 수 있는 시각보다 일찍 나서야 하면 그 시각으로 미룸 */
    fun offsetFor(weekend: Boolean): Int {
        val late = lateByReady(weekend)
        return if (late <= 0) baseOffsetFor(weekend) else (ceilMin(baseOffsetFor(weekend)) - late).coerceAtLeast(0) * 60
    }

    fun leaveMinuteFor(weekend: Boolean): Int = Math.floorMod(targetMinute - bufferMin - ceilMin(offsetFor(weekend)), 24 * 60)
    fun boardMinuteFor(weekend: Boolean): Int =
        Math.floorMod((learned(weekend).takeIf { it >= 0 } ?: baseBoardMinute) + lateByReady(weekend), 24 * 60)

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

    /** 나서야 할 시각(하루 중 분, 0~1439) */
    val leaveMinute: Int get() = leaveMinuteFor(primaryWeekend)
    /** 일어날 시각(하루 중 분) */
    val wakeMinute: Int get() = if (wakeAnchor >= 0) wakeAnchor else Math.floorMod(leaveMinute - routineMin, 24 * 60)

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
        .put("snoozeMin", snoozeMin).put("snoozeMax", snoozeMax).put("ringMin", ringMin)
        .put("buffer", bufferMin).put("fav", favoriteId ?: JSONObject.NULL)
        .put("offset", offsetSec).put("routine", routineMin).put("summary", summary)
        .put("hasTarget", hasTarget).put("homeWalk", homeWalkSec).put("firstWait", firstWaitSec)
        .put("firstRide", firstRide).put("firstStop", firstStop).put("boardKey", boardKey)
        .put("lat", lat).put("lon", lon).put("ready", readyMinute).put("wakeAnchor", wakeAnchor)
        .apply { prep?.let { put("prep", org.json.JSONArray(RoutineItem.listToJson(it))) } }

    companion object {
        fun fromJson(o: JSONObject) = AlarmItem(
            id = o.getLong("id"),
            enabled = o.optBoolean("enabled", true),
            name = o.optString("name"),
            snoozeMin = o.optInt("snoozeMin", 5), snoozeMax = o.optInt("snoozeMax", 3), ringMin = o.optInt("ringMin", 3),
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
            readyMinute = o.optInt("ready", -1),
            wakeAnchor = o.optInt("wakeAnchor", -1),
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
