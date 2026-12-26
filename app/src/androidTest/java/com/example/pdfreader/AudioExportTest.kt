package com.example.pdfreader

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class AudioExportTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun seconds(open: (MediaExtractor) -> Unit): Double {
        val x = MediaExtractor()
        try {
            open(x)
            assertEquals(1, x.trackCount)
            val f = x.getTrackFormat(0)
            assertEquals(MediaFormat.MIMETYPE_AUDIO_AAC, f.getString(MediaFormat.KEY_MIME))
            return f.getLong(MediaFormat.KEY_DURATION) / 1e6
        } finally { x.release() }
    }

    @Test fun encodesPlayableFile() {
        val file = File(ctx.cacheDir, "encode-test.m4a")
        try {
            AacWriter(file, 44100).use { w ->
                repeat(5) { w.write(FloatArray(44100) { i -> 0.3f * sin(2 * PI * 440 * i / 44100).toFloat() }) }
                w.finish()
            }
            assertEquals(5.0, seconds { it.setDataSource(file.path) }, 0.2)
        } finally { file.delete() }
    }

    /** Makes a real file in the music folder and removes it again. */
    @Test fun savesDocument() {
        val doc = Doc(Content(listOf(Para("This is the first sentence. This is the second one."), Para("And here is another paragraph."))), "en")
        val book = Book("export-test", "Export test", "Text", "en", 0, 0, 0, doc.sentences.size)
        inst.runOnMainSync { Library.init(ctx); Player.init(ctx) }
        org.junit.Assume.assumeTrue("voices not downloaded", VoiceModel.state.value.ready)
        inst.runOnMainSync { AudioExport.start(ctx, book, doc, doc.sentences.indices, book.title) }
        try {
            repeat(1200) { if (AudioExport.state.value.running) Thread.sleep(50) }
            val s = AudioExport.state.value
            assertEquals(null, s.error)
            assertTrue(seconds { it.setDataSource(ctx, s.saved!!, null) } > 3)
        } finally {
            inst.runOnMainSync { AudioExport.cancel() }
            AudioExport.state.value.saved?.let { ctx.contentResolver.delete(it, null, null) }
            AudioExport.state.value = ExportState()
        }
    }

    /** Saving in the background must not make playback stall. */
    @Test fun listeningStaysSmoothWhileSaving() {
        val doc = Doc(Content(List(40) { Para("The old lighthouse had stood on the cliff for over a century, watching the ships go by.") }), "en")
        val book = Book("export-test", "Export test", "Text", "en", 0, 0, 0, doc.sentences.size)
        inst.runOnMainSync {
            Library.init(ctx); Player.init(ctx)
            Player.fraction.value = 0f
            Player.state.value = Player.state.value.copy(bookId = book.id, doc = doc, sentence = 0)
        }
        org.junit.Assume.assumeTrue("voices not downloaded", VoiceModel.state.value.ready)
        val speed = Player.state.value.speed
        try {
            inst.runOnMainSync { Player.setSpeed(1.5f); AudioExport.start(ctx, book, doc, doc.sentences.indices, book.title); Player.play() }
            repeat(300) { if (Player.state.value.sentence < 1) Thread.sleep(50) }
            assertTrue("playback did not start", Player.state.value.sentence >= 1)
            val before = AudioExport.state.value.progress!!
            var stalled = 0
            repeat(600) { if (Player.state.value.buffering) stalled++; Thread.sleep(50) }
            val after = AudioExport.state.value.progress
            android.util.Log.i("AudioExportTest", "stalled ${stalled * 50} ms, at sentence ${Player.state.value.sentence}, export $before to $after")
            assertEquals("stalled ${stalled * 50} ms", 0, stalled)
            assertTrue("export made no progress", after!! > before)
        } finally {
            inst.runOnMainSync { AudioExport.cancel(); Player.setSpeed(speed); Player.close() }
            repeat(100) { if (AudioExport.state.value.running) Thread.sleep(50) }
            AudioExport.state.value = ExportState()
        }
    }
}
