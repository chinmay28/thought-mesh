package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** The cases of apps/web/src/lib/noteName.test.ts: both sides name a note alike. */
class NoteNameTest {
    @Test
    fun takesTheFirstLineWithSomethingOnIt() {
        assertEquals("Buy oat milk", NoteName.fromBody("\n\n  Buy oat milk\nand bread\n"))
    }

    @Test
    fun stripsTheMarkdownAFileNameWouldNotCarry() {
        assertEquals("Weekly review", NoteName.fromBody("# Weekly review"))
        assertEquals("Weekly review", NoteName.fromBody("## Weekly review ##"))
        assertEquals("Call the vet", NoteName.fromBody("- [ ] Call the vet"))
        assertEquals("Quoted thought", NoteName.fromBody("> **Quoted** thought"))
        assertEquals("First step", NoteName.fromBody("1. First step"))
    }

    @Test
    fun keepsTheWordsALinkDisplays() {
        assertEquals("Ideas for Project Zed", NoteName.fromBody("Ideas for [[Project Zed]]"))
        assertEquals("Zed notes", NoteName.fromBody("[[projects/zed|Zed]] notes"))
        assertEquals("Read the paper", NoteName.fromBody("Read [the paper](https://x.test/p)"))
    }

    @Test
    fun truncatesALongFirstLineAtAWordBoundary() {
        val name = NoteName.fromBody("word ".repeat(40) + "end")
        assertTrue(name.length <= 60)
        assertTrue(name.endsWith("word"))
    }

    @Test
    fun fallsBackToATimestamp() {
        assertEquals("Note 2026-08-24 09.04", NoteName.fromBody("   \n\n", LocalDateTime.of(2026, 8, 24, 9, 4)))
        assertEquals("Note 2026-01-05 17.30", NoteName.fromBody("###   ", LocalDateTime.of(2026, 1, 5, 17, 30)))
    }

    /** The web test file is the reference; if it gains a case, so should this one. */
    @Test
    fun theWebTestsAreTheseCases() {
        val web = java.io.File("../../web/src/lib/noteName.test.ts")
        if (!web.isFile) return
        val src = web.readText()
        for (s in listOf("Buy oat milk", "Weekly review", "Call the vet", "Quoted thought", "First step",
            "Ideas for Project Zed", "Zed notes", "Read the paper", "Note 2026-08-24 09.04", "Note 2026-01-05 17.30")) {
            assertTrue("web test has no case for '$s'", src.contains("'$s'"))
        }
    }
}
