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

    private val body = Para("Plenty of ordinary story text goes here. ".repeat(20).trim())
    private fun chapters(vararg p: Any) = TextProcessing.detectChapters(p.map { it as? Para ?: Para(it as String) })

    @Test fun findsChaptersAndSkipsContentsList() {
        val c = chapters("Contents", "Chapter 1 ..... 5", "Chapter 2 ..... 19", "Chapter 1", "The Arrival", body, "Chapter 2", body, "Chapter 2 describes the town.", body)
        assertEquals(listOf("Chapter 1: The Arrival", "Chapter 2"), c.map { it.title })
        assertEquals(listOf(3, 6), c.map { it.para })
    }

    @Test fun repeatedHeadingUsesTheRealChapter() {
        assertEquals(listOf(2, 4), chapters("Chapter One", "Chapter Two", "Chapter One", body, "Chapter Two", body).map { it.para })
    }

    @Test fun findsNumberedHeadingsButNotLists() {
        assertEquals(3, chapters("1 Introduction", body, "2 Method", body, "3 Results", body).size)
        assertEquals(0, chapters("1. Eggs", "2. Milk", "3. Bread", body).size)
        assertEquals(0, chapters(body, body).size)
    }

    @Test fun comparesVersions() {
        assertTrue(Updater.isNewer("1.1", "1.0")); assertTrue(Updater.isNewer("v1.10", "1.9")); assertTrue(Updater.isNewer("2", "1.9.9"))
        assertEquals(false, Updater.isNewer("1.1", "1.1.0")); assertEquals(false, Updater.isNewer("1.0", "1.1"))
    }
}
