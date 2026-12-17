package com.daitday.subwayalarm.tracking

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 음성 안내 (휴대폰 기본 음성 엔진, 한국어).
 * "신도림역까지 2정거장 남았습니다"처럼 말해 줍니다. 다른 소리(음악 등)는 잠깐 작게 줄였다가 돌려 놓고,
 * 내비게이션 안내와 같은 소리 종류로 재생해서 이어폰을 끼고 있으면 이어폰으로 들려요.
 * 음성 엔진이 없거나 한국어가 없으면 [fallback](기존 알림음)을 울립니다.
 */
object Voice : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var appContext: Context? = null
    /** null = 준비 중, true = 사용 가능, false = 못 씀 */
    @Volatile private var ready: Boolean? = null
    private val pending = mutableListOf<Job>()
    private val done = ConcurrentHashMap<String, () -> Unit>()
    private val seq = AtomicInteger()
    private val main = Handler(Looper.getMainLooper())
    private var focus: AudioFocusRequest? = null

    private class Job(val text: String, val fallback: () -> Unit, val onDone: () -> Unit, val alarm: Boolean = false)

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** 상태 문구 (관리자 화면용) */
    val status: String get() = when (ready) { true -> "사용 가능 (한국어)"; false -> "사용 불가 (음성 엔진·한국어 데이터 확인)"; null -> if (tts == null) "아직 안 씀" else "준비 중" }

    /** 미리 엔진을 깨워 둠 (추적 시작 때) */
    fun warmUp(context: Context) { ensure(context) }

    /** [alarm] = 알람 소리 크기로 (무음·방해 금지 모드에서도 들리게: 기상 다시 알림용) */
    fun speak(context: Context, text: String, fallback: () -> Unit = {}, onDone: () -> Unit = {}, alarm: Boolean = false) {
        main.post {
            ensure(context)
            val job = Job(text, fallback, onDone, alarm)
            when (ready) {
                true -> say(job)
                false -> { fallback(); onDone() }
                null -> pending += job
            }
        }
    }

    private val alarmAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** 말하던 것 멈추고 기다리던 '다 말한 뒤' 동작도 취소 (알람을 끌 때) */
    fun stop() {
        main.post {
            pending.clear()
            done.clear()
            tts?.stop()
            abandonFocus()
        }
    }

    private fun ensure(context: Context) {
        if (tts != null) return
        appContext = context.applicationContext
        ready = null
        tts = TextToSpeech(context.applicationContext, this).apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = finish(utteranceId)
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = finish(utteranceId)
                override fun onError(utteranceId: String?, errorCode: Int) = finish(utteranceId)
            })
        }
    }

    override fun onInit(status: Int) {
        main.post {
            val t = tts
            val ok = status == TextToSpeech.SUCCESS && t != null && run {
                val r = t.setLanguage(Locale.KOREAN)
                r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
            }
            ready = ok
            if (ok) { t!!.setAudioAttributes(attrs); t.setSpeechRate(1.0f) }
            val jobs = pending.toList(); pending.clear()
            jobs.forEach { if (ok) say(it) else { it.fallback(); it.onDone() } }
            if (!ok) { tts?.shutdown(); tts = null }
        }
    }

    private fun say(job: Job) {
        val t = tts ?: run { job.fallback(); job.onDone(); return }
        val id = "v" + seq.incrementAndGet()
        done[id] = job.onDone
        t.setAudioAttributes(if (job.alarm) alarmAttrs else attrs)
        requestFocus()
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
        if (t.speak(job.text, TextToSpeech.QUEUE_ADD, params, id) != TextToSpeech.SUCCESS) {
            done.remove(id); job.fallback(); job.onDone(); return
        }
        // 엔진이 끝을 알려주지 않는 경우 대비
        main.postDelayed({ finish(id) }, 10_000)
    }

    private fun finish(id: String?) {
        val cb = id?.let { done.remove(it) } ?: return
        main.post {
            if (done.isEmpty()) abandonFocus()
            cb()
        }
    }

    private fun requestFocus() {
        val ctx = appContext ?: return
        if (focus != null) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
        ctx.getSystemService(AudioManager::class.java).requestAudioFocus(req)
        focus = req
    }

    private fun abandonFocus() {
        val ctx = appContext ?: return
        focus?.let { ctx.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focus = null
    }
}
