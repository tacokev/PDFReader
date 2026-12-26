package com.example.pdfreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.zip.ZipFile

class Imported(val title: String, val kind: String, val content: Content)
class ImportException(message: String) : Exception(message)

object Importer {
    private const val MAX_DOWNLOAD = 100L * 1024 * 1024
    private val languages = setOf(
        "en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi", "hr", "hu", "id", "it",
        "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi",
    )

    fun explain(e: Throwable) = when (e) {
        is ImportException -> e.message!!
        is InvalidPasswordException -> "This PDF is password protected."
        is OutOfMemoryError -> "This file is too large to open."
        is java.net.UnknownHostException -> "Couldn't reach that site. Check the link and your connection."
        is SecurityException -> "The app isn't allowed to read that file."
        else -> "Couldn't open this: ${e.message ?: e.javaClass.simpleName}"
    }

    fun fromText(title: String, text: String): Imported {
        val paras = TextProcessing.plainText(text, false)
        return Imported(title.ifBlank { paras.firstOrNull()?.text?.take(60) ?: "Note" }, "Text", Content(paras))
    }

    fun fromUri(ctx: Context, uri: Uri, dir: File, progress: (String) -> Unit): Imported {
        val name = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment ?: "Document"
        val file = File(dir, "download")
        (ctx.contentResolver.openInputStream(uri) ?: throw ImportException("Couldn't read that file."))
            .use { i -> file.outputStream().use { i.copyTo(it) } }
        return read(ctx, file, name, ctx.contentResolver.getType(uri).orEmpty(), null, dir, progress)
    }

    fun fromUrl(ctx: Context, input: String, dir: File, progress: (String) -> Unit): Imported {
        val address = "https://" + input.trim().replace(Regex("^https?://", RegexOption.IGNORE_CASE), "")
        progress("Downloading…")
        val c = URL(address).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Mobile")
        try {
            if (c.responseCode !in 200..299) throw ImportException("The site answered with error ${c.responseCode}.")
            val file = File(dir, "download")
            c.inputStream.use { i ->
                file.outputStream().use { o ->
                    val buf = ByteArray(65536); var total = 0L
                    while (true) {
                        val n = i.read(buf); if (n < 0) break
                        total += n
                        if (total > MAX_DOWNLOAD) throw ImportException("That download is too large.")
                        o.write(buf, 0, n)
                    }
                }
            }
            val name = c.url.path.substringAfterLast('/').ifBlank { c.url.host }
            return read(ctx, file, name, c.contentType.orEmpty().ifEmpty { "text/html" }, c.url.toString(), dir, progress)
        } finally { c.disconnect() }
    }

    private fun read(ctx: Context, file: File, name: String, mime: String, url: String?, dir: File, progress: (String) -> Unit): Imported {
        val head = file.inputStream().use { s -> ByteArray(1024).let { b -> String(b, 0, maxOf(0, s.read(b)), Charsets.ISO_8859_1) } }
        val ext = name.substringAfterLast('.', "").lowercase()
        val title = name.replace(Regex("\\.(?=[^.]*[A-Za-z])[A-Za-z0-9]{1,8}$"), "").replace('_', ' ').trim().ifEmpty { "Document" }
        try {
            return when {
                "%PDF-" in head -> {
                    val source = File(dir, "source.pdf")
                    if (!file.renameTo(source)) throw IOException("Couldn't save the file")
                    pdf(ctx, source, title, dir, progress)
                }
                head.startsWith("PK") -> ZipFile(file).use { zip ->
                    when {
                        zip.getEntry("META-INF/container.xml") != null -> epub(zip, title, dir, progress)
                        zip.getEntry("word/document.xml") != null -> docx(zip, title)
                        else -> throw ImportException("This file type isn't supported.")
                    }
                }
                mime.startsWith("image/") -> image(file, title, dir, progress)
                mime.contains("html") || ext in setOf("html", "htm", "xhtml") -> html(Jsoup.parse(file, null, url ?: ""), title, url != null)
                mime.startsWith("text/") || ext in setOf("txt", "md", "markdown", "text", "log") -> {
                    val md = ext in setOf("md", "markdown") || mime.contains("markdown")
                    val paras = TextProcessing.plainText(decode(file.readBytes()), md)
                    Imported(title, if (md) "Markdown" else "Text", withHeadingChapters(paras))
                }
                else -> throw ImportException("This file type isn't supported. Try PDF, EPUB, DOCX, HTML, text or an image.")
            }
        } finally { file.delete() }
    }

