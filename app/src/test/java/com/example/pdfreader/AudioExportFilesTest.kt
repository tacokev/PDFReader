package com.example.pdfreader

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioExportFilesTest {
    private val doc = Doc(Content(listOf(Para("Preface here."), Para("One. Two."), Para("Three.")),
        listOf(Chapter("A", 1), Chapter("B", 2))), "en")

    @Test fun chaptersCoverTheirSentences() {
        assertEquals(listOf("One.", "Two."), doc.sentencesOfChapter(0).map { doc.textOf(it).trim() })
        assertEquals(listOf("Three."), doc.sentencesOfChapter(1).map { doc.textOf(it).trim() })
    }

    @Test fun pausesLongerBetweenParagraphs() =
        assertEquals(listOf(0.45f, 0.12f, 0.45f, 0.45f), doc.sentences.indices.map(doc::pauseAfter))

    @Test fun fileNamesAreSafe() {
        assertEquals("AC DC Live 1.m4a", exportFileName("AC/DC: Live? 1."))
        assertEquals("Audio.m4a", exportFileName("???"))
        assertEquals(84, exportFileName("x".repeat(300)).length)
    }
}
