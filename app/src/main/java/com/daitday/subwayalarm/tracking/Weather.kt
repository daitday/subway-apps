package com.daitday.subwayalarm.tracking

import android.content.Context
import com.daitday.subwayalarm.data.AlarmItem
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.data.RoutineItem
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 출발 시간대 날씨 확인 (Open-Meteo 무료 예보, 인증키 없음).
 * 첫 정류장/역 위치에서 나서야 할 시각 1시간 전 ~ 약속 시각 사이에 비·눈 예보가 있으면
 * 알람의 날씨 항목(🌧 비 오면 +15분, ❄️ 눈 오면 +30분)만큼 더 일찍 깨워요.
 *
 * 판단: 그 시간대 중 한 시간이라도
 *  - 눈: 적설 > 0cm, 또는 눈 날씨 코드(71~77, 85, 86)
 *  - 비: 강수 ≥ 0.3mm, 또는 강수확률 ≥ 60%, 또는 비 날씨 코드(51~67, 80~82, 95~99)
 */
object Weather {
    private const val TIMEOUT_MS = 8_000

    /** 결과: [kind] = "" / rain / snow */
    data class Result(val kind: String, val note: String)

    /** 네트워크로 예보를 받아 판단 (실패하면 null). 메인 스레드에서 부르지 마세요. */
    fun fetch(lat: Double, lon: Double, from: LocalDateTime, to: LocalDateTime): Result? = runCatching {
        if (lat == 0.0 && lon == 0.0) return null
        val url = URL(
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f".format(lat, lon) +
                "&hourly=precipitation,precipitation_probability,snowfall,weather_code&timezone=Asia%2FSeoul&forecast_days=3",
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS; readTimeout = TIMEOUT_MS
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        val h = JSONObject(body).getJSONObject("hourly")
        val times = h.getJSONArray("time")
        val precip = h.optJSONArray("precipitation")
        val prob = h.optJSONArray("precipitation_probability")
        val snow = h.optJSONArray("snowfall")
        val code = h.optJSONArray("weather_code")
        var rainy = false
        var snowy = false
        var maxP = 0.0
        var maxProb = 0
        val start = from.withMinute(0)
        for (i in 0 until times.length()) {
            val t = LocalDateTime.parse(times.getString(i))
            if (t.isBefore(start) || t.isAfter(to)) continue
            val p = precip?.optDouble(i, 0.0) ?: 0.0
            val pr = prob?.optInt(i, 0) ?: 0
            val s = snow?.optDouble(i, 0.0) ?: 0.0
            val c = code?.optInt(i, 0) ?: 0
            maxP = maxOf(maxP, p); maxProb = maxOf(maxProb, pr)
            if (s > 0.0 || c in 71..77 || c == 85 || c == 86) snowy = true
            else if (p >= 0.3 || pr >= 60 || c in 51..67 || c in 80..82 || c in 95..99) rainy = true
        }
        when {
            snowy -> Result(RoutineItem.COND_SNOW, "❄️ 눈 예보")
            rainy -> Result(RoutineItem.COND_RAIN, "🌧 비 예보" + (if (maxProb > 0) " (강수확률 $maxProb%)" else ""))
            else -> Result("", "☀️ 비·눈 예보 없음")
        }
    }.getOrNull()

    /**
     * 알람의 다음 출발 날 날씨를 확인해 저장 (실패하면 이전 결과 유지).
     * @return 저장한 결과 (날씨 항목이 없으면 null)
     */
    fun checkAlarm(context: Context, a: AlarmItem): Prefs.WeatherCheck? {
        if (!a.hasWeather) return null
        val prefs = Prefs(context)
        val leave = DepartureAlarm.nextLeave(a) ?: return null
        val day = leave.toLocalDate()
        val from = leave.minusHours(1)
        val to = day.atTime(a.targetMinute / 60, a.targetMinute % 60).let { if (it.isBefore(leave)) it.plusDays(1) else it }
        val r = fetch(a.lat, a.lon, from, to) ?: return prefs.weatherFor(a.id)
        val w = Prefs.WeatherCheck(day.toEpochDay(), r.kind, a.weatherExtra(r.kind), r.note, System.currentTimeMillis())
        prefs.saveWeather(a.id, w)
        return w
    }

    /** 그 날짜에 더 일찍 일어날 분 (확인 결과가 그 날짜 것일 때만) */
    fun extraFor(context: Context, a: AlarmItem, day: LocalDate): Int {
        val w = Prefs(context).weatherFor(a.id) ?: return 0
        if (w.day != day.toEpochDay()) return 0
        return a.weatherExtra(w.kind)
    }

    fun nowSeoul(): LocalDateTime = LocalDateTime.now(ZoneId.systemDefault())
}