    private fun decode(b: ByteArray): String = when {
        b.size > 1 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, Charsets.UTF_16)
        b.size > 1 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, Charsets.UTF_16)
        else -> String(b, Charsets.UTF_8).let { if ('\uFFFD' in it) String(b, charset("windows-1252")) else it }
    }

    private fun withHeadingChapters(paras: List<Para>) =
        Content(paras, paras.mapIndexedNotNull { i, p -> if (p.heading) Chapter(p.text, i) else null })

    // ---- PDF ----

    private fun configure(s: PDFTextStripper) = s.apply {
        lineSeparator = "\n"; paragraphStart = TextProcessing.PARA.toString(); paragraphEnd = "\n"
    }

    private fun readOutline(doc: PDDocument): List<OutlineEntry> = runCatching {
        fun entry(item: PDOutlineItem): OutlineEntry = OutlineEntry(TextProcessing.squash(item.title.orEmpty()),
            runCatching { item.findDestinationPage(doc) }.getOrNull()?.let(doc.pages::indexOf) ?: -1, item.children().map(::entry))
        doc.documentCatalog.documentOutline?.children()?.map(::entry).orEmpty()
    }.getOrDefault(emptyList())

    /** Reads only the contents list of a PDF that is already in the library. */
    fun chapters(ctx: Context, file: File, paras: List<Para>): List<Chapter> {
        PDFBoxResourceLoader.init(ctx)
        return PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly().setTempDir(ctx.cacheDir)).use { TextProcessing.outlineChapters(readOutline(it), paras) }
    }

    private fun pdf(ctx: Context, file: File, fallbackTitle: String, dir: File, progress: (String) -> Unit): Imported {
        PDFBoxResourceLoader.init(ctx)
        val pages = ArrayList<String>()
        var outline = emptyList<OutlineEntry>()
        var title = fallbackTitle
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly().setTempDir(ctx.cacheDir)).use { doc ->
            val upright = configure(object : PDFTextStripper() {
                private var lineStart = true
                override fun startPage(page: PDPage?) { lineStart = true; super.startPage(page) }
                override fun writeLineSeparator() { super.writeLineSeparator(); lineStart = true }
                // Note where each line sits, so that paragraphs can be told apart by the space between them.
                override fun writeString(text: String, positions: MutableList<TextPosition>) {
                    if (lineStart && positions.isNotEmpty()) { lineStart = false; output.write(TextProcessing.lineAt(positions[0].yDirAdj)) }
                    super.writeString(text, positions)
                }
                // Sideways text is nearly always a margin stamp or a chart label.
                override fun processTextPosition(text: TextPosition) { if (text.dir == 0f) super.processTextPosition(text) }
            })
            val everything = configure(PDFTextStripper())
            fun read(s: PDFTextStripper, page: Int): String {
                s.startPage = page; s.endPage = page
                return runCatching { s.getText(doc) }.getOrDefault("")
            }
            val total = doc.numberOfPages
            for (i in 1..total) {
                if (i % 5 == 1) progress("Reading page $i of $total")
                pages += read(upright, i).takeIf { t -> TextProcessing.letters(t) >= 12 } ?: read(everything, i)
            }
            doc.documentInformation?.title?.let(TextProcessing::squash)
                ?.takeIf { it.length in 4..150 && ' ' in it && !it.startsWith("Microsoft Word") && !it.contains("untitled", true) }
                ?.let { title = it }
            outline = readOutline(doc)
        }
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                saveCover(render(r, 0, 480), dir)
                val scanned = pages.indices.filter { p -> p < r.pageCount && TextProcessing.letters(pages[p]) < 12 }
                scanned.forEachIndexed { n, p ->
                    progress("Recognising scanned page ${n + 1} of ${scanned.size}")
                    val bmp = render(r, p, 1600)
                    pages[p] = ocr(bmp)
                    bmp.recycle()
                }
            }
        }
        val paras = TextProcessing.cleanPages(TextProcessing.splitAtGaps(pages))
        return Imported(title, "PDF", Content(paras, TextProcessing.outlineChapters(outline, paras)))
    }

    fun render(r: PdfRenderer, index: Int, width: Int): Bitmap = r.openPage(index).use { page ->
        val height = (width.toLong() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(1, width * 4)
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.WHITE)
            page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }

    private fun saveCover(bmp: Bitmap, dir: File) {
        File(dir, "cover.jpg").outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    }

    // ---- Images ----

    private fun ocr(bmp: Bitmap): String {
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val result = Tasks.await(client.process(InputImage.fromBitmap(bmp, 0)))
            return result.textBlocks.joinToString("\n") { b -> TextProcessing.PARA + b.lines.joinToString("\n") { it.text } }
        } finally { client.close() }
    }

    /** The letters on a scanned page and where they are, in the same order as [ocr] gives them. */
    fun ocrLetters(bmp: Bitmap): PageText {
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val letters = StringBuilder(); val boxes = ArrayList<Box>(); val others = ArrayList<Pair<Int, Box>>()
            for (block in Tasks.await(client.process(InputImage.fromBitmap(bmp, 0))).textBlocks) for (line in block.lines) for (word in line.elements) {
                val r = word.boundingBox ?: continue
                val w = bmp.width.toFloat(); val h = bmp.height.toFloat()
                val text = PageMatcher.plain(word.text)
                val symbols = word.symbols.flatMap { s -> PageMatcher.plain(s.text).map { it to s.boundingBox } }
                var n = letters.length
                for (s in word.symbols) {
                    val plain = PageMatcher.plain(s.text)
                    if (plain.isEmpty()) s.boundingBox?.let { others += minOf(n, letters.length + text.length) to Box(it.left / w, it.top / h, it.right / w, it.bottom / h) }
                    n += plain.length
                }
                letters.append(text)
                val exact = symbols.map { it.first }.joinToString("") == text
                // The word's own height keeps the marking even along a line.
                text.indices.forEach { i ->
                    val x = if (exact) symbols[i].second ?: r else r
                    boxes += Box(x.left / w, r.top / h, x.right / w, r.bottom / h)
                }
            }
            return PageText(letters.toString(), boxes, others)
        } finally { client.close() }
    }

    private fun decodeScaled(source: android.graphics.ImageDecoder.Source, max: Int) =
        android.graphics.ImageDecoder.decodeBitmap(source) { d, info, _ ->
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > max) d.setTargetSize((info.size.width.toLong() * max / longest).toInt().coerceAtLeast(1),
                (info.size.height.toLong() * max / longest).toInt().coerceAtLeast(1))
        }

    private fun image(file: File, title: String, dir: File, progress: (String) -> Unit): Imported {
        progress("Recognising text…")
        val bmp = decodeScaled(android.graphics.ImageDecoder.createSource(file), 3000)
        saveCover(Bitmap.createScaledBitmap(bmp, 480, maxOf(1, 480 * bmp.height / bmp.width), true), dir)
        return Imported(title, "Scan", Content(TextProcessing.cleanPages(listOf(ocr(bmp)))))
    }

    // ---- HTML, EPUB, DOCX ----

    private fun html(doc: Document, fallbackTitle: String, web: Boolean): Imported {
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")?.ifBlank { null }
            ?: doc.title().ifBlank { fallbackTitle }
        doc.select("nav,footer,aside,form,button,iframe,[role=navigation],[aria-hidden=true],[hidden]").remove()
        if (web) doc.select("sup.reference,.mw-editsection,.navbox,.infobox,.reflist,.references").remove()
        val body = doc.body()
        if (web) {
            // Drop page furniture, unless a block is so big that it must be the article itself.
            val total = body.text().length
            body.select("[class],[id]").filter { furniture.containsMatchIn(it.className() + " " + it.id()) && it.text().length < total * 0.3 }
                .forEach { it.remove() }
        }
        val main = doc.select("article,main,[role=main],.mw-parser-output").maxByOrNull { it.text().length }
            ?.takeIf { it.text().length > 400 } ?: body
        // On wikis the article body sits inside <main>, next to tabs and menus.
        val article = main.selectFirst(".mw-parser-output") ?: main
        return Imported(TextProcessing.squash(title), if (web) "Web" else "HTML", withHeadingChapters(blocks(article)))
    }

    private val furniture = Regex("""(?i)(?:^|[\s_-])(share|social|related|newsletter|cookie|promo|sidebar|breadcrumbs?|menu|toolbar|comments?|advert|hatnote|noprint)(?:$|[\s_-])""")

    private val blockTags = setOf("p", "div", "li", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "tr",
        "section", "article", "figure", "figcaption", "dt", "dd", "table", "ul", "ol", "header", "hr", "body")

    private fun blocks(root: Element): List<Para> {
        root.select("script,style,noscript,svg,template").remove()
        val out = ArrayList<Para>()
        val sb = StringBuilder()
        fun flush(heading: Boolean = false) {
            val t = TextProcessing.squash(sb.toString()); sb.clear()
            if (t.isNotEmpty()) out += Para(t, heading = heading)
        }
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                if (node is TextNode) sb.append(node.wholeText)
                else if (node is Element) {
                    val tag = node.normalName()
                    if (tag in blockTags) flush() else if (tag == "br" || tag == "td" || tag == "th") sb.append(' ')
                }
            }
            override fun tail(node: Node, depth: Int) {
                if (node is Element && node.normalName() in blockTags)
                    flush(node.normalName().let { it.length == 2 && it[0] == 'h' && it[1].isDigit() })
            }
        }, root)
        flush()
        return out
    }

    private fun ZipFile.text(path: String): String? =
        getEntry(path)?.let { e -> getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) } }

    private fun xml(s: String) = Jsoup.parse(s, "", Parser.xmlParser())

    /** Resolves an EPUB href against the file that contains it, dropping any #fragment. */
    private fun resolve(base: String, href: String): String {
        val path = URLDecoder.decode(href.substringBefore('#').replace("+", "%2B"), "UTF-8")
        val parts = ArrayList<String>()
        (base.substringBeforeLast('/', "") + "/" + path).split('/').forEach {
            if (it == "..") parts.removeLastOrNull() else if (it.isNotEmpty() && it != ".") parts += it
        }
        return parts.joinToString("/")
    }

    private fun epub(zip: ZipFile, fallbackTitle: String, dir: File, progress: (String) -> Unit): Imported {
        if (zip.getEntry("META-INF/encryption.xml") != null && zip.getEntry("META-INF/rights.xml") != null)
            throw ImportException("This book is copy protected (DRM), so it can't be opened.")
        val opfPath = xml(zip.text("META-INF/container.xml")!!).selectFirst("rootfile")?.attr("full-path")
            ?: throw ImportException("This EPUB is damaged.")
        val opf = xml(zip.text(opfPath) ?: throw ImportException("This EPUB is damaged."))
        val items = opf.getElementsByTag("item").ifEmpty { opf.getElementsByTag("opf:item") }.associateBy { it.attr("id") }
        val spine = opf.getElementsByTag("itemref").ifEmpty { opf.getElementsByTag("opf:itemref") }.mapNotNull { items[it.attr("idref")] }

        val titles = HashMap<String, String>()
        items.values.find { "nav" in it.attr("properties").split(' ') }?.let { nav ->
            val path = resolve(opfPath, nav.attr("href"))
            zip.text(path)?.let { Jsoup.parse(it) }?.select("nav a[href]")
                ?.forEach { titles.putIfAbsent(resolve(path, it.attr("href")), it.text()) }
        }
        items.values.find { it.attr("media-type") == "application/x-dtbncx+xml" }?.let { ncx ->
            val path = resolve(opfPath, ncx.attr("href"))
            zip.text(path)?.let(::xml)?.getElementsByTag("navPoint")?.forEach { p ->
                val src = p.getElementsByTag("content").firstOrNull()?.attr("src") ?: return@forEach
                titles.putIfAbsent(resolve(path, src), p.getElementsByTag("text").firstOrNull()?.text().orEmpty())
            }
        }

        val paras = ArrayList<Para>(); val chapters = ArrayList<Chapter>()
        spine.forEachIndexed { i, item ->
            progress("Reading section ${i + 1} of ${spine.size}")
            if ("nav" in item.attr("properties").split(' ')) return@forEachIndexed
            val path = resolve(opfPath, item.attr("href"))
            val section = blocks(Jsoup.parse(zip.text(path) ?: return@forEachIndexed).body())
            if (section.isEmpty()) return@forEachIndexed
            val title = titles[path]?.ifBlank { null } ?: section.take(3).firstOrNull { it.heading }?.text
            if (title != null) chapters += Chapter(TextProcessing.squash(title), paras.size)
            paras += section.map { it.copy(page = i) }
        }

        val coverId = opf.select("meta[name=cover]").firstOrNull()?.attr("content")
        val cover = items.values.find { "cover-image" in it.attr("properties").split(' ') } ?: items[coverId]
        if (cover != null) runCatching {
            val e = zip.getEntry(resolve(opfPath, cover.attr("href")))
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            zip.getInputStream(e).use { BitmapFactory.decodeStream(it, null, opts) }?.let { saveCover(it, dir) }
        }
        val title = opf.getElementsByTag("dc:title").firstOrNull()?.text()?.ifBlank { null } ?: fallbackTitle
        return Imported(title, "EPUB", Content(paras, chapters))
    }

    private fun docx(zip: ZipFile, title: String): Imported {
        val paras = xml(zip.text("word/document.xml")!!).getElementsByTag("w:p").mapNotNull { p ->
            val text = TextProcessing.squash(p.getAllElements().joinToString("") {
                when (it.tagName()) { "w:t" -> it.wholeText(); "w:tab", "w:br" -> " "; else -> "" }
            })
            val style = p.getElementsByTag("w:pStyle").firstOrNull()?.attr("w:val").orEmpty()
            if (text.isEmpty()) null else Para(text, heading = style.startsWith("Heading", true) || style.equals("Title", true))
        }
        return Imported(title, "DOCX", withHeadingChapters(paras))
    }

    // ---- Language ----

    fun detectLanguage(ctx: Context, content: Content): String = runCatching {
        // Sample the middle of the document, where front matter won't mislead the detector.
        val sample = content.paras.drop(content.paras.size / 3).joinToString(" ") { it.text }.take(2000)
            .ifBlank { content.paras.joinToString(" ") { it.text }.take(2000) }
        val found = ctx.getSystemService(TextClassificationManager::class.java).textClassifier
            .detectLanguage(TextLanguage.Request.Builder(sample).build())
        if (found.localeHypothesisCount == 0) "en"
        else found.getLocale(0).language.let { if (it == "in") "id" else it }.takeIf { it in languages } ?: "en"
    }.getOrDefault("en")
}
