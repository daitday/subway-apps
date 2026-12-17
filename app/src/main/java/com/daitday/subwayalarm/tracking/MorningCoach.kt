package com.daitday.subwayalarm.tracking

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.daitday.subwayalarm.ui.MainActivity
import com.daitday.subwayalarm.R
import com.daitday.subwayalarm.data.AppLog
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.data.RoutineItem
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/**
 * 🗣 아침 준비 코치: 기상 알람을 끈 뒤 나설 때까지, 준비 항목(씻기·머리·식사…)마다 지금 상황을 말로 알려줘요.
 *
 *  - 일어나면: "좋은 아침이에요. 8시에 나서야 해요. 먼저 씻기 20분, 7시 22분까지요."
 *  - 항목 시간이 끝날 때마다: "씻기 끝났죠? 다음은 머리 말리기 10분, 7시 32분까지. 나설 때까지 28분."
 *    알림의 [⏳ 아직 씻는 중]을 누르면 그 항목을 이어 가고, 남은 시간에 맞춰 뒤 항목을 줄이거나 빼요:
 *    "괜찮아요, 3분 더 씻어요. 대신 머리 말릴 시간은 없어요. 씻고 바로 나가야 해요."
 *  - 여유가 있으면 "여유 6분 있어요, 천천히 하셔도 돼요", 모자라면 무엇을 빼야 하는지 콕 집어서.
 *  - 다 끝나면 "준비 끝! 8시에 나서면 돼요." 나설 시각이 되거나 [그만]을 누르면 끝.
 * 줄이는 순서는 늦잠 계산(Oversleep)과 같아요: 꼭 필요하지 않은 것(식사·머리·화장·커피·짐)을 뒤에서부터, 그다음 씻기·옷을 최소한까지.
 */
