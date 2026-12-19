package com.solvelab.jarvis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The heart of Jarvis: waits for "Jarvis", listens to your command,
 * asks Gemini what to do, controls the phone, and talks back.
 */
class JarvisService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_LISTEN = "listen"
        const val ACTION_TEXT = "text"
        const val EXTRA_TEXT = "text"
        private const val CHANNEL = "jarvis"
        private const val MAX_STEPS = 10

        @Volatile var running = false
        /** MainActivity shows this status line. */
        @Volatile var statusListener: ((String) -> Unit)? = null

        fun send(ctx: Context, action: String, text: String? = null) {
            val i = Intent(ctx, JarvisService::class.java).setAction(action)
            if (text != null) i.putExtra(EXTRA_TEXT, text)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs
    private lateinit var brain: Brain
    private lateinit var actions: Actions
    private var wake: WakeWord? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    @Volatile private var busy = false
    private val utteranceId = AtomicInteger()
    private val pendingSpeech = AtomicInteger()
    @Volatile private var speechDone: CountDownLatch? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        brain = Brain(prefs)
        actions = Actions(this)
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.UK
                // Prefer a natural, high-quality voice if the phone has one
                tts?.voices?.filter { it.locale.language == "en" && !it.isNetworkConnectionRequired }
                    ?.maxByOrNull { it.quality }?.let { tts?.voice = it }
                tts?.setSpeechRate(prefs.speechRate)
            }
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = finishedOne()
            @Deprecated("Deprecated in Java") override fun onError(id: String?) = finishedOne()
        })
        wake = WakeWord(this) { main.post { onWakeWord() } }
    }

    private fun finishedOne() {
        if (pendingSpeech.decrementAndGet() <= 0) speechDone?.countDown()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        running = true
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); return START_NOT_STICKY }
            ACTION_LISTEN -> main.post { if (!busy) onWakeWord(silent = false) }
            ACTION_TEXT -> intent.getStringExtra(EXTRA_TEXT)?.let { t -> main.post { if (!busy) handleCommand(t) } }
            else -> main.post { goIdle() }
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Jarvis", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val talk = PendingIntent.getService(this, 1,
            Intent(this, JarvisService::class.java).setAction(ACTION_LISTEN), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2,
            Intent(this, JarvisService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val text = if (prefs.wakeWordEnabled && WakeWord.isModelReady(this)) "Say \"Jarvis\" anytime" else "Tap Talk to give a command"
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Jarvis is online")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Talk", talk).build())
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, n)
    }

    private fun status(s: String) = main.post { statusListener?.invoke(s) }

    /** Waiting for "Jarvis". */
    private fun goIdle() {
        busy = false
        if (prefs.wakeWordEnabled && wake?.start() == true) status("Listening for \"Jarvis\"…")
        else status("Ready. Tap Talk to give a command.")
    }

    private fun onWakeWord(silent: Boolean = false) {
        if (busy) return
        busy = true
        wake?.stop()
        if (!silent) beep()
        main.postDelayed({ listenForCommand() }, 250)
    }

    private fun beep() = try {
        ToneGenerator(AudioManager.STREAM_MUSIC, 70).startTone(ToneGenerator.TONE_PROP_ACK, 150)
    } catch (_: Exception) {}

    /** Uses the phone's speech recognizer (Google) to hear the command. */
    private fun listenForCommand() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            speakThen("Speech recognition is not available on this phone. Please install the Google app.") { goIdle() }
            return
        }
        status("Listening…")
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (text.isNullOrBlank()) goIdle() else handleCommand(text)
                }
                override fun onError(error: Int) {
                    status("Didn't catch that.")
                    goIdle()
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { status("Thinking…") }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.language)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            })
        }
    }

    /** The agent loop: Gemini plans, phone acts, Gemini checks the new screen, repeat. */
    private fun handleCommand(text: String) {
        busy = true
        wake?.stop()
        status("You: $text")
        if (prefs.apiKey.isBlank()) {
            speakThen("Please add your Gemini API key in the Jarvis app settings first.") { goIdle() }
            return
        }
        worker.execute {
            var listenAfter = false
            try {
                DeviceInfo.refresh(this)
                val a11y = JarvisAccessibility.instance
                var reply: JSONObject = brain.command(text, a11y?.readScreen())
                var step = 0
                while (true) {
                    val say = reply.optString("say").trim()
                    if (say.isNotEmpty()) { speak(say); status("Jarvis: $say") }

                    val list = reply.optJSONArray("actions")
                    val results = mutableListOf<String>()
                    if (list != null) for (i in 0 until list.length()) {
                        val r = actions.run(list.getJSONObject(i))
                        results.add(r)
                        Thread.sleep(350)
                    }

                    listenAfter = reply.optBoolean("listen", false)
                    val done = reply.optBoolean("done", true)
                    if (done || listenAfter || ++step >= MAX_STEPS) break

                    Thread.sleep(1300) // let the new screen load
                    DeviceInfo.refresh(this)
                    reply = brain.continueWith(results.joinToString("; ").ifEmpty { "none" },
                        JarvisAccessibility.instance?.readScreen())
                }
            } catch (e: Exception) {
                val msg = e.message ?: "unknown error"
                speak(if (msg.contains("Unable to resolve host") || msg.contains("timeout", true))
                    "I can't reach the internet right now." else "Sorry, something went wrong. $msg".take(200))
            }
            waitForSpeech()
            main.post { if (listenAfter) { busy = false; onWakeWord(silent = true) } else goIdle() }
        }
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        if (pendingSpeech.getAndIncrement() == 0) speechDone = CountDownLatch(1)
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "u${utteranceId.incrementAndGet()}")
    }

    private fun waitForSpeech() {
        if (pendingSpeech.get() > 0) speechDone?.await(60, TimeUnit.SECONDS)
        pendingSpeech.set(0)
    }

    private fun speakThen(text: String, then: () -> Unit) {
        worker.execute {
            speak(text)
            waitForSpeech()
            main.post(then)
        }
    }

    private fun shutdown() {
        running = false
        wake?.release()
        recognizer?.destroy()
        tts?.stop()
        status("Jarvis is off.")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        wake?.release()
        recognizer?.destroy()
        tts?.shutdown()
        worker.shutdownNow()
        super.onDestroy()
    }
}
