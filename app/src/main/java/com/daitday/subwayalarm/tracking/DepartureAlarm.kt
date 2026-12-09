package com.daitday.subwayalarm.tracking

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.daitday.subwayalarm.R
import com.daitday.subwayalarm.data.AlarmItem
import com.daitday.subwayalarm.data.BoardLog
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.ui.MainActivity
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 알람 예약·울림. 알람마다 '나갈 시각'(약속 − 여유 − 이동)을 기준으로
 *  ⏰ 기상(나갈 시각 − 아침 준비) → 준비 단계마다 '다음: ○○' → 5분 전 → 🏠 지금 나가세요
 * 를 울립니다. '지금 나가세요'를 누르면 그 알람의 경로로 바로 추적을 시작합니다.
 */
object DepartureAlarm {
    const val STAGE_PREP = 0
    const val STAGE_SOON = 1
    const val STAGE_LEAVE = 2
    const val STAGE_WAKE = 3
    /** 알림 없는 단계: 출발 알림이 꺼진 알람의 다음 회차 예약 */
    const val STAGE_RESCHEDULE = 4
    /** 준비 단계 i 시작 = STAGE_STEP_BASE + i */
    const val STAGE_STEP_BASE = 20
    private const val MAX_STEPS = 10
    const val ACTION_SNOOZE = "com.daitday.subwayalarm.SNOOZE"
    private const val EXTRA_STAGE = "stage"
    private const val EXTRA_LEAVE_AT = "leaveAt"
    const val EXTRA_ALARM_ID = "alarmId"
    const val EXTRA_START_PLAN = "startPlan"
    const val TEST_ALARM_ID = -42L
    private const val REQ_BASE = 100_000

    /** 알람·단계별 고유 요청 코드 (알림 id로도 사용) */
    private fun code(alarmId: Long, stage: Int) = REQ_BASE + Math.floorMod(alarmId, 20_000L).toInt() * 40 + stage

    private fun intentFor(context: Context) = Intent(context, DepartureAlarmReceiver::class.java)

