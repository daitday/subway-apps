package com.daitday.subwayalarm.tracking

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.daitday.subwayalarm.R
import com.daitday.subwayalarm.data.AlarmItem
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.ui.MainActivity
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 🛰 자동 추적: 저장 목록에서 고른 경로들이 각자의 계획 시각(나서야 할 시각 [LEAD_MIN]분 전)에 스스로 추적을 시작해요.
 *  - 한 번에 하나만: 이미 추적 중이면 그 회차는 건너뛰고 알려줘요.
 *  - 계획 시간이 겹치는 경로는 함께 켤 수 없어요(켤 때 막음).
 *  - 위치 '항상 허용'이면 화면이 꺼져 있어도 바로 시작, 아니면 알림을 한 번 눌러 시작.
 * 예약 정보는 알람과 같은 [AlarmItem] 형식(경로·약속·소요 시간 계산 결과)으로 저장해요.
 */
object AutoTrack {
    const val LEAD_MIN = 5
    const val EXTRA_FAV = "autoTrackFav"
    private const val REQ_BASE = 700_000
    private const val CHANNEL = "autotrack"
    private const val NOTI_BASE = 7_000

    /** 시작 ~ 약속 시각 (겹침 확인·표시용, 하루 중 분) */
    fun startMinute(a: AlarmItem): Int = Math.floorMod(a.leaveMinute - LEAD_MIN, 24 * 60)

    fun hasBackgroundLocation(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** 다음 시작 시각 */
    fun nextStart(a: AlarmItem, now: LocalDateTime = LocalDateTime.now()): LocalDateTime? =
        DepartureAlarm.nextLeave(a.copy(wakeOn = false), now)?.minusMinutes(LEAD_MIN.toLong())

    /** 🏢 퇴근형이면 퇴근 시각 5분 전보다 일찍 시작하지 않음 */
    private fun notBeforeReady(a: AlarmItem, st: LocalDateTime): LocalDateTime {
        if (a.readyMinute < 0) return st
        // 시작 시각 뒤 3시간 안의 값만 (아침 경로에 남은 퇴근 시각 같은 값은 무시)
        val near = listOf(-1L, 0L, 1L).map { st.toLocalDate().plusDays(it).atTime(a.readyMinute / 60, a.readyMinute % 60).minusMinutes(LEAD_MIN.toLong()) }
            .firstOrNull { !it.isBefore(st) && !it.isAfter(st.plusHours(3)) } ?: return st
        return near
    }

    private fun pending(context: Context, favId: Long, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context, REQ_BASE + Math.floorMod(favId, 100_000L).toInt(),
            Intent(context, AutoTrackReceiver::class.java).putExtra(EXTRA_FAV, favId),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

    /** 모든 자동 추적 예약을 다시 걸어요 (경로·시간이 바뀌거나 재부팅 뒤) */
    fun schedule(context: Context) {
        val prefs = Prefs(context)
        val am = context.getSystemService(AlarmManager::class.java)
        prefs.autoTrackCodes.forEach { id -> pending(context, id, PendingIntent.FLAG_NO_CREATE)?.let { am.cancel(it); it.cancel() } }
        val ids = mutableListOf<Long>()
        val sp = context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE)
        for (raw in prefs.autoTrack) {
            if (!raw.enabled) continue
            val a = AlarmItem.withLearning(context, raw)
            val favId = raw.favoriteId ?: continue
            val habit = if (DepartureAlarm.readyNear(a, DepartureAlarm.nextLeave(a, LocalDateTime.now()))) 0 else com.daitday.subwayalarm.data.Habit.shiftMin(context, favId)
            fun startOf(now: LocalDateTime) = nextStart(a, now)?.let { st -> notBeforeReady(a, st.minusMinutes(DepartureAlarm.earlyFor(context, prefs, a, st.toLocalDate()).toLong() + habit)) }
            var at = startOf(LocalDateTime.now()) ?: continue
            // 이번 회차를 이미 처리(시작·건너뜀)했으면 다음 회차로.
            // 예전엔 시작 시각이 지났어도 나설 시각 전이면 같은 회차를 '3초 뒤'로 다시 잡아서,
            // 건너뜀 알림이 나설 시각까지 몇 초마다 반복됐음
            if (sp.getString("autoFired_$favId", null) == at.toLocalDate().toString() + "@" + a.leaveMinute) {
                at = startOf(at.plusMinutes(LEAD_MIN + 120L)) ?: continue
            }
            sp.edit().putString("autoPending_$favId", at.toLocalDate().toString() + "@" + a.leaveMinute).apply()
            val ms = maxOf(at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), System.currentTimeMillis() + 3_000)
            val pi = pending(context, raw.favoriteId ?: continue, PendingIntent.FLAG_UPDATE_CURRENT) ?: continue
            if (ReminderScheduler.canExact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
            ids += raw.favoriteId
            com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "예약: 경로 id=${raw.favoriteId} 시작 $at")
        }
        prefs.autoTrackCodes = ids
    }

