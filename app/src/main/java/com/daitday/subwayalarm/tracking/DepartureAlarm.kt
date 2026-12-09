package com.daitday.subwayalarm.tracking

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.daitday.subwayalarm.R
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.ui.MainActivity
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 출발 알림: 도착 목표 시각에서 (경로 소요 + 여유)만큼 앞선 '나갈 시각'을 기준으로
 *  ① 준비 시작(나가기 N분 전) ② 5분 뒤 출발 ③ 지금 나가세요(알람) 를 울립니다.
 * ③을 누르면 앱이 열리며 바로 추적을 시작합니다.
 */
object DepartureAlarm {
    const val STAGE_PREP = 0
    const val STAGE_SOON = 1
    const val STAGE_LEAVE = 2
    private const val EXTRA_STAGE = "stage"
    private const val EXTRA_LEAVE_AT = "leaveAt"
    const val EXTRA_START_PLAN = "startPlan"
    private const val REQ_BASE = 7300

    private fun pi(context: Context, stage: Int, leaveAt: Long, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context, REQ_BASE + stage,
            Intent(context, DepartureAlarmReceiver::class.java).putExtra(EXTRA_STAGE, stage).putExtra(EXTRA_LEAVE_AT, leaveAt),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

    fun cancel(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        for (stage in STAGE_PREP..STAGE_LEAVE) {
            pi(context, stage, 0, PendingIntent.FLAG_NO_CREATE)?.let { am.cancel(it); it.cancel() }
        }
    }

    /** 다음 '나갈 시각' (없으면 null) */
    fun nextLeave(prefs: Prefs, now: LocalDateTime = LocalDateTime.now()): LocalDateTime? {
        val minute = prefs.planMinuteOfDay
        if (minute < 0) return null
        for (d in 0..8) {
            val date = now.toLocalDate().plusDays(d.toLong())
            val weekend = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
            if (prefs.departRepeat == 1 && weekend) continue
            val leave = date.atTime(minute / 60, minute % 60).minusSeconds(prefs.departOffsetSec.toLong())
            if (leave.isAfter(now)) return leave
        }
        return null
    }

    /** 설정에 따라 다음 회차의 세 알림을 예약 */
    fun schedule(context: Context) {
        cancel(context)
        val prefs = Prefs(context)
        if (!prefs.departAlarmOn || !prefs.planByArrival) return
        val leave = nextLeave(prefs) ?: return
        val now = LocalDateTime.now()
        val leaveMs = leave.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val stages = buildList {
            if (prefs.prepMinutes > 5) add(STAGE_PREP to leave.minusMinutes(prefs.prepMinutes.toLong()))
            add(STAGE_SOON to leave.minusMinutes(5))
            add(STAGE_LEAVE to leave)
        }
        val am = context.getSystemService(AlarmManager::class.java)
        for ((stage, time) in stages) {
            if (!time.isAfter(now)) continue
            val at = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val p = pi(context, stage, leaveMs, PendingIntent.FLAG_UPDATE_CURRENT) ?: continue
            try {
                if (ReminderScheduler.canExact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
            } catch (_: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
            }
        }
    }

    internal fun onFire(context: Context, stage: Int, leaveAt: Long) {
        val prefs = Prefs(context)
        val leave = java.time.Instant.ofEpochMilli(leaveAt).atZone(ZoneId.systemDefault()).toLocalTime()
        val clock = "%02d:%02d".format(leave.hour, leave.minute)
        val target = prefs.planMinuteOfDay.let { "%02d:%02d".format(it / 60, it % 60) }
        val route = prefs.departSummary
        val (title, text) = when (stage) {
            STAGE_PREP -> "준비를 시작하세요" to "$clock 에 나가야 $target 도착 · $route"
            STAGE_SOON -> "5분 뒤 출발이에요" to "$clock 에 나가세요 · 신발 신을 시간!"
            else -> "지금 나가세요!" to "지금 나가면 $target 도착 · 눌러서 추적 시작"
        }
        ReminderScheduler.createChannel(context)
        val open = PendingIntent.getActivity(
            context, REQ_BASE + 10,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_START_PLAN, stage == STAGE_LEAVE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, ReminderScheduler.CH_REMINDER)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (stage == STAGE_LEAVE) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
        if (stage == STAGE_LEAVE) {
            b.addAction(0, "추적 시작", open)
            val stop = PendingIntent.getBroadcast(
                context, REQ_BASE + 11, Intent(context, AlarmStopReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, "알람 끄기", stop).setDeleteIntent(stop)
        }
        if (Notifications.canPost(context)) {
            try { NotificationManagerCompat.from(context).notify(REQ_BASE + stage, b.build()) } catch (_: SecurityException) {}
        }
        if (stage == STAGE_LEAVE) {
            AlarmPlayer.arrival(context, prefs.soundEnabled)
            // 다음 회차 예약 (한 번만이면 끔)
            if (prefs.departRepeat == 0) prefs.departAlarmOn = false else schedule(context)
        } else {
            AlarmPlayer.short(context, prefs.soundEnabled)
        }
    }
}

class DepartureAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DepartureAlarm.onFire(context, intent.getIntExtra("stage", DepartureAlarm.STAGE_LEAVE), intent.getLongExtra("leaveAt", 0))
    }
}
