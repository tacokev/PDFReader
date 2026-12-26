package com.example.pdfreader

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

data class Book(
    val id: String,
    val title: String,
    val kind: String,
    val lang: String,
    val added: Long,
    val opened: Long,
    val sentence: Int,
    val sentenceCount: Int,
) {
    val progress get() = if (sentenceCount <= 1) 0f else sentence / (sentenceCount - 1f)
}

/** A book's text, split into speakable sentences. */
class Doc(val content: Content, lang: String) {
    val sentences = TextProcessing.sentences(content.paras, Locale.forLanguageTag(lang))
    private val firstOfPara = IntArray(content.paras.size + 1).also { a ->
        var s = 0
        for (p in content.paras.indices) {
            while (s < sentences.size && sentences[s].para < p) s++
            a[p] = s
        }
        a[content.paras.size] = sentences.size
    }
    private val charsBefore = IntArray(sentences.size + 1).also { a ->
        sentences.forEachIndexed { i, s -> a[i + 1] = a[i] + s.end - s.start }
    }

    fun firstSentence(para: Int) = firstOfPara[para.coerceIn(0, content.paras.size)]
    fun sentencesOf(para: Int) = firstOfPara[para] until firstOfPara[para + 1]
    /** The sentence that holds a character of a paragraph. */
    fun sentenceAt(para: Int, offset: Int): Int {
        if (para !in content.paras.indices) return 0
        val range = sentencesOf(para)
        return range.firstOrNull { offset < sentences[it].end } ?: range.last.coerceAtLeast(0)
    }
    fun charsFrom(sentence: Int) = charsBefore.last() - charsBefore[sentence.coerceIn(0, sentences.size)]
    /** First sentence on or after a PDF page, or null when only blank pages follow. */
    fun firstSentenceOfPage(page: Int) = content.paras.indexOfFirst { it.page >= page }.takeIf { it >= 0 }?.let(::firstSentence)?.takeIf { it < sentences.size }
    fun pageOf(sentence: Int) = sentences.getOrNull(sentence)?.let { content.paras[it.para].page } ?: 0
    fun sentencesOfChapter(chapter: Int) = firstSentence(content.chapters[chapter].para) until
        (content.chapters.getOrNull(chapter + 1)?.let { firstSentence(it.para) } ?: sentences.size)
    fun textOf(sentence: Int) = sentences[sentence].let { content.paras[it.para].text.substring(it.start, it.end) }
    /** Seconds of silence after a sentence; longer at the end of a paragraph. */
    fun pauseAfter(sentence: Int) = if (sentences.getOrNull(sentence + 1)?.para != sentences[sentence].para) 0.45f else 0.12f
    fun chapterOf(para: Int) = content.chapters.indexOfLast { it.para <= para }
}

data class ImportState(val message: String? = null, val error: String? = null, val finishedId: String? = null)

