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

/** The new state of a document whose page was changed. [drawn] is false if new text couldn't be put on the page's picture. */
class PageChange(val content: Content, val rewrite: Rewrite, val drawn: Boolean = true)

/** An open PDF: pictures of its pages, and where text is on them. Pages are numbered as in the [Content], which may leave some out. */
class PdfSource(private val ctx: Context, private val file: File) {
    private val lock = Mutex()
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(fd)
    private var closed = false
    private val total = renderer.pageCount

    private val textLock = Mutex()
    private var pdf: PDDocument? = null
    private var textClosed = false
    private val texts = HashMap<Int, PageText>()
    private val patched = HashMap<Int, Pair<List<Patch>, PageText>>()

    fun count(c: Content) = c.pages?.size ?: total
    /** The number of a page in the PDF itself. */
    fun original(c: Content, i: Int) = if (c.pages == null) i else c.pages.getOrElse(i) { -1 }

    /** A page of the PDF itself, with [patches] on it. */
    suspend fun page(original: Int, width: Int, patches: List<Patch>): Bitmap? = withContext(Dispatchers.IO) {
        lock.withLock { if (closed) null else runCatching { Importer.render(renderer, original, width) }.getOrNull() }?.also { PageInk.draw(it, patches) }
    }

    private suspend fun page(i: Int, width: Int, c: Content) = original(c, i).let { page(it, width, c.patches[it].orEmpty()) }

    /** Colour numbers and places of the highlights on a page. Reads the page's text only when there may be some. */
    suspend fun highlights(i: Int, c: Content, all: List<Highlight>): List<Pair<Int, Box>> {
        if (all.isEmpty()) return emptyList()
        return withContext(Dispatchers.IO) {
            textLock.withLock {
                if (textClosed) return@withLock emptyList()
                try {
                    val matcher = matcher(c)
                    val range = matcher.candidates(i)
                    val here = all.filter { it.para in range }
                    if (here.isEmpty()) emptyList() else matcher.paint(i, text(i, c), here)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.w("PdfSource", "Highlights not placed on page $i", e); emptyList() }
            }
        }
    }

    /** A sharp picture of a page with its highlights, for printing. */
    suspend fun forPrint(i: Int, c: Content, all: List<Highlight>, colors: List<Int>): Bitmap? {
        val marks = highlights(i, c, all)
        return withContext(Dispatchers.IO) {
            // About 300 dots per inch on A4 or Letter paper.
            val width = lock.withLock { if (closed) return@withContext null else renderer.openPage(original(c, i)).use { p -> if (p.width > p.height) 3400 else minOf(2480, 3500 * p.width / p.height).coerceAtLeast(1) } }
            page(i, width, c)?.also { draw(it, marks, colors) }
        }
    }

    private fun matcher(c: Content) = PageMatcher(c.paras) { if (it in 0 until count(c)) text(it, c).letters else "" }

    private suspend fun <T> reading(work: suspend () -> T): T = withContext(Dispatchers.IO) {
        textLock.withLock { check(!textClosed) { "document closed" }; work() }
    }

    /** The paragraphs on a page, as they can be edited. */
    suspend fun paragraphs(i: Int, c: Content): List<String> = reading { matcher(c).parts(i).map { c.paras[it.para].text.substring(it.start, it.end) } }

    /** Gives a page new paragraphs. Only those that differ are drawn anew. Null when nothing changed. */
    suspend fun edit(i: Int, c: Content, lines: List<String>): PageChange? = reading {
        val matcher = matcher(c)
        val parts = matcher.parts(i)
        val r = Rewrite.replace(c.paras, i, parts, lines)
        if (r.hunks.isEmpty()) return@reading null
        val now = text(i, c)
        val pieces = matcher.pieces(i).groupBy { it.para }
        val picture = page(i, 1200, c)
        val new = r.hunks.map { h ->
            picture?.let { b -> PageInk.patch(now, h.old.flatMap { pieces[parts[it].para].orEmpty() }, h.new.joinToString("\n") { lines[it] }, b) }
        }
        picture?.recycle()
        val page = original(c, i)
        PageChange(c.copy(paras = r.paras, patches = c.patches + (page to c.patches[page].orEmpty() + new.filterNotNull())), r, null !in new)
    }

