package io.github.chinmay28.thoughtmesh.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The web editor's toolbar and [[ autocomplete (components/Editor.tsx), as functions. */
class EditorOpsTest {
    private fun note(path: String) = NoteInfo(path, VaultPaths.nameOf(path), VaultPaths.dirOf(path), 0, 0)

    @Test
    fun anOpenDoubleBracketBeforeTheCaretIsALinkContext() {
        assertEquals("", EditorOps.linkContext("see [[", 6))
        assertEquals("Ide", EditorOps.linkContext("see [[Ide", 9))
        assertNull(EditorOps.linkContext("see [[Idea]] now", 16))
        assertNull(EditorOps.linkContext("[[a\nb", 5))
        assertNull(EditorOps.linkContext("no link", 7))
        assertNull(EditorOps.linkContext("[[" + "x".repeat(81), 83))
    }

    @Test
    fun suggestionsPreferNamesThatStartWithWhatWasTyped() {
        val notes = listOf(note("Big idea.md"), note("Idea.md"), note("x/Ideas.md"), note("Other.md"), note("Me.md"))
        assertEquals(listOf("Idea", "Ideas", "Big idea"), EditorOps.suggestions("ide", notes, "Me.md").map { it.name })
        assertEquals(4, EditorOps.suggestions("", notes, "Me.md").size)
        assertEquals(6, EditorOps.suggestions("", List(10) { note("n$it.md") }, "").size)
    }

    @Test
    fun insertingASuggestionClosesTheLinkAndSkipsATypedClose() {
        assertEquals(TextEdit("see [[Idea]] then", 12), EditorOps.insertSuggestion("see [[Id then", 8, "Idea"))
        assertEquals(TextEdit("[[Idea]] x", 8), EditorOps.insertSuggestion("[[Id]] x", 4, "Idea"))
    }

    @Test
    fun wrapSelectsWhatIsInside() {
        assertEquals(TextEdit("a **b** c", 4, 5), EditorOps.wrap("a b c", 2, 3, "**", "**", "bold"))
        assertEquals(TextEdit("a [[Note name]]", 4, 13), EditorOps.apply(EditorOps.Tool.LINK, "a ", 2, 2))
    }

    @Test
    fun prefixLinesTogglesEachLine() {
        assertEquals(TextEdit("## Title", 8), EditorOps.prefixLines("Title", 5, 5, "## "))
        assertEquals(TextEdit("Title", 5), EditorOps.prefixLines("## Title", 8, 8, "## "))
        assertEquals("x\n- a\n- b", EditorOps.prefixLines("x\na\nb", 2, 5, "- ").text)
        assertEquals("- [ ] buy", EditorOps.apply(EditorOps.Tool.TASK, "buy", 3, 3).text)
    }
}
