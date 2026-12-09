package com.daitday.subwayalarm.tracking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationManagerCompat

/** 진동/소리 재생. 도착 알람은 사용자가 끌 때까지(최대 [ARRIVAL_MAX_MS]) 울립니다. */
object AlarmPlayer {
    private const val ARRIVAL_MAX_MS = 30_000L
    private val handler = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private val stopRunnable = Runnable { stop(appContext ?: return@Runnable) }
    private var appContext: Context? = null

    private fun vibrator(context: Context): Vibrator =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

    /** 짧은 알림(2역 전, 1역 전, 환승) */
    fun short(context: Context, sound: Boolean) {
        vibrator(context).vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1))
        if (sound) {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            RingtoneManager.getRingtone(context, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                play()
            }
        }
    }

    /** 도착 알람: 반복 진동 + (설정 시) 알람음 */
    /** 기상 알람: 끌 때까지(최대 5분) 알람음 + 진동 */
    fun wake(context: Context) = arrival(context, sound = true, maxMs = 5 * 60_000L)

    fun arrival(context: Context, sound: Boolean, maxMs: Long = ARRIVAL_MAX_MS) {
        appContext = context.applicationContext
        stopInternal(context)
        vibrator(context).vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400, 800, 400), 0))
        if (sound) {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ringtone = RingtoneManager.getRingtone(context, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isLooping = true
                play()
            }
        }
        TrackingState.update { it.copy(alarmRinging = true) }
        handler.postDelayed(stopRunnable, maxMs)
    }

    fun stop(context: Context) {
        stopInternal(context)
        NotificationManagerCompat.from(context).cancel(Notifications.ID_ARRIVAL)
        TrackingState.update { it.copy(alarmRinging = false) }
    }

    private fun stopInternal(context: Context) {
        handler.removeCallbacks(stopRunnable)
        ringtone?.stop()
        ringtone = null
        vibrator(context).cancel()
    }
}

/** 알림의 "알람 끄기" 버튼 */
class AlarmStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AlarmPlayer.stop(context)
    }
}
