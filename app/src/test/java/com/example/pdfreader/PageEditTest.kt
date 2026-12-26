package com.example.pdfreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageEditTest {
    // The second paragraph runs from page 0 onto page 1, and the fourth from page 1 onto page 2.
    private val pages = listOf("First one here. She walked down to the", "harbour every single evening. Then home. It rained for days on end and", "nobody went outside at all. The end.")
    private val paras = listOf(Para("First one here."), Para("She walked down to the harbour every single evening."), Para("Then home.", 1),
        Para("It rained for days on end and nobody went outside at all.", 1), Para("The end.", 2))
    private fun parts(page: Int) = PageMatcher(paras) { PageMatcher.plain(pages.getOrElse(it) { "" }) }.parts(page)
    private fun text(page: Int) = parts(page).map { paras[it.para].text.substring(it.start, it.end) }
    private fun edit(page: Int, vararg lines: String) = Rewrite.replace(paras, page, parts(page), lines.toList())

    @Test fun findsTheTextOfEachPage() {
        assertEquals(listOf("First one here.", "She walked down to the"), text(0))
        assertEquals(listOf("harbour every single evening.", "Then home.", "It rained for days on end and"), text(1))
        assertEquals(listOf("nobody went outside at all.", "The end."), text(2))
    }

    @Test fun savingUnchangedTextChangesNothing() = pages.indices.forEach { p ->
        val r = edit(p, *text(p).toTypedArray())
        assertEquals(paras, r.paras); assertTrue(r.hunks.isEmpty())
        assertEquals(paras.indices.toList(), r.kept.map { it.toPara }.distinct())
    }

    @Test fun editsParagraphsThatCrossPages() {
        val r = edit(1, "port every single evening.", "Then home.", "It snowed for days on end and")
        assertEquals("She walked down to the port every single evening.", r.paras[1].text)
        assertEquals(Para("It snowed for days on end and nobody went outside at all.", 1), r.paras[3])
        assertEquals(paras.size, r.paras.size)
        assertEquals(listOf(Hunk(0..0, 0..0), Hunk(2..2, 2..2)), r.hunks)
    }

    @Test fun marksFollowTheirWords() {
        val m = Marks(listOf(Bookmark(1, 0), Bookmark(4, 0)), listOf(Highlight(2, 5, 9, 1), Highlight(3, 0, 13, 2), Highlight(4, 4, 7, 0)))
        val r = edit(1, "harbour every single evening.", "A new one.", "Then home.", "It snowed for days on end and")
        val moved = r.marks(m)
        fun at(h: Highlight) = r.paras[h.para].text.substring(h.start, h.end)
        assertEquals(listOf("home", "It snowed for", "end"), moved.highlights.map(::at))
        assertEquals(listOf(Bookmark(1, 0), Bookmark(5, 0)), moved.bookmarks)
    }

    @Test fun splitsAndJoinsParagraphs() {
        val split = edit(0, "First", "one here.", "She walked down to the")
        assertEquals(listOf("First", "one here."), split.paras.take(2).map { it.text })
        assertEquals("here", split.marks(Marks(highlights = listOf(Highlight(0, 10, 14, 0)))).highlights.single().let { split.paras[it.para].text.substring(it.start, it.end) })
        assertEquals(1 to 0, split.place(0, 6)!!.let { it.toPara to it.toStart })
        assertEquals("First one here. She walked down to the harbour every single evening.", edit(0, "First one here. She walked down to the").paras[0].text)
    }

    @Test fun removesAPageWithItsText() {
        val r = Rewrite.remove(paras, 1, parts(1))
        assertEquals(listOf(Para("First one here."), Para("She walked down to the"), Para("nobody went outside at all.", 1), Para("The end.", 1)), r.paras)
        assertEquals(2 to 0, r.place(2, 0)!!.let { it.toPara to it.toStart })
        assertEquals(listOf(Highlight(3, 0, 3, 0)), r.marks(Marks(highlights = listOf(Highlight(2, 0, 4, 0), Highlight(4, 0, 3, 0)))).highlights)
        assertEquals(listOf(Chapter("One", 0), Chapter("Two", 2)), r.chapters(listOf(Chapter("One", 0), Chapter("Two", 2)), paras))
        assertEquals(listOf(Chapter("Three", 3)), r.chapters(listOf(Chapter("Three", 4)), paras))
    }

    @Test fun removesTheFirstAndLastPages() {
        assertEquals(listOf("harbour every single evening.", "Then home."), Rewrite.remove(paras, 0, parts(0)).paras.take(2).map { it.text })
        val r = Rewrite.remove(paras, 2, parts(2))
        assertEquals("It rained for days on end and", r.paras.last().text)
        assertNull(r.place(4, 0))
    }

    @Test fun writesOnAnEmptyPage() {
        val old = listOf(Para("One."), Para("Three.", 2))
        val r = Rewrite.replace(old, 1, emptyList(), listOf("Two."))
        assertEquals(listOf(Para("One."), Para("Two.", 1), Para("Three.", 2)), r.paras)
        assertEquals(2, r.place(1, 0)!!.toPara)
    }

    @Test fun clearsAPage() = assertEquals(listOf("First one here.", "She walked down to the", "nobody went outside at all.", "The end."), edit(1).paras.map { it.text })

    @Test fun insertsBetweenEveryPair() {
        val r = edit(1, "A.", "harbour every single evening.", "B.", "Then home.", "C.", "It rained for days on end and", "D.")
        assertEquals("She walked down to the A.", r.paras[1].text)
        assertEquals("D. nobody went outside at all.", r.paras[7].text)
    }
}
