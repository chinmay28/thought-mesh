package io.github.chinmay28.thoughtmesh.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLinksTest {
    @Test
    fun plainPathsOnTheOriginPass() {
        for (p in listOf("/", AppLinks.TODAY, AppLinks.NEW_NOTE, "/new", "/notes/journal/2026-11-28.md", "/notes/a%20b.md?edit=1")) {
            assertEquals(p, AppLinks.safe(p))
        }
    }

    @Test
    fun anythingElseIsHome() {
        for (p in listOf(null, "", "today", "//evil.test/x", "https://evil.test", "/a\\b", "/a b", "/x\n",
            "/notes/../sync", "/./x", "/notes/%2e%2e/x")) {
            assertEquals("for $p", "/", AppLinks.safe(p))
        }
    }

    /** The shortcuts in res/xml/shortcuts.xml are these links. */
    @Test
    fun theShortcutsOpenTheseLinks() {
        val xml = java.io.File("../app/src/main/res/xml/shortcuts.xml")
        if (!xml.isFile) return
        val src = xml.readText()
        for (link in listOf(AppLinks.TODAY, AppLinks.NEW_NOTE)) {
            org.junit.Assert.assertTrue("no shortcut opens $link", src.contains("android:value=\"$link\""))
        }
    }

    @Test
    fun notePagesEncodeEachSegmentAsTheWebClientDoes() {
        assertEquals("/notes/journal/2026-11-28.md", AppLinks.note("journal/2026-11-28.md"))
        assertEquals("/notes/Ideas/Caf%C3%A9%20%26%20more.md", AppLinks.note("Ideas/Café & more.md"))
        assertEquals("it's%20(ok)!", AppLinks.encodeComponent("it's (ok)!"))
    }
}
