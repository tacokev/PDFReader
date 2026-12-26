package com.example.pdfreader

import java.text.BreakIterator
import java.util.Locale

data class Para(val text: String, val page: Int = 0, val heading: Boolean = false)
data class Chapter(val title: String, val para: Int)
/** [pages] lists the PDF's pages that are still shown, or is null for all of them; [patches] is new text by PDF page. */
data class Content(val paras: List<Para>, val chapters: List<Chapter> = emptyList(), val pages: List<Int>? = null, val patches: Map<Int, List<Patch>> = emptyMap())

/** An entry of a PDF's own contents list; [page] is -1 when it leads nowhere. */
class OutlineEntry(val title: String, val page: Int, val children: List<OutlineEntry> = emptyList())

/** A spoken unit: characters [start, end) of paragraph [para]. */
data class Sentence(val para: Int, val start: Int, val end: Int)

/** Pure text logic, free of Android types so it can be unit tested on the JVM. */
object TextProcessing {
    /** Marks the start of a paragraph in raw page text. */
    const val PARA = '\u2029'
    private const val MAX_SENTENCE = 220

    private val pageNumber =
        Regex("""^\W*(page\s+)?(\d{1,4}|[ivxlc]{1,7})(\s*(of|/)\s*\d{1,4})?\W*$""", RegexOption.IGNORE_CASE)
    private val abbreviation = Regex(
        """(?:^|[\s(\["“])(?:Mr|Mrs|Ms|Dr|Prof|Sr|Jr|St|vs|etc|e\.g|i\.e|cf|al|Fig|Figs|Eq|No|Vol|pp|p|ch|Sec|Inc|Ltd|Co|Gen|Col|Lt|Sgt|Capt|Rev|Hon|approx|[A-Z]|(?:[A-Z]\.)+[A-Z])\.\s*$"""
    )
    private val url = Regex("""(?:https?://|www\.)\S+""")
    private val citation = Regex("""\[\d+(?:\s*[,–-]\s*\d+)*]""")
    private val spaces = Regex("""[\s\u00A0]+""")

    fun squash(s: String) = s.replace("\u00AD", "").replace(spaces, " ").trim()

    private const val AT = '\uE000'
    private const val AT_END = '\uE001'
    private val lineMark = Regex("$AT(-?\\d+)$AT_END")

    /** Tag for a line's vertical position, in tenths of a point; removed again by [splitAtGaps]. */
    fun lineAt(y: Float) = "$AT${Math.round(y * 10)}$AT_END"
    fun letters(raw: String) = raw.replace(lineMark, "").count(Char::isLetterOrDigit)

    /** Starts a paragraph wherever the space above a line is clearly larger than usual for the page. */
    fun splitAtGaps(pages: List<String>): List<String> {
        fun median(l: List<Int>) = l.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        val lines = pages.map { it.split('\n') }
        val gaps = lines.map { page ->
            var last: Int? = null
            page.map { line ->
                val y = lineMark.find(line)?.groupValues?.get(1)?.toInt() ?: return@map 0
                // Some PDFs draw blank lines as spaces; those are part of the gap.
                if (line.replace(lineMark, "").all { it.isWhitespace() || it == PARA || it == '\u00A0' }) return@map 0
                val gap = last?.let { y - it } ?: 0
                last = y
                gap
            }
        }
        val usual = median(gaps.flatten().filter { it > 20 })
        return lines.mapIndexed { p, page ->
            val own = gaps[p].filter { it > 20 }
            val normal = if (own.size >= 8) median(own) else usual
            page.mapIndexed { i, line ->
                val text = line.replace(lineMark, "")
                if (normal > 0 && gaps[p][i] > normal * 1.4f && !text.startsWith(PARA)) "$PARA$text" else text
            }.joinToString("\n")
        }
    }

