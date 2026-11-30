package io.github.chinmay28.thoughtmesh.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** server/internal/vault/vault_test.go, case for case. */
class VaultTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun newVault() = FileVault(tmp.newFolder("vault"))

    @Test
    fun cleanPath() {
        val good = mapOf(
            "Foo" to "Foo.md",
            "Foo.md" to "Foo.md",
            "a/b/Note" to "a/b/Note.md",
            "  Spaced  " to "Spaced.md",
            "Ünïcode näme" to "Ünïcode näme.md",
            "journal/2026-08-23.md" to "journal/2026-08-23.md",
            "With (parens) & +.md" to "With (parens) & +.md",
        )
        for ((input, want) in good) assertEquals(input, want, VaultPaths.cleanPath(input))
        val bad = listOf(
            "", "   ", "../evil", "a/../b", "a//b", "/abs", ".hidden", "dir/.hidden",
            "has#hash", "has|pipe", "has[bracket", "back\\slash", "colon:name",
            "quest?ion", "star*", "quote\"", "less<", "more>", "ctrl\u0001char", ".md",
        )
        for (input in bad) {
            try {
                val got = VaultPaths.cleanPath(input)
                fail("cleanPath(\"$input\") = \"$got\"; want an error")
            } catch (_: ValidationException) {
            }
        }
    }

    @Test
    fun sanitizeName() {
        assertEquals("What is a --mesh--- -ideas", VaultPaths.sanitizeName("  What is a [[mesh]]? #ideas  "))
        try {
            VaultPaths.sanitizeName("###")
            fail("all-forbidden should fail")
        } catch (_: ValidationException) {
        }
    }

    @Test
    fun createReadWriteDelete() {
        val v = newVault()
        val info = v.create("ideas/First Note", "# First\n")
        assertEquals(NoteInfo("ideas/First Note.md", "First Note", "ideas", info.size, info.mtimeMs), info)
        try {
            v.create("ideas/First Note.md", "again")
            fail("create over an existing note should fail")
        } catch (_: ExistsException) {
        }
        assertEquals("# First\n", v.read("ideas/First Note.md").first)
        v.write("ideas/First Note.md", "updated")
        assertEquals("updated", v.read("ideas/First Note.md").first)
        v.delete("ideas/First Note.md")
        try {
            v.read("ideas/First Note.md")
            fail("read after delete should be not-found")
        } catch (_: NotFoundException) {
        }
        assertFalse("the emptied folder is pruned", File(v.root, "ideas").exists())
    }

    @Test
    fun listSkipsHiddenAndNonMarkdown() {
        val v = newVault()
        v.create("a.md", "")
        v.create("dir/b.md", "")
        File(v.root, "image.png").writeText("x")
        File(v.root, ".obsidian").mkdirs()
        File(v.root, ".obsidian/c.md").writeText("x")
        File(v.root, ".hidden.md").writeText("x")
        assertEquals(listOf("a.md", "dir/b.md"), v.list().map { it.path })
        // The file walk carries the attachment too — but nothing hidden.
        assertEquals(listOf("a.md", "dir/b.md", "image.png"), v.files().map { it.path })
    }

    @Test
    fun rename() {
        val v = newVault()
        v.create("old/Name.md", "body")
        v.create("taken.md", "")
        try {
            v.rename("old/Name.md", "taken.md")
            fail("rename onto an existing note should fail")
        } catch (_: ExistsException) {
        }
        assertEquals("new/Renamed.md", v.rename("old/Name.md", "new/Renamed.md").path)
        assertEquals("body", v.read("new/Renamed.md").first)
        assertFalse("old folder was not pruned", File(v.root, "old").exists())
    }

    // An mtime is what a save is checked against; two writes inside one
    // millisecond must still tell themselves apart.
    @Test
    fun everyWriteMovesTheModificationTimeForward() {
        val v = newVault()
        val a = v.create("n.md", "one")
        val b = v.write("n.md", "two")
        val c = v.write("n.md", "three")
        assertTrue(b.mtimeMs > a.mtimeMs)
        assertTrue(c.mtimeMs > b.mtimeMs)
    }

    @Test
    fun filePathsAreLooserThanNotePathsButNeverEscape() {
        assertEquals("Screenshot 2026-08-25 at 14.02.31.png", VaultPaths.cleanFilePath("Screenshot 2026-08-25 at 14.02.31.png"))
        assertEquals("a/#tag.txt", VaultPaths.cleanFilePath("./a/#tag.txt"))
        for (bad in listOf("", "/abs", "a/../b", ".git/config", "a\\b", "x/\u0001")) {
            try {
                VaultPaths.cleanFilePath(bad)
                fail("cleanFilePath(\"$bad\") should be refused")
            } catch (_: ValidationException) {
            }
        }
    }
}
