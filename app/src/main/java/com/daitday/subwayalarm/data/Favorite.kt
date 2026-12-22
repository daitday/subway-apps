package com.daitday.subwayalarm.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek

/**
 * 즐겨찾기 경로. [days]는 요일 비트마스크(월=bit0 … 일=bit6).
 * [reminder]가 켜져 있으면 지정한 요일·시각에 "추적 시작" 알림을 보냅니다.
 */
data class Favorite(
    val id: Long,
    val name: String,
    val from: String,
    val to: String,
    val reminder: Boolean = false,
    val hour: Int = 8,
    val minute: Int = 0,
    val days: Int = WEEKDAYS,
    /** 지하철 다음에 탈 버스 구간 (없으면 null). [from]/[to]가 비어 있으면 버스만 타는 경로 */
    val bus: BusLeg? = null,
    /** 지하철 타기 전에 탈 버스 구간 */
    val busBefore: BusLeg? = null,
    /** 구간을 직접 구성한 계획 (2.0부터). 없으면 예전 필드로 만듦 */
    val plan: Plan? = null,
    /** 즐겨찾기(⭐) 표시. false면 '저장한 경로'에만 보임 */
    val starred: Boolean = true,
    /** 저장한 시각(정렬용) */
    val savedAt: Long = id,
    /** 이 경로의 약속(도착) 시각, 하루 중 분. null = 아직 안 정함 */
    val targetMinute: Int? = null,
    /** 약속보다 일찍 도착할 여유(분) */
    val bufferMin: Int? = null,
    /** 장소 종류 (회사·면접·친구 약속…): 약속 몇 분 전 도착을 권할지 */
    val place: String? = null,
    /** 이 경로의 아침 준비 항목 (씻기·식사…). null = 아직 안 정함 → 오전 약속이면 기본 준비, 오후·저녁이면 없음 */
    val prep: List<RoutineItem>? = null,
    /** 나설 수 있는 시각(하루 중 분): 퇴근·수업이 끝나는 시각. null = 제한 없음 */
    val readyMinute: Int? = null,
    /** 나설 수 있는 시각보다 보통 늦어지는 분 (예: 18:30 퇴근인데 보통 18:40에 나섬 → 10) */
    val readyDelay: Int? = null,
    /**
     * ⏰ 도착 시각이 있는 경로(출근·약속)인지. 없으면(퇴근·귀가) 🛏 하차 지킴이만: 계획 대비 빠름/늦음·지각 방지 학습 없이
     * 내릴 곳 전에 깨우기만. null = 예전 데이터 → 나설 수 있는 시각(퇴근형)이 있으면 없음으로 봄.
     */
    val deadline: Boolean? = null,
    /** 시간 계획 방식: false = 나서는 시각 기준([departMinute]), true/null = 약속 시각 기준 */
    val byArrival: Boolean? = null,
    /** 나서는 시각 기준일 때 정한 시각(하루 중 분), null = 지금 */
    val departMinute: Int? = null,
) {
    /** ⏰ 도착 시각이 있는 경로인지 (없으면 🛏 하차 지킴이만) */
    fun hasDeadline(): Boolean = deadline ?: (readyMinute == null && targetMinute != null)

    fun effectivePlan(): Plan = plan ?: Plan.fromLegacy(from, to, busBefore, bus)

    val title: String
        get() = name.ifBlank { summary }

    val summary: String
        get() = plan?.summary() ?: buildString {
            if (busBefore != null) append("${busBefore.routeName}번 ${busBefore.board.name}")
            if (from.isNotEmpty()) {
                if (isNotEmpty()) append(" → ")
                append("$from → $to")
            }
            if (bus != null) {
                if (isNotEmpty()) append(" → ")
                append("${bus.routeName}번 ${bus.alight.name}")
            }
        }

    fun hasDay(day: DayOfWeek) = days and (1 shl (day.value - 1)) != 0

    fun scheduleText(): String {
        if (!reminder || days == 0) return ""
        val dayText = when (days) {
            EVERYDAY -> "매일"
            WEEKDAYS -> "평일"
            WEEKEND -> "주말"
            else -> DayOfWeek.values().filter { hasDay(it) }.joinToString("") { DAY_LABELS[it.value - 1] }
        }
        return "$dayText %02d:%02d".format(hour, minute)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("from", from).put("to", to)
        .put("reminder", reminder).put("hour", hour).put("minute", minute).put("days", days)
        .put("bus", bus?.toJson() ?: JSONObject.NULL)
        .put("busBefore", busBefore?.toJson() ?: JSONObject.NULL)
        .put("plan", plan?.toJson() ?: JSONObject.NULL)
        .put("starred", starred)
        .put("savedAt", savedAt)
        .put("target", targetMinute ?: JSONObject.NULL)
        .put("buffer", bufferMin ?: JSONObject.NULL)
        .put("place", place ?: JSONObject.NULL)
        .put("ready", readyMinute ?: JSONObject.NULL)
        .put("readyDelay", readyDelay ?: JSONObject.NULL)
        .put("deadline", deadline ?: JSONObject.NULL)
        .put("byArrival", byArrival ?: JSONObject.NULL)
        .put("depart", departMinute ?: JSONObject.NULL)
        .put("prep", prep?.let { org.json.JSONArray(RoutineItem.listToJson(it)) } ?: JSONObject.NULL)

    companion object {
        const val WEEKDAYS = 0b0011111
        const val WEEKEND = 0b1100000
        const val EVERYDAY = 0b1111111
        val DAY_LABELS = listOf("월", "화", "수", "목", "금", "토", "일")

        fun fromJson(o: JSONObject) = Favorite(
            id = o.getLong("id"),
            name = o.optString("name"),
            from = o.optString("from"),
            to = o.optString("to"),
            reminder = o.optBoolean("reminder", false),
            hour = o.optInt("hour", 8),
            minute = o.optInt("minute", 0),
            days = o.optInt("days", WEEKDAYS),
            bus = BusLeg.fromJson(o.optJSONObject("bus")),
            busBefore = BusLeg.fromJson(o.optJSONObject("busBefore")),
            plan = o.optJSONArray("plan")?.let { Plan.fromJson(it.toString()) },
            // 예전 버전의 즐겨찾기는 모두 ⭐로 유지
            starred = o.optBoolean("starred", true),
            savedAt = o.optLong("savedAt", o.getLong("id")),
            targetMinute = if (o.isNull("target") || !o.has("target")) null else o.optInt("target"),
            bufferMin = if (o.isNull("buffer") || !o.has("buffer")) null else o.optInt("buffer"),
            place = if (o.isNull("place") || !o.has("place")) null else o.optString("place"),
            readyMinute = if (o.isNull("ready") || !o.has("ready")) null else o.optInt("ready"),
            readyDelay = if (o.isNull("readyDelay") || !o.has("readyDelay")) null else o.optInt("readyDelay"),
            deadline = if (o.isNull("deadline") || !o.has("deadline")) null else o.optBoolean("deadline"),
            byArrival = if (o.isNull("byArrival") || !o.has("byArrival")) null else o.optBoolean("byArrival"),
            departMinute = if (o.isNull("depart") || !o.has("depart")) null else o.optInt("depart"),
            prep = o.optJSONArray("prep")?.let { RoutineItem.listFromJson(it.toString()) },
        )

        fun listToJson(list: List<Favorite>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()

        fun listFromJson(text: String?): List<Favorite> {
            if (text.isNullOrEmpty()) return emptyList()
            val arr = JSONArray(text)
            return (0 until arr.length()).mapNotNull { runCatching { fromJson(arr.getJSONObject(it)) }.getOrNull() }
        }
    }
}