    /** Leaves out a page and its text. */
    suspend fun remove(i: Int, c: Content): PageChange = reading {
        val r = Rewrite.remove(c.paras, i, matcher(c).parts(i))
        PageChange(c.copy(paras = r.paras, pages = (c.pages ?: List(total) { it }).filterIndexed { n, _ -> n != i }, patches = c.patches - original(c, i)), r)
    }

    private fun text(i: Int, c: Content): PageText {
        val page = original(c, i)
        val patches = c.patches[page] ?: return text(page)
        patched[page]?.let { (p, t) -> if (p == patches) return t }
        return PageInk.apply(text(page), patches).also { patched[page] = patches to it }
    }

    private fun text(i: Int): PageText = texts.getOrPut(i) {
        val doc = pdf ?: run {
            PDFBoxResourceLoader.init(ctx)
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly().setTempDir(ctx.cacheDir)).also { pdf = it }
        }
        // The same choices as on import, so that the text comes in the same order.
        read(doc, i, true) ?: read(doc, i, false) ?: kotlinx.coroutines.runBlocking { page(i, 1600, emptyList()) }?.let { b -> Importer.ocrLetters(b).also { b.recycle() } } ?: PageText("", emptyList())
    }

    private fun read(doc: PDDocument, i: Int, upright: Boolean): PageText? {
        val page = doc.getPage(i)
        val turned = page.rotation % 180 != 0
        val width = page.cropBox.let { if (turned) it.height else it.width }
        val height = page.cropBox.let { if (turned) it.width else it.height }
        val letters = StringBuilder(); val boxes = ArrayList<Box>()
        val others = ArrayList<Pair<Int, Box>>(); val styles = ArrayList<Int>()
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
                var n = letters.length
                positions.forEachIndexed { k, p ->
                    if (each[k].first.isEmpty() && !p.unicode.isNullOrBlank()) others += minOf(n, letters.length + word.length) to each[k].second
                    n += each[k].first.length
                }
                val style = positions.firstOrNull()?.let(::style) ?: 0
                repeat(word.length) { styles += style }
                letters.append(word)
                if (each.joinToString("") { it.first } == word) each.forEach { (s, box) -> repeat(s.length) { boxes += box } }
                // Right-to-left words are stored the other way round: mark the word as a whole.
                else each.map { it.second }.filter { it.right > it.left }.let { l -> val all = if (l.isEmpty()) Box(0f, 0f, 0f, 0f) else l.reduce(Box::with); repeat(word.length) { boxes += all } }
            }
        }
        stripper.startPage = i + 1; stripper.endPage = i + 1
        val raw = runCatching { stripper.getText(doc) }.getOrDefault("")
        return if (TextProcessing.letters(raw) < 12) null else PageText(letters.toString(), boxes, others.filter { it.second.right > it.second.left }, styles)
    }

    private fun style(p: TextPosition): Int = runCatching {
        val name = p.font.name.orEmpty(); val about = p.font.fontDescriptor
        val sans = sansName.containsMatchIn(name) || (about != null && !about.isSerif && !serifName.containsMatchIn(name))
        (if (sans) PageInk.SANS else 0) or (if (boldName.containsMatchIn(name) || (about?.fontWeight ?: 0f) >= 600) PageInk.BOLD else 0) or
            (if (italicName.containsMatchIn(name) || about?.isItalic == true) PageInk.ITALIC else 0)
    }.getOrDefault(0)

    suspend fun close() {
        lock.withLock { closed = true; renderer.close(); fd.close() }
        textLock.withLock { textClosed = true; runCatching { pdf?.close() } }
    }

    companion object {
        private val sansName = Regex("sans|arial|helvet|calibri|verdana|tahoma|roboto|inter|segoe|gothic|futura|frutiger|univers|myriad|cmss", RegexOption.IGNORE_CASE)
        private val serifName = Regex("serif|times|roman|georgia|garamond|palatino|cambria|minion|caslon|baskerville|bookman|century|^(?:.*\\+)?(?:cm|sf|lm)", RegexOption.IGNORE_CASE)
        private val boldName = Regex("bold|black|heavy|cmbx", RegexOption.IGNORE_CASE)
        private val italicName = Regex("italic|oblique|cmti", RegexOption.IGNORE_CASE)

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
