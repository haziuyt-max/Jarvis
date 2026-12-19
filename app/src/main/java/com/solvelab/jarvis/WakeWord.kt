package com.solvelab.jarvis

import android.content.Context
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Offline "Jarvis" wake-word detector using Vosk.
 * The small English model (~40 MB) is downloaded once on first setup.
 */
class WakeWord(private val ctx: Context, private val onWake: () -> Unit) {

    companion object {
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        private const val MODEL_DIR = "vosk-model-small-en-us-0.15"
        private const val GRAMMAR = "[\"jarvis\", \"hey jarvis\", \"[unk]\"]"

        fun modelFolder(ctx: Context) = File(ctx.filesDir, "vosk/$MODEL_DIR")
        fun isModelReady(ctx: Context) = File(modelFolder(ctx), "am").exists() ||
            File(modelFolder(ctx), "conf").exists()

        /** Downloads and unzips the model. Call from a background thread. */
        fun downloadModel(ctx: Context, progress: (Int) -> Unit) {
            val base = File(ctx.filesDir, "vosk").apply { mkdirs() }
            val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: 41_000_000L
            val zipFile = File(base, "model.zip")
            conn.inputStream.use { input ->
                FileOutputStream(zipFile).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var read = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        val pct = (read * 100 / total).toInt().coerceAtMost(99)
                        if (pct != lastPct) { lastPct = pct; progress(pct) }
                    }
                }
            }
            ZipInputStream(zipFile.inputStream()).use { zip ->
                val root = base.canonicalPath
                while (true) {
                    val e = zip.nextEntry ?: break
                    val out = File(base, e.name)
                    if (!out.canonicalPath.startsWith(root)) continue // zip-slip guard
                    if (e.isDirectory) out.mkdirs()
                    else {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { zip.copyTo(it) }
                    }
                }
            }
            zipFile.delete()
            progress(100)
        }
    }

    private var model: Model? = null
    private var service: SpeechService? = null

    fun start(): Boolean {
        if (service != null) return true
        if (!isModelReady(ctx)) return false
        return try {
            if (model == null) model = Model(modelFolder(ctx).absolutePath)
            val rec = Recognizer(model, 16000f, GRAMMAR)
            service = SpeechService(rec, 16000f).also {
                it.startListening(object : RecognitionListener {
                    override fun onPartialResult(hypothesis: String?) = check(hypothesis)
                    override fun onResult(hypothesis: String?) = check(hypothesis)
                    override fun onFinalResult(hypothesis: String?) {}
                    override fun onError(exception: Exception?) {}
                    override fun onTimeout() {}
                })
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun check(json: String?) {
        if (json != null && json.contains("jarvis")) {
            stop()
            onWake()
        }
    }

    fun stop() {
        service?.let {
            try { it.stop(); it.shutdown() } catch (_: Exception) {}
        }
        service = null
    }

    fun release() {
        stop()
        model?.close()
        model = null
    }
}
