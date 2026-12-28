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
    /** 지금 내 경로의 아침 준비 항목 (null = 안 정함 → 약속 시각으로 기본값) */
    var planPrep: List<RoutineItem>?
        get() = RoutineItem.listFromJson(sp.getString("planPrep", null))
        set(v) = sp.edit().putString("planPrep", v?.let { RoutineItem.listToJson(it) }).apply()

    /** 경로에 준비 항목을 안 정했을 때: 오전(12시 전) 약속이면 기본 준비(씻기·옷 입기), 아니면 없음(퇴근길 등) */
    fun defaultPrepFor(targetMinute: Int?): List<RoutineItem> =
        if (targetMinute != null && targetMinute in 0 until 12 * 60) routine else emptyList()

    /** 저장 경로의 아침 준비 */
    fun routePrepOf(fav: Favorite): List<RoutineItem> = fav.prep ?: defaultPrepFor(fav.targetMinute)

    /** 지금 내 경로의 아침 준비 */
    fun currentPlanPrep(): List<RoutineItem> = planPrep ?: defaultPrepFor(if (planByArrival) planMinuteOfDay.takeIf { it >= 0 } else null)

    /** 지금 내 경로의 장소 종류 ([Place.types]의 key, 없으면 null) */
    var planPlace: String?
        get() = sp.getString("planPlace", null)
        set(v) = sp.edit().putString("planPlace", v).apply()

    /** 지금 내 경로의 '나설 수 있는 시각'(-1 = 제한 없음)과 보통 늦어지는 분 */
    var planReady: Int
        get() = sp.getInt("planReady", -1)
        set(v) = sp.edit().putInt("planReady", v).apply()
    var planReadyDelay: Int
        get() = sp.getInt("planReadyDelay", 0)
        set(v) = sp.edit().putInt("planReadyDelay", v).apply()

    /** 경로별 실제 출발 기록(하루 중 분, 최근 7번): 추적을 직접 시작한 시각 */
    fun routeLeaves(favId: Long): List<Int> =
        sp.getString("leaves_$favId", "")!!.split(",").mapNotNull { it.toIntOrNull() }

    fun recordRouteLeave(favId: Long, minuteOfDay: Int) {
        val list = (routeLeaves(favId) + minuteOfDay).takeLast(7)
        sp.edit().putString("leaves_$favId", list.joinToString(",")).apply()
    }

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

    /** 도착 목표에서 몇 초 전에 나서야 하는지 (경로 소요 + 여유). 알림 예약 때 계산해 저장 */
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
    /**
     * 오늘 이동의 '고정 계획' (추적을 처음 시작할 때 정하고, 경로를 고치거나 추적을 다시 시작해도 바꾸지 않음).
     * [0] 처음 추적 시작(벽시계 ms), [1] 계획 도착 시각, [2] 계획 탑승 시각, [3] 약속 시각(없으면 0), [4] 도착 완료(1)
     */
    var tripBaseline: LongArray?
        get() = sp.getString("tripBaseline", null)?.split(",")?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 5 }?.toLongArray()
        set(v) = sp.edit().putString("tripBaseline", v?.joinToString(",")).apply()

    /** 관리자(admin) 계정: 비밀번호는 솔트를 붙인 SHA-256 해시로만 이 휴대폰에 저장 */
    var adminHash: String?
        get() = sp.getString("adminHash", null)
        set(v) = sp.edit().putString("adminHash", v).apply()
    var adminSalt: String
        get() = sp.getString("adminSalt", null) ?: java.util.UUID.randomUUID().toString().also { adminSalt = it }
        set(v) = sp.edit().putString("adminSalt", v).apply()

    /** 음성 안내 (도착 전 알림을 말로) */
    var voiceGuide: Boolean
        get() = sp.getBoolean("voiceGuide", true)
        set(v) = sp.edit().putBoolean("voiceGuide", v).apply()

    /** 관리자 로그인 상태 (기능 테스트 화면 보임) */
    var devMode: Boolean
        get() = sp.getBoolean("devMode", false)
        set(v) = sp.edit().putBoolean("devMode", v).apply()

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
    /** 🛰 자동 추적으로 고른 경로들 (알람과 같은 형식: 경로·약속·계산된 소요 시간) */
    var autoTrack: List<AlarmItem>
        get() = AlarmItem.listFromJson(sp.getString("autoTrack", null)) ?: emptyList()
        set(v) = sp.edit().putString("autoTrack", AlarmItem.listToJson(v)).apply()

    /** 자동 추적 예약에 쓴 경로 id들 (취소용) */
    var autoTrackCodes: List<Long>
        get() = sp.getString("autoTrackCodes", "")!!.split(",").mapNotNull { it.toLongOrNull() }
        set(v) = sp.edit().putString("autoTrackCodes", v.joinToString(",")).apply()

    /** 앱 밖(자동 추적)에서 '내 경로'를 바꾼 횟수: 앱이 다시 열리면 이 값을 보고 내 경로를 다시 읽음 */
    var planRev: Int
        get() = sp.getInt("planRev", 0)
        set(v) = sp.edit().putInt("planRev", v).apply()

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

    // ---------- 아침 준비 스마트 추정 (내 기록 학습) ----------

    /** [일어난 시각, 집을 나선 시각] 기록 (epoch ms). 집 나섬은 0이면 아직 */
    private fun prepLogRaw(): MutableList<LongArray> = runCatching {
        val arr = org.json.JSONArray(sp.getString("prepLog", "[]"))
        (0 until arr.length()).map { i -> arr.getJSONArray(i).let { longArrayOf(it.getLong(0), it.getLong(1)) } }.toMutableList()
    }.getOrDefault(mutableListOf())

    private fun savePrepLog(list: List<LongArray>) {
        val arr = org.json.JSONArray()
        list.takeLast(30).forEach { arr.put(org.json.JSONArray().put(it[0]).put(it[1])) }
        sp.edit().putString("prepLog", arr.toString()).apply()
    }

    /** 기상 알람에서 '일어났어요'를 누른 시각 */
    fun recordWake(now: Long = System.currentTimeMillis()) {
        val list = prepLogRaw()
        list += longArrayOf(now, 0L)
        savePrepLog(list)
    }

    /** 집을 나선 시각 (추적 시작). 3시간 안에 일어난 기록이 있을 때만 짝지음 */
    /** recordLeave 되돌리기 (경로를 벗어나 이번 이동을 버릴 때) */
    fun undoLeave(at: Long) {
        val list = prepLogRaw()
        val last = list.lastOrNull() ?: return
        if (last[1] == at) { last[1] = 0L; savePrepLog(list) }
    }

    /** 위치로 잰 실제로 나선 시각으로 고쳐 씀 (추적을 켠 시각보다 정확). 3시간 안에 일어난 기록이 있을 때만 */
    fun recordRealLeave(at: Long) {
        val list = prepLogRaw()
        val last = list.lastOrNull() ?: return
        if (at <= last[0] || at - last[0] > 3 * 3600_000L) return
        last[1] = at
        savePrepLog(list)
    }

    fun recordLeave(now: Long = System.currentTimeMillis()) {
        val list = prepLogRaw()
        val last = list.lastOrNull() ?: return
        if (last[1] != 0L || now - last[0] > 3 * 3600_000L || now <= last[0]) return
        last[1] = now
        savePrepLog(list)
    }

    /** 실제 준비 시간(분) 기록들: 10분~3시간 사이만, 최근 순 */
    fun prepSamples(): List<Int> = prepLogRaw()
        .filter { it[1] > it[0] }
        .map { ((it[1] - it[0]) / 60_000L).toInt() }
        .filter { it in 10..180 }
        .takeLast(10)

    /** 기록이 3번 이상이면 중앙값(분) = 내 실제 준비 시간 추정 */
    fun learnedPrepMinutes(): Int? {
        val s = prepSamples().sorted()
        if (s.size < 3) return null
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** 기록에 맞춰 준비 시간을 자동으로 조정할지 */
    var autoPrep: Boolean
        get() = sp.getBoolean("autoPrep", true)
        set(v) = sp.edit().putBoolean("autoPrep", v).apply()

    /** 실제로 쓰는 준비 루틴: 자동 조정이 켜져 있고 기록이 있으면 비율대로 늘이거나 줄임 */
    fun effectiveRoutine(): List<RoutineItem> = effectivePrep(routine)

    /**
     * 날씨 항목을 뺀 평소 준비 항목에, 실제 아침 기록 비율을 적용 (자동 조정이 켜져 있고 기록이 3번 이상일 때).
     */
    /** 직접 정한 준비 항목 합 (학습 반영 전) */
    fun basePrepMinutes(items: List<RoutineItem>): Int = items.filterNot { it.isWeather }.sumOf { it.minutes }

    fun effectivePrep(items: List<RoutineItem>): List<RoutineItem> {
        val base = items.filterNot { it.isWeather }
        val learned = learnedPrepMinutes()
        val total = base.sumOf { it.minutes }
        if (!autoPrep || learned == null || total <= 0) return base
        // 학습값은 직접 정한 준비시간 +15분까지만 (실제 기록엔 늦장·대기까지 섞여 있어 그대로 쓰면 새벽 알람이 됨)
        val k = learned.coerceAtMost(total + PREP_LEARN_MAX).toDouble() / total
        return base.map { it.copy(minutes = Math.round(it.minutes * k).toInt().coerceAtLeast(1)) }
    }

    /** 날씨 확인 결과 (알람별): 그날 비·눈이면 더 일찍 깨움 */
    data class WeatherCheck(val day: Long, val kind: String, val extraMin: Int, val note: String, val checkedAt: Long)

    fun weatherFor(alarmId: Long): WeatherCheck? = runCatching {
        val o = org.json.JSONObject(sp.getString("weather_$alarmId", null) ?: return null)
        WeatherCheck(o.getLong("day"), o.optString("kind"), o.optInt("extra"), o.optString("note"), o.optLong("at"))
    }.getOrNull()

    fun saveWeather(alarmId: Long, w: WeatherCheck) {
        sp.edit().putString(
            "weather_$alarmId",
            org.json.JSONObject().put("day", w.day).put("kind", w.kind).put("extra", w.extraMin).put("note", w.note).put("at", w.checkedAt).toString(),
        ).apply()
    }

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
        /** 준비시간 학습으로 늘릴 수 있는 최대 분 */
        const val PREP_LEARN_MAX = 15
        const val MAX_RECENT = 15
    }
}
