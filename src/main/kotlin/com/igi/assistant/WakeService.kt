package com.igi.assistant

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Главный сервис. Слушает микрофон локально (Vosk), ждёт слово «Иджи»,
 * показывает ромб, принимает команду, думает, отвечает голосом.
 * Все переходы состояний выполняются в главном потоке.
 */
class WakeService : Service() {
    companion object {
        const val ACTION_ACTIVATE = "com.igi.assistant.ACTIVATE"
        const val ACTION_REFRESH = "com.igi.assistant.REFRESH"
        const val ACTION_STOP = "com.igi.assistant.STOP"
        private const val CHANNEL = "igi_listen"
        private const val NOTIF_ID = 1

        private fun send(ctx: Context, i: Intent) {
            try {
                ctx.startForegroundService(i)
            } catch (e: Exception) {
                Shared.status = "Система не дала запустить службу: " + e.message
            }
        }

        fun start(ctx: Context) = send(ctx, Intent(ctx, WakeService::class.java))
        fun refresh(ctx: Context) = send(ctx, Intent(ctx, WakeService::class.java).setAction(ACTION_REFRESH))
        fun activate(ctx: Context, source: String) =
            send(ctx, Intent(ctx, WakeService::class.java).setAction(ACTION_ACTIVATE).putExtra("source", source))

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, WakeService::class.java))
        }
    }

    private enum class St { IDLE, LISTENING, THINKING, FOUND, ERROR }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var overlay: Overlay
    private lateinit var speaker: Speaker

    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var needReset = false
    private var model: Model? = null
    private var audioThread: Thread? = null

    private var st = St.IDLE
    private var speaking = false
    private var followUp = false
    private var prompted = false
    private val history = ArrayList<Pair<String, String>>()
    private var idleRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        overlay = Overlay(this)
        speaker = Speaker(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Прослушивание слова Иджи", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Shared.status = "Нет разрешения на микрофон"
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val n = buildNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            Shared.status = "Не удалось запустить службу: " + e.message
            stopSelf()
            return START_NOT_STICKY
        }
        ensureRunning()
        when (intent?.action) {
            ACTION_ACTIVATE -> {
                val src = intent?.getStringExtra("source") ?: "gesture"
                main.post { activate(src) }
            }
            ACTION_REFRESH -> applyStrip()
            else -> {}
        }
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Иджи")
            .setContentText("Жду слово «Иджи»")
            .setSmallIcon(R.drawable.ic_stat)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    private fun applyStrip() {
        if (Prefs.stripEnabled(this)) {
            overlay.showStrip(Prefs.stripVisible(this)) { activate("gesture") }
        } else {
            overlay.hideStrip()
        }
    }

    private fun ensureRunning() {
        if (running) return
        running = true
        applyStrip()
        Shared.status = "Загружаю модель распознавания..."
        val th = Thread { audioLoop() }
        th.name = "igi-audio"
        audioThread = th
        th.start()
    }

    // ------------------------------------------------------------------ звук и распознавание

    private fun audioLoop() {
        var recognizer: Recognizer? = null
        var rec: AudioRecord? = null
        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            val m = model ?: Model(VoskLoader.ensure(this)).also { model = it }
            val r = Recognizer(m, 16000f)
            recognizer = r
            val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val ar = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 16000) * 2
            )
            rec = ar
            if (ar.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("микрофон недоступен")
            ar.startRecording()
            Shared.status = "Жду слово «Иджи»"
            val buf = ShortArray(1600)
            while (running) {
                val n = ar.read(buf, 0, buf.size)
                if (n <= 0) {
                    Thread.sleep(20)
                    continue
                }
                if (paused) continue
                if (needReset) {
                    r.reset()
                    needReset = false
                }
                var sum = 0.0
                for (i in 0 until n) sum += buf[i].toDouble() * buf[i].toDouble()
                val rms = sqrt(sum / n)
                overlay.setLevel(min(1f, (rms / 6000.0).toFloat()))
                if (r.acceptWaveForm(buf, n)) {
                    val txt = JSONObject(r.result).optString("text")
                    if (txt.isNotBlank()) main.post { onFinal(txt) }
                } else {
                    val p = JSONObject(r.partialResult).optString("partial")
                    if (p.isNotBlank()) main.post { onPartial(p) }
                }
            }
        } catch (e: Throwable) {
            Shared.status = "Ошибка: " + (e.message ?: e.javaClass.simpleName)
        } finally {
            try { rec?.stop() } catch (_: Exception) {}
            try { rec?.release() } catch (_: Exception) {}
            try { recognizer?.close() } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------ логика диалога (главный поток)

    private fun onPartial(text: String) {
        Shared.lastHeard = text
        if (st == St.IDLE && Wake.find(text) != null) activate("voice")
    }

    private fun onFinal(text: String) {
        Shared.lastHeard = text
        when (st) {
            St.IDLE -> {
                if (Wake.find(text) != null) {
                    activate("voice")
                    handleCommand(Wake.strip(text))
                }
            }
            St.LISTENING -> handleCommand(Wake.strip(text))
            St.FOUND -> if (followUp && !speaking) handleCommand(Wake.strip(text))
            else -> {}
        }
    }

    private fun visual(s: St): VisualState = when (s) {
        St.THINKING -> VisualState.THINKING
        St.FOUND -> VisualState.FOUND
        St.ERROR -> VisualState.ERROR
        else -> VisualState.LISTENING
    }

    private fun setState(s: St, text: String) {
        st = s
        overlay.show(visual(s), text)
    }

    private fun scheduleIdle(ms: Long, action: () -> Unit) {
        cancelIdle()
        val r = Runnable { action() }
        idleRunnable = r
        main.postDelayed(r, ms)
    }

    private fun cancelIdle() {
        idleRunnable?.let { main.removeCallbacks(it) }
        idleRunnable = null
    }

    private fun activate(source: String) {
        if (st != St.IDLE) return
        if (!overlay.canDraw()) {
            Shared.status = "Нет разрешения «Поверх других окон»"
            return
        }
        cancelIdle()
        followUp = false
        prompted = false
        setState(St.LISTENING, "Слушаю...")
        beep()
        if (source != "voice") {
            prompted = true
            speakText("Слушаю вас") { listenTimeout() }
        } else {
            listenTimeout()
        }
    }

    private fun listenTimeout() {
        scheduleIdle(9000) {
            if (st == St.LISTENING) {
                setState(St.ERROR, "Не удалось распознать запрос")
                scheduleIdle(1800) { deactivate() }
            }
        }
    }

    private fun handleCommand(cmd: String) {
        if (cmd.isBlank()) {
            if (!prompted && st == St.LISTENING) {
                prompted = true
                speakText("Слушаю вас") { listenTimeout() }
            }
            return
        }
        cancelIdle()
        process(cmd)
    }

    private fun process(cmd: String) {
        setState(St.THINKING, "Думаю...")
        followUp = false
        val h = ArrayList(history)
        val app = applicationContext
        worker.execute {
            val reply = try {
                Brain.answer(app, cmd, h)
            } catch (e: Exception) {
                Brain.Reply("Нет связи. Попробуй ещё раз", false)
            }
            main.post { onReply(cmd, reply) }
        }
    }

    private fun onReply(cmd: String, reply: Brain.Reply) {
        if (st != St.THINKING) return
        if (reply.ok) {
            history.add(Pair(cmd, reply.text))
            if (history.size > 6) history.removeAt(0)
            setState(St.FOUND, shorten(reply.text))
        } else {
            setState(St.ERROR, shorten(reply.text))
        }
        val ok = reply.ok
        speakText(reply.text) {
            followUp = ok
            scheduleIdle(if (ok) 7000L else 1500L) { deactivate() }
        }
    }

    private fun shorten(s: String): String = if (s.length <= 80) s else s.substring(0, 77) + "..."

    private fun deactivate() {
        cancelIdle()
        speaker.stop()
        speaking = false
        followUp = false
        history.clear()
        st = St.IDLE
        overlay.hide()
        main.postDelayed({
            needReset = true
            paused = false
        }, 300)
        Shared.status = "Жду слово «Иджи»"
    }

    private fun speakText(text: String, after: () -> Unit) {
        speaking = true
        paused = true
        val vol = Prefs.volume(this) / 100f
        speaker.speak(text, vol, { overlay.pulse() }) {
            speaking = false
            main.postDelayed({
                needReset = true
                paused = false
            }, 350)
            after()
        }
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 35)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 120)
            main.postDelayed({ tg.release() }, 500)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        running = false
        cancelIdle()
        try { speaker.shutdown() } catch (_: Exception) {}
        overlay.hide()
        overlay.hideStrip()
        worker.shutdownNow()
        val th = audioThread
        Thread {
            try { th?.join(1500) } catch (_: Exception) {}
            try { model?.close() } catch (_: Exception) {}
            model = null
        }.start()
        Shared.status = "Остановлен"
        super.onDestroy()
    }
}