    /** 시각이 됐을 때 */
    fun fire(context: Context, favId: Long) {
        val prefs = Prefs(context)
        val item = prefs.autoTrack.firstOrNull { it.favoriteId == favId && it.enabled }
        val fav = prefs.favorites().firstOrNull { it.id == favId }
        com.daitday.subwayalarm.data.AppLog.i(context, "자동추적", "시각 도래: '${fav?.title}' 켜짐=${item != null} 추적중=${TrackingState.state.value.active}")
        // 이 회차는 처리한 것으로 (다시 잡히지 않게)
        context.getSharedPreferences("subway_alarm", Context.MODE_PRIVATE).let { sp ->
            sp.getString("autoPending_$favId", null)?.let { sp.edit().putString("autoFired_$favId", it).apply() }
        }
        if (item != null && fav != null && fav.targetMinute != null) {
            val cur = TrackingState.state.value
            if (cur.active) {
                val why = if (cur.favId == favId) "이미 '${fav.title}'을(를) 추적 중이에요." else "'${cur.routeName.ifBlank { "다른 경로" }}'을(를) 추적 중이라 한 번에 하나만 추적해요."
                notify(context, favId, "🛰 '${fav.title}' 자동 추적은 건너뛰었어요", why, null)
            } else start(context, fav)
        }
        schedule(context)   // 다음 회차
    }

    private fun start(context: Context, fav: Favorite) {
        val prefs = Prefs(context)
        // 이 경로와 약속 시각을 '내 경로'로 (추적의 계획 시각 기준이 되고, 앱을 열면 이 경로가 보임)
        val plan = fav.effectivePlan()
        prefs.plan = plan
        prefs.planByArrival = true
        fav.targetMinute?.let { prefs.planMinuteOfDay = it }
        fav.bufferMin?.let { prefs.bufferMinutes = it }
        prefs.planPrep = fav.prep
        prefs.planPlace = fav.place
        prefs.planRev = prefs.planRev + 1
        val started = hasBackgroundLocation(context) && runCatching {
            TrackingService.start(
                context, plan, auto = true, favId = fav.id, name = fav.title,
                applied = if (!com.daitday.subwayalarm.data.Predictor.enabled(context)) 0
                else com.daitday.subwayalarm.data.Predictor.predict(context, fav.id, java.time.LocalDate.now(), DepartureAlarm.weatherKindFor(prefs, fav.id, java.time.LocalDate.now()))?.minutes ?: 0,
            )
        }.isSuccess
        if (!started) {
            notify(
                context, fav.id, "🛰 '${fav.title}' 추적을 시작할 시간이에요",
                "눌러서 추적을 시작하세요. 위치를 '항상 허용'하면 다음부터 자동으로 시작해요.",
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(ReminderScheduler.EXTRA_AUTO_START, true)
                    .putExtra(ReminderScheduler.EXTRA_FAVORITE_ID, fav.id),
            )
        }
    }

    private fun notify(context: Context, favId: Long, title: String, text: String, open: Intent?) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "자동 추적", NotificationManager.IMPORTANCE_HIGH))
        val intent = open ?: Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            context, NOTI_BASE + Math.floorMod(favId, 1000L).toInt(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
        if (open != null) b.addAction(0, "추적 시작", pi)
        runCatching { nm.notify(NOTI_BASE + Math.floorMod(favId, 1000L).toInt(), b.build()) }
    }
}

class AutoTrackReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(AutoTrack.EXTRA_FAV, -1)
        if (id >= 0) AutoTrack.fire(context, id)
    }
}
