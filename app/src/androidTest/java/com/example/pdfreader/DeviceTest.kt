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

    /** A highlight must cover its words on the page, and nothing else, in a picture made for printing. */
    private fun highlightsWord(scanned: Boolean) = runBlocking {
        val f = pdf(scanned)
        // Importing moves nothing: the page text is read from the copy it keeps.
        val paras = Importer.fromUri(ctx, Uri.fromFile(f), dir) {}.content.paras
        val p = paras.indexOfFirst { "calm" in it.text }
        val at = paras[p].text.indexOf("calm")
        val source = PdfSource(ctx, File(dir, "source.pdf"))
        try {
            val (color, box) = source.highlights(0, paras, listOf(Highlight(p, at, at + 4, 1))).single()
            assertEquals(1, color)
            val paint = Paint().apply { textSize = 24f }
            val left = 60 + paint.measureText("The river was "); val right = left + paint.measureText("calm")
            assertEquals(left / 595, box.left, 0.008f); assertEquals(right / 595, box.right, 0.008f)
            assertTrue("$box", box.top in 0.11f..0.125f && box.bottom in 0.14f..0.152f)
            val print = source.forPrint(0, paras, listOf(Highlight(p, at, at + 4, 0)), listOf(Color.YELLOW))!!
            fun yellow(x: Float) = print.getPixel((x * print.width).toInt(), ((box.top + 0.002f) * print.height).toInt()) == Color.YELLOW
            assertTrue(yellow((box.left + box.right) / 2)); assertTrue(!yellow(box.left - 0.02f)); assertTrue(!yellow(box.right + 0.02f))
        } finally { source.close() }
    }
    @Test fun highlightsTextPdf() = highlightsWord(false)
    @Test fun highlightsScannedPdf() = highlightsWord(true)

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