    /** Turns raw PDF pages (lines, with [PARA] at paragraph starts) into flowing paragraphs. */
    fun cleanPages(pages: List<String>): List<Para> {
        val lines = pages.map { p ->
            // A marker may sit on its own; attach it to the line that follows it.
            p.replace("\r", "").replace(Regex("$PARA\\s*"), "\n$PARA").split('\n')
                .filter { it.trim(PARA, ' ', '\t', '\u00A0').isNotEmpty() }
        }
        fun key(l: String): String {
            val t = squash(l.replace(PARA.toString(), ""))
            // Page numbers vary within a running header, but "Chapter 1" and "Chapter 2" are different lines.
            return (if (chapterLine.containsMatchIn(t)) t else t.replace(Regex("""\d+"""), "#")).lowercase()
        }
        fun atEdge(i: Int, size: Int) = i < 2 || i >= size - 2

        val counts = HashMap<String, Int>()
        lines.forEach { page ->
            page.filterIndexed { i, _ -> atEdge(i, page.size) }.map(::key).toSet()
                .forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        val repeated = maxOf(3, pages.size * 3 / 10)

        val out = ArrayList<Para>()
        lines.forEachIndexed { pageIndex, page ->
            val kept = page.filterIndexed { i, line ->
                val plain = squash(line.replace(PARA.toString(), ""))
                val outermost = i == 0 || i == page.size - 1
                !(atEdge(i, page.size) && (counts[key(line)] ?: 0) >= repeated) &&
                    !(outermost && pageNumber.matches(plain) && !romanLine.matches(plain))
            }
            val sb = StringBuilder()
            fun flush() {
                val t = squash(sb.toString()); sb.clear()
                if (t.isEmpty()) return
                val last = out.lastOrNull()
                // Rejoin paragraphs that were split by a page or column break.
                if (last != null && t[0].isLowerCase() && last.text.last() !in ".!?:;\"”") {
                    out[out.size - 1] = last.copy(text = joinLines(last.text, t))
                } else out += Para(t, pageIndex)
            }
            kept.forEachIndexed { i, line ->
                if (line.startsWith(PARA) || i == 0) flush()
                val t = squash(line.replace(PARA.toString(), ""))
                val joined = if (sb.isEmpty()) t else joinLines(sb.toString(), t)
                sb.clear(); sb.append(joined)
            }
            flush()
        }
        return out
    }

    private fun joinLines(a: String, b: String): String =
        if (a.length > 1 && a.last() in "-\u2010" && a[a.length - 2].isLetter() && b.firstOrNull()?.isLowerCase() == true)
            a.dropLast(1) + b
        else "$a $b"

    fun plainText(raw: String, markdown: Boolean): List<Para> {
        val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val blank = Regex("""\n\s*\n""")
        val blocks = if (blank.containsMatchIn(text)) text.split(blank) else text.split('\n')
        return blocks.flatMap { block ->
            if (!markdown) return@flatMap listOf(Para(squash(block)))
            val parts = ArrayList<Para>()
            val sb = StringBuilder()
            fun flush() { parts += Para(squash(sb.toString())); sb.clear() }
            block.lines().forEach { line ->
                val head = Regex("""^\s{0,3}#{1,6}\s+(.*?)#*$""").find(line)
                val item = Regex("""^\s*(?:[-*+]|\d+\.)\s+""").containsMatchIn(line)
                if (head != null) { flush(); parts += Para(squash(inlineMarkdown(head.groupValues[1])), heading = true) }
                else if (!line.trim().startsWith("```")) {
                    if (item) flush()
                    sb.append(inlineMarkdown(line.replace(Regex("""^\s*(?:[-*+]|>)\s+"""), ""))).append(' ')
                }
            }
            flush()
            parts
        }.filter { it.text.isNotEmpty() }
    }

    private fun inlineMarkdown(s: String) = s
        .replace(Regex("""!\[([^]]*)]\([^)]*\)"""), "$1")
        .replace(Regex("""\[([^]]+)]\([^)]*\)"""), "$1")
        .replace(Regex("""(\*\*|__|`|~~)"""), "")
        .replace(Regex("""(?<!\w)[*_](\S[^*_]*)[*_](?!\w)"""), "$1")

    private val numeral = """(?:\d{1,3}|[IVXLCivxlc]{1,7}|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty(?:[- ]\w+)?)"""
    private val chapterLine = Regex("""^(?:chapter|part|book|letter|act|canto|kapitel|chapitre|cap[ií]tulo|capitolo)\s+$numeral(?![\w-])""", RegexOption.IGNORE_CASE)
    private val namedLine = Regex("""^(?:prologue|epilogue|introduction|preface|foreword|afterword|conclusion|appendix(?:\s+\w)?)$""", RegexOption.IGNORE_CASE)
    private val numberedLine = Regex("""^(\d{1,2})[.)]?\s+\p{Lu}.{1,58}$""")
    /** A chapter headed only by a capital numeral. Page numbers in front matter use small ones. */
    private val romanLine = Regex("""^[IVXLC]{1,7}\.?$""")
    private val contentsLine = Regex("""(?:\.\s?){3,}\s*\d+$|\D\s\d{1,4}$""")

    private fun roman(s: String): Int {
        val v = s.mapNotNull { mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100)[it] }
        return v.indices.sumOf { i -> if (i + 1 < v.size && v[i] < v[i + 1]) -v[i] else v[i] }
    }

