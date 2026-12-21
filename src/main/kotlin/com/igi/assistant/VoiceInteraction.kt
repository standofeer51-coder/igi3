package com.igi.assistant

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** Иджи как системный ассистент: запускает прослушивание после перезагрузки и по системному вызову. */
class IgiVoiceService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        if (Prefs.enabled(this)) WakeService.start(this)
    }
}

class IgiSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = IgiSession(this)
}

class IgiSession(ctx: Context) : VoiceInteractionSession(ctx) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        WakeService.activate(context, "system")
        Handler(Looper.getMainLooper()).postDelayed({
            try { hide() } catch (_: Throwable) {}
        }, 50)
    }
}

/** Заглушка, которую требует Android для сервиса ассистента. Сама ничего не распознаёт. */
class IgiRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: RecognitionService.Callback?) {
        try { listener?.error(SpeechRecognizer.ERROR_CLIENT) } catch (_: Exception) {}
    }

    override fun onCancel(listener: RecognitionService.Callback?) {}

    override fun onStopListening(listener: RecognitionService.Callback?) {}
}
