package com.example.pdfreader

import org.json.JSONArray
import org.json.JSONObject

/** Marks point at characters of a paragraph, so they stay put if sentences are ever split differently. */
data class Bookmark(val para: Int, val start: Int)
data class Highlight(val para: Int, val start: Int, val end: Int, val color: Int)

data class Marks(val bookmarks: List<Bookmark> = emptyList(), val highlights: List<Highlight> = emptyList()) {
    fun bookmarkIn(s: Sentence) = bookmarks.find { it.para == s.para && it.start in s.start until s.end }

    fun toggleBookmark(s: Sentence): Marks {
        val on = bookmarkIn(s)
        return copy(bookmarks = if (on != null) bookmarks - on else (bookmarks + Bookmark(s.para, s.start)).sortedWith(compareBy({ it.para }, { it.start })))
    }

    /** Adds [h]. Text has one colour at a time: the same colour joins up, another colour gives way. */
    fun highlight(h: Highlight): Marks {
        val (touched, rest) = highlights.partition { it.para == h.para && it.start < h.end && it.end > h.start }
        val (same, other) = touched.partition { it.color == h.color }
        val joined = h.copy(start = minOf(h.start, same.minOfOrNull { it.start } ?: h.start), end = maxOf(h.end, same.maxOfOrNull { it.end } ?: h.end))
        val left = other.flatMap { listOf(it.copy(end = h.start), it.copy(start = h.end)) }.filter { it.end > it.start }
        return copy(highlights = (rest + left + joined).sortedWith(compareBy({ it.para }, { it.start })))
    }

    /** Removes every highlight that touches characters [start, end). */
    fun clear(para: Int, start: Int, end: Int) = copy(highlights = highlights.filterNot { it.para == para && it.start < end && it.end > start })

    fun encode() = JSONObject()
        .put("bookmarks", JSONArray().apply { bookmarks.forEach { put(JSONArray().put(it.para).put(it.start)) } })
        .put("highlights", JSONArray().apply { highlights.forEach { put(JSONArray().put(it.para).put(it.start).put(it.end).put(it.color)) } })
        .toString()

    companion object {
        fun decode(s: String): Marks {
            val o = JSONObject(s)
            val b = o.getJSONArray("bookmarks"); val h = o.getJSONArray("highlights")
            return Marks(List(b.length()) { i -> b.getJSONArray(i).let { Bookmark(it.getInt(0), it.getInt(1)) } },
                List(h.length()) { i -> h.getJSONArray(i).let { Highlight(it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3)) } })
        }
    }
}
