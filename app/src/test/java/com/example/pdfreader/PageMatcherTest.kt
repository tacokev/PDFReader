package com.example.pdfreader

import org.junit.Assert.assertEquals
import org.junit.Test

class PageMatcherTest {
    private fun matcher(pages: List<String>, paras: List<Para>) = PageMatcher(paras) { PageMatcher.plain(pages[it]) }
    private fun found(pages: List<String>, paras: List<Para>, page: Int) =
        matcher(pages, paras).pieces(page).map { it.para to PageMatcher.plain(pages[page]).substring(it.at, it.at + it.length) }

    @Test fun findsParagraphsAfterHeadersAndHyphens() {
        val pages = listOf("My Book 12\nThe light-\nhouse stood alone.\nNobody came.\n12")
        assertEquals(listOf(0 to "Thelighthousestoodalone", 1 to "Nobodycame"), found(pages, listOf(Para("The lighthouse stood alone."), Para("Nobody came.")), 0))
    }

    @Test fun followsParagraphOntoNextPage() {
        val pages = listOf("First one here. She walked down to the", "My Book\nharbour every single evening. Then home.")
        val paras = listOf(Para("First one here."), Para("She walked down to the harbour every single evening."), Para("Then home.", 1))
        assertEquals(listOf(0 to "Firstonehere", 1 to "Shewalkeddowntothe"), found(pages, paras, 0))
        assertEquals(listOf(1 to "harboureverysingleevening", 2 to "Thenhome"), found(pages, paras, 1))
    }

    @Test fun tellsRepeatedParagraphsApart() {
        val pieces = matcher(listOf("Yes. No. Yes."), listOf(Para("Yes."), Para("No."), Para("Yes."))).pieces(0)
        assertEquals(listOf(0, 3, 5), pieces.map { it.at })
    }

    @Test fun paintsOnlyTheChosenWordsLineByLine() {
        val boxes = List(8) { i -> val x = (i % 4) * 0.1f; val y = if (i < 4) 0.1f else 0.2f; Box(x, y, x + 0.09f, y + 0.05f) }
        val text = PageText("abcdefgh", boxes)
        val painted = PageMatcher(listOf(Para("ab cd ef gh"))) { text.letters }.paint(0, text, listOf(Highlight(0, 3, 8, 2)))
        assertEquals(listOf(2 to boxes[2].with(boxes[3]), 2 to boxes[4].with(boxes[5])), painted)
    }

    @Test fun ignoresLigaturesAndAccents() = assertEquals("fiancee", PageMatcher.letters("ﬁancée").first)
}
