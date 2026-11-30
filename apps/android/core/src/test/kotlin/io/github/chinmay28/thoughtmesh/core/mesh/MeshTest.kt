package io.github.chinmay28.thoughtmesh.core.mesh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** server/internal/mesh/mesh_test.go and folders_test.go, case for case. */
class MeshTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun newMesh() = Mesh(FileVault(tmp.newFolder("vault")))

    private fun Mesh.put(path: String, content: String) = vault.write(path, content)

    private fun Mesh.read(path: String) = vault.read(path).first

    private fun Mesh.paths() = snapshot().notes.map { it.path }

    @Test
    fun parseLinks() {
        val content = "# Title\n" +
            "See [[Alpha]] and [[beta|the beta note]] plus [[Gamma#Section]].\n" +
            "```\nnot a link: [[Ignored]]\n```\n" +
            "[[Alpha]] again, and [[#just-a-heading]] which names no note.\n"
        val links = Links.parse(content)
        assertEquals(listOf("Alpha", "beta", "Gamma", "Alpha"), links.map { it.target })
        assertEquals(2, links[0].line)
        assertTrue(links[0].snippet.isNotEmpty())
    }

    @Test
    fun resolveAndBacklinks() {
        val m = newMesh()
        m.put("Alpha.md", "links to [[Beta]] and [[deep/Gamma]] and [[Nowhere]]")
        m.put("Beta.md", "back to [[alpha]]")
        m.put("deep/Gamma.md", "mentions [[Beta]] twice: [[Beta|again]]")
        m.put("other/Beta.md", "a second Beta — the shorter path should win")
        val snap = m.snapshot()

        assertEquals("Beta.md", snap.resolve("beta"))
        assertEquals("other/Beta.md", snap.resolve("other/Beta"))
        assertEquals("deep/Gamma.md", snap.resolve("deep/Gamma"))
        assertNull(snap.resolve("Nowhere"))

        val links = snap.links("Alpha.md")
        assertEquals(listOf("Beta.md", "deep/Gamma.md", null), links.map { it.path })

        val backs = snap.backlinks("Beta.md")
        assertEquals(listOf("Alpha.md" to 1, "deep/Gamma.md" to 2), backs.map { it.path to it.count })
    }

    @Test
    fun aPathThatMissesFallsBackToTheName() {
        val m = newMesh()
        m.put("notes/Idea.md", "")
        assertEquals("notes/Idea.md", m.snapshot().resolve("elsewhere/Idea"))
    }

    @Test
    fun snapshotCacheInvalidation() {
        val m = newMesh()
        m.put("A.md", "[[B]]")
        m.put("B.md", "")
        m.snapshot()
        m.put("A.md", "no links now")
        assertTrue("stale backlinks after rewrite", m.snapshot().backlinks("B.md").isEmpty())
    }

    @Test
    fun graph() {
        val m = newMesh()
        m.put("A.md", "[[B]] [[B]] [[Ghost]]")
        m.put("B.md", "[[A]]")
        val (nodes, edges) = m.snapshot().graph()
        assertEquals(3, nodes.size)
        assertEquals(3, edges.size) // A→B (deduped), A→Ghost, B→A
        val ghost = nodes.single { it.missing }
        assertEquals("Ghost", ghost.name)
        assertEquals(1, ghost.linksIn)
    }

    @Test
    fun search() {
        val m = newMesh()
        m.put("Recipes.md", "# Recipes\nchocolate cake\n")
        m.put("journal/Monday.md", "ate too much chocolate today")
        val results = m.search("chocolate")
        assertEquals(2, results.size)
        for (r in results) assertTrue("content hit missing snippet/line: $r", r.snippet.isNotEmpty() && r.line != 0)
        val byName = m.search("recip")
        assertEquals(listOf(SearchResult("Recipes.md", "Recipes", "", 0)), byName)
        assertTrue(m.search("   ").isEmpty())
    }

    @Test
    fun renameRewritesLinks() {
        val m = newMesh()
        m.put("Hub.md", "see [[Old Name]] and [[Old Name|alias]] and [[Old Name#part]]\n```\n[[Old Name]] in code stays\n```\n")
        m.put("Other.md", "unrelated [[Hub]]")
        m.put("Old Name.md", "self ref: [[Old Name]]")
        val (info, updated) = m.rename("Old Name.md", "New Name.md")
        assertEquals("New Name.md", info.path)
        assertEquals(2, updated) // Hub.md and the note's own self-link
        assertEquals("see [[New Name]] and [[New Name|alias]] and [[New Name#part]]\n```\n[[Old Name]] in code stays\n```\n", m.read("Hub.md"))
        assertEquals("self ref: [[New Name]]", m.read("New Name.md"))
        assertEquals("unrelated [[Hub]]", m.read("Other.md"))
    }

    @Test
    fun renameIntoFolderUsesPathWhenAmbiguous() {
        val m = newMesh()
        m.put("Ref.md", "[[Target]]")
        m.put("Target.md", "")
        m.put("s/Clash.md", "")
        m.rename("Target.md", "deep/Clash.md")
        assertEquals("[[deep/Clash]]", m.read("Ref.md"))
    }

    // --- folders ---

    @Test
    fun folderListIncludesAncestorsAndRoot() {
        val m = newMesh()
        m.put("Unfiled.md", "at the root")
        m.put("Reading/2026/Deep.md", "nested two down")
        m.put("Money/One.md", "a")
        m.put("Money/Two.md", "b")
        val got = m.snapshot().folders()
        assertEquals(listOf("", "Money", "Reading", "Reading/2026"), got.map { it.path })
        val by = got.associateBy { it.path }
        assertEquals(0, by.getValue("Reading").count)
        assertEquals(1, by.getValue("Reading").total)
        assertEquals(2, by.getValue("Money").count)
        assertEquals(4, by.getValue("").total)
        assertEquals(1, by.getValue("").count)
        assertEquals(2, by.getValue("Reading/2026").depth)
    }

    @Test
    fun renameFolderMovesNotesAndRewritesLinks() {
        val m = newMesh()
        m.put("Money/Stocks.md", "about stocks")
        m.put("Money/Sub/Deep.md", "nested")
        m.put("Outside.md", "see [[Money/Stocks|the note]] and [[Deep]]")
        assertEquals(2, m.renameFolder("Money", "Finance").moved)
        assertTrue(m.paths().containsAll(listOf("Finance/Stocks.md", "Finance/Sub/Deep.md", "Outside.md")))
        val content = m.read("Outside.md")
        assertFalse("link still points at the old folder: $content", content.contains("[[Money/Stocks"))
        assertTrue("alias was lost: $content", content.contains("|the note]]"))
        for (l in m.snapshot().links("Outside.md")) assertNotNull("${l.target} stopped resolving", l.path)
    }

    @Test
    fun renameFolderMergesIntoExistingAndKeepsBlockedNotes() {
        val m = newMesh()
        m.put("Work/Same.md", "mine")
        m.put("Work/Only.md", "moves fine")
        m.put("work/Same.md", "theirs — the name is taken")
        m.renameFolder("Work", "Archive")
        assertEquals(3, m.paths().size)
    }

    @Test
    fun renameFolderRejectsRootAndSelfNesting() {
        val m = newMesh()
        m.put("Money/A.md", "a")
        expect<ValidationException> { m.renameFolder("", "Money") }
        expect<ValidationException> { m.renameFolder("Money", "Money/Inner") }
        expect<NotFoundException> { m.renameFolder("Nope", "Other") }
    }

    @Test
    fun deleteFolderUnfilesRatherThanDeleting() {
        val m = newMesh()
        m.put("Money/A.md", "a")
        m.put("Money/Sub/B.md", "b")
        assertEquals(2, m.deleteFolder("Money").moved)
        assertEquals(setOf("A.md", "Sub/B.md"), m.paths().toSet())
    }

    @Test
    fun deleteNestedFolderKeepsTheParent() {
        val m = newMesh()
        m.put("Reading/2026/A.md", "a")
        m.deleteFolder("Reading/2026")
        assertEquals(listOf("Reading/A.md"), m.paths())
    }

    @Test
    fun moveNoteFilesAndUnfiles() {
        val m = newMesh()
        m.put("Loose.md", "a note with no folder")
        m.moveNote("Loose.md", "Money")
        assertEquals(listOf("Money/Loose.md"), m.paths())
        m.moveNote("Money/Loose.md", "")
        assertEquals(listOf("Loose.md"), m.paths())
        assertEquals(listOf(""), m.snapshot().folders().map { it.path })
    }

    @Test
    fun cleanFolderRejectsTraversal() {
        for (bad in listOf("../escape", "a/../../b", "a/./b", ".hidden", "a/.git")) expect<ValidationException> { VaultPaths.cleanFolder(bad) }
        for (ok in listOf("", "/", "Money", "Reading/2026", "a/b/c")) VaultPaths.cleanFolder(ok)
    }

    private inline fun <reified E : Throwable> expect(block: () -> Unit) {
        try {
            block()
            fail("expected ${E::class.simpleName}")
        } catch (e: Throwable) {
            if (e !is E) throw e
        }
    }
}