object Library {
    val books = MutableStateFlow<List<Book>>(emptyList())
    /** False until the saved library has been read from disk. */
    val loaded = MutableStateFlow(false)
    val importing = MutableStateFlow(ImportState())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Bookmarks and highlights of the books opened so far. */
    val marks = MutableStateFlow<Map<String, Marks>>(emptyMap())
    private val importLock = Mutex()
    private val writeLock = Any()
    private const val CONTENT_VERSION = 2
    private lateinit var app: Context
    private val root get() = File(app.filesDir, "books")

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        scope.launch {
            val found = root.listFiles().orEmpty().mapNotNull { dir -> runCatching { readMeta(dir) }.getOrNull() }
            books.update { now -> (now + found).distinctBy { it.id } }
            loaded.value = true
        }
    }

    fun dir(id: String) = File(root, id)
    fun cover(id: String) = File(dir(id), "cover.jpg")
    fun pdf(id: String) = File(dir(id), "source.pdf")

    fun importUri(uri: Uri) = import { Importer.fromUri(app, uri, it, ::progress) }
    fun importUrl(url: String) = import { Importer.fromUrl(app, url, it, ::progress) }
    fun importText(title: String, text: String) = import { Importer.fromText(title, text) }

    private fun progress(message: String) = importing.update { ImportState(message) }

    private fun import(read: (File) -> Imported) {
        scope.launch {
            importLock.withLock {
                val id = UUID.randomUUID().toString()
                val dir = dir(id).apply { mkdirs() }
                progress("Opening…")
                try {
                    val r = read(dir)
                    if (r.content.paras.isEmpty()) throw ImportException("No readable text was found.")
                    progress("Preparing…")
                    val encoded = encode(r.content)
                    // Adding the same thing twice opens the copy that is already there.
                    val same = books.value.find { b -> b.kind == r.kind && runCatching { textOf(File(dir(b.id), "content.json").readText()) }.getOrNull() == textOf(encoded) }
                    if (same != null) {
                        dir.deleteRecursively()
                        importing.value = ImportState(finishedId = same.id)
                        return@withLock
                    }
                    val lang = Importer.detectLanguage(app, r.content)
                    val now = System.currentTimeMillis()
                    val book = Book(id, r.title, r.kind, lang, now, now, 0, Doc(r.content, lang).sentences.size)
                    File(dir, "content.json").writeText(encoded)
                    writeMeta(book)
                    books.update { it + book }
                    importing.value = ImportState(finishedId = id)
                } catch (e: CancellationException) {
                    dir.deleteRecursively(); throw e
                } catch (e: Throwable) {
                    android.util.Log.w("Library", "Import failed", e)
                    dir.deleteRecursively()
                    importing.value = ImportState(error = Importer.explain(e))
                }
            }
        }
    }

    private fun read(o: JSONObject): Content {
        val ps = o.getJSONArray("paras"); val cs = o.getJSONArray("chapters")
        val patches = o.optJSONObject("patches")
        return Content(List(ps.length()) { i -> ps.getJSONArray(i).let { Para(it.getString(0), it.getInt(1), it.getInt(2) == 1) } },
            List(cs.length()) { i -> cs.getJSONArray(i).let { Chapter(it.getString(0), it.getInt(1)) } },
            o.optJSONArray("pages")?.let { a -> List(a.length()) { a.getInt(it) } },
            patches?.keys()?.asSequence()?.associate { k -> k.toInt() to patches.getJSONArray(k).let { a -> List(a.length()) { Patch.decode(a.getJSONObject(it)) } } }.orEmpty())
    }

    fun load(book: Book): Doc {
        val o = JSONObject(File(dir(book.id), "content.json").readText())
        val content = read(o)
        val paras = content.paras
        var chapters = content.chapters
        // Books added by an older version may lack chapters that were nested in the PDF's contents list.
        if (book.kind == "PDF" && o.optInt("version") < CONTENT_VERSION) runCatching {
            Importer.chapters(app, pdf(book.id), paras).let { if (it.isNotEmpty()) chapters = it }
            replace(book.id, "content", encode(Content(paras, chapters)))
        }.onFailure { android.util.Log.w("Library", "Chapters not refreshed", it) }
        if (book.id !in marks.value) {
            val saved = File(dir(book.id), "marks.json")
            val read = if (!saved.exists()) Marks() else runCatching { Marks.decode(saved.readText()) }
                .getOrElse { android.util.Log.w("Library", "Marks not readable", it); Marks() }
            marks.update { if (book.id in it) it else it + (book.id to read) }
        }
        return Doc(content.copy(chapters = TextProcessing.bestChapters(chapters, paras)), book.lang)
    }

    /** Saves a document whose page was edited or deleted; its marks move along with the text. */
    fun save(id: String, change: PageChange): Doc {
        val book = books.value.find { it.id == id } ?: error("not in the library")
        // The chapters on screen may have been worked out from the text, so start again from the saved ones.
        val before = read(JSONObject(File(dir(id), "content.json").readText()))
        val content = change.content.copy(chapters = change.rewrite.chapters(before.chapters, before.paras))
        replace(id, "content", encode(content))
        mark(id, change.rewrite::marks)
        return Doc(content.copy(chapters = TextProcessing.bestChapters(content.chapters, content.paras)), book.lang)
    }

    fun change(id: String, edit: (Book) -> Book) {
        books.update { list -> list.map { if (it.id == id) edit(it) else it } }
        scope.launch { books.value.find { it.id == id }?.let(::writeMeta) }
    }

    fun mark(id: String, edit: (Marks) -> Marks) {
        marks.update { all -> all[id]?.let { all + (id to edit(it)) } ?: all }
        // Whichever write runs last saves the newest state.
        scope.launch { synchronized(writeLock) { runCatching { marks.value[id]?.let { replace(id, "marks", it.encode()) } } }.onFailure { android.util.Log.w("Library", "Marks not saved", it) } }
    }

    fun delete(id: String) {
        marks.update { it - id }
        books.update { list -> list.filterNot { it.id == id } }
        scope.launch { synchronized(writeLock) { dir(id).deleteRecursively() } }
    }

    private fun encode(c: Content) = JSONObject()
        .put("paras", JSONArray().apply { c.paras.forEach { put(JSONArray().put(it.text).put(it.page).put(if (it.heading) 1 else 0)) } })
        .put("chapters", JSONArray().apply { c.chapters.forEach { put(JSONArray().put(it.title).put(it.para)) } })
        .put("version", CONTENT_VERSION)
        .put("pages", c.pages?.let { JSONArray(it) })
        .put("patches", if (c.patches.isEmpty()) null else JSONObject().apply { c.patches.forEach { (page, l) -> put("$page", JSONArray().apply { l.forEach { put(it.encode()) } }) } })
        .toString()

    /** Encoded paragraphs without the chapters, which may be found differently by another version. */
    private fun textOf(encoded: String) = encoded.substringBeforeLast("\"chapters\":")

    private fun replace(id: String, name: String, text: String) = synchronized(writeLock) {
        val dir = dir(id)
        if (!dir.exists()) return@synchronized
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(File(dir, "$name.json"))) throw java.io.IOException("Couldn't save $name")
    }

    private fun writeMeta(b: Book) = synchronized(writeLock) {
        val dir = dir(b.id)
        if (!dir.exists()) return@synchronized
        val tmp = File(dir, "meta.tmp")
        tmp.writeText(JSONObject().put("title", b.title).put("kind", b.kind).put("lang", b.lang).put("added", b.added)
            .put("opened", b.opened).put("sentence", b.sentence).put("count", b.sentenceCount).toString())
        tmp.renameTo(File(dir, "meta.json"))
        Unit
    }

    private fun readMeta(dir: File): Book {
        val o = JSONObject(File(dir, "meta.json").readText())
        return Book(dir.name, o.getString("title"), o.getString("kind"), o.getString("lang"), o.getLong("added"),
            o.getLong("opened"), o.getInt("sentence"), o.getInt("count"))
    }
}
