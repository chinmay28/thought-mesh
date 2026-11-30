package io.github.chinmay28.thoughtmesh.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.LocalDateTime

/** The API's note handlers, the composer, /today and the share sheet, on the phone. */
class NotesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun notes() = Notes(Mesh(FileVault(tmp.newFolder("vault"))))

    @Test
    fun createByNameAndFolderOrByPath() {
        val n = notes()
        assertEquals("ideas/What is a --mesh.md", n.create(name = "What is a [[mesh]]", dir = "/ideas/").path)
        assertEquals("journal/x.md", n.create(path = "journal/x", content = "hi").path)
        try {
            n.create(name = "What is a [[mesh]]", dir = "ideas")
            fail("a taken name is an ExistsException (409)")
        } catch (_: ExistsException) {
        }
    }

    @Test
    fun aSaveAgainstAMovedFileIsStale() {
        val n = notes()
        val made = n.create(path = "a.md", content = "one")
        val saved = n.save("a.md", "two", made.mtimeMs)
        try {
            n.save("a.md", "three", made.mtimeMs)
            fail("a stale base must be refused")
        } catch (_: StaleException) {
        }
        n.save("a.md", "three", saved.mtimeMs)
        n.save("a.md", "forced", null)
        assertEquals("forced", n.get("a.md").content)
    }

    @Test
    fun getCarriesLinksAndBacklinks() {
        val n = notes()
        n.create(path = "A.md", content = "[[B]] [[Missing]]")
        n.create(path = "B.md", content = "")
        val a = n.get("A.md")
        assertEquals(listOf("B.md", null), a.links.map { it.path })
        assertEquals(listOf("A.md"), n.get("B.md").backlinks.map { it.path })
    }

    @Test
    fun todayIsMadeOnceWithItsHeading() {
        val n = notes()
        val day = LocalDate.of(2026, 11, 30)
        val (first, created) = n.today(day)
        assertEquals("journal/2026-11-30.md", first.path)
        assertTrue(created)
        assertEquals("# 2026-11-30\n\n", n.get(first.path).content)
        assertFalse(n.today(day).second)
    }

    @Test
    fun theComposerNamesFromTheFirstLineAndStepsPastTakenNames() {
        val n = notes()
        val now = LocalDateTime.of(2026, 11, 30, 9, 4)
        assertEquals("Shopping list.md", n.newFromBody("# Shopping list\n- eggs  \n", now = now).path)
        assertEquals("Shopping list 2.md", n.newFromBody("Shopping list", now = now).path)
        assertEquals("# Shopping list\n- eggs\n", n.get("Shopping list.md").content)
        assertEquals("Note 2026-11-30 09.04.md", n.newFromBody("***", now = now).path)
    }

    @Test
    fun sharedTextLandsAsAParagraphInTodaysNote() {
        val n = notes()
        val day = LocalDate.of(2026, 11, 30)
        n.appendToToday("first", day)
        n.appendToToday("https://example.com", day)
        assertEquals("# 2026-11-30\n\nfirst\n\nhttps://example.com\n", n.get("journal/2026-11-30.md").content)
    }
}
