package com.example.pdfreader

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

data class ExportState(
    val bookId: String? = null,
    val title: String = "",
    /** 0–1 while a file is being made, otherwise null. */
    val progress: Float? = null,
    /** Estimated seconds until the file is ready, once that can be told. */
    val left: Int? = null,
    val saved: Uri? = null,
    val error: String? = null,
) {
    val running get() = progress != null
}

/** A title made safe to use as the name of an audio file. */
fun exportFileName(title: String) = title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]+"""), " ").replace(Regex("\\s+"), " ")
    .trim(' ', '.').take(80).trimEnd().ifEmpty { "Audio" } + ".m4a"

/** Saves a document's speech as an audio file that other apps can play. Call from the main thread. */
object AudioExport {
    const val BIT_RATE = 96_000
    val folder = "${Environment.DIRECTORY_MUSIC}/PDF Reader"
    val state = MutableStateFlow(ExportState())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    @Volatile private var stopReason: String? = null

    fun seconds(doc: Doc, range: IntRange) = (doc.charsFrom(range.first) - doc.charsFrom(range.last + 1)) / Player.charsPerSecond
    fun bytes(seconds: Float) = (seconds * BIT_RATE / 8).toLong()

    fun start(ctx: Context, book: Book, doc: Doc, range: IntRange, title: String) {
        if (state.value.running || range.isEmpty()) return
        if (!VoiceModel.state.value.ready) { VoiceModel.prompt.value = true; return }
        val app = ctx.applicationContext
        val voice = Player.state.value.voice
        stopReason = null
        state.value = ExportState(book.id, title, 0f)
        job = scope.launch {
            // Finished files move to shared storage, so an interrupted one never shows up in other apps.
            val dir = File(app.cacheDir, "export")
            try {
                dir.deleteRecursively(); dir.mkdirs()
                val needed = bytes(seconds(doc, range)) * 2 + 50_000_000
                if (dir.usableSpace < needed) throw IOException("Not enough free space. ${needed / 1_000_000} MB is needed.")
                val file = File(dir, "audio.m4a")
                synthesise(app, doc, range, book.lang, voice, file)
                val uri = publish(app, file, exportFileName(title))
                state.value = ExportState(book.id, title, saved = uri)
            } catch (e: CancellationException) {
                state.value = ExportState(book.id, title, error = stopReason)
                throw e
            } catch (e: Throwable) {
                Log.e("AudioExport", "Export failed", e)
                state.value = ExportState(book.id, title, error = e.message ?: "The audio couldn't be saved.")
            } finally { dir.deleteRecursively() }
        }
        ExportService.start(app)
    }

    /** Stops after the sentence being voiced; [why] is shown to the user. */
    fun cancel(why: String? = null) { stopReason = why; job?.cancel() }

    fun view(uri: Uri): Intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private suspend fun synthesise(app: Context, doc: Doc, range: IntRange, lang: String, voice: Int, file: File) {
        val rate = Tts.sampleRate(app)
        val total = maxOf(1, doc.charsFrom(range.first) - doc.charsFrom(range.last + 1)).toFloat()
        val extras = mutableListOf<Tts.Extra>()
        try {
            repeat(minOf(extraVoices(app), range.count() - 1)) { extras += Tts.Extra(app) }
            AacWriter(file, rate).use { out ->
                val began = SystemClock.elapsedRealtime()
                // Leaving this scope waits for sentences still being voiced, so the extra voices can be closed after it.
                coroutineScope {
                    // Each voice takes the next sentence as soon as it is free; the results are written in order.
                    val idle = Channel<Tts.Extra?>(extras.size + 1)
                    idle.send(null) // The voice shared with playback.
                    extras.forEach { idle.send(it) }
                    val turn = Mutex()
                    val sentences = Channel<Deferred<FloatArray>>(4)
                    launch {
                        for (i in range) {
                            val extra = idle.receive()
                            sentences.send(async {
                                val text = doc.textOf(i)
                                suspend fun speak() = extra?.speak(text, lang, voice, Tts.FAST) ?: Tts.speak(app, text, lang, voice, Tts.FAST)
                                // Listening comes first: meanwhile voice one sentence at a time, and only when playback has enough ready.
                                val samples = if (!Player.state.value.playing) speak() else turn.withLock {
                                    while (Player.needsVoice) delay(100)
                                    speak()
                                }
                                idle.send(extra)
                                samples
                            })
                        }
                        sentences.close()
                    }
                    var i = range.first
                    for (samples in sentences) {
                        out.write(samples.await())
                        out.write(FloatArray((rate * doc.pauseAfter(i)).toInt()))
                        i++
                        val progress = (doc.charsFrom(range.first) - doc.charsFrom(i)) / total
                        val seconds = (SystemClock.elapsedRealtime() - began) / 1000f
                        state.update { it.copy(progress = progress, left = if (seconds < 8 || progress <= 0f) null else (seconds * (1 - progress) / progress).toInt()) }
                    }
                }
                out.finish()
            }
        } finally { extras.forEach { it.close() } }
    }

    /** More voices at once are faster but need memory. */
    private fun extraVoices(app: Context): Int {
        val memory = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return when { memory.lowMemory -> 0; memory.totalMem > 7_000_000_000 -> 2; memory.totalMem > 5_000_000_000 -> 1; else -> 0 }
    }

    private suspend fun publish(app: Context, file: File, name: String): Uri {
        val resolver = app.contentResolver
        val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw IOException("The audio couldn't be saved.")
        try {
            val context = kotlin.coroutines.coroutineContext
            (resolver.openOutputStream(uri) ?: throw IOException("The audio couldn't be saved.")).use { out ->
                file.inputStream().use { input ->
                    val buf = ByteArray(256 * 1024)
                    while (true) { context.ensureActive(); val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }
}

/** Encodes mono samples as AAC in an MP4 file. The file is only playable after [finish]. */
class AacWriter(file: File, private val rate: Int) : AutoCloseable {
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val codec = try {
        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { c ->
            try {
                c.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, AudioExport.BIT_RATE)
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                c.start()
            } catch (e: Throwable) { c.release(); throw e }
        }
    } catch (e: Throwable) { muxer.release(); throw e }
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var written = 0L
    private val time get() = written * 1_000_000 / rate

    fun write(samples: FloatArray) {
        var at = 0
        while (at < samples.size) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val buffer = codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                val n = minOf(buffer.remaining(), samples.size - at)
                repeat(n) { buffer.put((samples[at + it].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()) }
                codec.queueInputBuffer(i, 0, n * 2, time, 0)
                at += n; written += n
            }
            drain(false)
        }
    }

    fun finish() {
        while (true) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) { codec.queueInputBuffer(i, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM); break }
            drain(false)
        }
        drain(true)
        muxer.stop()
    }

    private fun drain(toEnd: Boolean) {
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (toEnd) 10_000 else 0)
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) { if (toEnd) continue else return }
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(codec.outputFormat); muxer.start() }
            if (i < 0) continue
            // The codec's setup data already went to the muxer with the format.
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(i)!!, info)
            codec.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    override fun close() {
        codec.release()
        // Releasing an unfinished file may complain; the file is thrown away then.
        runCatching { muxer.release() }
    }
}
