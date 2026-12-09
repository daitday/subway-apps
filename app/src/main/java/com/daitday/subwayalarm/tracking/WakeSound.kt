package com.daitday.subwayalarm.tracking

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.daitday.subwayalarm.R

/**
 * 기상벨 소리.
 * 저장 형식: "builtin:wake_chime" (앱 기본), 또는 content:// URI (휴대폰 알람음 / 내 mp3)
 * 재생은 MediaPlayer(알람 음량)로 하고, 처음엔 작게 시작해 20초에 걸쳐 커집니다.
 */
object WakeSound {
    data class Builtin(val key: String, val name: String, val res: Int)

    val builtins = listOf(
        Builtin("builtin:wake_chime", "맑은 차임", R.raw.wake_chime),
        Builtin("builtin:wake_marimba", "아침 마림바", R.raw.wake_marimba),
        Builtin("builtin:wake_rise", "올라가는 화음", R.raw.wake_rise),
        Builtin("builtin:wake_beep", "디지털 알람", R.raw.wake_beep),
    )
    const val DEFAULT = "builtin:wake_chime"

    fun uriOf(context: Context, key: String): Uri? {
        builtins.firstOrNull { it.key == key }?.let { return Uri.parse("android.resource://${context.packageName}/${it.res}") }
        if (key.startsWith("content://") || key.startsWith("file://") || key.startsWith("android.resource://")) return Uri.parse(key)
        return null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var ramp: Runnable? = null

    /**
     * 재생 시작. [rampUp]이면 작게 시작해서 점점 크게.
     * @return 재생에 성공하면 true (실패하면 호출한 쪽에서 기본 알람음으로 대체)
     */
    fun play(context: Context, key: String, loop: Boolean, rampUp: Boolean): Boolean {
        stop()
        val uri = uriOf(context, key) ?: return false
        return try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(context.applicationContext, uri)
                isLooping = loop
                prepare()
            }
            if (rampUp) {
                var vol = 0.15f
                mp.setVolume(vol, vol)
                val r = object : Runnable {
                    override fun run() {
                        vol = (vol + 0.05f).coerceAtMost(1f)
                        try { player?.setVolume(vol, vol) } catch (_: Exception) {}
                        if (vol < 1f) handler.postDelayed(this, 1_000)
                    }
                }
                ramp = r
                handler.postDelayed(r, 1_000)
            }
            mp.start()
            player = mp
            true
        } catch (_: Exception) {
            stop()
            false
        }
    }

    fun stop() {
        ramp?.let { handler.removeCallbacks(it) }
        ramp = null
        player?.let { p -> try { p.stop() } catch (_: Exception) {}; p.release() }
        player = null
    }

    /** 표시 이름 (휴대폰 알람음은 시스템 제목) */
    fun displayName(context: Context, key: String, savedName: String): String {
        builtins.firstOrNull { it.key == key }?.let { return it.name }
        if (savedName.isNotBlank()) return savedName
        return runCatching { RingtoneManager.getRingtone(context, Uri.parse(key))?.getTitle(context) }.getOrNull() ?: "사용자 지정"
    }
}
