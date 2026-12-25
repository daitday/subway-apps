package com.daitday.subwayalarm.tracking

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.daitday.subwayalarm.R
import com.daitday.subwayalarm.data.Favorite
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.ui.MainActivity
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 즐겨찾기의 "매일 같은 시간" 알림 예약.
 * 정해진 시각에 알림을 띄우고, 알림을 누르면 앱이 열리며 바로 추적을 시작합니다.
 * (안드로이드는 백그라운드에서 위치 추적을 마음대로 시작할 수 없어서, 한 번 눌러 시작하는 방식입니다.)
 */
object ReminderScheduler {
    const val CH_REMINDER = "reminder"
    private const val ACTION_REMIND = "com.daitday.subwayalarm.REMIND"
    const val EXTRA_FAVORITE_ID = "favoriteId"
    const val EXTRA_AUTO_START = "autoStart"

    fun canExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    private fun pendingIntent(context: Context, id: Long, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(
            context, requestCode(id),
            Intent(context, ReminderReceiver::class.java).setAction(ACTION_REMIND).putExtra(EXTRA_FAVORITE_ID, id),
            flags or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun requestCode(id: Long) = (id xor (id ushr 32)).toInt()

    fun schedule(context: Context, fav: Favorite) {
        cancel(context, fav.id)
        if (!fav.reminder || fav.days == 0) return
        val next = nextTrigger(fav, LocalDateTime.now()) ?: return
        val millis = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pendingIntent(context, fav.id, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        try {
            if (canExact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
        }
    }

    fun cancel(context: Context, id: Long) {
        val pi = pendingIntent(context, id, PendingIntent.FLAG_NO_CREATE) ?: return
        context.getSystemService(AlarmManager::class.java).cancel(pi)
        pi.cancel()
    }

    fun rescheduleAll(context: Context) {
        Prefs(context).favorites().forEach { schedule(context, it) }
    }

    fun nextTrigger(fav: Favorite, now: LocalDateTime): LocalDateTime? {
        for (plus in 0..7) {
            val date = now.toLocalDate().plusDays(plus.toLong())
            val candidate = date.atTime(fav.hour, fav.minute)
            if (candidate.isAfter(now) && fav.hasDay(candidate.dayOfWeek)) return candidate
        }
        return null
    }

    fun createChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CH_REMINDER, "즐겨찾기 경로 알림", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "매일 같은 시간에 추적 시작을 알려줍니다"
            }
        )
    }

    internal fun showReminder(context: Context, fav: Favorite) {
        if (!Notifications.canPost(context)) return
        createChannel(context)
        val open = PendingIntent.getActivity(
            context, requestCode(fav.id),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_FAVORITE_ID, fav.id)
                .putExtra(EXTRA_AUTO_START, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CH_REMINDER)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(if (fav.name.isBlank()) fav.summary else "${fav.name}: ${fav.summary}")
            .setContentText("탭하면 바로 하차 알림 추적을 시작해요")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, "추적 시작", open)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(1000 + (requestCode(fav.id) and 0xFFFF), n)
        } catch (_: SecurityException) {
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(ReminderScheduler.EXTRA_FAVORITE_ID, -1)
        val fav = Prefs(context).favorites().find { it.id == id } ?: return
        ReminderScheduler.showReminder(context, fav)
        ReminderScheduler.schedule(context, fav) // 다음 회차 예약
    }
}

/** 재부팅·앱 업데이트·시간 변경 후 예약을 다시 걸어 줍니다. */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ReminderScheduler.rescheduleAll(context)
        DepartureAlarm.schedule(context)
        AutoTrack.schedule(context)
        runCatching { RideAsk.register(context) }
    }
}
