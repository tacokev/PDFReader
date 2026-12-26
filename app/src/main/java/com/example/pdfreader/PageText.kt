package com.example.pdfreader

import java.text.Normalizer

/** A rectangle on a page, in fractions of the page's width and height. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun with(b: Box) = Box(minOf(left, b.left), minOf(top, b.top), maxOf(right, b.right), maxOf(bottom, b.bottom))
}

/** The letters and digits of a page in reading order, and where each one is. */
class PageText(val letters: String, val boxes: List<Box>)

/** Finds paragraphs back on the PDF pages they came from. Only letters are compared, as spacing and hyphens change on import. */
class PageMatcher(private val paras: List<Para>, private val pageLetters: (Int) -> String) {
    /** [length] letters of a paragraph from letter [from] on, found at letter [at] of the page. */
    class Piece(val para: Int, val from: Int, val at: Int, val length: Int)

    /** The paragraphs that may have text on [page]: those that begin there, and the one before, which may run on. */
    fun candidates(page: Int): IntRange {
        val first = paras.indexOfFirst { it.page >= page }.let { if (it < 0) paras.size else it }
        var end = first
        while (end < paras.size && paras[end].page == page) end++
        return maxOf(0, first - 1) until end
    }

    fun pieces(page: Int): List<Piece> {
        val out = ArrayList<Piece>()
        val text = pageLetters(page)
        var cursor = 0
        fun place(para: Int, start: Int) {
            val letters = letters(paras[para].text).first
            var from = start
            // A paragraph can be interrupted, for instance by a page number that was left out.
            while (from < letters.length) {
                val (at, n) = longest(letters, from, text, cursor)
                if (n < minOf(ENOUGH, letters.length - from)) break
                out += Piece(para, from, at, n)
                from += n; cursor = at + n
            }
        }
        val range = candidates(page)
        for (p in range) {
            if (paras[p].page < page) place(p, readBefore(p, page))
            else if (p < range.last) place(p, 0)
            else {
                // The last one may break off at the foot of the page, after only a word or two.
                val letters = letters(paras[p].text).first
                val before = out.size
                place(p, 0)
                if (out.size == before) longest(letters, 0, text, cursor, last = true).let { (at, n) -> if (n >= 2) out += Piece(p, 0, at, n) }
            }
        }
        return out
    }

    /** How many letters of a paragraph were used up on the pages before [page]. */
    private fun readBefore(para: Int, page: Int): Int {
        val letters = letters(paras[para].text).first
        var from = 0
        for (p in paras[para].page until page) {
            if (from >= letters.length) break
            val n = longest(letters, from, pageLetters(p), 0, last = p == paras[para].page).second
            if (n >= 2) from += n
        }
        return from
    }

    companion object {
        private const val ENOUGH = 12

        /** The letters and digits of [text] without accents, and the character each came from. */
        fun letters(text: String): Pair<String, IntArray> {
            val sb = StringBuilder(); val from = ArrayList<Int>()
            var i = 0
            while (i < text.length) {
                val n = Character.charCount(text.codePointAt(i))
                for (c in plain(text.substring(i, i + n))) { sb.append(c); from += i }
                i += n
            }
            return sb.toString() to from.toIntArray()
        }

        fun plain(s: String): String =
            (if (s.all { it.code < 128 }) s else Normalizer.normalize(s, Normalizer.Form.NFKD)).filter(Char::isLetterOrDigit)

        /** Where the longest possible run of [s] from [from] on appears in [text], and its length. */
        private fun longest(s: String, from: Int, text: String, cursor: Int, last: Boolean = false): Pair<Int, Int> {
            fun find(n: Int) = s.substring(from, from + n).let { if (last) text.lastIndexOf(it).takeIf { i -> i >= cursor } ?: -1 else text.indexOf(it, cursor) }
            var low = 0; var high = s.length - from
            while (low < high) { val mid = (low + high + 1) / 2; if (find(mid) >= 0) low = mid else high = mid - 1 }
            return (if (low == 0) -1 else find(low)) to low
        }

        /** Joins letters that follow each other on a line. */
        fun lines(boxes: List<Box>): List<Box> {
            val out = ArrayList<Box>()
            for (b in boxes) {
                if (b.right <= b.left || b.bottom <= b.top) continue
                val a = out.lastOrNull()
                val shared = if (a == null) 0f else minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
                if (a != null && shared > 0.5f * minOf(a.bottom - a.top, b.bottom - b.top) && b.right >= a.left && b.left - a.right < 0.1f) out[out.size - 1] = a.with(b)
                else out += b
            }
            return out
        }
    }

    /** The colour and place of every part of [highlights] on [page]. */
    fun paint(page: Int, text: PageText, highlights: List<Highlight>): List<Pair<Int, Box>> {
        val pieces = pieces(page).groupBy { it.para }
        return highlights.flatMap { h ->
            val source = paras.getOrNull(h.para)?.let { letters(it.text).second } ?: return@flatMap emptyList()
            pieces[h.para].orEmpty().flatMap { p ->
                val boxes = (0 until p.length).filter { source[p.from + it] in h.start until h.end }.map { text.boxes[p.at + it] }
                lines(boxes).map { h.color to it }
            }
        }
    }
}
