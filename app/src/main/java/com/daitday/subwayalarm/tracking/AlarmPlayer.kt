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

/** 진동/소리 재생. 도착 알람은 진동 10회(약 12초) 울리고 저절로 끝나요 (그 전에 끄기 가능). */
object AlarmPlayer {
    /** 도착 진동 횟수 */
    private const val ARRIVAL_PULSES = 10
    /** 0.8초 진동 + 0.4초 쉼 × 10회 (약 12초) */
    private val ARRIVAL_PATTERN = LongArray(1 + ARRIVAL_PULSES * 2) { i -> if (i == 0) 0L else if (i % 2 == 1) 800L else 400L }
    /** 도착 알람 소리도 진동과 같이 끝남 */
    private val ARRIVAL_MAX_MS = ARRIVAL_PATTERN.sum()
    private const val WAKE_MAX_MS = 11 * 60_000L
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
    /** 기상 알람: 고른 벨소리를 점점 크게, 끌 때까지(최대 5분) + 진동. 벨소리 재생이 안 되면 기본 알람음 */
    fun wake(context: Context, key: String) {
        appContext = context.applicationContext
        com.daitday.subwayalarm.data.AppLog.i(context, "알람", "벨소리 재생(기상): $key")
        stopInternal(context)
        if (!WakeSound.play(context, key, loop = true, rampUp = true)) {
            arrival(context, sound = true, maxMs = WAKE_MAX_MS)
            return
        }
        vibrator(context).vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400, 800, 400), 0))
        TrackingState.update { it.copy(alarmRinging = true) }
        handler.postDelayed(stopRunnable, WAKE_MAX_MS)
    }

    fun arrival(context: Context, sound: Boolean, maxMs: Long = ARRIVAL_MAX_MS) {
        appContext = context.applicationContext
        com.daitday.subwayalarm.data.AppLog.i(context, "알람", "알람음·진동 재생 (소리=$sound, 최대 ${maxMs / 1000}초)")
        stopInternal(context)
        // 반복(끌 때까지)이 아니라 정해진 횟수만 울리고 휴대폰이 알아서 멈춤 — 앱이 잠들어도 계속 울리지 않게
        vibrator(context).vibrate(VibrationEffect.createWaveform(ARRIVAL_PATTERN, -1))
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

    /** 알람을 끌 때마다 1씩 증가. 음성 안내가 끝난 뒤 울리기로 한 알람이 '이미 꺼졌는지' 확인용 */
    @Volatile var generation = 0
        private set

    fun stop(context: Context) {
        generation++
        com.daitday.subwayalarm.data.AppLog.i(context, "알람", "끄기 (소리·진동·울림 서비스 정지)")
        Voice.stop()
        stopInternal(context)
        NotificationManagerCompat.from(context).cancel(Notifications.ID_ARRIVAL)
        TrackingState.update { it.copy(alarmRinging = false) }
        AlarmRingService.stop(context)
    }

    /** 소리·진동만 멈춤 (울림 서비스가 끝날 때) */
    fun silence(context: Context) {
        generation++
        stopInternal(context)
        TrackingState.update { it.copy(alarmRinging = false) }
    }

    private fun stopInternal(context: Context) {
        handler.removeCallbacks(stopRunnable)
        ringtone?.stop()
        ringtone = null
        WakeSound.stop()
        vibrator(context).cancel()
    }
}

/** 알림의 "알람 끄기" 버튼 */
class AlarmStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        com.daitday.subwayalarm.data.AppLog.i(context, "알람", "알림의 '알람 끄기' 또는 밀어서 지움 (nid=${intent.getIntExtra("nid", -1)})")
        AlarmPlayer.stop(context)
        // 기상 알람을 알림에서 끈 경우도 '일어난 시각'으로 기록
        if (intent.getBooleanExtra("wake", false)) com.daitday.subwayalarm.data.Prefs(context).recordWake()
        // 눌린 알림도 닫기
        intent.getIntExtra("nid", -1).takeIf { it >= 0 }?.let { NotificationManagerCompat.from(context).cancel(it) }
    }
}
