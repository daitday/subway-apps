package com.daitday.subwayalarm.tracking

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.Handler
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
 * 알람 예약·울림. 알람마다 '나서야 할 시각'(약속 − 여유 − 이동)을 기준으로
 *  ⏰ 기상(나서야 할 시각 − 아침 준비) → 준비 단계마다 '다음: ○○' → 5분 전 → 🚪 지금 나서세요
 * 를 울립니다. '지금 나서세요'를 누르면 그 알람의 경로로 바로 추적을 시작합니다.
 */
object DepartureAlarm {
    const val STAGE_PREP = 0
    const val STAGE_SOON = 1
    const val STAGE_LEAVE = 2
    const val STAGE_WAKE = 3
    /** 알림 없는 단계: 출발 알림이 꺼진 알람의 다음 회차 예약 */
    const val STAGE_RESCHEDULE = 4
    /** 날씨 확인 (출발 날 새벽: 기상 예정 시각보다 일찍) */
    const val STAGE_WEATHER = 5
    /** 날씨 확인 (전날 밤 9시: 새벽에 인터넷이 안 될 때를 대비) */
    const val STAGE_WEATHER_EVE = 6
    /** 준비 단계 i 시작 = STAGE_STEP_BASE + i */
    const val STAGE_STEP_BASE = 20
    /** 🛏 하차 알람 (내릴 곳 도착: 끌 때까지 울림) */
    const val STAGE_ALIGHT = 9
    private const val MAX_STEPS = 10
    const val ACTION_SNOOZE = "com.daitday.subwayalarm.SNOOZE"
    const val ACTION_WOKE = "com.daitday.subwayalarm.WOKE"
    /** 몇 번째 다시 알림인지 */
    const val EXTRA_SNOOZE = "snooze"
    const val SNOOZE_MIN = 5
    private const val EXTRA_STAGE = "stage"
    private const val EXTRA_LEAVE_AT = "leaveAt"
    const val EXTRA_ALARM_ID = "alarmId"
    const val EXTRA_START_PLAN = "startPlan"
    const val TEST_ALARM_ID = -42L
    private const val REQ_BASE = 100_000

    fun stageName(stage: Int) = when {
        stage == STAGE_WAKE -> "기상"
        stage == STAGE_LEAVE -> "나서기"
        stage == STAGE_SOON -> "5분전"
        stage == STAGE_PREP -> "준비"
        stage == STAGE_RESCHEDULE -> "다음회차예약"
        stage == STAGE_WEATHER -> "날씨확인"
        stage == STAGE_WEATHER_EVE -> "전날날씨"
        stage == STAGE_ALIGHT -> "하차"
        stage >= STAGE_STEP_BASE -> "준비${stage - STAGE_STEP_BASE + 1}"
        else -> "?$stage"
    }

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

    /** 이 알람의 다음 '나서야 할 시각' */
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

    /** 기준 기상 시각에서 학습으로 당길 수 있는 최대 분 */
    const val WAKE_PULL = 10

