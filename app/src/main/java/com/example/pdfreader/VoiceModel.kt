package com.example.pdfreader

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ModelState(val ready: Boolean = false, val downloading: Boolean = false, val progress: Float = 0f, val error: String? = null)

/** The voice files: fetched once from a pinned revision, checked, then used offline. */
object VoiceModel {
    private class Item(val name: String, val size: Long, val sha256: String)

    private const val BASE = "https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11/resolve/" +
        "cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4/"
    private val items = listOf(
        Item("tts.json", 8253, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"),
        Item("unicode_indexer.bin", 262144, "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30"),
        Item("voice.bin", 517168, "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8"),
        Item("duration_predictor.int8.onnx", 3700147, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
        Item("vocoder.int8.onnx", 25991073, "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152"),
        Item("text_encoder.int8.onnx", 36416150, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
        Item("vector_estimator.int8.onnx", 78400833, "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd"),
    )
    private val total = items.sumOf { it.size }
    val megabytes = (total / 1_000_000).toInt()

    val state = MutableStateFlow(ModelState())
    /** True while the download sheet should be on screen. */
    val prompt = MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    // Not backed up: it is large and can always be fetched again.
    fun dir(ctx: Context) = File(ctx.noBackupFilesDir, "supertonic")

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        if (state.value.ready || state.value.downloading) return
        // A file gets its final name only once its checksum has matched.
        val ready = items.all { File(dir(app), it.name).length() == it.size }
        state.value = ModelState(ready = ready, progress = done(app) / total.toFloat())
    }

    private fun done(ctx: Context) = items.sumOf { i ->
        val f = File(dir(ctx), i.name)
        if (f.exists()) f.length() else File(dir(ctx), i.name + ".part").length()
    }

    fun download(ctx: Context) {
        if (state.value.ready || job?.isActive == true) return
        val app = ctx.applicationContext
        state.update { it.copy(downloading = true, error = null) }
        job = scope.launch {
            try {
                val dir = dir(app).apply { mkdirs() }
                val missing = total - done(app)
                if (dir.usableSpace < missing + 50_000_000) throw IOException("Not enough free space. ${missing / 1_000_000 + 50} MB is needed.")
                for (item in items) {
                    val file = File(dir, item.name)
                    if (file.length() == item.size) continue
                    fetch(app, item, File(dir, item.name + ".part"), file) { ensureActive() }
                }
                state.value = ModelState(ready = true, progress = 1f)
            } catch (e: CancellationException) {
                state.update { it.copy(downloading = false) }
                throw e
            } catch (e: Exception) {
                Log.w("VoiceModel", "Download failed", e)
                val why = when (e) {
                    is java.net.UnknownHostException, is java.net.SocketException, is java.net.SocketTimeoutException, is javax.net.ssl.SSLException ->
                        "The connection was lost. Try again to carry on where it stopped."
                    else -> e.message ?: "The download failed."
                }
                state.update { it.copy(downloading = false, error = why) }
            }
        }
    }

    fun cancel() { job?.cancel() }

    private fun fetch(ctx: Context, item: Item, part: File, file: File, check: () -> Unit) {
        if (part.length() > item.size) part.delete()
        if (part.length() < item.size) {
            val have = part.length()
            val c = URL(BASE + item.name).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 20000
            c.setRequestProperty("Accept-Encoding", "identity")
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            try {
                val code = c.responseCode
                if (code != 200 && code != 206) throw IOException("The voice server answered with error $code.")
                c.inputStream.use { input ->
                    // A server that ignores the range sends the whole file again.
                    FileOutputStream(part, code == 206).use { out ->
                        val buf = ByteArray(128 * 1024)
                        var shown = 0L
                        while (true) {
                            check()
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n)
                            shown += n
                            if (shown > 500_000) { shown = 0; state.update { it.copy(progress = done(ctx) / total.toFloat()) } }
                        }
                    }
                }
            } finally { c.disconnect() }
        }
        if (part.length() < item.size) throw java.net.SocketException("Connection closed early")
        val digest = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { s -> val b = ByteArray(128 * 1024); while (true) { val n = s.read(b); if (n < 0) break; digest.update(b, 0, n) } }
        if (digest.digest().joinToString("") { "%02x".format(it) } != item.sha256) {
            part.delete()
            throw IOException("A voice file arrived damaged. Try again.")
        }
        if (!part.renameTo(file)) throw IOException("The voice files couldn't be saved.")
        state.update { it.copy(progress = done(ctx) / total.toFloat()) }
    }
}
