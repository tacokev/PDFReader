package com.example.pdfreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextProcessingTest {
    private val m = TextProcessing.PARA
    private fun split(text: String) = TextProcessing.sentences(listOf(Para(text))).map { text.substring(it.start, it.end).trim() }

    @Test fun joinsWrappedLinesAndHyphens() {
        assertEquals(listOf("The quick brown fox jumped.", "Next one."),
            TextProcessing.cleanPages(listOf("${m}The quick bro-\nwn fox\njumped.\n${m}Next one.\n")).map { it.text })
    }

    @Test fun removesRepeatedHeadersAndPageNumbers() {
        val pages = (1..5).map { "${m}My Book Title\n${m}Unique body text ${"abcde"[it - 1]} here.\n${m}$it\n" }
        val text = TextProcessing.cleanPages(pages).map { it.text }
        assertEquals(5, text.size)
        assertTrue(text.all { it.startsWith("Unique body") })
    }

    @Test fun rejoinsParagraphAcrossPages() {
        val p = TextProcessing.cleanPages(listOf("${m}This sentence runs\n", "${m}onto the next page.\n"))
        assertEquals("This sentence runs onto the next page.", p.single().text)
    }

    @Test fun keepsAbbreviationsTogether() {
        assertEquals(listOf("Dr. Smith met J. R. Jones.", "They talked."), split("Dr. Smith met J. R. Jones. They talked."))
    }

    @Test fun splitsLongSentencesWithoutLosingText() {
        val text = "word another, ".repeat(80).trim()
        val s = TextProcessing.sentences(listOf(Para(text)))
        assertTrue(s.all { it.end - it.start <= 220 })
        assertEquals(text, s.joinToString("") { text.substring(it.start, it.end) })
    }

    @Test fun clausesKeepAllText() {
        val text = "When the long winter finally ended, the villagers came out of their houses, and they began to plant."
        val c = TextProcessing.clauses(text)
        assertTrue(c.size > 1)
        assertEquals(text, c.joinToString(""))
        assertEquals(listOf("Short, one."), TextProcessing.clauses("Short, one."))
    }

    @Test fun speakableDropsNoise() {
        assertEquals("See link for more.", TextProcessing.speakable("See https://a.b/c?d=1 for more[12, 13]."))
        assertEquals("", TextProcessing.speakable("* * *"))
    }

    @Test fun wordAtFindsWholeWords() {
        val t = "Hello big world"; val s = Sentence(0, 0, t.length)
        assertEquals(0..4, TextProcessing.wordAt(t, s, 0f))
        assertEquals(10..14, TextProcessing.wordAt(t, s, 1f))
    }

    @Test fun markdownIsStripped() {
        val p = TextProcessing.plainText("# Title\nSome **bold** [link](http://x.y).\n\n- one\n- two", true)
        assertEquals(listOf("Title", "Some bold link.", "one", "two"), p.map { it.text })
        assertTrue(p[0].heading)
    }
}
