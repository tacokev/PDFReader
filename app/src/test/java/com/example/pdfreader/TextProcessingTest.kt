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

    @Test fun findsChaptersHeadedOnlyByNumerals() {
        val pages = listOf("I", "II", "III", "IV").mapIndexed { i, n -> "$m$n\n$m${"Alpha Bravo Carol Delta".split(' ')[i]} ${body.text}\n$m${i + 1}\n" }
        val paras = TextProcessing.cleanPages(pages)
        assertEquals(listOf("Chapter I", "Chapter II", "Chapter III", "Chapter IV"), TextProcessing.detectChapters(paras).map { it.title })
    }

    @Test fun shortContentsListGivesWayToRealChapters() {
        val paras = listOf(Para("Chapter 1"), body, Para("Chapter 2"), body, Para("Chapter 3"), body)
        assertEquals(3, TextProcessing.bestChapters(listOf(Chapter("Cover", 0)), paras).size)
        val own = (0..3).map { Chapter("Own $it", it) }
        assertEquals(own, TextProcessing.bestChapters(own, paras))
    }

    @Test fun keepsChapterHeadingsInShortDocuments() {
        val pages = (1..4).map { "${m}Chapter $it\n$m${"Alpha Bravo Carol Delta".split(' ')[it - 1]} ${body.text}\n$m$it\n" }
        assertEquals(4, TextProcessing.detectChapters(TextProcessing.cleanPages(pages)).size)
    }

    @Test fun contentsListStartsAtTheHeadingOnItsPage() {
        val paras = (1..3).flatMap { listOf(Para("The end of the chapter before.", it), Para("CHAPTER $it", it), body.copy(page = it)) }
        val own = (0..2).map { Chapter("${it + 1} — A Title", it * 3) }
        assertEquals(listOf(1, 4, 7), TextProcessing.bestChapters(own, paras).map { it.para })
    }

    @Test fun splitsParagraphsAtLargerGaps() {
        var y = 50f
        fun line(text: String, gap: Float): String { y += gap; return TextProcessing.lineAt(y) + text }
        val page = listOf(line("CHAPTER I.", 0f), line("First line of text", 24f), line("continues here", 12f), line("and ends.", 12f),
            line("Second paragraph", 24f), line("goes on", 12f), line("and on", 12f), line("and on", 12f), line("until done.", 12f)).joinToString("\n")
        assertEquals(listOf("CHAPTER I.", "First line of text continues here and ends.", "Second paragraph goes on and on and on until done."),
            TextProcessing.cleanPages(TextProcessing.splitAtGaps(listOf(page))).map { it.text })
    }

    @Test fun headingMayEndWithPeriod() {
        assertEquals(listOf("CHAPTER I: Down the Rabbit-Hole", "CHAPTER II: Who Stole the Tarts?"),
            chapters("CHAPTER I.", "Down the Rabbit-Hole", body, "CHAPTER II.", "Who Stole the Tarts?", body).map { it.title })
    }

    @Test fun blankLinesDrawnAsSpacesCountAsGaps() {
        val texts = listOf("One starts", "and ends.", "  ", "Two starts", "and goes on", "and ends.", " ", "Three.")
        val page = texts.mapIndexed { i, t -> TextProcessing.lineAt(50f + i * 12) + t }.joinToString("\n")
        assertEquals(3, TextProcessing.cleanPages(TextProcessing.splitAtGaps(listOf(page))).size)
    }
}
