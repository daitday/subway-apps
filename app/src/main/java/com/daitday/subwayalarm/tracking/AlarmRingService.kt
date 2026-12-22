package com.daitday.subwayalarm.tracking

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.daitday.subwayalarm.R
import com.daitday.subwayalarm.data.Prefs
import com.daitday.subwayalarm.ui.AlarmRingActivity

/**
 * 알람이 울리는 동안 앱을 살려두는 포그라운드 서비스.
 * - 잠금 화면 위에 전체 화면 알람([AlarmRingActivity])을 띄움
 * - 화면이 꺼져 있어도 끝까지 울리도록 웨이크락 유지
 * 기상 알람과 '지금 나서세요'에 씁니다.
 */
class AlarmRingService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) { stopSelfNow(); return START_NOT_STICKY }
        com.daitday.subwayalarm.data.AppLog.i(
            this, "알람", "울림 시작: id=${intent.getLongExtra(EXTRA_ALARM_ID, -1)} 단계=${DepartureAlarm.stageName(intent.getIntExtra(EXTRA_STAGE, -1))} " +
                "다시알림=${intent.getIntExtra(DepartureAlarm.EXTRA_SNOOZE, 0)} '${intent.getStringExtra(EXTRA_TITLE)}'",
        )
        createChannel(this)
        val alarmId = intent.getLongExtra(EXTRA_ALARM_ID, -1)
        val stage = intent.getIntExtra(EXTRA_STAGE, DepartureAlarm.STAGE_WAKE)
        val leaveAt = intent.getLongExtra(EXTRA_LEAVE_AT, 0)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "알람"
        val text = intent.getStringExtra(EXTRA_TEXT) ?: ""
        val sound = intent.getStringExtra(EXTRA_SOUND)
        val snoozeCount = intent.getIntExtra(DepartureAlarm.EXTRA_SNOOZE, 0)
        val speech = intent.getStringExtra(EXTRA_SPEECH)

        val full = PendingIntent.getActivity(
            this, 9100,
            AlarmRingActivity.intent(this, alarmId, stage, leaveAt, title, text, snoozeCount),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getBroadcast(
            this, 9101,
            if (stage == DepartureAlarm.STAGE_WAKE)
                Intent(this, DepartureAlarmReceiver::class.java).setAction(DepartureAlarm.ACTION_WOKE).putExtra(DepartureAlarm.EXTRA_ALARM_ID, alarmId)
            else Intent(this, AlarmStopReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(this, CH_RING)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            // 밀어서 지우면 알람이 꺼짐 (모든 알람 공통)
            .setOngoing(false)
            .setDeleteIntent(stop)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        if (stage == DepartureAlarm.STAGE_WAKE) {
            val snooze = PendingIntent.getBroadcast(
                this, 9102,
                Intent(this, DepartureAlarmReceiver::class.java).setAction(DepartureAlarm.ACTION_SNOOZE)
                    .putExtra(DepartureAlarm.EXTRA_ALARM_ID, alarmId).putExtra("leaveAt", leaveAt)
                    .putExtra(DepartureAlarm.EXTRA_SNOOZE, snoozeCount),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            // 밀어서 지우기 = 끄기 (다시 알림은 버튼으로만)
            b.addAction(0, "☀️ 일어났어요 (끄기)", stop).addAction(0, "😴 다시 알림", snooze)
        } else {
            b.addAction(0, "알람 끄기", stop)
        }
        ServiceCompat.startForeground(
            this, NOTIF_ID, b.build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
        )

        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "subwayalarm:ring")
            .apply { acquire(11 * 60_000L) }

        if (stage == DepartureAlarm.STAGE_WAKE && sound != null) {
            // 같은 벨(내 mp3 포함)로 다시 울림
            AlarmPlayer.wake(this, sound)
            // 아무도 안 끄면(음악이 끝나도) 정한 '울림' 시간 뒤 다시 알림으로 넘어감 (설명 → 다시 울림)
            handler.removeCallbacksAndMessages(null)
            val ringMs = (Prefs(this).alarms.firstOrNull { it.id == alarmId }?.ringMin ?: 3) * 60_000L
            handler.postDelayed({
                if (TrackingState.state.value.alarmRinging) {
                    com.daitday.subwayalarm.data.AppLog.i(this, "알람", "응답 없음 ${ringMs / 60_000}분 → 자동 다시 알림")
                    DepartureAlarm.snooze(this, alarmId, leaveAt, snoozeCount, auto = true)
                }
            }, ringMs)
        } else if (stage == DepartureAlarm.STAGE_ALIGHT) {
            // 🛏 하차 알람: 끌 때까지 — 3분씩, 20초 쉬고 다시, 최대 3번(약 10분)
            val loud = intent.getBooleanExtra(EXTRA_LOUD, true)
            handler.removeCallbacksAndMessages(null)
            fun ring(n: Int) {
                AlarmPlayer.arrival(this, sound = loud, maxMs = ALIGHT_RING_MS)
                if (n < 3) handler.postDelayed({
                    com.daitday.subwayalarm.data.AppLog.i(this, "알람", "하차 알람 응답 없음 → 다시 울림 ${n + 1}/3")
                    ring(n + 1)
                }, ALIGHT_RING_MS + 20_000L)
                else handler.postDelayed({ stopSelfNow() }, ALIGHT_RING_MS + 1_000L)
            }
            // 먼저 말로(무음 모드에서도 들리게 알람 소리 크기로) 알린 뒤 울림
            if (speech != null) Voice.speak(this, speech, onDone = { ring(1) }, alarm = true) else ring(1)
        } else AlarmPlayer.arrival(this, sound = true, maxMs = 60_000L)
        return START_NOT_STICKY
    }

    private fun stopSelfNow() {
        com.daitday.subwayalarm.data.AppLog.i(this, "알람", "울림 서비스 종료")
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        AlarmPlayer.silence(this)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        const val CH_RING = "ring"
        private const val NOTIF_ID = 9000
        private const val ACTION_STOP = "com.daitday.subwayalarm.RING_STOP"
        const val EXTRA_ALARM_ID = "alarmId"
        const val EXTRA_STAGE = "stage"
        const val EXTRA_LEAVE_AT = "leaveAt"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_SOUND = "sound"
        const val EXTRA_SPEECH = "speech"
        const val EXTRA_LOUD = "loud"
        private const val ALIGHT_RING_MS = 3 * 60_000L
        /** 아무도 안 끄면 이만큼 울린 뒤 자동으로 5분 뒤 다시 (mp3가 길어도) */
        private const val RING_WINDOW_MS = 3 * 60_000L

        fun createChannel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CH_RING, "알람 울림", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "기상 알람과 '지금 나서세요' 알람"
                    setSound(null, null)   // 소리는 앱이 직접 재생
                    enableVibration(false)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                }
            )
        }

        fun start(
            context: Context, alarmId: Long, stage: Int, leaveAt: Long, title: String, text: String, sound: String?,
            snoozeCount: Int = 0, speech: String? = null, loud: Boolean? = null,
        ) {
            val i = Intent(context, AlarmRingService::class.java)
                .putExtra(EXTRA_ALARM_ID, alarmId).putExtra(EXTRA_STAGE, stage).putExtra(EXTRA_LEAVE_AT, leaveAt)
                .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_TEXT, text)
                .putExtra(DepartureAlarm.EXTRA_SNOOZE, snoozeCount)
            if (speech != null) i.putExtra(EXTRA_SPEECH, speech)
            if (sound != null) i.putExtra(EXTRA_SOUND, sound)
            if (loud != null) i.putExtra(EXTRA_LOUD, loud)
            try {
                ContextCompat.startForegroundService(context, i)
            } catch (_: Exception) {
                // 서비스를 못 띄우는 상황이면 최소한 소리라도
                if (stage == DepartureAlarm.STAGE_WAKE && sound != null) AlarmPlayer.wake(context, sound)
                else AlarmPlayer.arrival(context, sound = true, maxMs = 60_000L)
            }
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, AlarmRingService::class.java)) } catch (_: Exception) {}
        }
    }
}