    private val numbering = Regex("""^[\dA-Z]?[\d.]*\s+""")
    private val groupLine = Regex("""^(?:part|book|volume|section)\s+$numeral(?![\w-])""", RegexOption.IGNORE_CASE)
    private val numberedEntry = Regex("""^\d{1,3}(?:[.):]\s*|\s+)\D""")

    /** Lists chapters that a PDF keeps beneath its parts, or beneath each book of a collection, but not sections within a chapter. */
    private fun chapterEntries(items: List<OutlineEntry>): List<OutlineEntry> = items.flatMap { item ->
        fun numbered(t: String) = numberedEntry.containsMatchIn(t) || chapterLine.containsMatchIn(t)
        val group = groupLine.containsMatchIn(item.title) || (!numbered(item.title) && item.children.count { numbered(it.title) } >= 2)
        if (group) listOf(item) + chapterEntries(item.children) else listOf(item)
    }

    /** Places the entries of a PDF's contents list in its text. */
    fun outlineChapters(outline: List<OutlineEntry>, paras: List<Para>): List<Chapter> {
        // Skip entries that lead nowhere, such as links to the publisher.
        var items = outline.filter { it.children.isNotEmpty() || it.page >= 0 }
        // The book title is often the only real entry, with the chapters beneath it.
        while (items.size in 1..2 && items.any { it.children.isNotEmpty() }) items = items.flatMap { it.children.ifEmpty { listOf(it) } }
        return chapterEntries(items).filter { it.title.isNotEmpty() && it.page >= 0 }.mapNotNull { e ->
            // Several entries can share a page, so look for the heading itself first.
            val exact = paras.indexOfFirst { it.page == e.page && it.text.replace(numbering, "").startsWith(e.title.replace(numbering, ""), ignoreCase = true) }
            val para = if (exact >= 0) exact else paras.indexOfFirst { it.page >= e.page }
            if (para < 0) null else Chapter(e.title, para)
        }.distinctBy { it.para }.sortedBy { it.para }
    }

    private val firstNumeral = Regex("""\s(?:1|i|one)$""", RegexOption.IGNORE_CASE)

    /** The document's own list, unless it is too short to be a real one and the text shows more. */
    fun bestChapters(own: List<Chapter>, paras: List<Para>): List<Chapter> =
        detectChapters(paras).let { found ->
            if (own.size < 3) return@let if (found.size > own.size) found else own
            // Contents lists often point at a page; start at the heading on it, not at the end of the last chapter.
            val byPage = found.groupBy { paras[it.para].page }
            own.map { o ->
                val here = byPage[paras[o.para].page]?.singleOrNull()
                val alone = own.count { paras[it.para].page == paras[o.para].page } == 1
                if (here != null && alone && here.para > o.para && !paras[o.para].text.startsWith(o.title, ignoreCase = true)) o.copy(para = here.para) else o
            }
        }