    /** 그날만 쓰는 기상 시각 (사용자가 [그 시각에 깨워 주세요]를 누른 날) */
    private fun wakeOverride(context: Context, a: AlarmItem, date: java.time.LocalDate): LocalDateTime? {
        val raw = context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).getString("wakeOv_${a.id}", null) ?: return null
        val (d, m) = raw.split(",").mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 }?.let { it[0] to it[1].toInt() } ?: return null
        return if (d == date.toEpochDay()) date.atTime(m / 60, m % 60) else null
    }

    /** 기준보다 10분 넘게 일찍 깨워야 할 때: 혼자 바꾸지 않고 그날 한 번 물어봄 */
    private fun askEarlier(context: Context, a: AlarmItem, needed: LocalDateTime, anchor: LocalDateTime, why: String) {
        val sp = context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)
        val key = "wakeAsk_${a.id}_${anchor.toLocalDate().toEpochDay()}_${needed.toLocalTime()}"
        if (sp.getBoolean(key, false)) return
        sp.edit().putBoolean(key, true).apply()
        val hmN = "%02d:%02d".format(needed.hour, needed.minute)
        val hmA = "%02d:%02d".format(anchor.hour, anchor.minute)
        com.daitday.subwayalarm.data.AppLog.i(context, "알람", "기준 기상 $hmA 보다 일찍 필요: $hmN · ${why.ifBlank { "준비·이동 시간" }} → 물어봄")
        if (!Notifications.canPost(context)) return
        val yes = PendingIntent.getBroadcast(
            context, (a.id % 100000).toInt() + 7700,
            Intent(context, WakeOverrideReceiver::class.java)
                .putExtra("id", a.id).putExtra("day", anchor.toLocalDate().toEpochDay()).putExtra("min", needed.hour * 60 + needed.minute),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = androidx.core.app.NotificationCompat.Builder(context, Notifications.CH_ALERT)
            .setSmallIcon(com.daitday.subwayalarm.R.drawable.ic_stat_train)
            .setContentTitle("⏰ ${dayWordOf(anchor.toLocalDate())}은 $hmN 에 일어나야 여유 있게 도착해요")
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(
                "평소 기준은 $hmA 이에요. 이유: ${why.ifBlank { "준비·이동 시간" }}. 그대로 두면 ${"%02d:%02d".format(anchor.minusMinutes(WAKE_PULL.toLong()).hour, anchor.minusMinutes(WAKE_PULL.toLong()).minute)}에 깨우고 아침 준비를 줄여서 안내해요.",
            ))
            .setAutoCancel(true)
            .addAction(0, "$hmN 에 깨워 주세요", yes)
            .build()
        try { androidx.core.app.NotificationManagerCompat.from(context).notify((a.id % 100000).toInt() + 7700, n) } catch (_: SecurityException) {}
    }

    private fun dayWordOf(d: java.time.LocalDate) = when (d) {
        java.time.LocalDate.now() -> "오늘"; java.time.LocalDate.now().plusDays(1) -> "내일"; else -> "${d.monthValue}/${d.dayOfMonth}"
    }

    internal fun setWakeOverride(context: Context, id: Long, day: Long, min: Int) {
        context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).edit().putString("wakeOv_$id", "$day,$min").apply()
        com.daitday.subwayalarm.data.AppLog.i(context, "알람", "그날만 기상 ${"%02d:%02d".format(min / 60, min % 60)} (사용자 승인)")
        androidx.core.app.NotificationManagerCompat.from(context).cancel((id % 100000).toInt() + 7700)
        schedule(context)
    }

    /** 실제로 예약해 둔 다음 울림 (시각, 단계). 지났거나 없으면 null */
    fun scheduledNext(context: Context, a: AlarmItem, now: LocalDateTime = LocalDateTime.now()): Pair<LocalDateTime, Int>? {
        val raw = context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).getString("nextRing_${a.id}", null) ?: return null
        val (ms, st) = raw.split(",").let { (it.getOrNull(0)?.toLongOrNull() ?: return null) to (it.getOrNull(1)?.toIntOrNull() ?: return null) }
        val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime()
        return if (t.isAfter(now)) t to st else null
    }

    /** 학습한 준비시간이 직접 정한 것보다 15분 넘게 길면 일주일에 한 번 알려 줌 */
    private fun maybeAskPrep(context: Context, a: AlarmItem, base: Int, learned: Int?) {
        if (learned == null || base <= 0 || learned - base <= Prefs.PREP_LEARN_MAX) return
        val sp = context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - sp.getLong("prepAsk_${a.id}", 0) < 7 * 24 * 3600_000L) return
        sp.edit().putLong("prepAsk_${a.id}", now).apply()
        com.daitday.subwayalarm.data.AppLog.i(context, "알람", "준비시간 확인 요청: 설정 ${base}분 · 실제 기록 ${learned}분")
        Notifications.schedule(
            context, "🧴 아침 준비가 실제로는 ${learned}분 걸려요",
            "정해 둔 준비는 ${base}분이에요. 알람은 +${Prefs.PREP_LEARN_MAX}분까지만 반영해요. 실제에 맞추려면 ☰ → 알람 → 아침 준비에서 항목 시간을 바꿔 주세요",
        )
    }

    /** 다음에 울릴 첫 알람 시각 (목록·저장 안내용) */
    fun nextFirstRing(a: AlarmItem, now: LocalDateTime = LocalDateTime.now(), context: Context? = null): LocalDateTime? {
        context?.let { c -> scheduledNext(c, a, now)?.let { return it.first } }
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
        val now = LocalDateTime.now()
        val zone = ZoneId.systemDefault()
        val codes = HashSet<Int>()
        for (raw in prefs.alarms) {
            // 최근 탑승 기록을 매번 새로 반영 (어제 탄 기록이 오늘 밤 예약에 바로 반영)
            val a = AlarmItem.withLearning(context, raw)
            if (!a.enabled || !a.hasTarget || (!a.wakeOn && !a.departOn)) continue
            // 🚪 출발 습관만큼 알람이 먼저 울리니, 회차도 그만큼 앞당겨 판단 (먼저 울린 나서기 알람 뒤 같은 회차를 다시 잡지 않게)
            // 🏢 퇴근형(나설 수 있는 시각이 정해진 경로)은 그 시각 전에 나서라고 하지 않으니 알람을 당기지 않음
            val habit = if (a.readyMinute >= 0 && readyNear(a, nextLeave(a, now))) 0 else a.favoriteId?.let { com.daitday.subwayalarm.data.Habit.shiftMin(context, it) } ?: 0
            val baseLeave = nextLeave(a, now.plusMinutes(habit.toLong())) ?: continue
            // 🤖 AI 예측: 이 경로·요일·날씨라면 평소보다 몇 분 일찍 나서야 하는지 (기록 3번부터)
            // + 🤖 요일별 보정(예: 월요일은 버스가 5분 더 걸림)
            // ⛔ 당기는 건 합쳐서 최대 30분 (조건·예측·보정·출발 습관이 서로 겹쳐 새벽 6시 알람이 되던 문제)
            val d0 = baseLeave.toLocalDate()
            val pr = predictFor(context, prefs, a, d0)
            val cal = a.favoriteId?.let { com.daitday.subwayalarm.data.Calibrator.extraMinFor(context, it, d0.dayOfWeek.value) } ?: 0
            val gd = a.favoriteId?.let { com.daitday.subwayalarm.data.Guard.extraMin(context, it, d0, weatherKindFor(prefs, it, d0)) } ?: 0
            // 🤖 예측은 구간 보정으로 이미 설명되는 지연을 빼고 남는 만큼만 (같은 지하철 지연을 두 번 세지 않게)
            val prRest = (pr - cal).coerceAtLeast(0)
            // 🧴 준비시간 학습으로 늘어난 분 (직접 정한 준비 대비, 최대 +15분)
            val prepItems = a.prep ?: a.favoriteId?.let { id -> prefs.favorites().firstOrNull { it.id == id } }?.let { prefs.routePrepOf(it) } ?: prefs.currentPlanPrep()
            val prepBase = prefs.basePrepMinutes(prepItems)
            val prepLearned = prepFor(prefs, a).sumOf { it.minutes }
            // ⛔ 학습으로 당기는 건 모두 합쳐 최대 30분: 준비 학습 → 조건·예측·보정 → 출발 습관 순으로 채움
            var budget = MAX_EARLY
            val prepX = (prepLearned - prepBase).coerceIn(0, budget); budget -= prepX
            val early = (prRest + cal + gd).coerceAtMost(budget); budget -= early
            val habitUsed = habit.coerceAtMost(budget)
            val totalEarly = early + habitUsed + prepX
            val why = listOfNotNull(
                gd.takeIf { it > 0 }?.let { "🛡 조건 ${it}분" }, prRest.takeIf { it > 0 }?.let { "🤖 예측 ${it}분" },
                cal.takeIf { it > 0 }?.let { "🤖 구간 보정 ${it}분" }, habitUsed.takeIf { it > 0 }?.let { "🚪 출발 습관 ${it}분" },
                prepX.takeIf { it > 0 }?.let { "🧴 준비 학습 +${it}분" },
            ).joinToString(" · ") + (if (prRest + cal + gd + habit + (prepLearned - prepBase).coerceAtLeast(0) > MAX_EARLY) " (합쳐 최대 ${MAX_EARLY}분까지만)" else "")
            maybeAskPrep(context, a, prepBase, prefs.learnedPrepMinutes())
            context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).edit()
                .putString("wakeWhy_${a.id}", if (totalEarly >= 10) "평소보다 ${totalEarly}분 일찍: $why" else "").apply()
            val leave0 = baseLeave.minusMinutes(early.toLong())
            // 🏢 퇴근형: AI 예측·보정·🛡 조건이 더 일찍 나서라고 해도 퇴근 시각(나설 수 있는 시각) 전으로는 당기지 않음
            //   (예: 퇴근 18:30인데 18:28에 '지금 나서세요'가 울리던 문제) → 대신 도착이 그만큼 늦어짐
            // 나서야 할 시각 뒤 3시간 안의 값만 반영 (아침 경로에 남은 퇴근 시각 같은 엉뚱한 값은 무시)
            val readyAt = if (a.readyMinute >= 0) listOf(-1L, 0L, 1L)
                .map { leave0.toLocalDate().plusDays(it).atTime(a.readyMinute / 60, a.readyMinute % 60) }
                .firstOrNull { !it.isBefore(leave0) && !it.isAfter(leave0.plusHours(3)) } else null
            val leave = if (readyAt != null && leave0.isBefore(readyAt)) readyAt else leave0
            val leaveMs = leave.atZone(zone).toInstant().toEpochMilli()
            // 이 알람의 준비 항목(씻기·식사…) + 그날 비·눈이면 날씨 항목만큼 더 일찍
            // 준비 항목: 학습값을 예산(prepX)만큼만 반영해 비례 조정
            val routine = prepItems.filterNot { it.isWeather }.let { base ->
                val tot = base.sumOf { it.minutes }
                if (tot <= 0) base else base.map { it.copy(minutes = Math.round(it.minutes * (tot + prepX).toDouble() / tot).toInt().coerceAtLeast(1)) }
            }.take(MAX_STEPS)
            val weatherExtra = Weather.extraFor(context, a, leave.toLocalDate())
            val wakeAt = leave.minusMinutes((routine.sumOf { it.minutes } + weatherExtra).toLong())
            // ⏰ 기준 기상 시각: 사용자가 정한 시각이 기준. 학습은 최대 10분만 당기고, 그보다 일찍 필요하면 물어봄
            val anchored = a.wakeAnchor >= 0
            val wakeFinal = if (!anchored) wakeAt else {
                val needed = wakeAt.minusMinutes(habitUsed.toLong())
                val anchorAt = leave.toLocalDate().atTime(a.wakeAnchor / 60, a.wakeAnchor % 60).let { if (it.isAfter(leave)) it.minusDays(1) else it }
                val ov = wakeOverride(context, a, anchorAt.toLocalDate())
                when {
                    ov != null -> ov
                    !needed.isBefore(anchorAt) -> anchorAt
                    !needed.isBefore(anchorAt.minusMinutes(WAKE_PULL.toLong())) -> needed
                    else -> { askEarlier(context, a, needed, anchorAt, why); anchorAt.minusMinutes(WAKE_PULL.toLong()) }
                }
            }
            val stages = buildList {
                if (a.wakeOn) {
                    add(STAGE_WAKE to wakeFinal)
                    // 준비 단계: 시간이 남으면 나서기에 맞춰 뒤로, 모자라면 비례해서 줄임 (🧴 코치가 순서를 줄여 안내)
                    val total = routine.sumOf { it.minutes }
                    val avail = java.time.Duration.between(wakeFinal, leave).toMinutes().toInt() - weatherExtra
                    val k = if (total > 0 && avail < total) avail.coerceAtLeast(0).toDouble() / total else 1.0
                    var t = if (k < 1.0) wakeFinal else leave.minusMinutes((total + weatherExtra).toLong()).let { if (it.isBefore(wakeFinal)) wakeFinal else it }
                    routine.forEachIndexed { i, item ->
                        if (i > 0) add(STAGE_STEP_BASE + i to t)
                        t = t.plusMinutes(Math.round(item.minutes * k))
                    }
                    // 날씨 확인: 기상(날씨로 최대한 당겨진 경우)보다 1시간 반 일찍, 그리고 전날 밤 9시
                    if (a.hasWeather) {
                        val earliest = leave.minusMinutes((routine.sumOf { it.minutes } + maxOf(a.rainMin, a.snowMin)).toLong())
                        add(STAGE_WEATHER to earliest.minusMinutes(90))
                        add(STAGE_WEATHER_EVE to leave.toLocalDate().minusDays(1).atTime(21, 0))
                    }
                }
                if (a.departOn) {
                    add(STAGE_SOON to leave.minusMinutes(5))
                    add(STAGE_LEAVE to leave)
                } else add(STAGE_RESCHEDULE to leave)
            }
            // 🚪 출발 습관: 평소 늦게 나서는 만큼 기상·준비·5분 전·나서기 알람을 먼저 (나설 시각 자체는 그대로)
            val stagesShifted = if (habitUsed <= 0) stages else stages.map { (st, t) ->
                // 기준 기상 시각이 있으면 기상·준비는 이미 위에서 정했으니 출발 알림만 먼저
                if (st == STAGE_RESCHEDULE || st == STAGE_WEATHER_EVE || (anchored && (st == STAGE_WAKE || st >= STAGE_STEP_BASE))) st to t
                else st to t.minusMinutes(habitUsed.toLong())
            }
            // 화면에 보여 줄 '다음 울림' = 실제로 예약한 첫 알람 (계산식으로 다시 추정하지 않음)
            stagesShifted.filter { it.second.isAfter(now) && it.first != STAGE_RESCHEDULE && it.first != STAGE_WEATHER && it.first != STAGE_WEATHER_EVE }
                .minByOrNull { it.second }?.let { (st, t) ->
                    context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).edit()
                        .putString("nextRing_${a.id}", "${t.atZone(zone).toInstant().toEpochMilli()},$st").apply()
                }
            com.daitday.subwayalarm.data.AppLog.i(
                context, "알람", "예약 '${a.name.ifBlank { "알람" }}'(id=${a.id}): 나서기 ${leave.toLocalDate()} ${leave.toLocalTime().withNano(0)}" +
                    " (기본 ${baseLeave.toLocalTime().withNano(0)}${if (habitUsed > 0) ", 출발 습관 알람 ${habitUsed}분 먼저" else ""}${if (totalEarly > 0) " · 당김 $why" else ""}) · " +
                    stagesShifted.filter { it.second.isAfter(now) }.joinToString(", ") { "${stageName(it.first)} ${it.second.toLocalTime().withNano(0)}" },
            )
            for ((stage, time) in stagesShifted) {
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
    /**
     * 다시 알림(스누즈) — 알람답게: 끄기·밀어서 닫기·시간 초과 모두 여기로.
     *  1. 소리를 바로 멈춤
     *  2. 비서처럼 지금 상황을 설명 (화면 알림 + 음성): '알겠어요, 5분 뒤 다시 깨울게요. 그때 일어나면 식사는 10분만…'
     *  3. 알람에서 정한 간격 뒤 같은 벨로 다시 울림 (정한 횟수까지, 나서야 할 시각 전까지만)
     * [count] = 지금까지 다시 알린 횟수, [auto] = 아무도 안 꺼서 시간이 다 된 경우
     */
    fun snooze(context: Context, alarmId: Long, leaveAt: Long, count: Int = 0, auto: Boolean = false) {
        com.daitday.subwayalarm.data.AppLog.i(context, "알람", "다시 알림 요청: id=$alarmId ${count}번째 자동=$auto")
        val prefs = Prefs(context)
        val a = prefs.alarms.firstOrNull { it.id == alarmId }
        val minutes = a?.snoozeMin ?: SNOOZE_MIN
        val max = if (alarmId == TEST_ALARM_ID) 1 else a?.snoozeMax ?: 3
        AlarmPlayer.stop(context)
        AlarmRingService.stop(context)
        val nid = code(alarmId, STAGE_WAKE)
        NotificationManagerCompat.from(context).cancel(nid)

        val nextAt = System.currentTimeMillis() + minutes * 60_000L
        val repeat = count < max && (leaveAt <= 0 || nextAt < leaveAt)
        if (repeat) {
            set(
                context, nid, nextAt,
                intentFor(context).putExtra(EXTRA_ALARM_ID, alarmId).putExtra(EXTRA_STAGE, STAGE_WAKE).putExtra(EXTRA_LEAVE_AT, leaveAt)
                    .putExtra(EXTRA_SNOOZE, count + 1)
                    .apply { if (alarmId == TEST_ALARM_ID) putExtra(EXTRA_TEST, true).putExtra(EXTRA_SOUND, prefs.wakeSound) },
            )
            prefs.scheduledCodes = prefs.scheduledCodes + nid
        }

        // 비서 설명: 지금 일어나면 / 다시 울릴 때 일어나면 계획이 어떻게 되는지
        val nowCase = Oversleep.forAlarm(context, alarmId, leaveAt, 0)
        val laterCase = Oversleep.forAlarm(context, alarmId, leaveAt, minutes)
        val nextClock = java.time.Instant.ofEpochMilli(nextAt).atZone(ZoneId.systemDefault()).toLocalTime().let { "%02d:%02d".format(it.hour, it.minute) }
        val leaveClock = if (leaveAt > 0) java.time.Instant.ofEpochMilli(leaveAt).atZone(ZoneId.systemDefault()).toLocalTime().let { "%02d:%02d".format(it.hour, it.minute) } else null
        val left = if (repeat) max - count - 1 else 0
        val title = when {
            repeat -> "😴 $nextClock 에 다시 깨울게요" + if (left > 0) " (남은 다시 알림 ${left}번)" else " (마지막)"
            else -> "⏰ 이제 일어나야 해요"
        }
        val text = buildString {
            if (auto) append("알람을 ${a?.ringMin ?: 3}분 울렸는데 응답이 없어서 멈췄어요. ")
            if (repeat) {
                append(laterCase?.let { if (it.ok) "그때 일어나도 계획대로 준비할 수 있어요." else "그때 일어나면 ${it.text}." } ?: "")
                nowCase?.takeIf { !it.ok || laterCase?.ok == false }?.let { append(" 지금 일어나면: ${if (it.ok) "계획대로 준비할 수 있어요" else it.text}.") }
            } else {
                append(if (count >= max) "다시 알림을 다 썼어요. " else "")
                append(nowCase?.let { if (it.ok) "지금 일어나면 계획대로 준비할 수 있어요." else "지금 일어나도 ${it.text}." } ?: "")
            }
            leaveClock?.let { append(" 🚪 $it 까지 나서야 해요.") }
        }
        val speech = buildString {
            if (repeat) {
                append("알겠어요. ${minutes}분 뒤에 다시 깨울게요. ")
                laterCase?.let { append(if (it.ok) "그때 일어나도 계획대로 준비할 수 있어요." else it.speech.replaceFirst("지금 일어나지 않으면", "그때 일어나면")) }
            } else {
                append("이제 일어나야 해요. ")
                nowCase?.let { append(if (it.ok) "지금 일어나면 계획대로 준비할 수 있어요." else it.speech.replaceFirst("지금 일어나지 않으면", "지금 일어나도")) }
            }
        }
        secretaryNotice(context, alarmId, nid, title, text, repeat)
        if (prefs.voiceGuide) Voice.speak(context, speech, alarm = true)
        // 더 미룰 수 없으면 마지막으로 한 번 더 울림
        if (repeat) com.daitday.subwayalarm.data.AppLog.i(context, "알람", "다시 울림 예약 $nextClock")
        // 응답이 없어서 멈춘 경우에만 마지막으로 한 번 더 (사용자가 직접 누른 건 존중)
        if (auto && !repeat && a != null && alarmId != TEST_ALARM_ID && count < max + 1 && leaveAt > System.currentTimeMillis() + 60_000L) {
            set(
                context, nid, System.currentTimeMillis() + 20_000L,
                intentFor(context).putExtra(EXTRA_ALARM_ID, alarmId).putExtra(EXTRA_STAGE, STAGE_WAKE).putExtra(EXTRA_LEAVE_AT, leaveAt)
                    .putExtra(EXTRA_SNOOZE, max + 1),
            )
            prefs.scheduledCodes = prefs.scheduledCodes + nid
        }
    }

    /** 비서 알림: 지금 상황 설명 + [☀️ 일어났어요](다시 알림 취소) */
    private fun secretaryNotice(context: Context, alarmId: Long, nid: Int, title: String, text: String, pending: Boolean) {
        ReminderScheduler.createChannel(context)
        val woke = PendingIntent.getBroadcast(
            context, nid + 3_000_000,
            intentFor(context).setAction(ACTION_WOKE).putExtra(EXTRA_ALARM_ID, alarmId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, ReminderScheduler.CH_REMINDER)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOnlyAlertOnce(true)
            .addAction(0, "☀️ 일어났어요 (그만 울리기)", woke)
            // 밀어서 지우면 다시 울리지 않음 (모든 알람 공통: 지우면 끝)
            .setDeleteIntent(woke)
        if (pending) b.setOngoing(false)
        if (Notifications.canPost(context)) {
            try { NotificationManagerCompat.from(context).notify(nid, b.build()) } catch (_: SecurityException) {}
        }
    }

    /** [☀️ 일어났어요] (다시 알림 대기 중): 예약된 다시 알림 취소 + 일어난 시각 기록 */
    fun woke(context: Context, alarmId: Long) {
        com.daitday.subwayalarm.data.AppLog.i(context, "알람", "일어났어요/지움: id=$alarmId → 예약된 다시 알림 취소")
        val nid = code(alarmId, STAGE_WAKE)
        PendingIntent.getBroadcast(context, nid, intentFor(context), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            ?.let { context.getSystemService(AlarmManager::class.java).cancel(it); it.cancel() }
        AlarmPlayer.stop(context)
        AlarmRingService.stop(context)
        NotificationManagerCompat.from(context).cancel(nid)
        if (alarmId != TEST_ALARM_ID) {
            Prefs(context).recordWake()
            Prefs(context).alarms.firstOrNull { it.id == alarmId }?.favoriteId?.let { com.daitday.subwayalarm.data.Habit.noteWoke(context, it, System.currentTimeMillis()) }
            // 🧴 아침 준비 코치 시작 (나설 때까지 항목마다 안내)
            val prefs = Prefs(context)
            val leaveAt = context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).getLong("coachLeave_$alarmId", 0L)
            prefs.alarms.firstOrNull { it.id == alarmId }?.let { a ->
                if (leaveAt > System.currentTimeMillis()) MorningCoach.start(context, alarmId, leaveAt, prepFor(prefs, a))
            }
        }
    }

    /** 이 회차가 끝났을 때: 한 번만 알람이면 끄고, 반복이면 다음 회차 예약 */
    private fun finishRound(context: Context, a: AlarmItem) {
        val prefs = Prefs(context)
        if (a.days == 0) prefs.alarms = prefs.alarms.map { if (it.id == a.id) it.copy(enabled = false) else it }
        schedule(context)
    }

    /** 그 날짜의 날씨 확인 결과 종류 ("" / rain / snow): 같은 경로 알람의 날씨 확인 결과에서 */
    fun weatherKindFor(prefs: Prefs, favId: Long, date: java.time.LocalDate): String =
        prefs.alarms.filter { it.favoriteId == favId }.mapNotNull { prefs.weatherFor(it.id) }
            .firstOrNull { it.day == date.toEpochDay() }?.kind.orEmpty()

    /** 나설 수 있는 시각이 이 회차의 나서기 직후(3시간 안)에 있는지 = 퇴근형으로 볼지 */
    fun readyNear(a: AlarmItem, leave: java.time.LocalDateTime?): Boolean {
        if (a.readyMinute < 0 || leave == null) return false
        return listOf(-1L, 0L, 1L).map { leave.toLocalDate().plusDays(it).atTime(a.readyMinute / 60, a.readyMinute % 60) }
            .any { !it.isBefore(leave.minusMinutes(30)) && !it.isAfter(leave.plusHours(3)) }
    }

    /** 🤖 그날 앞당길 분 = 지각 예측 + 그 요일 구간 보정 (계획보다 더 걸리는 분) */
    /** 나서는 시각을 당기는 최대 분 (조건+예측+보정+출발 습관 합계) */
    const val MAX_EARLY = 30

    fun earlyFor(context: Context, prefs: Prefs, a: AlarmItem, date: java.time.LocalDate): Int =
        predictFor(context, prefs, a, date) +
            (a.favoriteId?.let { com.daitday.subwayalarm.data.Calibrator.extraMinFor(context, it, date.dayOfWeek.value) } ?: 0) +
            // 🛡 지각 방지 조건 (늦었던 날 AI가 붙인 변수)
            (a.favoriteId?.let { com.daitday.subwayalarm.data.Guard.extraMin(context, it, date, weatherKindFor(prefs, it, date)) } ?: 0)

    /** 🤖 그날 앞당길 분 (예측을 껐거나 기록이 부족하면 0) */
    fun predictFor(context: Context, prefs: Prefs, a: AlarmItem, date: java.time.LocalDate): Int {
        val fav = a.favoriteId ?: return 0
        if (!com.daitday.subwayalarm.data.Predictor.enabled(context)) return 0
        return com.daitday.subwayalarm.data.Predictor.predict(context, fav, date, weatherKindFor(prefs, fav, date))?.minutes ?: 0
    }

    /** 알람의 평소 준비 항목 (날씨 항목 빼고, 아침 기록 비율 적용) */
    fun prepFor(prefs: Prefs, a: AlarmItem): List<com.daitday.subwayalarm.data.RoutineItem> = prefs.effectivePrep(
        a.prep ?: a.favoriteId?.let { id -> prefs.favorites().firstOrNull { it.id == id } }?.let { prefs.routePrepOf(it) } ?: prefs.currentPlanPrep()
    )

    internal fun onFire(context: Context, alarmId: Long, stage: Int, leaveAt: Long, snoozeCount: Int = 0) {
        val prefs = Prefs(context)
        if (alarmId == TEST_ALARM_ID) return
        val a = prefs.alarms.firstOrNull { it.id == alarmId }?.let { AlarmItem.withLearning(context, it) } ?: return
        if (stage == STAGE_RESCHEDULE) { finishRound(context, a); return }
        // 🧴 아침 코치가 실제 진행에 맞춰 안내 중이면 시각표대로의 준비 단계 알림은 생략
        if (stage >= STAGE_STEP_BASE && MorningCoach.active(context)) return

        val leaveZ = Instant.ofEpochMilli(leaveAt).atZone(ZoneId.systemDefault())
        val leave = leaveZ.toLocalTime()
        val boardClock = AlarmItem.hhmm(a.boardMinuteFor(BoardLog.isWeekend(leaveZ.toLocalDate())))
        val clock = "%02d:%02d".format(leave.hour, leave.minute)
        val target = AlarmItem.hhmm(a.targetMinute)
        val goal = AlarmItem.hhmm(Math.floorMod(a.targetMinute - a.bufferMin, 24 * 60))
        // 나설 수 있는 시각(퇴근 등) 때문에 계획보다 늦게 나서는 날: 도착 예상과 약속까지 남는 분
        val lateBy = a.lateByReady(BoardLog.isWeekend(leaveZ.toLocalDate()))
        val lateNote = if (lateBy > 0) {
            val eta = Math.floorMod(a.targetMinute - a.bufferMin + lateBy, 24 * 60)
            val spare = a.bufferMin - lateBy
            " · 계획보다 ${lateBy}분 늦은 출발 → ${AlarmItem.hhmm(eta)} 도착 예상 (" + (if (spare >= 0) "약속 ${spare}분 전" else "약속에 ${-spare}분 늦음") + ")"
        } else ""
        val routine = prepFor(prefs, a)
        val label = a.name.ifBlank { "약속" }
        val weather = prefs.weatherFor(a.id)?.takeIf { it.day == leaveZ.toLocalDate().toEpochDay() && it.extraMin > 0 }
        val ai = a.favoriteId?.takeIf { com.daitday.subwayalarm.data.Predictor.enabled(context) }?.let { f ->
            com.daitday.subwayalarm.data.Predictor.predict(context, f, leaveZ.toLocalDate(), weatherKindFor(prefs, f, leaveZ.toLocalDate()))
        }?.takeIf { it.minutes > 0 }
        val aiNote = ai?.let { "🤖 오늘은 ${it.minutes}분 일찍 (${it.reasons.drop(1).ifEmpty { it.reasons }.joinToString(" · ")}) · " } ?: ""
        // 🚪 출발 습관만큼 먼저 울린 경우: 실제 나설 시각까지 남은 분
        val minsLeft = ((leaveAt - System.currentTimeMillis() + 30_000) / 60_000).toInt().coerceAtLeast(0)
        val habit = a.favoriteId?.let { com.daitday.subwayalarm.data.Habit.shiftMin(context, it) } ?: 0
        val habitNote = if (habit > 0) " · 평소 ${habit}분 늦게 나서서 미리 알려드려요" else ""
        // 🧴 아침 코치가 '나설 시각'을 알 수 있게 (일어났어요를 누르면 시작)
        if (stage == STAGE_WAKE) context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).edit().putLong("coachLeave_$alarmId", leaveAt).apply()
        if (stage == STAGE_WAKE && snoozeCount == 0) a.favoriteId?.let { com.daitday.subwayalarm.data.Habit.noteWakeAlarm(context, it, System.currentTimeMillis()) }
        // 다시 알림이면: 지금 일어나도 계획이 다 들어가는지, 무엇을 줄이거나 못 하는지
        val over = if (stage == STAGE_WAKE && snoozeCount > 0) Oversleep.forAlarm(context, alarmId, leaveAt, 0) else null
        val (title, text) = when {
            over != null -> "⏰ 지금 일어나야 해요 (${snoozeCount * SNOOZE_MIN}분 늦음)" to
                "${over.text} · 🚪 $clock 까지 나서야 🎯 $goal 도착"
            stage == STAGE_WAKE -> "⏰ 일어날 시간이에요" to buildString {
                context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).getString("wakeWhy_$alarmId", "")
                    ?.takeIf { it.isNotEmpty() }?.let { append("$it · ") } ?: append(aiNote)
                weather?.let { append("${it.note} → ${it.extraMin}분 일찍 깨웠어요 · ") }
                if (a.firstRide.isNotEmpty()) append("$boardClock ${a.firstRide} 탑승 · ")
                append("$clock 나서기 · 🎯 $goal 도착 목표 ($target $label)")
                routine.firstOrNull()?.let { append(" · 먼저 ${it.emoji} ${it.label} ${it.minutes}분") }
            }
            stage >= STAGE_STEP_BASE -> {
                val item = routine.getOrNull(stage - STAGE_STEP_BASE)
                "다음: ${item?.emoji ?: ""} ${item?.label ?: "준비"}" to "${item?.minutes ?: 0}분 · $clock 에 나서야 해요"
            }
            stage == STAGE_SOON -> "${minsLeft}분 뒤 출발이에요" to "$clock 에 나서야 🎯 $goal 에 도착해요 · 신발 신을 시간!$habitNote$lateNote"
            minsLeft >= 1 -> "🚪 ${minsLeft}분 뒤 나서야 해요 ($clock)" to "지금 신발 신고 나갈 준비! $habitNote · " + aiNote +
                (if (a.firstRide.isNotEmpty()) "$boardClock ${a.firstStop}에서 ${a.firstRide} · " else "") + "🎯 $goal 도착 목표$lateNote · 눌러서 추적 시작"
            a.readyMinute >= 0 && minsLeft < 1 -> "🏢 나설 시간이에요 (퇴근)" to aiNote +
                (if (a.firstRide.isNotEmpty()) "$boardClock ${a.firstStop}에서 ${a.firstRide} · " else "") + "🎯 $goal 도착 예정$lateNote · 눌러서 추적 시작"
            else -> "지금 나서세요!" to aiNote + (if (a.firstRide.isNotEmpty()) "$boardClock ${a.firstStop}에서 ${a.firstRide} · " else "") + "🎯 $goal 도착 목표 ($target $label)$lateNote · 눌러서 추적 시작"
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
                intentFor(context).setAction(ACTION_SNOOZE).putExtra(EXTRA_ALARM_ID, alarmId).putExtra(EXTRA_LEAVE_AT, leaveAt)
                    .putExtra(EXTRA_SNOOZE, snoozeCount),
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
                AlarmRingService.start(
                    context, alarmId, stage, leaveAt, title, text, a.sound, snoozeCount,
                )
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
            DepartureAlarm.snooze(
                context, id, intent.getLongExtra("leaveAt", 0),
                intent.getIntExtra(DepartureAlarm.EXTRA_SNOOZE, 0), intent.getBooleanExtra("auto", false),
            )
            return
        }
        if (intent.action == DepartureAlarm.ACTION_WOKE) { DepartureAlarm.woke(context, id); return }
        if (intent.getBooleanExtra(DepartureAlarm.EXTRA_TEST, false)) {
            val stage = intent.getIntExtra("stage", DepartureAlarm.STAGE_WAKE)
            if (stage == DepartureAlarm.STAGE_LEAVE) {
                AlarmRingService.start(
                    context, DepartureAlarm.TEST_ALARM_ID, DepartureAlarm.STAGE_LEAVE, System.currentTimeMillis(),
                    "🧪 지금 나서세요! (테스트)", "출발 알람이 잘 울리고 있어요. 실제로는 첫 버스·약속 시각이 함께 나와요.", null,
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
        val stage = intent.getIntExtra("stage", DepartureAlarm.STAGE_LEAVE)
        if (stage == DepartureAlarm.STAGE_WEATHER || stage == DepartureAlarm.STAGE_WEATHER_EVE) {
            // 날씨 확인은 인터넷이 필요해서 잠깐 백그라운드로: 결과에 맞춰 기상 시각을 다시 예약
            val pending = goAsync()
            Thread {
                try {
                    Prefs(context).alarms.firstOrNull { it.id == id }?.let { Weather.checkAlarm(context, AlarmItem.withLearning(context, it)) }
                    DepartureAlarm.schedule(context)
                } finally { pending.finish() }
            }.start()
            return
        }
        com.daitday.subwayalarm.data.AppLog.i(
            context, "알람", "시각 도래: id=$id 단계=${DepartureAlarm.stageName(stage)} 다시알림=${intent.getIntExtra(DepartureAlarm.EXTRA_SNOOZE, 0)}" +
                " · 등록된 알람=${Prefs(context).alarms.any { it.id == id }}",
        )
        DepartureAlarm.onFire(context, id, stage, intent.getLongExtra("leaveAt", 0), intent.getIntExtra(DepartureAlarm.EXTRA_SNOOZE, 0))
    }
}

/** [그 시각에 깨워 주세요] → 그날만 기상 시각 바꾸기 */
class WakeOverrideReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("id", -1); if (id < 0) return
        DepartureAlarm.setWakeOverride(context, id, intent.getLongExtra("day", 0), intent.getIntExtra("min", 0))
    }
}
