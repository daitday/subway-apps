package com.daitday.subwayalarm.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 🤖 AI 보정 (요일별): 저장 경로마다 도착할 때 모은 '구간별 계획 vs 실제'를 요일별로 분석해요.
 *  - 전체(요일 무관) 보정은 첫 기록부터 시작: 1번이면 늦었던 만큼의 2/3, 2번이면 4/5를 반영(빨랐던 건 더 천천히).
 *  - 같은 요일에 같은 구간을 3번 이상 다니면, 그 요일의 실제(최근 5번 중앙값)가 계획과 2분 이상 다른 구간을
 *    '그 요일 전용'으로 고쳐요. 예) 월요일만 ○○번 12→17분 (월요일 출근길 정체).
 *  - 그 요일 기록이 아직 3번이 안 되면, 요일 상관없이 모은 전체 기록(3번 이상)으로 고친 값을 써요.
 *  - 보정은 사용자가 직접 입력한 구간 시간 '위에 얹는 층'이라 원래 값은 그대로 남고, 되돌리기 쉬워요.
 *    사용자가 그 구간을 직접 다시 입력하면 그 구간 보정은 지워져요(사용자 입력이 우선).
 *
 * 구간 측정: 타는 곳에 도착한 시각 → 내리는 곳에 도착한 시각 (= 기다린 시간 + 타고 간 시간).
 * 보정은 '타고 가는 시간'에 반영하고(실제 − 계획 대기), 대기 시간은 사용자가 정한 값을 존중해요.
 */
object Calibrator {
    const val MIN_SAMPLES = 3
    private const val USE_LAST = 5
    private const val MIN_DIFF = 2
    /** 요일 상관없는 전체 보정 */
    const val ALL = 0
    /** 4.1.0에서 직접 입력값에 바로 써 넣었던 보정 (되돌리기만 지원) */
    const val LEGACY = -1

    private val DOW = arrayOf("", "월", "화", "수", "목", "금", "토", "일")
    fun dowName(d: Int) = when (d) { ALL -> "전체"; LEGACY -> "공통"; else -> DOW.getOrElse(d) { "?" } }

    /**
     * [from] = 보정 전 직접 입력값(null = 기본 추정값이었음), [fromShown] = 보정 전 분 (보정 없는 원래 값),
     * [dow] = 1~7 그 요일 전용, 0 = 전체, -1 = 예전 방식
     */
    data class Change(val at: Long, val key: String, val label: String, val from: Int?, val fromShown: Int, val to: Int, val dow: Int = LEGACY)

    data class SegStat(val key: String, val label: String, val planned: Int, val median: Int, val n: Int)

    data class DowStat(val dow: Int, val n: Int, val onTime: Int, val avgActual: Double?, val avgLate: Double, val extraMin: Int)

