package com.daitday.subwayalarm.data

import android.content.Context
import org.json.JSONArray

/** 간단한 설정 / 최근 검색 저장소 */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)

    var soundEnabled: Boolean
        get() = sp.getBoolean("sound", true)
        set(v) = sp.edit().putBoolean("sound", v).apply()

    var alertTwoBefore: Boolean
        get() = sp.getBoolean("alert2", true)
        set(v) = sp.edit().putBoolean("alert2", v).apply()

    var alertOneBefore: Boolean
        get() = sp.getBoolean("alert1", true)
        set(v) = sp.edit().putBoolean("alert1", v).apply()

    var alertTransfer: Boolean
        get() = sp.getBoolean("alertTransfer", true)
        set(v) = sp.edit().putBoolean("alertTransfer", v).apply()

    /** GPS가 잡히지 않는 지하 구간에서 경과 시간으로 위치를 추정할지 */
    var estimateWhenNoGps: Boolean
        get() = sp.getBoolean("estimate", true)
        set(v) = sp.edit().putBoolean("estimate", v).apply()

    /** 시간 추정에 쓰는 역당 평균 소요 시간(초) */
    var secondsPerStation: Int
        get() = sp.getInt("secPerStation", 120)
        set(v) = sp.edit().putInt("secPerStation", v).apply()

    var lastFrom: String?
        get() = sp.getString("lastFrom", null)
        set(v) = sp.edit().putString("lastFrom", v).apply()

    var lastTo: String?
        get() = sp.getString("lastTo", null)
        set(v) = sp.edit().putString("lastTo", v).apply()

    fun recent(): List<Pair<String, String>> {
        val arr = JSONArray(sp.getString("recent", "[]"))
        return (0 until arr.length()).mapNotNull {
            val p = arr.getString(it).split("|")
            if (p.size == 2) p[0] to p[1] else null
        }
    }

    fun addRecent(from: String, to: String): List<Pair<String, String>> {
        val list = (listOf(from to to) + recent().filterNot { it.first == from && it.second == to }).take(MAX_RECENT)
        saveRecent(list)
        return list
    }

    fun clearRecent() = saveRecent(emptyList())

    fun removeRecent(pair: Pair<String, String>): List<Pair<String, String>> {
        val list = recent().filterNot { it == pair }
        saveRecent(list)
        return list
    }

    /** 공공데이터포털 인증키 (기기에만 저장) */
    var apiKey: String
        get() = sp.getString("apiKey", "") ?: ""
        set(v) = sp.edit().putString("apiKey", v.trim()).apply()

    /** 경기도 버스용 인증키 (비어 있으면 서울 키를 그대로 사용) */
    var apiKeyGyeonggi: String
        get() = sp.getString("apiKeyGg", "") ?: ""
        set(v) = sp.edit().putString("apiKeyGg", v.trim()).apply()

    /** 지하철 타기 전에 탈 버스 */
    var busBefore: BusLeg?
        get() = sp.getString("busBefore", null)?.let { runCatching { BusLeg.fromJson(org.json.JSONObject(it)) }.getOrNull() }
        set(v) = sp.edit().putString("busBefore", v?.toJson()?.toString()).apply()

    var busLeg: BusLeg?
        get() = sp.getString("busLeg", null)?.let { runCatching { BusLeg.fromJson(org.json.JSONObject(it)) }.getOrNull() }
        set(v) = sp.edit().putString("busLeg", v?.toJson()?.toString()).apply()

    /** 사용자가 직접 입력한 구간별 소요 시간(분). 키: Route.Leg.key */
    fun legMinutes(): Map<String, Int> = runCatching {
        val o = org.json.JSONObject(sp.getString("legMinutes", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getInt(it) }
    }.getOrDefault(emptyMap())

    fun saveLegMinutes(map: Map<String, Int>) {
        sp.edit().putString("legMinutes", org.json.JSONObject(map as Map<*, *>).toString()).apply()
    }

    /** 현재 이동 계획 (null이면 예전 설정에서 이전) */
    var plan: Plan?
        get() = Plan.fromJson(sp.getString("plan", null))
        set(v) = sp.edit().putString("plan", v?.toJson()?.toString()).apply()

    /** 시간 계획: true = 도착 목표 시각 기준, false = 출발 시각 기준 */
    var planByArrival: Boolean
        get() = sp.getBoolean("planByArrival", false)
        set(v) = sp.edit().putBoolean("planByArrival", v).apply()

    /** 시간 계획 기준 시각(하루 중 분). -1 = 지금 */
    var planMinuteOfDay: Int
        get() = sp.getInt("planMinute", -1)
        set(v) = sp.edit().putInt("planMinute", v).apply()

    /** 도착 목표 기준 계획에서 미리 도착할 여유 시간(분) */
    var bufferMinutes: Int
        get() = sp.getInt("bufferMin", 5)
        set(v) = sp.edit().putInt("bufferMin", v).apply()

    /** 출발 알림 켜짐 */
    var departAlarmOn: Boolean
        get() = sp.getBoolean("departAlarm", false)
        set(v) = sp.edit().putBoolean("departAlarm", v).apply()

    /** 나가기 몇 분 전에 '준비 시작' 알림 (0 = 안 함) */
    var prepMinutes: Int
        get() = sp.getInt("prepMin", 30)
        set(v) = sp.edit().putInt("prepMin", v).apply()

    /** 반복: 0 = 한 번, 1 = 평일, 2 = 매일 */
    var departRepeat: Int
        get() = sp.getInt("departRepeat", 1)
        set(v) = sp.edit().putInt("departRepeat", v).apply()

    /** 도착 목표에서 몇 초 전에 나가야 하는지 (경로 소요 + 여유). 알림 예약 때 계산해 저장 */
    var departOffsetSec: Int
        get() = sp.getInt("departOffset", 0)
        set(v) = sp.edit().putInt("departOffset", v).apply()

    /** 출발 알림에 보여줄 경로 요약 */
    var departSummary: String
        get() = sp.getString("departSummary", "") ?: ""
        set(v) = sp.edit().putString("departSummary", v).apply()

    /** 아침 준비 루틴 (처음엔 기본값) */
    var routine: List<RoutineItem>
        get() = RoutineItem.listFromJson(sp.getString("routine", null)) ?: RoutineItem.defaults()
        set(v) = sp.edit().putString("routine", RoutineItem.listToJson(v)).apply()

    /** 기상 알람 켜짐 (출발 알림이 켜져 있을 때 함께 동작) */
    /** 기상벨: "builtin:…" 또는 content:// URI */
    var wakeSound: String
        get() = sp.getString("wakeSound", null) ?: "builtin:wake_chime"
        set(v) = sp.edit().putString("wakeSound", v).apply()

    /** 기상벨 표시 이름 (내 파일·휴대폰 알람음) */
    var wakeSoundName: String
        get() = sp.getString("wakeSoundName", "") ?: ""
        set(v) = sp.edit().putString("wakeSoundName", v).apply()

    var wakeAlarmOn: Boolean
        get() = sp.getBoolean("wakeAlarm", false)
        set(v) = sp.edit().putBoolean("wakeAlarm", v).apply()

    /** 알람 목록. 처음이면 예전 단일 알람 설정에서 하나 만들어 옮김 */
    var alarms: List<AlarmItem>
        get() = AlarmItem.listFromJson(sp.getString("alarms", null)) ?: migrateAlarm()
        set(v) = sp.edit().putString("alarms", AlarmItem.listToJson(v)).apply()

    private fun migrateAlarm(): List<AlarmItem> {
        val list = if ((wakeAlarmOn || departAlarmOn) && planMinuteOfDay >= 0) {
            listOf(
                AlarmItem(
                    id = System.currentTimeMillis(), enabled = true, targetMinute = planMinuteOfDay,
                    days = when (departRepeat) { 0 -> 0; 1 -> Favorite.WEEKDAYS; else -> Favorite.EVERYDAY },
                    wakeOn = wakeAlarmOn, departOn = departAlarmOn, sound = wakeSound, soundName = wakeSoundName,
                    bufferMin = bufferMinutes,
                )
            )
        } else emptyList()
        alarms = list
        return list
    }

    /** 예약해 둔 알람들의 요청 코드 (취소할 때 사용) */
    var scheduledCodes: Set<Int>
        get() = sp.getStringSet("alarmCodes", emptySet())!!.mapNotNull { it.toIntOrNull() }.toSet()
        set(v) = sp.edit().putStringSet("alarmCodes", v.map { it.toString() }.toSet()).apply()

    fun favorites(): List<Favorite> = Favorite.listFromJson(sp.getString("favorites", null))

    fun saveFavorites(list: List<Favorite>) {
        sp.edit().putString("favorites", Favorite.listToJson(list)).apply()
    }

    private fun saveRecent(list: List<Pair<String, String>>) {
        val arr = JSONArray()
        list.forEach { arr.put("${it.first}|${it.second}") }
        sp.edit().putString("recent", arr.toString()).apply()
    }

    companion object {
        const val MAX_RECENT = 15
    }
}
