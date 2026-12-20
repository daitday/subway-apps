package com.daitday.subwayalarm.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 첫 버스 탑승 시각 학습.
 *
 * 추적할 때 첫 버스에 실제로 탄 시각(속도 감지 또는 다음 정류장 GPS에서 역산)을 정류장·노선별로 기록하고,
 * 평일/주말을 나눠 최근 3일 기록으로 "평소 타는 버스" 시각을 정합니다.
 *  - 기록이 없으면(첫날) 기준표(대기 시간 추정)대로
 *  - 기록이 있으면 그 버스 시각에 맞춰 '나서야 할 시각'을 정함 (정류장 도착 = 버스 [MARGIN_MIN]분 전)
 *  - 날마다 몇 분씩 흔들리면 같은 버스로 묶고 가장 이른 시각을 써서 놓치지 않게
 *  - 기록된 버스로는 약속에 늦으면 쓰지 않음 (기준표로)
 */
object BoardLog {
    const val MARGIN_MIN = 2
    private const val KEEP = 20
    private const val USE_DAYS = 3
    /** 같은 버스로 볼 차이(분) */
    private const val SAME_BUS_MIN = 5
    private const val PREF = "boardLog"

    data class Sample(val day: Long, val minute: Int, val weekend: Boolean, val inferred: Boolean)

    /** 학습 결과. [minute] = 탈 버스 시각(하루 중 분), -1 = 기록 없음, -2 = 기록된 버스로는 늦음 */
    data class Learned(val minute: Int, val count: Int, val samples: Int)

    fun isWeekend(date: LocalDate) = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY

    private fun sp(context: Context) = context.applicationContext.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)

    private fun all(context: Context): JSONObject =
        runCatching { JSONObject(sp(context).getString(PREF, "{}") ?: "{}") }.getOrDefault(JSONObject())

    fun samples(context: Context, key: String): List<Sample> {
        val arr = all(context).optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { Sample(it.optLong("d"), it.optInt("m"), it.optBoolean("we"), it.optBoolean("inf")) }
        }
    }

    /** 실제 탑승 기록 (하루에 하나: 같은 날 다시 기록하면 바꿈. 직접 감지가 역산보다 우선) */
    fun record(context: Context, key: String, epochMs: Long, inferred: Boolean) {
        if (key.isEmpty()) return
        val t = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
        val s = Sample(t.toLocalDate().toEpochDay(), t.hour * 60 + t.minute, isWeekend(t.toLocalDate()), inferred)
        val list = samples(context, key).toMutableList()
        val same = list.indexOfFirst { it.day == s.day }
        if (same >= 0) {
            if (!list[same].inferred && inferred) return
            list[same] = s
        } else list += s
        val arr = JSONArray()
        list.sortedBy { it.day }.takeLast(KEEP).forEach {
            arr.put(JSONObject().put("d", it.day).put("m", it.minute).put("we", it.weekend).put("inf", it.inferred))
        }
        val o = all(context).put(key, arr)
        sp(context).edit().putString(PREF, o.toString()).apply()
    }

    /** 그날 기록 지우기 (경로를 벗어나 이번 이동을 버릴 때) */
    fun removeDay(context: Context, key: String, epochMs: Long) {
        if (key.isEmpty()) return
        val day = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
        val list = samples(context, key).filterNot { it.day == day }
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("d", it.day).put("m", it.minute).put("we", it.weekend).put("inf", it.inferred)) }
        sp(context).edit().putString(PREF, all(context).put(key, arr).toString()).apply()
    }

    fun keys(context: Context): List<String> = all(context).keys().asSequence().toList()

    fun clear(context: Context, key: String) {
        val o = all(context); o.remove(key)
        sp(context).edit().putString(PREF, o.toString()).apply()
    }

    /**
     * [latestBoard] = 기준표로 계산한 '늦어도 이때는 타야 하는' 시각(하루 중 분).
     * 그 시각 근처(45분 전 ~ 20분 뒤)에 탄 최근 3일 기록으로 탈 버스를 정합니다.
     */
    fun learn(context: Context, key: String, weekend: Boolean, latestBoard: Int): Learned {
        if (key.isEmpty()) return Learned(-1, 0, 0)
        val near = samples(context, key)
            .filter { it.weekend == weekend && diff(it.minute, latestBoard) in -45..20 }
            .sortedBy { it.day }
            .takeLast(USE_DAYS)
        if (near.isEmpty()) return Learned(-1, 0, 0)
        // 같은 버스끼리 묶기 (몇 분 차이는 같은 버스)
        val sorted = near.map { latestBoard + diff(it.minute, latestBoard) }.sorted()
        val groups = mutableListOf(mutableListOf(sorted.first()))
        for (m in sorted.drop(1)) {
            if (m - groups.last().first() <= SAME_BUS_MIN) groups.last() += m else groups += mutableListOf(m)
        }
        // 약속에 맞는(늦지 않는) 버스 중 가장 늦은 것 = 가장 덜 기다리고 탈 수 있는 버스. 그 묶음의 가장 이른 시각을 씀
        val ok = groups.filter { it.first() <= latestBoard }
        val pick = ok.lastOrNull() ?: return Learned(-2, 0, near.size)
        return Learned(Math.floorMod(pick.first(), 24 * 60), pick.size, near.size)
    }

    /** 하루 경계를 넘는 분 차이 (-720..720) */
    private fun diff(a: Int, b: Int): Int {
        var d = a - b
        if (d > 720) d -= 1440
        if (d < -720) d += 1440
        return d
    }
}
