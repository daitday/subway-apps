package com.daitday.subwayalarm.tracking

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.daitday.subwayalarm.R
import com.daitday.subwayalarm.ui.MainActivity

object Notifications {
    const val CH_TRACKING = "tracking"
    const val CH_ALERT = "alert"
    const val ID_TRACKING = 1
    const val ID_ALERT = 2
    const val ID_ARRIVAL = 3
    const val ID_SCHEDULE = 4

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_TRACKING, "역 추적 중", NotificationManager.IMPORTANCE_LOW).apply {
                description = "현재 역과 남은 역 수를 표시합니다"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "하차 알림", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "종착역 도착 전/도착 알림"
                // 소리·진동은 앱 설정(소리 켜기/끄기)에 따라 AlarmPlayer가 직접 재생합니다.
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    private fun openAppIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    fun tracking(context: Context, title: String, text: String, showBoarded: Boolean = false): Notification {
        val stop = PendingIntent.getService(
            context, 1,
            Intent(context, TrackingService::class.java).setAction(TrackingService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CH_TRACKING)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setContentIntent(openAppIntent(context))
            .addAction(0, "추적 중지", stop)
            .apply {
                if (showBoarded) {
                    val boarded = PendingIntent.getService(
                        context, 3,
                        Intent(context, TrackingService::class.java).setAction(TrackingService.ACTION_BOARDED),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    addAction(0, "🚏 탔어요", boarded)
                }
            }
            .build()
    }

    /** 계획 대비 진행 알림 (같은 자리에 갱신) */
    fun schedule(context: Context, title: String, text: String) {
        if (!canPost(context)) return
        val n = NotificationCompat.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .build()
        try { NotificationManagerCompat.from(context).notify(ID_SCHEDULE, n) } catch (_: SecurityException) {}
    }

    const val EXTRA_STOP_ALARM = "stopAlarm"

    fun alert(context: Context, title: String, text: String, arrival: Boolean) {
        if (!canPost(context)) return
        val builder = NotificationCompat.Builder(context, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (arrival) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
        if (arrival) {
            val stopAlarm = PendingIntent.getBroadcast(
                context, 2, Intent(context, AlarmStopReceiver::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            // 알림을 눌러도(앱 열기) 알람을 끔 — 예전엔 눌러서 지우면 진동이 계속됐음
            val openAndStop = PendingIntent.getActivity(
                context, 3,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(EXTRA_STOP_ALARM, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.setContentIntent(openAndStop).addAction(0, "알람 끄기", stopAlarm).setDeleteIntent(stopAlarm)
        }
        try {
            NotificationManagerCompat.from(context).notify(if (arrival) ID_ARRIVAL else ID_ALERT, builder.build())
        } catch (_: SecurityException) {
        }
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
