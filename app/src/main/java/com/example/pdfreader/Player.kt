package com.example.pdfreader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

data class PlayState(
    val bookId: String? = null,
    val doc: Doc? = null,
    val sentence: Int = 0,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val speed: Float = 1f,
    val voice: Int = 0,
    val sleepAt: Long? = null,
    val sleepAtChapterEnd: Boolean = false,
    val error: String? = null,
)

/** Synthesises sentences a little ahead of the listener and streams them. Call from the main thread. */
object Player {
    val state = MutableStateFlow(PlayState())
    /** How far through the current sentence playback is, 0–1. */
    val fraction = MutableStateFlow(0f)
    /** The voice whose sample is being played, if any. */
    val previewing = MutableStateFlow<Int?>(null)
    /** Characters spoken per second at 1x, refined while playing; used for time estimates. */
    var charsPerSecond = 15f; private set

    /** Audio for the part of a sentence between fractions [from] and [to]. */
    private class Clip(val sentence: Int, val samples: FloatArray, val gap: Int, val from: Float, val to: Float)
    private class Segment(val clip: Clip, val start: Long) {
        val sentence = clip.sentence
        val speech = clip.samples.size
        val end = start + speech + clip.gap
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: Context
    private val prefs by lazy { app.getSharedPreferences("player", Context.MODE_PRIVATE) }
    private val audio by lazy { app.getSystemService(AudioManager::class.java) }
    private val voicing = AtomicInteger()
    /** Clips that are ready but not yet being written out. */
    @Volatile private var ahead = AtomicInteger()
    /** True while playback has little audio in hand and should have the voice to itself. */
    val needsVoice get() = state.value.buffering || (voicing.get() > 0 && ahead.get() < 2)
    private var job: Job? = null
    private var track: AudioTrack? = null
    private var preview: Job? = null
    private var resumeOnFocus = false

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocus) play()
                    AudioManager.AUDIOFOCUS_LOSS -> pause()
                    else -> { val was = state.value.playing; pause(); resumeOnFocus = was }
                }
            }.build()
    }

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        VoiceModel.init(app)
        state.update { it.copy(speed = prefs.getFloat("speed", 1f), voice = prefs.getInt("voice", 0)) }
        // Headphones unplugged: don't switch to the loudspeaker.
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = pause()
        }, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    suspend fun open(book: Book) {
        if (state.value.bookId == book.id && state.value.doc != null) return
        val doc = withContext(Dispatchers.IO) { Library.load(book) }
        close()
        fraction.value = 0f
        state.update { it.copy(bookId = book.id, doc = doc, sentence = book.sentence.coerceIn(0, maxOf(0, doc.sentences.size - 1)), error = null) }
        Library.change(book.id) { it.copy(opened = System.currentTimeMillis()) }
    }

    fun close() {
        pause(); stopJob(); preview?.cancel()
        audio.abandonAudioFocusRequest(focus)
        state.update { it.copy(bookId = null, doc = null, sentence = 0, sleepAt = null, sleepAtChapterEnd = false) }
    }

    fun toggle() = if (state.value.playing) pause() else play()

    fun play() {
        val s = state.value
        val doc = s.doc ?: return
        if (s.playing || doc.sentences.isEmpty()) return
        if (!VoiceModel.state.value.ready) { VoiceModel.prompt.value = true; return }
        preview?.cancel()
        resumeOnFocus = false
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        state.update { it.copy(playing = true, error = null) }
        PlaybackService.start(app)
        // While the voice is still loading there is no track yet; the running job starts it when ready.
        if (job?.isActive == true) track?.play()
        else start(if (s.sentence >= doc.sentences.size - 1 && fraction.value >= 1f) 0 else s.sentence)
    }

    fun pause() {
        resumeOnFocus = false
        if (!state.value.playing) return
        track?.pause()
        state.update { it.copy(playing = false, buffering = false) }
    }

    fun seekTo(sentence: Int, play: Boolean = state.value.playing) {
        val doc = state.value.doc ?: return
        val target = sentence.coerceIn(0, maxOf(0, doc.sentences.size - 1))
        stopJob()
        fraction.value = 0f
        moveTo(target)
        if (state.value.playing) start(target) else if (play) play()
    }

    /** Carries on from [sentence] of the document's new text. */
    fun replace(id: String, doc: Doc, sentence: Int) {
        Library.change(id) { it.copy(sentence = sentence, sentenceCount = doc.sentences.size) }
        if (state.value.bookId != id) return
        stopJob()
        fraction.value = 0f
        if (doc.sentences.isEmpty()) pause()
        state.update { it.copy(doc = doc, sentence = sentence) }
        if (state.value.playing) start(sentence)
    }

    fun skip(by: Int) = seekTo(state.value.sentence + by)

    fun setSpeed(speed: Float) {
        state.update { it.copy(speed = speed) }
        prefs.edit().putFloat("speed", speed).apply()
        track?.let { applySpeed(it) }
    }

    fun setVoice(voice: Int) {
        state.update { it.copy(voice = voice) }
        prefs.edit().putInt("voice", voice).apply()
        if (state.value.playing) seekTo(state.value.sentence) else { stopJob(); if (VoiceModel.state.value.ready) preview(voice) else VoiceModel.prompt.value = true }
    }

    fun sleepIn(minutes: Int?) = state.update {
        it.copy(sleepAt = minutes?.let { m -> SystemClock.elapsedRealtime() + m * 60_000L }, sleepAtChapterEnd = false)
    }

    fun sleepAtChapterEnd() = state.update { it.copy(sleepAt = null, sleepAtChapterEnd = true) }

    private fun moveTo(sentence: Int) {
        if (state.value.sentence == sentence) return
        state.update { it.copy(sentence = sentence) }
        state.value.bookId?.let { id -> Library.change(id) { it.copy(sentence = sentence) } }
    }

    private fun stopJob() {
        // Silence at once; the job may first have to finish a sentence it is synthesising.
        track?.let { it.pause(); it.flush() }
        track = null
        job?.cancel(); job = null
    }

    private fun applySpeed(t: AudioTrack) {
        runCatching { t.playbackParams = PlaybackParams().setSpeed(state.value.speed).setPitch(1f) }
            .onFailure { Log.w("Player", "Speed not applied", it) }
    }

    private fun newTrack(rate: Int): AudioTrack {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(min * 4, rate * 4)).setTransferMode(AudioTrack.MODE_STREAM).build().also {
                if (Build.VERSION.SDK_INT >= 31) it.setStartThresholdInFrames(rate / 10)
            }
    }

    private fun start(from: Int) {
        val s = state.value
        val doc = s.doc ?: return
        val lang = Library.books.value.find { it.id == s.bookId }?.lang ?: "en"
        state.update { it.copy(buffering = true) }
        job = scope.launch {
            var mine: AudioTrack? = null
            try {
                val rate = Tts.sampleRate(app)
                val t = newTrack(rate).also { mine = it; track = it }
                applySpeed(t)
                if (state.value.playing) t.play()
                stream(doc, from, lang, s.voice, rate, t)
                // Reached the end of the document.
                fraction.value = 1f
                state.update { it.copy(playing = false, buffering = false) }
                audio.abandonAudioFocusRequest(focus)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("Player", "Playback failed", e)
                fraction.value = 0f
                state.update { it.copy(playing = false, buffering = false, error = "Playback failed: ${e.message}") }
            } finally {
                if (track === mine) track = null
                mine?.release()
            }
        }
    }

    private suspend fun stream(doc: Doc, from: Int, lang: String, voice: Int, rate: Int, t: AudioTrack) = coroutineScope {
        val clips = Channel<Clip>(3)
        val segments = CopyOnWriteArrayList<Segment>()
        val ready = AtomicInteger().also { ahead = it }
        val list = doc.sentences

        launch(Dispatchers.Default) {
            for (i in from until list.size) {
                val text = doc.textOf(i)
                // Start speaking sooner by voicing the first sentence clause by clause.
                val parts = if (i == from) TextProcessing.clauses(text) else listOf(text)
                var at = 0
                parts.forEachIndexed { n, part ->
                    val fast = i == from || state.value.speed > 1.5f
                    voicing.incrementAndGet()
                    val samples = try { Tts.speak(app, part, lang, voice, if (fast) Tts.FAST else Tts.FINE) } finally { voicing.decrementAndGet() }
                    val gap = if (n < parts.size - 1) 0.02f else doc.pauseAfter(i)
                    ready.incrementAndGet()
                    clips.send(Clip(i, samples, (rate * gap).toInt(), at.toFloat() / text.length, (at + part.length).toFloat() / text.length))
                    at += part.length
                }
            }
            clips.close()
        }

        val writer = launch(Dispatchers.Default) {
            var written = 0L
            for (clip in clips) {
                ready.decrementAndGet()
                segments += Segment(clip, written)
                for (data in arrayOf(clip.samples, FloatArray(clip.gap))) {
                    var at = 0
                    while (at < data.size) {
                        val n = t.write(data, at, minOf(8192, data.size - at), AudioTrack.WRITE_NON_BLOCKING)
                        if (n < 0) error("audio output error $n")
                        at += n
                        written += n
                        if (n == 0) delay(20)
                    }
                }
            }
        }

        var current: Segment? = null
        while (true) {
            // Track the position being heard, not the position being synthesised.
            val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            while (segments.size > 1 && head >= segments[0].end) segments.removeAt(0)
            val seg = segments.firstOrNull()
            val finishedSeg = seg != null && head >= seg.end
            if (seg != null && seg !== current) {
                val previous = current
                current = seg
                if (previous != null && sleepsBetween(doc, previous.sentence, seg.sentence)) {
                    moveTo(seg.sentence); fraction.value = 0f
                    state.update { it.copy(sleepAtChapterEnd = false) }
                    pause()
                }
                moveTo(seg.sentence)
                if (seg.speech > rate) {
                    val chars = list[seg.sentence].let { it.end - it.start } * (seg.clip.to - seg.clip.from)
                    charsPerSecond = charsPerSecond * 0.9f + 0.1f * (chars * rate.toFloat() / seg.speech)
                }
            }
            if (seg != null) {
                val within = if (seg.speech == 0) 0f else ((head - seg.start).toFloat() / seg.speech).coerceIn(0f, 1f)
                fraction.value = seg.clip.from + (seg.clip.to - seg.clip.from) * within
            }
            val waiting = state.value.playing && (seg == null || finishedSeg) && writer.isActive
            if (state.value.buffering != waiting) state.update { it.copy(buffering = waiting) }
            state.value.sleepAt?.let { if (state.value.playing && SystemClock.elapsedRealtime() >= it) { sleepIn(null); pause() } }
            if (!writer.isActive && (seg == null || finishedSeg)) break
            delay(if (state.value.playing) 50 else 200)
        }
    }

    private fun sleepsBetween(doc: Doc, a: Int, b: Int): Boolean =
        state.value.sleepAtChapterEnd && doc.chapterOf(doc.sentences[a].para) != doc.chapterOf(doc.sentences[b].para)

    private fun preview(voice: Int) {
        preview?.cancel()
        preview = scope.launch {
            var t: AudioTrack? = null
            previewing.value = voice
            try {
                val rate = Tts.sampleRate(app)
                val name = Tts.voices[voice].name
                val samples = Tts.speak(app, "Hi, I'm $name. I can read your books and documents aloud.", "en", voice)
                t = newTrack(rate).also { it.play() }
                var at = 0
                val padded = samples + FloatArray(rate / 4)
                while (at < padded.size) {
                    val n = t.write(padded, at, minOf(8192, padded.size - at), AudioTrack.WRITE_NON_BLOCKING)
                    if (n < 0) break
                    at += n
                    if (n == 0) delay(20)
                }
                while (t.playbackHeadPosition < samples.size) delay(50)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("Player", "Preview failed", e)
                state.update { it.copy(error = "Couldn't play that voice: ${e.message}") }
            } finally { t?.release(); if (previewing.value == voice) previewing.value = null }
        }
    }
}