    /**
     * 시계 앱과 같은 '알람 시계' 방식(setAlarmClock)으로 예약: 절전 모드에서도 정확한 시각에 울리고
     * 상태 표시줄에 알람 아이콘이 보여요. 권한이 없으면 대략적인 예약으로 대체.
     */
    private fun set(context: Context, code: Int, atMs: Long, intent: Intent) {
        val p = PendingIntent.getBroadcast(context, code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val am = context.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(
            context, 9200, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        try {
            if (ReminderScheduler.canExact(context)) am.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, show), p)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, p)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, p)
        }
    }

    private const val TEST_CODE = 99_999
    const val EXTRA_TEST = "test"
    const val EXTRA_SOUND = "sound"

    /** 테스트 알람: [seconds]초 뒤 실제와 똑같이 울림 */
    fun scheduleTest(context: Context, seconds: Int, sound: String, stage: Int = STAGE_WAKE) {
        set(
            context, TEST_CODE, System.currentTimeMillis() + seconds * 1000L,
            intentFor(context).putExtra(EXTRA_TEST, true).putExtra(EXTRA_SOUND, sound).putExtra(EXTRA_STAGE, stage),
        )
    }

    /** 개발자 모드: 테스트 알람이 예약돼 있으면 취소 */
    fun cancelTest(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        PendingIntent.getBroadcast(context, TEST_CODE, intentFor(context), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            ?.let { am.cancel(it); it.cancel() }
    }

    /** 예약해 둔 다음 알람 시각(시스템 알람 시계 기준) */
    fun nextSystemAlarm(context: Context): Long? =
        context.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime

    /** 예약해 둔 모든 알람 취소 */
    fun cancelAll(context: Context) {
        val prefs = Prefs(context)
        val am = context.getSystemService(AlarmManager::class.java)
        for (c in prefs.scheduledCodes) {
            PendingIntent.getBroadcast(context, c, intentFor(context), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
                ?.let { am.cancel(it); it.cancel() }
        }
        prefs.scheduledCodes = emptySet()
    }

    /** 이 알람의 다음 '나갈 시각' */
    fun nextLeave(a: AlarmItem, now: LocalDateTime = LocalDateTime.now()): LocalDateTime? {
        for (d in 0..8) {
            val date = now.toLocalDate().plusDays(d.toLong())
            if (a.days != 0 && a.days and (1 shl (date.dayOfWeek.value - 1)) == 0) continue
            val leave = date.atTime(a.targetMinute / 60, a.targetMinute % 60)
                .minusMinutes(a.bufferMin.toLong()).minusSeconds(a.offsetFor(BoardLog.isWeekend(date)).toLong())
            // 기상 알람이 아직 안 지났으면 이 회차
            val first = if (a.wakeOn) leave.minusMinutes(a.routineMin.toLong()) else leave.minusMinutes(5)
            if (first.isAfter(now) || leave.isAfter(now)) return leave
        }
        return null
    }

    /** 다음에 울릴 첫 알람 시각 (목록·저장 안내용) */
    fun nextFirstRing(a: AlarmItem, now: LocalDateTime = LocalDateTime.now()): LocalDateTime? {
        val leave = nextLeave(a, now) ?: return null
        val candidates = buildList {
            if (a.wakeOn) add(leave.minusMinutes(a.routineMin.toLong()))
            if (a.departOn) { add(leave.minusMinutes(5)); add(leave) }
        }
        return candidates.filter { it.isAfter(now) }.minOrNull()
    }

    /** 켜진 알람 전체를 다시 예약 */
    fun schedule(context: Context) {
        cancelAll(context)
        val prefs = Prefs(context)
        val routine = prefs.effectiveRoutine().take(MAX_STEPS)
        val now = LocalDateTime.now()
        val zone = ZoneId.systemDefault()
        val codes = HashSet<Int>()
        for (raw in prefs.alarms) {
            // 최근 탑승 기록을 매번 새로 반영 (어제 탄 기록이 오늘 밤 예약에 바로 반영)
            val a = AlarmItem.withLearning(context, raw)
            if (!a.enabled || !a.hasTarget || (!a.wakeOn && !a.departOn)) continue
            val leave = nextLeave(a, now) ?: continue
            val leaveMs = leave.atZone(zone).toInstant().toEpochMilli()
            val wakeAt = leave.minusMinutes(a.routineMin.toLong())
            val stages = buildList {
                if (a.wakeOn) {
                    add(STAGE_WAKE to wakeAt)
                    var t = wakeAt
                    routine.forEachIndexed { i, item ->
                        if (i > 0) add(STAGE_STEP_BASE + i to t)
                        t = t.plusMinutes(item.minutes.toLong())
                    }
                }
                if (a.departOn) {
                    add(STAGE_SOON to leave.minusMinutes(5))
                    add(STAGE_LEAVE to leave)
                } else add(STAGE_RESCHEDULE to leave)
            }
            for ((stage, time) in stages) {
                if (!time.isAfter(now)) continue
                val c = code(a.id, stage)
                set(
                    context, c, time.atZone(zone).toInstant().toEpochMilli(),
                    intentFor(context).putExtra(EXTRA_ALARM_ID, a.id).putExtra(EXTRA_STAGE, stage).putExtra(EXTRA_LEAVE_AT, leaveMs),
                )
                codes += c
            }
        }
        prefs.scheduledCodes = codes
    }

    /** 기상 알람 5분 뒤 다시 */
    fun snooze(context: Context, alarmId: Long, leaveAt: Long) {
        AlarmPlayer.stop(context)
        NotificationManagerCompat.from(context).cancel(code(alarmId, STAGE_WAKE))
        val c = code(alarmId, STAGE_WAKE)
        set(
            context, c, System.currentTimeMillis() + 5 * 60_000L,
            intentFor(context).putExtra(EXTRA_ALARM_ID, alarmId).putExtra(EXTRA_STAGE, STAGE_WAKE).putExtra(EXTRA_LEAVE_AT, leaveAt),
        )
        val prefs = Prefs(context)
        prefs.scheduledCodes = prefs.scheduledCodes + c
    }

    /** 이 회차가 끝났을 때: 한 번만 알람이면 끄고, 반복이면 다음 회차 예약 */
    private fun finishRound(context: Context, a: AlarmItem) {
        val prefs = Prefs(context)
        if (a.days == 0) prefs.alarms = prefs.alarms.map { if (it.id == a.id) it.copy(enabled = false) else it }
        schedule(context)
    }

    internal fun onFire(context: Context, alarmId: Long, stage: Int, leaveAt: Long) {
        val prefs = Prefs(context)
        if (alarmId == TEST_ALARM_ID) return
        val a = prefs.alarms.firstOrNull { it.id == alarmId }?.let { AlarmItem.withLearning(context, it) } ?: return
        if (stage == STAGE_RESCHEDULE) { finishRound(context, a); return }

        val leaveZ = Instant.ofEpochMilli(leaveAt).atZone(ZoneId.systemDefault())
        val leave = leaveZ.toLocalTime()
        val boardClock = AlarmItem.hhmm(a.boardMinuteFor(BoardLog.isWeekend(leaveZ.toLocalDate())))
        val clock = "%02d:%02d".format(leave.hour, leave.minute)
        val target = AlarmItem.hhmm(a.targetMinute)
        val routine = prefs.effectiveRoutine()
        val label = a.name.ifBlank { "약속" }
        val (title, text) = when {
            stage == STAGE_WAKE -> "⏰ 일어날 시간이에요" to buildString {
                if (a.firstRide.isNotEmpty()) append("$boardClock ${a.firstRide} 탑승 · ")
                append("$clock 집 나서기 · $target $label")
                routine.firstOrNull()?.let { append(" · 먼저 ${it.emoji} ${it.label} ${it.minutes}분") }
            }
            stage >= STAGE_STEP_BASE -> {
                val item = routine.getOrNull(stage - STAGE_STEP_BASE)
                "다음: ${item?.emoji ?: ""} ${item?.label ?: "준비"}" to "${item?.minutes ?: 0}분 · $clock 에 나가야 해요"
            }
            stage == STAGE_SOON -> "5분 뒤 출발이에요" to "$clock 에 나가세요 · 신발 신을 시간!"
            else -> "지금 나가세요!" to (if (a.firstRide.isNotEmpty()) "$boardClock ${a.firstStop}에서 ${a.firstRide} · " else "") + "$target $label · 눌러서 추적 시작"
        }
        ReminderScheduler.createChannel(context)
        val nid = code(alarmId, stage)
        val open = PendingIntent.getActivity(
            context, nid,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_START_PLAN, stage == STAGE_LEAVE)
                .putExtra(EXTRA_ALARM_ID, alarmId),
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
        val stop = PendingIntent.getBroadcast(
            context, nid + 1_000_000, Intent(context, AlarmStopReceiver::class.java).putExtra("nid", nid),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (stage == STAGE_WAKE) {
            val snooze = PendingIntent.getBroadcast(
                context, nid + 2_000_000,
                intentFor(context).setAction(ACTION_SNOOZE).putExtra(EXTRA_ALARM_ID, alarmId).putExtra(EXTRA_LEAVE_AT, leaveAt),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, "일어났어요", stop).addAction(0, "5분 뒤", snooze).setDeleteIntent(stop)
        }
        if (stage == STAGE_LEAVE) b.addAction(0, "추적 시작", open).addAction(0, "알람 끄기", stop).setDeleteIntent(stop)
        if (Notifications.canPost(context)) {
            try { NotificationManagerCompat.from(context).notify(nid, b.build()) } catch (_: SecurityException) {}
        }

        when (stage) {
            // 기상·출발: 울림 전용 서비스(전체 화면 알람, 끝까지 울림)
            STAGE_WAKE -> {
                NotificationManagerCompat.from(context).cancel(nid)
                AlarmRingService.start(context, alarmId, stage, leaveAt, title, text, a.sound)
            }
            STAGE_LEAVE -> {
                NotificationManagerCompat.from(context).cancel(nid)
                AlarmRingService.start(context, alarmId, stage, leaveAt, title, text, null)
                finishRound(context, a)
            }
            else -> AlarmPlayer.short(context, prefs.soundEnabled)
        }
    }
}

class DepartureAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(DepartureAlarm.EXTRA_ALARM_ID, -1)
        if (intent.action == DepartureAlarm.ACTION_SNOOZE) {
            DepartureAlarm.snooze(context, id, intent.getLongExtra("leaveAt", 0))
            return
        }
        if (intent.getBooleanExtra(DepartureAlarm.EXTRA_TEST, false)) {
            val stage = intent.getIntExtra("stage", DepartureAlarm.STAGE_WAKE)
            if (stage == DepartureAlarm.STAGE_LEAVE) {
                AlarmRingService.start(
                    context, DepartureAlarm.TEST_ALARM_ID, DepartureAlarm.STAGE_LEAVE, System.currentTimeMillis(),
                    "🧪 지금 나가세요! (테스트)", "출발 알람이 잘 울리고 있어요. 실제로는 첫 버스·약속 시각이 함께 나와요.", null,
                )
                return
            }
            AlarmRingService.start(
                context, DepartureAlarm.TEST_ALARM_ID, DepartureAlarm.STAGE_WAKE, System.currentTimeMillis(),
                "🔔 테스트 알람", "알람이 잘 울리고 있어요! 실제 알람도 이렇게 울려요.",
                intent.getStringExtra(DepartureAlarm.EXTRA_SOUND) ?: "builtin:wake_chime",
            )
            return
        }
        DepartureAlarm.onFire(context, id, intent.getIntExtra("stage", DepartureAlarm.STAGE_LEAVE), intent.getLongExtra("leaveAt", 0))
    }
}
