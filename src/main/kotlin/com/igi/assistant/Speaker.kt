package com.igi.assistant

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Озвучка ответа. Громкость берётся из настроек, на каждое слово даёт импульс ромбу. */
class Speaker(ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var counter = 0
    private var curId = ""
    private var onDone: (() -> Unit)? = null
    private var onWord: (() -> Unit)? = null

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}

        override fun onDone(utteranceId: String?) {
            main.post { finish(utteranceId) }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            main.post { finish(utteranceId) }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            main.post { finish(utteranceId) }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            main.post { finish(utteranceId) }
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            main.post { onWord?.invoke() }
        }
    }

    init {
        tts = TextToSpeech(ctx.applicationContext) { status ->
            val t = tts
            if (status == TextToSpeech.SUCCESS && t != null) {
                t.language = Locale("ru", "RU")
                pickVoice(t)
                t.setSpeechRate(1.05f)
                t.setPitch(0.95f)
                t.setOnUtteranceProgressListener(listener)
                ready = true
            }
        }
    }

    private fun pickVoice(t: TextToSpeech) {
        try {
            val best = t.voices
                ?.filter { it.locale.language == "ru" && !it.isNetworkConnectionRequired }
                ?.maxByOrNull { it.quality }
            if (best != null) t.voice = best
        } catch (_: Exception) {
        }
    }

    private fun finish(id: String?) {
        if (id != null && id == curId) {
            val cb = onDone
            onDone = null
            cb?.invoke()
        }
    }

    fun speak(text: String, volume: Float, onWord: () -> Unit, onDone: () -> Unit) {
        this.onWord = onWord
        this.onDone = onDone
        val t = tts
        if (!ready || t == null) {
            main.post { this.onDone?.invoke(); this.onDone = null }
            return
        }
        counter += 1
        val id = "u$counter"
        curId = id
        val params = Bundle()
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0.05f, 1f))
        t.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
    }

    fun stop() {
        onDone = null
        try { tts?.stop() } catch (_: Exception) {}
    }

    fun shutdown() {
        onDone = null
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null
    }
}
