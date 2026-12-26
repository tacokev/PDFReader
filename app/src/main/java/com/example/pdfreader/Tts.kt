package com.example.pdfreader

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class Voice(val id: Int, val name: String, val detail: String)

/** The on-device voice model (Supertonic 3), loaded once and used by one caller at a time. */
object Tts {
    /** Speaker ids follow the sorted order of the model's voice styles: F1–F5, then M1–M5. */
    val voices = listOf("Ava", "Clara", "Maya", "June", "Nora").mapIndexed { i, n -> Voice(i, n, "Female ${i + 1}") } +
        listOf("Owen", "Felix", "Miles", "Theo", "Jack").mapIndexed { i, n -> Voice(i + 5, n, "Male ${i + 1}") }

    /** Refinement passes: more sounds better, fewer is faster. */
    const val FAST = 5
    const val FINE = 8
    private val lock = Mutex()
    private var engine: OfflineTts? = null

    suspend fun sampleRate(ctx: Context) = lock.withLock { withContext(Dispatchers.Default) { load(ctx).sampleRate() } }

    /** Returns mono samples, or an empty array when there is nothing to say. */
    suspend fun speak(ctx: Context, text: String, lang: String, voice: Int, steps: Int = FINE): FloatArray {
        val say = TextProcessing.speakable(text)
        if (say.isEmpty()) return FloatArray(0)
        return lock.withLock {
            withContext(Dispatchers.Default) {
                ensureActive()
                generate(load(ctx), say, lang, voice, steps)
            }
        }
    }

    /** A second copy of the voice, for making audio in parallel. Takes about 250 MB until closed; for one caller at a time. */
    class Extra(ctx: Context) : AutoCloseable {
        private val engine = create(ctx, 2)
        fun speak(text: String, lang: String, voice: Int, steps: Int): FloatArray {
            val say = TextProcessing.speakable(text)
            return if (say.isEmpty()) FloatArray(0) else generate(engine, say, lang, voice, steps)
        }
        override fun close() = engine.release()
    }

    private fun generate(tts: OfflineTts, say: String, lang: String, voice: Int, steps: Int): FloatArray {
        val t = System.nanoTime()
        val audio = tts.generateWithConfig(say, GenerationConfig(sid = voice, speed = 1f, numSteps = steps, extra = mapOf("lang" to lang)))
        val took = (System.nanoTime() - t) / 1e9
        val length = audio.samples.size.toDouble() / audio.sampleRate
        Log.i("Tts", "steps=$steps chars=%d audio=%.2fs took=%.2fs rtf=%.3f".format(say.length, length, took, took / length))
        return audio.samples
    }

    private fun load(ctx: Context): OfflineTts = engine ?: create(ctx, 4).also { engine = it }

    private fun create(ctx: Context, threads: Int): OfflineTts {
        val t = System.nanoTime()
        val d = VoiceModel.dir(ctx).path
        return OfflineTts(null, OfflineTtsConfig(OfflineTtsModelConfig(
            supertonic = OfflineTtsSupertonicModelConfig(
                durationPredictor = "$d/duration_predictor.int8.onnx",
                textEncoder = "$d/text_encoder.int8.onnx",
                vectorEstimator = "$d/vector_estimator.int8.onnx",
                vocoder = "$d/vocoder.int8.onnx",
                ttsJson = "$d/tts.json",
                unicodeIndexer = "$d/unicode_indexer.bin",
                voiceStyle = "$d/voice.bin",
            ),
            numThreads = threads,
        ))).also {
            Log.i("Tts", "loaded in %.2fs, rate=%d voices=%d".format((System.nanoTime() - t) / 1e9, it.sampleRate(), it.numSpeakers()))
        }
    }
}
