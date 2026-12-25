package com.example.pdfreader

import java.text.BreakIterator
import java.util.Locale

data class Para(val text: String, val page: Int = 0, val heading: Boolean = false)
data class Chapter(val title: String, val para: Int)
data class Content(val paras: List<Para>, val chapters: List<Chapter> = emptyList())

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

    /** Turns raw PDF pages (lines, with [PARA] at paragraph starts) into flowing paragraphs. */
    fun cleanPages(pages: List<String>): List<Para> {
        val lines = pages.map { p ->
            // A marker may sit on its own; attach it to the line that follows it.
            p.replace("\r", "").replace(Regex("$PARA\\s*"), "\n$PARA").split('\n')
                .filter { it.trim(PARA, ' ', '\t', '\u00A0').isNotEmpty() }
        }
        fun key(l: String) = squash(l.replace(PARA.toString(), "")).replace(Regex("""\d+"""), "#").lowercase()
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
                    !(outermost && pageNumber.matches(plain))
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
