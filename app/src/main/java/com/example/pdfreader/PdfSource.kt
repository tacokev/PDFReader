package com.example.pdfreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** An open PDF: pictures of its pages, and where highlighted text is on them. */
class PdfSource(private val ctx: Context, private val file: File) {
    private val lock = Mutex()
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(fd)
    private var closed = false
    val count = renderer.pageCount

    private val textLock = Mutex()
    private var pdf: PDDocument? = null
    private var textClosed = false
    private val texts = HashMap<Int, PageText>()

    suspend fun page(i: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        lock.withLock { if (closed) null else runCatching { Importer.render(renderer, i, width) }.getOrNull() }
    }

    /** Colour numbers and places of the highlights on a page. Reads the page's text only when there may be some. */
    suspend fun highlights(i: Int, paras: List<Para>, all: List<Highlight>): List<Pair<Int, Box>> {
        if (all.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            textLock.withLock {
                if (textClosed) return@withLock emptyList()
                try {
                    val matcher = PageMatcher(paras) { text(it).letters }
                    val range = matcher.candidates(i)
                    val here = all.filter { it.para in range }
                    if (here.isEmpty()) emptyList() else matcher.paint(i, text(i), here)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.w("PdfSource", "Highlights not placed on page $i", e); emptyList() }
            }
        }
    }

    /** A sharp picture of a page with its highlights, for printing. */
    suspend fun forPrint(i: Int, paras: List<Para>, all: List<Highlight>, colors: List<Int>): Bitmap? {
        val marks = highlights(i, paras, all)
        return withContext(Dispatchers.IO) {
            // About 300 dots per inch on A4 or Letter paper.
            val width = lock.withLock { if (closed) return@withContext null else renderer.openPage(i).use { p -> if (p.width > p.height) 3400 else minOf(2480, 3500 * p.width / p.height).coerceAtLeast(1) } }
            page(i, width)?.also { draw(it, marks, colors) }
        }
    }

    private fun text(i: Int): PageText = texts.getOrPut(i) {
        val doc = pdf ?: run {
            PDFBoxResourceLoader.init(ctx)
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly().setTempDir(ctx.cacheDir)).also { pdf = it }
        }
        // The same choices as on import, so that the text comes in the same order.
        read(doc, i, true) ?: read(doc, i, false) ?: kotlinx.coroutines.runBlocking { page(i, 1600) }?.let { b -> Importer.ocrLetters(b).also { b.recycle() } } ?: PageText("", emptyList())
    }

    private fun read(doc: PDDocument, i: Int, upright: Boolean): PageText? {
        val page = doc.getPage(i)
        val turned = page.rotation % 180 != 0
        val width = page.cropBox.let { if (turned) it.height else it.width }
        val height = page.cropBox.let { if (turned) it.width else it.height }
        val letters = StringBuilder(); val boxes = ArrayList<Box>()
        val stripper = object : PDFTextStripper() {
            override fun processTextPosition(text: TextPosition) { if (!upright || text.dir == 0f) super.processTextPosition(text) }
            override fun writeString(text: String, positions: MutableList<TextPosition>) {
                super.writeString(text, positions)
                val each = positions.map { p ->
                    val size = p.fontSizeInPt.takeIf { it > 0 } ?: p.height
                    // Text that runs sideways on the page as shown has no usable box.
                    PageMatcher.plain(p.unicode.orEmpty()) to if (p.dir != ((page.rotation % 360 + 360) % 360).toFloat()) Box(0f, 0f, 0f, 0f)
                        else Box(p.x / width, (p.y - maxOf(p.height, size * 0.78f)) / height, (p.x + p.width) / width, (p.y + size * 0.22f) / height)
                }
                val word = PageMatcher.plain(text)
                letters.append(word)
                if (each.joinToString("") { it.first } == word) each.forEach { (s, box) -> repeat(s.length) { boxes += box } }
                // Right-to-left words are stored the other way round: mark the word as a whole.
                else each.map { it.second }.filter { it.right > it.left }.let { l -> val all = if (l.isEmpty()) Box(0f, 0f, 0f, 0f) else l.reduce(Box::with); repeat(word.length) { boxes += all } }
            }
        }
        stripper.startPage = i + 1; stripper.endPage = i + 1
        val raw = runCatching { stripper.getText(doc) }.getOrDefault("")
        return if (TextProcessing.letters(raw) < 12) null else PageText(letters.toString(), boxes)
    }

    suspend fun close() {
        lock.withLock { closed = true; renderer.close(); fd.close() }
        textLock.withLock { textClosed = true; runCatching { pdf?.close() } }
    }

    companion object {
        /** Paints like a marker pen: the paper takes the colour and the print stays black. */
        fun draw(b: Bitmap, marks: List<Pair<Int, Box>>, colors: List<Int>) {
            val canvas = Canvas(b)
            val paint = Paint().apply { blendMode = BlendMode.MULTIPLY }
            for ((c, m) in marks) {
                paint.color = colors[c.coerceIn(colors.indices)]
                canvas.drawRect(m.left * b.width, m.top * b.height, m.right * b.width, m.bottom * b.height, paint)
            }
        }
    }
}