    /** Finds chapter headings in documents that carry no table of contents of their own. */
    fun detectChapters(paras: List<Para>): List<Chapter> {
        val before = IntArray(paras.size + 1).also { a -> paras.forEachIndexed { i, p -> a[i + 1] = a[i] + p.text.length } }
        fun title(i: Int): String {
            val t = paras[i].text
            val head = chapterLine.find(t)?.value ?: return t
            if (t.length > 90) return head
            val next = paras.getOrNull(i + 1)?.text
            val bare = t.length <= head.length + 1
            return if (bare && next != null && next.length <= 70 && next.last() !in ".,;:" && !chapterLine.containsMatchIn(next)) "${head.trimEnd('.')}: $next" else t
        }
        val named = paras.indices.filter { i ->
            val t = paras[i].text
            val m = chapterLine.find(t)
            if (m == null) namedLine.matches(t)
            // Prose such as "Chapter 4 describes…" is not a heading; "CHAPTER 4 It was…" is.
            else (t.length <= 90 && (t.last() !in ".,;" || t.length <= m.value.length + 1) && !t.drop(m.value.length).trimStart().let { r -> r.isNotEmpty() && r[0].isLowerCase() }) ||
                t.substringBefore(' ').let { it.length > 3 && it == it.uppercase() }
        }.filter { i -> chapterLine.find(paras[i].text)?.let { m -> !contentsLine.containsMatchIn(paras[i].text.drop(m.value.length)) } ?: true }
        if (named.count { chapterLine.containsMatchIn(paras[it].text) } >= 2) {
            // A heading can appear again in a contents list or notes; the real one is followed by the most text.
            val body = named.mapIndexed { n, i -> i to before[named.getOrElse(n + 1) { paras.size }] - before[i] }.toMap()
            fun head(i: Int) = (chapterLine.find(paras[i].text)?.value ?: paras[i].text).lowercase()
            val real = named.groupBy(::head).map { (_, same) -> same.maxBy { body.getValue(it) } }.toMutableSet()
            // Numbering may start again in each part, or in each book of a collection. Such a run is about as long as the others.
            named.filter { chapterLine.containsMatchIn(paras[it].text) }.groupBy { head(it).substringBefore(' ') }.values.forEach { kind ->
                val runs = ArrayList<MutableList<Int>>()
                kind.forEach { i ->
                    val restart = firstNumeral.containsMatchIn(head(i)) && runs.lastOrNull()?.any { !firstNumeral.containsMatchIn(head(it)) } == true
                    if (runs.isEmpty() || restart) runs += ArrayList<Int>()
                    runs.last() += i
                }
                val lengths = runs.map { r -> r.sumOf { body.getValue(it) } }
                val long = runs.filterIndexed { n, r -> r.map(::head).distinct().size >= 2 && lengths[n] > 0 && lengths[n] >= lengths.max() / 4 }
                if (long.size >= 2) long.forEach { r -> real += r.groupBy(::head).values.map { same -> same.maxBy { body.getValue(it) } } }
            }
            return real.sorted().map { Chapter(title(it), it) }
        }
        // Otherwise accept headings numbered 1, 2, 3… that are far enough apart not to be a list.
        val run = ArrayList<Int>()
        paras.forEachIndexed { i, p ->
            val n = numberedLine.find(p.text)?.groupValues?.get(1)?.toInt() ?: return@forEachIndexed
            if (p.text.last() in ".,;:" || contentsLine.containsMatchIn(p.text)) return@forEachIndexed
            if (n == run.size + 1 && (run.isEmpty() || before[i] - before[run.last()] > 400)) run += i
        }
        fun withNamed(list: List<Chapter>) = (list + paras.indices.filter { namedLine.matches(paras[it].text) }.map { Chapter(paras[it].text, it) })
            .distinctBy { it.para }.sortedBy { it.para }
        if (run.size >= 3) return withNamed(run.map { Chapter(paras[it].text, it) })
        run.clear()
        paras.forEachIndexed { i, p ->
            if (romanLine.matches(p.text) && roman(p.text) == run.size + 1 && (run.isEmpty() || before[i] - before[run.last()] > 400)) run += i
        }
        return if (run.size >= 3) withNamed(run.map { Chapter("Chapter " + paras[it].text.trimEnd('.'), it) }) else emptyList()
    }

