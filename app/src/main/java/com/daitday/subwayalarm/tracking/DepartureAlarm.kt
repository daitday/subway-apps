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
    const val STAGE_WAKE = 3
    /** 화면에 안 보이는 단계: 출발 알림이 꺼져 있을 때 다음 날 알람을 다시 예약 */
    const val STAGE_RESCHEDULE = 4
    /** 준비 루틴 단계 i 시작 = STAGE_STEP_BASE + i */
    const val STAGE_STEP_BASE = 20
    private const val MAX_STEPS = 10
    const val ACTION_SNOOZE = "com.daitday.subwayalarm.SNOOZE"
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
        val stages = (STAGE_PREP..STAGE_RESCHEDULE) + (STAGE_STEP_BASE until STAGE_STEP_BASE + MAX_STEPS)
        for (stage in stages) {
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
        // 기상 알람과 출발 알림은 따로 켤 수 있음
        if ((!prefs.departAlarmOn && !prefs.wakeAlarmOn) || !prefs.planByArrival) return
        val leave = nextLeave(prefs) ?: return
        val now = LocalDateTime.now()
        val leaveMs = leave.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val routine = prefs.routine.take(MAX_STEPS)
        val routineMin = routine.sumOf { it.minutes }
        val wakeAt = leave.minusMinutes(routineMin.toLong())
        val stages = buildList {
            if (prefs.wakeAlarmOn) {
                // 기상 알람 + 준비 단계마다 '다음: ○○'
                add(STAGE_WAKE to wakeAt)
                var t = wakeAt
                routine.forEachIndexed { i, item ->
                    if (i > 0) add(STAGE_STEP_BASE + i to t)
                    t = t.plusMinutes(item.minutes.toLong())
                }
            } else if (routineMin > 0 && prefs.departAlarmOn) {
                add(STAGE_PREP to wakeAt)   // 준비 시작 (부드러운 알림)
            }
            if (prefs.departAlarmOn) {
                add(STAGE_SOON to leave.minusMinutes(5))
                add(STAGE_LEAVE to leave)
            } else {
                add(STAGE_RESCHEDULE to leave)   // 다음 회차 예약용 (알림 없음)
            }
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

    /** 기상 알람 5분 뒤 다시 */
    fun snooze(context: Context, leaveAt: Long) {
        AlarmPlayer.stop(context)
        NotificationManagerCompat.from(context).cancel(REQ_BASE + STAGE_WAKE)
        val at = System.currentTimeMillis() + 5 * 60_000L
        val p = pi(context, STAGE_WAKE, leaveAt, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        val am = context.getSystemService(AlarmManager::class.java)
        try {
            if (ReminderScheduler.canExact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p)
        }
    }

    internal fun onFire(context: Context, stage: Int, leaveAt: Long) {
        val prefs = Prefs(context)
        if (stage == STAGE_RESCHEDULE) {
            if (prefs.departRepeat == 0) { prefs.wakeAlarmOn = false; prefs.departAlarmOn = false } else schedule(context)
            return
        }
        val leave = java.time.Instant.ofEpochMilli(leaveAt).atZone(ZoneId.systemDefault()).toLocalTime()
        val clock = "%02d:%02d".format(leave.hour, leave.minute)
        val target = prefs.planMinuteOfDay.let { "%02d:%02d".format(it / 60, it % 60) }
        val route = prefs.departSummary
        val routine = prefs.routine
        val (title, text) = when {
            stage == STAGE_WAKE -> "⏰ 일어날 시간이에요" to buildString {
                append("$clock 출발 · $target 도착")
                routine.firstOrNull()?.let { append(" · 먼저 ${it.emoji} ${it.label} ${it.minutes}분") }
            }
            stage >= STAGE_STEP_BASE -> {
                val item = routine.getOrNull(stage - STAGE_STEP_BASE)
                "다음: ${item?.emoji ?: ""} ${item?.label ?: "준비"}" to "${item?.minutes ?: 0}분 · $clock 에 나가야 해요"
            }
            stage == STAGE_PREP -> "준비를 시작하세요" to "$clock 에 나가야 $target 도착 · $route"
            stage == STAGE_SOON -> "5분 뒤 출발이에요" to "$clock 에 나가세요 · 신발 신을 시간!"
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
            .setCategory(if (stage == STAGE_LEAVE || stage == STAGE_WAKE) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
        if (stage == STAGE_WAKE) {
            val stop = PendingIntent.getBroadcast(
                context, REQ_BASE + 12, Intent(context, AlarmStopReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val snooze = PendingIntent.getBroadcast(
                context, REQ_BASE + 13,
                Intent(context, DepartureAlarmReceiver::class.java).setAction(ACTION_SNOOZE).putExtra(EXTRA_LEAVE_AT, leaveAt),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, "일어났어요", stop).addAction(0, "5분 뒤", snooze).setDeleteIntent(stop)
        }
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
        if (stage == STAGE_WAKE) {
            AlarmPlayer.wake(context)
            return
        }
        if (stage == STAGE_LEAVE) {
            AlarmPlayer.arrival(context, prefs.soundEnabled)
            // 다음 회차 예약 (한 번만이면 끔)
            if (prefs.departRepeat == 0) { prefs.departAlarmOn = false; prefs.wakeAlarmOn = false } else schedule(context)
        } else {
            AlarmPlayer.short(context, prefs.soundEnabled)
        }
    }
}

class DepartureAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DepartureAlarm.ACTION_SNOOZE) {
            DepartureAlarm.snooze(context, intent.getLongExtra("leaveAt", 0))
            return
        }
        DepartureAlarm.onFire(context, intent.getIntExtra("stage", DepartureAlarm.STAGE_LEAVE), intent.getLongExtra("leaveAt", 0))
    }
}
