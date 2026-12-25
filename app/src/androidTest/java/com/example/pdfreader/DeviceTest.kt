package com.example.pdfreader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs importers and the voice on a real device. Everything stays in the cache folder. */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(ctx.cacheDir, "devicetest").apply { deleteRecursively(); mkdirs() }

    private fun pdf(scanned: Boolean): File {
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        val paint = Paint().apply { color = Color.BLACK; textSize = 24f; isAntiAlias = true }
        fun draw(c: Canvas) { c.drawText("The river was calm that morning.", 60f, 120f, paint); c.drawText("Nobody spoke for an hour.", 60f, 160f, paint) }
        if (scanned) {
            val b = Bitmap.createBitmap(595 * 3, 842 * 3, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            draw(Canvas(b).apply { scale(3f, 3f) })
            page.canvas.scale(1 / 3f, 1 / 3f); page.canvas.drawBitmap(b, 0f, 0f, null)
        } else draw(page.canvas)
        doc.finishPage(page)
        return File(dir, "in.pdf").also { f -> f.outputStream().use(doc::writeTo); doc.close() }
    }

    private fun textOf(f: File) = Importer.fromUri(ctx, Uri.fromFile(f), dir) {}.content.paras.joinToString(" ") { it.text }

    @Test fun readsTextPdf() { assertTrue(textOf(pdf(false)).contains("The river was calm that morning.")) }

    @Test fun readsScannedPdf() { assertTrue(textOf(pdf(true)).contains("river was calm")) }

    @Test fun voiceProducesAudioInManyLanguages() = runBlocking {
        VoiceModel.init(ctx)
        org.junit.Assume.assumeTrue("voices not downloaded", VoiceModel.state.value.ready)
        assertEquals(44100, Tts.sampleRate(ctx))
        for ((lang, text) in listOf("en" to "Good morning.", "de" to "Guten Morgen, wie geht es dir?", "fr" to "Bonjour tout le monde.")) {
            val a = Tts.speak(ctx, text, lang, 6, Tts.FAST)
            assertTrue(a.size > 22050 && a.any { kotlin.math.abs(it) > 0.05f })
        }
        // Timing for both quality levels is written to the log.
        val s = "The old lighthouse had stood on the cliff for over a century, watching the ships go by."
        for (steps in listOf(Tts.FAST, Tts.FINE)) repeat(2) { Tts.speak(ctx, s, "en", 0, steps) }
    }
}