    data class Stats(
        val trips: Int,
        /** 🎯 목표보다 늦지 않게 도착한 횟수 */
        val onTime: Int,
        /** 소요 시간 예측 평균 오차(분, 실제 − 계획) */
        val avgTotalErr: Double?,
        /** 소요 시간 예측 평균 절대 오차(분) */
        val mae: Double?,
        val avgLeaveDelay: Double?,
        val segs: List<SegStat>,
        /** 월~일 요일별 */
        val byDow: List<DowStat>,
    )

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)

    fun enabled(c: Context) = sp(c).getBoolean("aiCalibrate", true)
    fun setEnabled(c: Context, on: Boolean) = sp(c).edit().putBoolean("aiCalibrate", on).apply()

    // ---------------- 보정 층: dow → key → (to, from) ----------------

    private data class Entry(val to: Int, val from: Int)

    private fun layers(c: Context, favId: Long): MutableMap<Int, MutableMap<String, Entry>> {
        val o = runCatching { JSONObject(sp(c).getString("calibWd_$favId", "{}")) }.getOrDefault(JSONObject())
        val out = mutableMapOf<Int, MutableMap<String, Entry>>()
        o.keys().forEach { d ->
            val m = o.optJSONObject(d) ?: return@forEach
            out[d.toIntOrNull() ?: return@forEach] = m.keys().asSequence().associateWith { k ->
                m.getJSONObject(k).let { Entry(it.optInt("to"), it.optInt("from")) }
            }.toMutableMap()
        }
        return out
    }

    private fun saveLayers(c: Context, favId: Long, l: Map<Int, Map<String, Entry>>) {
        val o = JSONObject()
        l.filterValues { it.isNotEmpty() }.forEach { (d, m) ->
            o.put(d.toString(), JSONObject().also { j -> m.forEach { (k, e) -> j.put(k, JSONObject().put("to", e.to).put("from", e.from)) } })
        }
        sp(c).edit().putString("calibWd_$favId", o.toString()).apply()
    }

    private fun effective(l: Map<Int, Map<String, Entry>>, dow: Int, key: String): Pair<Int, Entry>? =
        l[dow]?.get(key)?.let { dow to it } ?: l[ALL]?.get(key)?.let { ALL to it }

    /** 그 경로·요일에 쓸 구간 시간 = 직접 입력값 + (전체 보정) + (그 요일 보정) */
    fun legsFor(c: Context, favId: Long, dow: Int, base: Map<String, Int>): Map<String, Int> {
        if (favId < 0 || !enabled(c)) return base
        val l = layers(c, favId)
        val out = base.toMutableMap()
        l[ALL]?.forEach { (k, e) -> out[k] = e.to }
        l[dow]?.forEach { (k, e) -> out[k] = e.to }
        return out
    }

    /** 그 요일 보정으로 계획보다 더(+)/덜(−) 걸리는 분 — 알람·자동 추적을 그만큼 당기거나 늦춤 */
    fun extraMinFor(c: Context, favId: Long, dow: Int): Int {
        if (favId < 0 || !enabled(c)) return 0
        val l = layers(c, favId)
        val keys = (l[ALL]?.keys.orEmpty() + l[dow]?.keys.orEmpty())
        return keys.sumOf { k -> effective(l, dow, k)?.second?.let { it.to - it.from } ?: 0 }
    }

    /** 그 요일에 실제로 쓰이는 보정 구간 수와 출처 (현황판 요약용) */
    fun activeFor(c: Context, favId: Long, dow: Int): List<Pair<Int, String>> {
        val l = layers(c, favId)
        return (l[ALL]?.keys.orEmpty() + l[dow]?.keys.orEmpty()).mapNotNull { k -> effective(l, dow, k)?.let { it.first to k } }
    }

    /** 사용자가 그 구간을 직접 입력하면 그 구간 보정은 모두 지움 (사용자 입력 우선) */
    fun forgetKey(c: Context, favIds: List<Long>, key: String) {
        favIds.forEach { id ->
            val l = layers(c, id)
            if (l.values.any { it.remove(key) != null }) saveLayers(c, id, l)
        }
    }

    // ---------------- 기록 ----------------

    fun log(c: Context, favId: Long): List<Change> {
        val arr = runCatching { JSONArray(sp(c).getString("calib_$favId", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let {
                Change(
                    it.optLong("t"), it.optString("k"), it.optString("l"), if (it.isNull("f")) null else it.optInt("f"),
                    it.optInt("fs"), it.optInt("to"), if (it.has("d")) it.optInt("d") else LEGACY,
                )
            }
        }
    }

    private fun saveLog(c: Context, favId: Long, list: List<Change>) {
        val arr = JSONArray()
        list.takeLast(40).forEach {
            arr.put(
                JSONObject().put("t", it.at).put("k", it.key).put("l", it.label).put("f", it.from ?: JSONObject.NULL)
                    .put("fs", it.fromShown).put("to", it.to).put("d", it.dow),
            )
        }
        sp(c).edit().putString("calib_$favId", arr.toString()).apply()
    }

    fun stats(c: Context, favId: Long): Stats {
        val trips = Predictor.trips(c, favId)
        val withTotal = trips.filter { plausibleTotal(it) }
        val errs = withTotal.map { (it.actualTotal - it.plannedTotal).toDouble() }
        val bySeg = trips.flatMap { it.segs }.let { usable(it) }.groupBy { it.key }
        val segs = bySeg.map { (k, list) ->
            val last = list.takeLast(USE_LAST)
            SegStat(k, last.last().label, last.last().planned, median(last.map { it.actual }), last.size)
        }
        val byDow = (1..7).mapNotNull { d ->
            val ts = trips.filter { it.dow == d }
            if (ts.isEmpty()) return@mapNotNull null
            DowStat(
                d, ts.size, ts.count { it.arriveDelay <= 0 },
                ts.filter { plausibleTotal(it) }.map { it.actualTotal.toDouble() }.takeIf { it.isNotEmpty() }?.average(),
                ts.map { it.arriveDelay.toDouble() }.average(),
                extraMinFor(c, favId, d),
            )
        }
        return Stats(
            trips = trips.size,
            onTime = trips.count { it.arriveDelay <= 0 },
            avgTotalErr = errs.takeIf { it.isNotEmpty() }?.average(),
            mae = errs.takeIf { it.isNotEmpty() }?.map { kotlin.math.abs(it) }?.average(),
            avgLeaveDelay = trips.filter { kotlin.math.abs(it.leaveDelay) <= 60 }.takeIf { it.isNotEmpty() }?.map { it.leaveDelay.toDouble() }?.average(),
            segs = segs,
            byDow = byDow,
        )
    }

    /** 그 요일 기록 수 (현황판 '월요일 분석 중 1/3') */
    fun countFor(c: Context, favId: Long, dow: Int) = Predictor.trips(c, favId).count { it.dow == dow }

    /**
     * 도착할 때마다 호출. 전체 기록과 요일별 기록을 각각 보고,
     * 3번 이상 모인 구간 중 지금 그 요일 계획과 2분 이상 다른 구간의 '타고 가는 시간'을 실제에 맞춤.
     * 이미 보정된 구간이 실제와 2분 안으로 맞으면 그대로 둠(흔들리지 않게).
     * @param base 사용자가 직접 입력한 구간 시간 (보정 없는 원래 값)
     * @param rideDefault 직접 입력이 없을 때 그 구간의 기본 추정 분
     * @return 이번에 고친 내용 (없으면 빈 목록)
     */
    fun run(c: Context, favId: Long, base: Map<String, Int>, rideDefault: (String) -> Int?): List<Change> {
        if (!enabled(c) || favId < 0) return emptyList()
        prune(c, favId)
        val trips = Predictor.trips(c, favId)
        val l = layers(c, favId)
        val changes = mutableListOf<Change>()
        val now = System.currentTimeMillis()
        for (scope in listOf(ALL) + (1..7)) {
            val scoped = if (scope == ALL) trips else trips.filter { it.dow == scope }
            val bySeg = scoped.flatMap { it.segs }.let { usable(it, trips.flatMap { t -> t.segs }) }.groupBy { it.key }
            for ((key, list) in bySeg) {
                val last = list.takeLast(USE_LAST)
                // 요일 전용은 그 요일 3번부터. 전체(요일 무관)는 첫 기록부터 조금씩 (아래 w)
                if (last.size < (if (scope == ALL) 1 else MIN_SAMPLES)) continue
                val med = median(last.map { it.actual })
                val latest = last.last()
                val orig = base[key] ?: rideDefault(key) ?: (latest.planned - latest.plannedWait)
                // 지금 이 범위(요일)에서 쓰이는 탑승 시간
                val current = (if (scope == ALL) l[ALL]?.get(key) else effective(l, scope, key)?.second)?.to ?: orig
                if (kotlin.math.abs(med - (latest.plannedWait + current)) < MIN_DIFF) continue
                val full = med - latest.plannedWait
                // 기록이 적을 때는 차이의 일부만 반영. 지각노노답게 '느렸던 쪽'은 빨리(1번 2/3, 2번 4/5),
                // '빨랐던 쪽'은 천천히(1번 1/3, 2번 1/2) 따라가요. 3번부터는 그대로.
                val n = last.size
                val w = when {
                    n >= MIN_SAMPLES -> 1.0
                    full > orig -> n / (n + 0.5)
                    else -> n / (n + 2.0)
                }
                val ride = Math.round(orig + (full - orig) * w).toInt().coerceAtLeast(1)
                if (ride == current) continue
                val layer = l.getOrPut(scope) { mutableMapOf() }
                // 요일 보정이 전체 보정과 같아지면 요일 층은 지워서 단순하게
                if (scope != ALL && l[ALL]?.get(key)?.to == ride) layer.remove(key)
                else if (ride == orig) layer.remove(key)
                else layer[key] = Entry(ride, orig)
                changes += Change(now, key, latest.label, base[key], current, ride, scope)
            }
        }
        if (changes.isNotEmpty()) {
            changes.forEach { AppLog.i(c, "보정", "경로 $favId [${dowName(it.dow)}] ${it.label} ${it.fromShown}→${it.to}분") }
            saveLayers(c, favId, l)
            saveLog(c, favId, log(c, favId) + changes)
        }
        return changes
    }

    /**
     * 근거 없는 보정 정리: 지금 기준으로 그럴듯한 측정이 없는(측정 오류로 걸러진) 보정은 지움.
     * 4.5.2 전에 잘못 잰 기록(환승 걷기·출구 시간 섞임)으로 생긴 보정이 남아 있으면 도착 예정이 부풀어서.
     * @return 지운 보정 (구간 이름, 요일, 값)
     */
    fun prune(c: Context, favId: Long): List<String> {
        val l = layers(c, favId)
        if (l.isEmpty()) return emptyList()
        val trips = Predictor.trips(c, favId)
        val removed = mutableListOf<String>()
        for ((scope, layer) in l) {
            val scoped = if (scope == ALL) trips else trips.filter { it.dow == scope }
            val good = scoped.flatMap { it.segs }.let { usable(it, trips.flatMap { t -> t.segs }) }.groupingBy { it.key }.eachCount()
            val need = if (scope == ALL) 1 else MIN_SAMPLES
            layer.keys.filter { (good[it] ?: 0) < need }.forEach { k ->
                val e = layer.remove(k) ?: return@forEach
                val label = scoped.flatMap { it.segs }.lastOrNull { it.key == k }?.label ?: k
                removed += "[${dowName(scope)}] $label ${e.to}→${e.from}분"
            }
        }
        if (removed.isNotEmpty()) {
            saveLayers(c, favId, l)
            removed.forEach { AppLog.i(c, "보정", "경로 $favId 근거 없는 보정 해제: $it") }
        }
        return removed
    }

    /** 보정 되돌리기: 요일·전체 보정은 그 층에서 지우고, 예전 방식은 직접 입력값을 되돌림 */
    fun undo(c: Context, favId: Long, change: Change, legMinutes: Map<String, Int>, save: (Map<String, Int>) -> Unit) {
        if (change.dow == LEGACY) {
            val map = legMinutes.toMutableMap()
            if (change.from == null) map.remove(change.key) else map[change.key] = change.from
            save(map)
        } else {
            val l = layers(c, favId)
            l[change.dow]?.remove(change.key)
            saveLayers(c, favId, l)
        }
        saveLog(c, favId, log(c, favId).filterNot { it.at == change.at && it.key == change.key && it.dow == change.dow })
    }

    fun clear(c: Context, favId: Long) = sp(c).edit().remove("calib_$favId").remove("calibWd_$favId").apply()

    /**
     * 측정이 그럴듯한지: 지하철은 시간표대로 다녀서 계획 ±max(5분, 25%) 밖이면 측정 오류(환승 걷기·출구 시간 섞임 등)로 보고 버림.
     * 버스는 정체가 있으니 계획의 0.5배 ~ 2.5배+5분까지.
     */
    /**
     * 분석에 쓸 구간 기록: [plausible] + 지하철이 ±25% 밖이어도 '같은 쪽으로 2번 이상, 서로 비슷하게' 반복되면 진짜로 인정.
     *  (예: 계획보다 매일 10분 넘게 더 걸림 → 측정 오류가 아니라 실제로 그만큼 걸리는 것)
     * [ref] = 반복 여부를 볼 전체 기록 (보통 그 경로의 모든 이동 기록)
     */
    fun usable(segs: List<Predictor.Seg>, ref: List<Predictor.Seg> = segs): List<Predictor.Seg> {
        val ok = confirmedKeys(ref)
        return segs.filter { plausible(it) || (it.key in ok && roughlyOk(it)) }
    }

    private fun roughlyOk(sg: Predictor.Seg) =
        sg.actual > 0 && sg.planned > 0 && sg.actual >= sg.planned * 0.5 && sg.actual <= sg.planned * 2.0 + 5

    private fun confirmedKeys(ref: List<Predictor.Seg>): Set<String> =
        ref.filter { it.key.startsWith("subway:") && !plausible(it) && roughlyOk(it) }
            .groupBy { it.key }
            .filter { (_, l) ->
                val last = l.takeLast(3)
                val sameSide = last.all { it.actual > it.planned } || last.all { it.actual < it.planned }
                val a = last.map { it.actual }
                last.size >= 2 && sameSide && (a.max() - a.min()) <= maxOf(5, (a.sorted()[a.size / 2] * 0.25).toInt())
            }.keys

    fun plausible(sg: Predictor.Seg): Boolean {
        if (sg.actual <= 0 || sg.planned <= 0) return false
        return if (sg.key.startsWith("subway:")) kotlin.math.abs(sg.actual - sg.planned) <= maxOf(5.0, sg.planned * 0.25)
        else sg.actual >= sg.planned * 0.5 && sg.actual <= sg.planned * 2.5 + 5
    }

    /** 전체 소요가 그럴듯한지 (앱이 꺼졌던 날의 0분, 추적을 일찍 켠 날의 2배 같은 건 제외) */
    fun plausibleTotal(t: Predictor.Trip): Boolean =
        t.plannedTotal > 0 && t.actualTotal > 0 && t.actualTotal >= t.plannedTotal * 0.5 && t.actualTotal <= t.plannedTotal * 2.0

    private fun median(v: List<Int>): Int = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
}