    fun sentences(paras: List<Para>, locale: Locale = Locale.ENGLISH): List<Sentence> {
        val it = BreakIterator.getSentenceInstance(locale)
        return paras.flatMapIndexed { p, para -> split(para.text, it).map { r -> Sentence(p, r.first, r.second) } }
    }

    private fun split(text: String, iter: BreakIterator): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        iter.setText(text)
        var start = 0
        var end = iter.next()
        while (end != BreakIterator.DONE) {
            // Do not stop at "Dr." or an initial such as "J.".
            if (end == text.length || !abbreviation.containsMatchIn(text.substring(start, end))) {
                addLimited(text, start, end, out)
                start = end
            }
            end = iter.next()
        }
        if (start < text.length) addLimited(text, start, text.length, out)
        return out
    }

    /** Breaks overlong sentences at a clause or word boundary, so speech starts promptly. */
    private fun addLimited(text: String, from: Int, to: Int, out: MutableList<Pair<Int, Int>>) {
        var s = from
        while (to - s > MAX_SENTENCE) {
            val window = text.substring(s, s + MAX_SENTENCE)
            var cut = window.indexOfLast { it in ";:,—，、；" } + 1
            if (cut < MAX_SENTENCE / 3) cut = window.lastIndexOf(' ') + 1
            if (cut < MAX_SENTENCE / 3) cut = MAX_SENTENCE
            if (text[s + cut - 1].isHighSurrogate()) cut--
            out += s to s + cut
            s += cut
        }
        if (text.substring(s, to).isNotBlank()) out += s to to
    }

    /** Splits a sentence at punctuation into pieces that start quickly; joined, they equal [s]. */
    fun clauses(s: String): List<String> {
        val out = ArrayList<String>()
        var from = 0
        Regex("""[,;:—]\s+""").findAll(s).forEach { m ->
            val end = m.range.last + 1
            if (end - from >= 25 && s.length - end >= 25) { out += s.substring(from, end); from = end }
        }
        // No early pause: break at a word so the wait stays short.
        if (out.isEmpty() && s.length > 140) s.indexOf(' ', 70).takeIf { it in 1..s.length - 25 }?.let { out += s.substring(0, it + 1); from = it + 1 }
        out += s.substring(from)
        return out
    }

    /** What is sent to the voice; the text on screen is unchanged. Empty means nothing to say. */
    fun speakable(s: String): String {
        val t = squash(s.replace(url, "link").replace(citation, "")
            .replace(Regex("""[•▪●◦■□►*_#|<>{}~^\\]+"""), " ").replace(Regex("""[.·…]{3,}"""), "… "))
        return if (t.any { it.isLetterOrDigit() }) t else ""
    }

    /** Range of the whole words from one character to another, in either direction. */
    fun wordsBetween(text: String, from: Int, to: Int): IntRange? {
        if (text.isEmpty()) return null
        var a = minOf(from, to).coerceIn(text.indices); var b = maxOf(from, to).coerceIn(text.indices)
        while (a > 0 && !text[a].isWhitespace() && !text[a - 1].isWhitespace()) a--
        while (b < text.length - 1 && !text[b].isWhitespace() && !text[b + 1].isWhitespace()) b++
        while (a < b && text[a].isWhitespace()) a++
        while (b > a && text[b].isWhitespace()) b--
        return if (text[a].isWhitespace()) null else a..b
    }

    /** Range of the word at [fraction] of the way through the sentence. */
    fun wordAt(text: String, s: Sentence, fraction: Float): IntRange? {
        if (s.end > text.length || s.end <= s.start) return null
        var i = (s.start + ((s.end - s.start) * fraction).toInt()).coerceIn(s.start, s.end - 1)
        while (i > s.start && text[i].isWhitespace()) i--
        if (text[i].isWhitespace()) return null
        var a = i; var b = i
        while (a > s.start && !text[a - 1].isWhitespace()) a--
        while (b < s.end - 1 && !text[b + 1].isWhitespace()) b++
        return a..b
    }
}