object MorningCoach {
    const val ACTION_TICK = "com.daitday.subwayalarm.COACH_TICK"
    const val ACTION_NOT_YET = "com.daitday.subwayalarm.COACH_NOT_YET"
    const val ACTION_DONE = "com.daitday.subwayalarm.COACH_DONE"
    const val ACTION_STOP = "com.daitday.subwayalarm.COACH_STOP"
    private const val NID = 7300
    private const val REQ = 7301
    /** 신발 신고 문 나서는 데 */
    private const val SHOES_MIN = 2
    private const val MIN_ESSENTIAL = 3

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)

    fun enabled(c: Context) = sp(c).getBoolean("morningCoach", true)
    fun setEnabled(c: Context, on: Boolean) { sp(c).edit().putBoolean("morningCoach", on).apply(); if (!on) stop(c, "설정에서 끔") }

    private data class Item(val emoji: String, val label: String, val minutes: Int)
    private data class Session(val alarmId: Long, val leaveAt: Long, val items: List<Item>, val idx: Int, val itemStart: Long, val extra: Int)

    private fun load(c: Context): Session? = runCatching {
        val o = JSONObject(sp(c).getString("coach", null) ?: return null)
        val arr = o.getJSONArray("items")
        Session(
            o.getLong("a"), o.getLong("leave"),
            (0 until arr.length()).map { arr.getJSONObject(it).let { j -> Item(j.optString("e"), j.optString("l"), j.optInt("m")) } },
            o.getInt("i"), o.getLong("s"), o.optInt("x"),
        )
    }.getOrNull()

    private fun save(c: Context, s: Session?) {
        if (s == null) { sp(c).edit().remove("coach").apply(); return }
        val arr = JSONArray().apply { s.items.forEach { put(JSONObject().put("e", it.emoji).put("l", it.label).put("m", it.minutes)) } }
        sp(c).edit().putString(
            "coach",
            JSONObject().put("a", s.alarmId).put("leave", s.leaveAt).put("items", arr).put("i", s.idx).put("s", s.itemStart).put("x", s.extra).toString(),
        ).apply()
    }

    /** 코치가 안내 중이면 시각표대로의 '다음: …' 준비 알림은 생략 (겹치지 않게) */
    fun active(c: Context): Boolean = load(c)?.let { System.currentTimeMillis() < it.leaveAt } == true

    /** 화면용: 지금 코치 상태 한 줄 (없으면 null) */
    fun statusLine(c: Context): String? {
        val s = load(c) ?: return null
        val now = System.currentTimeMillis()
        if (now >= s.leaveAt) return null
        val cur = s.items.getOrNull(s.idx)
        val left = minsUntil(now, s.leaveAt)
        return if (cur == null) "🗣 준비 끝 · ${clock(s.leaveAt)}에 나서기 (${left}분 남음)"
        else "🗣 지금 ${cur.emoji} ${cur.label} · 나설 때까지 ${left}분 (${clock(s.leaveAt)})"
    }

    /** 기상 알람을 끈 순간 시작 */
    fun start(c: Context, alarmId: Long, leaveAt: Long, routine: List<RoutineItem>) {
        if (!enabled(c)) return
        val now = System.currentTimeMillis()
        val items = routine.filter { !it.isWeather && it.minutes > 0 }.map { Item(it.emoji, it.label, it.minutes) }
        if (items.isEmpty() || leaveAt <= now + 60_000) return
        val s = Session(alarmId, leaveAt, items, 0, now, 0)
        save(c, s)
        AppLog.i(c, "코치", "시작: 나서기 ${clock(leaveAt)} · " + items.joinToString { "${it.label} ${it.minutes}분" })
        val p = plan(s, now)
        val first = items[0]
        val spare = minsUntil(now, leaveAt) - SHOES_MIN - items.sumOf { it.minutes }
        val msg = buildString {
            append("좋은 아침이에요. 지금 ${speakClock(now)}, ${speakClock(leaveAt)}에 나서야 해요. ")
            if (spare >= 0) {
                append("먼저 ${first.label} ${p[0]}분, ${speakClock(now + p[0] * 60_000L)}까지 해 주세요.")
                if (spare >= 5) append(" 여유가 ${spare}분 있어요.")
            } else {
                append("시간이 빠듯해요. ")
                append(cutAdvice(items, p, from = 0))
                append(" 먼저 ${first.label} ${p[0]}분만 해요.")
            }
        }
        announce(c, s, "🗣 ${first.emoji} ${first.label}부터 · ${clock(leaveAt)}에 나서기", msg)
        scheduleTick(c, now + p[0].coerceAtLeast(1) * 60_000L)
    }

    /** 각 항목에 쓸 분 (지금부터 나설 시각까지 들어가게 줄이거나 뺌). [s.idx] 항목은 이미 지난 시간을 빼고 남은 분 */
    private fun plan(s: Session, now: Long): List<Int> {
        val avail = minsUntil(now, s.leaveAt) - SHOES_MIN
        val out = s.items.map { it.minutes }.toMutableList()
        for (i in 0 until s.idx) out[i] = 0
        if (s.idx < out.size) {
            val spent = ((now - s.itemStart) / 60_000).toInt()
            out[s.idx] = (s.items[s.idx].minutes + s.extra - spent).coerceAtLeast(1)
        }
        var deficit = out.sum() - avail
        if (deficit <= 0) return out
        // 1) 꼭 필요하지 않은 것부터, 뒤에서부터 (지금 하는 항목은 마지막에)
        val order = (s.idx until out.size).reversed()
        for (i in order.filterNot { essential(s.items[it]) || it == s.idx }) {
            if (deficit <= 0) break
            val cut = minOf(deficit, out[i]); out[i] -= cut; deficit -= cut
        }
        // 2) 꼭 필요한 것(씻기·옷)과 지금 하는 항목은 최소한까지
        for (i in order) {
            if (deficit <= 0) break
            val cut = minOf(deficit, (out[i] - MIN_ESSENTIAL).coerceAtLeast(0)); out[i] -= cut; deficit -= cut
        }
        return out
    }

    private fun essential(i: Item) = i.label.contains("씻") || i.label.contains("옷") || i.label.contains("샤워") || i.label.contains("세수")

    /** 줄이거나 빼는 항목을 사람 말처럼 */
    private fun cutAdvice(items: List<Item>, p: List<Int>, from: Int): String {
        val lines = mutableListOf<String>()
        for (i in from until items.size) {
            val it = items[i]; val m = p[i]
            if (m >= it.minutes) continue
            val l = it.label
            lines += when {
                m <= 0 && (l.contains("머리") || l.contains("드라이")) -> "머리 말릴 시간은 없어요. 수건으로 잘 털고 나가요."
                m <= 0 && (l.contains("식사") || l.contains("아침") || l.contains("밥")) -> "아침은 못 먹어요. 간단히 챙겨서 가는 길에 드세요."
                m <= 0 && (l.contains("화장") || l.contains("메이크")) -> "화장은 이동하면서 해요."
                m <= 0 && l.contains("커피") -> "커피는 가는 길에 사요."
                m <= 0 && (l.contains("짐") || l.contains("챙기")) -> "짐은 나가면서 한 번에 챙겨요."
                m <= 0 -> "${l}${eun(l)} 오늘은 건너뛰어요."
                l.contains("씻") || l.contains("샤워") -> "샤워는 ${m}분만, 빠르게 해요."
                else -> "${l}${eun(l)} ${m}분만 해요."
            }
        }
        // 꼭 필요하지 않은 건 다 빠지고 씻기만 남으면: 씻고 바로 나가기
        val rest = (from until items.size)
        val optionalLeft = rest.any { p[it] > 0 && !essential(items[it]) }
        val washLeft = rest.any { p[it] > 0 && (items[it].label.contains("씻") || items[it].label.contains("샤워")) }
        if (lines.isNotEmpty() && !optionalLeft && washLeft) lines += "씻고 바로 나가야 해요."
        if (rest.all { p[it] <= 0 }) lines += "지금 바로 나가야 해요."
        return lines.joinToString(" ")
    }

    /** 항목 시간이 끝났을 때 (또는 '아직'의 연장이 끝났을 때) */
    fun onTick(c: Context) {
        val s0 = load(c) ?: return
        val now = System.currentTimeMillis()
        if (now >= s0.leaveAt - 60_000) { stop(c, "나설 시각"); return }
        val done = s0.items[s0.idx]
        // 시간이 끝났으니 다음으로 넘어간다고 보고 안내 (아니면 [아직]으로 되돌리기)
        val s = s0.copy(idx = s0.idx + 1, itemStart = now, extra = 0)
        save(c, s)
        val left = minsUntil(now, s.leaveAt)
        if (s.idx >= s.items.size) {
            val spare = left - SHOES_MIN
            AppLog.i(c, "코치", "준비 끝 안내 · 남은 ${left}분")
            announce(
                c, s, "🗣 준비 끝! ${clock(s.leaveAt)}에 나서기",
                "${done.label} 끝났죠? 준비 끝이에요! " +
                    (if (spare >= 3) "나설 때까지 ${left}분, 신발 신고 짐 확인하고 ${speakClock(s.leaveAt)}에 나서요." else "지금 바로 신발 신고 나가요."),
                notYetOf = done,
            )
            return
        }
        val p = plan(s, now)
        val next = s.items[s.idx]
        val full = s.items.drop(s.idx).sumOf { it.minutes }
        val spare = left - SHOES_MIN - full
        val msg = buildString {
            append("${done.label} 끝났죠? 지금 ${speakClock(now)}. ")
            if (p[s.idx] <= 0) {
                append(cutAdvice(s.items, p, s.idx))
            } else {
                append("다음은 ${next.label} ${p[s.idx]}분, ${speakClock(now + p[s.idx] * 60_000L)}까지요. ")
                append(
                    when {
                        spare >= 5 -> "여유 ${spare}분 있어요, 천천히 하셔도 돼요."
                        spare >= 0 -> "나설 때까지 ${left}분, 딱 맞아요."
                        else -> "나설 때까지 ${left}분이라 빠듯해요. " + cutAdvice(s.items, p, s.idx)
                    },
                )
            }
        }
        AppLog.i(c, "코치", "${done.label} → ${next.label} ${p[s.idx]}분 · 남은 ${left}분 · 여유 ${spare}분")
        announce(c, s, "🗣 다음: ${next.emoji} ${next.label} ${p[s.idx]}분 · 나서기까지 ${left}분", msg, notYetOf = done)
        // 이번 항목에 쓸 분이 0이면(빼야 함) 바로 다음으로
        scheduleTick(c, now + p[s.idx].coerceAtLeast(1) * 60_000L)
    }

    /** [⏳ 아직 하는 중]: 방금 넘어간 항목으로 되돌아가 이어 하고, 남은 시간에 맞춰 뒤를 줄임 */
    fun onNotYet(c: Context) {
        val s0 = load(c) ?: return
        val now = System.currentTimeMillis()
        if (s0.idx <= 0) return
        val back = s0.items[s0.idx - 1]
        val left = minsUntil(now, s0.leaveAt)
        // 더 할 시간: 뒤 항목까지 다 해도 5분 넘게 남으면 5분, 아니면 3분 (나설 시각 안으로)
        val restFull = s0.items.drop(s0.idx).sumOf { it.minutes }
        val more = (if (left - SHOES_MIN - restFull >= 5) 5 else 3).coerceAtMost((left - SHOES_MIN).coerceAtLeast(1))
        val s2 = s0.copy(idx = s0.idx - 1, itemStart = now, extra = 0, items = s0.items.toMutableList().also { it[s0.idx - 1] = back.copy(minutes = more) })
        save(c, s2)
        val p = plan(s2, now)
        val rest = cutAdvice(s2.items, p, s2.idx + 1)
        val msg = "괜찮아요, ${back.label} ${more}분 더 해요. 나설 때까지 ${left}분이에요. " +
            (if (rest.isNotEmpty()) "대신 $rest" else "뒤 일정은 그대로 할 수 있어요.")
        AppLog.i(c, "코치", "아직 ${back.label} → ${more}분 더 · 남은 ${left}분 · $rest")
        announce(c, s2, "🗣 ${back.emoji} ${back.label} ${more}분 더 · 나서기까지 ${left}분", msg)
        scheduleTick(c, now + more * 60_000L)
    }

    /** [✅ 다 했어요] (지금 항목을 일찍 끝냄) */
    fun onDone(c: Context) {
        cancelTick(c)
        onTick(c)
    }

    fun stop(c: Context, why: String) {
        if (load(c) == null) return
        AppLog.i(c, "코치", "끝: $why")
        save(c, null)
        cancelTick(c)
        NotificationManagerCompat.from(c).cancel(NID)
    }

    private fun announce(c: Context, s: Session, title: String, speech: String, notYetOf: Item? = null) {
        val prefs = Prefs(c)
        if (prefs.voiceGuide) Voice.speak(c, speech, alarm = true)
        if (!Notifications.canPost(c)) return
        ReminderScheduler.createChannel(c)
        fun pi(action: String, code: Int) = PendingIntent.getBroadcast(
            c, code, Intent(c, MorningCoachReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            c, REQ + 9, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(c, ReminderScheduler.CH_REMINDER)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(speech)
            .setStyle(NotificationCompat.BigTextStyle().bigText(speech))
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(false)
            .setAutoCancel(false)
        if (notYetOf != null) b.addAction(0, "⏳ 아직 ${notYetOf.label} 중", pi(ACTION_NOT_YET, REQ + 1))
        else if (s.idx < s.items.size) b.addAction(0, "✅ ${s.items[s.idx].label} 다 했어요", pi(ACTION_DONE, REQ + 2))
        b.addAction(0, "그만", pi(ACTION_STOP, REQ + 3))
        b.setDeleteIntent(pi(ACTION_STOP, REQ + 4))
        runCatching { NotificationManagerCompat.from(c).notify(NID, b.build()) }
    }

    private fun tickIntent(c: Context) = PendingIntent.getBroadcast(
        c, REQ, Intent(c, MorningCoachReceiver::class.java).setAction(ACTION_TICK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun scheduleTick(c: Context, atMs: Long) {
        val s = load(c) ?: return
        val at = minOf(atMs, s.leaveAt - 60_000)
        val am = c.getSystemService(AlarmManager::class.java)
        try {
            if (ReminderScheduler.canExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tickIntent(c))
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tickIntent(c))
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tickIntent(c))
        }
    }

    private fun cancelTick(c: Context) = c.getSystemService(AlarmManager::class.java).cancel(tickIntent(c))

    private fun minsUntil(now: Long, t: Long) = ((t - now) / 60_000).toInt()
    private fun clock(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime().let { "%02d:%02d".format(it.hour, it.minute) }
    private fun speakClock(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime().let { "${it.hour}시 ${it.minute}분" }

    private fun eun(word: String): String {
        val ch = word.trim().lastOrNull() ?: return "는"
        if (ch !in '가'..'힣') return "는"
        return if ((ch - '가') % 28 != 0) "은" else "는"
    }
}

class MorningCoachReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            MorningCoach.ACTION_TICK -> MorningCoach.onTick(context)
            MorningCoach.ACTION_NOT_YET -> MorningCoach.onNotYet(context)
            MorningCoach.ACTION_DONE -> MorningCoach.onDone(context)
            MorningCoach.ACTION_STOP -> { Voice.stop(); MorningCoach.stop(context, "사용자가 그만/지움") }
        }
    }
}
