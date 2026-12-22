package com.cheji.askai

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * 本地提示音和简短播报（“已切换到知识电台”等），不花云端费用。
 * 系统 TTS 只在第一次需要时才初始化；车机没有可用的中文 TTS 时退回成“嘀嘀”两声。
 */
class Speaker(private val context: Context, private val attrs: android.media.AudioAttributes) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean? = null // null：还没初始化完
    private var pending: Pair<String, () -> Unit>? = null
    private var tone: ToneGenerator? = null

    /** 一声短“叮”，表示可以说话了。 */
    fun beep(twice: Boolean = false) {
        try {
            val t = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 70).also { tone = it }
            t.startTone(if (twice) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_BEEP, if (twice) 260 else 140)
        } catch (_: Exception) {
        }
    }

    /** 说一句话，说完（或失败）后在主线程回调 [done]。最多等 6 秒。 */
    fun say(text: String, done: () -> Unit) {
        var called = false
        val once = { if (!called) { called = true; done() } }
        main.postDelayed({ once() }, 6000)
        when (ttsReady) {
            true -> speakNow(text, once)
            false -> fallback(once)
            null -> {
                pending = text to once
                if (tts == null) {
                    tts = TextToSpeech(context.applicationContext) { status ->
                        main.post { onInit(status) }
                    }
                }
            }
        }
    }

    private fun onInit(status: Int) {
        val t = tts
        val ok = status == TextToSpeech.SUCCESS && t != null &&
            t.setAudioAttributes(attrs).let { true } &&
            t.setLanguage(Locale.CHINA).let { it != TextToSpeech.LANG_MISSING_DATA && it != TextToSpeech.LANG_NOT_SUPPORTED }
        ttsReady = ok
        val p = pending ?: return
        pending = null
        if (ok) speakNow(p.first, p.second) else fallback(p.second)
    }

    private fun speakNow(text: String, done: () -> Unit) {
        val t = tts ?: return fallback(done)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { main.post(done) }
            @Deprecated("old API") override fun onError(id: String?) { main.post(done) }
        })
        if (t.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "askai") != TextToSpeech.SUCCESS) fallback(done)
    }

    private fun fallback(done: () -> Unit) {
        beep(twice = true)
        main.postDelayed(done, 350)
    }

    fun release() {
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null
        try { tone?.release() } catch (_: Exception) {}
        tone = null
    }
}
