package io.github.chinmay28.thoughtmesh.core.mesh

import io.github.chinmay28.thoughtmesh.core.mesh.Markdown.Block
import io.github.chinmay28.thoughtmesh.core.mesh.Markdown.Inline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** apps/web/src/lib/markdown.test.tsx, against the parsed tree the app draws. */
class MarkdownTest {
    private fun md(src: String) = Markdown.parse(src)

    private fun all(blocks: List<Block>): List<Any> = blocks.flatMap { b ->
        when (b) {
            is Block.Quote -> listOf(b) + all(b.blocks)
            is Block.ListBlock -> listOf(b) + b.items.flatMap { i -> listOfNotNull(i.children) }.let(::all)
            else -> listOf(b)
        }
    }

    private fun inlines(i: List<Inline>): List<Inline> = i.flatMap { x ->
        when (x) {
            is Inline.Bold -> listOf(x) + inlines(x.children)
            is Inline.Italic -> listOf(x) + inlines(x.children)
            is Inline.Strike -> listOf(x) + inlines(x.children)
            is Inline.Link -> listOf(x) + inlines(x.children)
            else -> listOf(x)
        }
    }

    @Test
    fun wikiTargetAndLabel() {
        assertEquals("Note", Markdown.wikiTarget("Note#Heading|shown"))
        assertEquals("Note", Markdown.wikiTarget(" Note "))
        assertEquals("shown text", Markdown.wikiLabel("Note|shown text"))
        assertEquals("Note#Heading", Markdown.wikiLabel("Note#Heading"))
    }

    @Test
    fun headingsEmphasisAndCode() {
        val b = md("# Title\n\nSome **bold** and *italic* and `code`.")
        assertEquals(Block.Heading(1, listOf(Inline.Text("Title"))), b[0])
        val p = b[1] as Block.Paragraph
        assertEquals(
            listOf(
                Inline.Text("Some "), Inline.Bold(listOf(Inline.Text("bold"))), Inline.Text(" and "),
                Inline.Italic(listOf(Inline.Text("italic"))), Inline.Text(" and "), Inline.Code("code"), Inline.Text("."),
            ),
            p.lines.single(),
        )
    }

    @Test
    fun wikilinksCarryTheirTargetAndLabel() {
        assertEquals(listOf(Inline.Text("go to "), Inline.Wiki("Known", "Known")), (md("go to [[Known]]")[0] as Block.Paragraph).lines[0])
        assertEquals(Inline.Wiki("Known", "the known one"), (md("see [[Known|the known one]]")[0] as Block.Paragraph).lines[0][1])
        assertEquals(Inline.Wiki("Known", "Known#Part"), (md("[[Known#Part]]")[0] as Block.Paragraph).lines[0][0])
    }

    @Test
    fun neverMarkupFromNoteContent() {
        val p = md("<script>alert(1)</script> <b>plain</b>")[0] as Block.Paragraph
        assertEquals(listOf(Inline.Text("<script>alert(1)</script> <b>plain</b>")), p.lines[0])
    }

    @Test
    fun wikilinksInCodeBlocksStayLiteral() {
        assertEquals(listOf(Block.CodeBlock("", "[[Known]]")), md("```\n[[Known]]\n```"))
        assertEquals(Block.CodeBlock("kotlin", "val x = 1"), md("~~~kotlin\nval x = 1\n~~~")[0])
    }

    @Test
    fun taskLists() {
        val l = md("- [ ] open\n- [x] done")[0] as Block.ListBlock
        assertEquals(listOf(false, true), l.items.map { it.task })
    }

    @Test
    fun listsNestByIndentation() {
        val l = md("- a\n  - a1\n- b")[0] as Block.ListBlock
        assertEquals(2, l.items.size)
        assertEquals(listOf(Inline.Text("a1")), l.items[0].children!!.items[0].inlines)
        assertEquals(true, (md("1. one\n2. two")[0] as Block.ListBlock).ordered)
    }

    @Test
    fun singleNewlinesAreLineBreaksInsideOneParagraph() {
        val b = md("line one\nline two")
        assertEquals(1, b.size)
        assertEquals(2, (b[0] as Block.Paragraph).lines.size)
    }

    @Test
    fun blockquotesAndRules() {
        val b = md("> quoted [[Known]]\n\n---")
        val q = b[0] as Block.Quote
        assertEquals(Inline.Wiki("Known", "Known"), (q.blocks[0] as Block.Paragraph).lines[0][1])
        assertEquals(Block.Rule, b[1])
    }

    @Test
    fun externalLinksAndImages() {
        assertEquals(Inline.Link("https://example.com", listOf(Inline.Text("docs"))), (md("[docs](https://example.com)")[0] as Block.Paragraph).lines[0][0])
        assertEquals(Inline.Image("alt", "pic.png"), (md("![alt](pic.png)")[0] as Block.Paragraph).lines[0][0])
        // A wikilink beats a [text](url) link that starts on the same "[".
        assertTrue(inlines((md("x [[A]](b) y")[0] as Block.Paragraph).lines[0]).any { it is Inline.Wiki })
        assertEquals(Inline.Strike(listOf(Inline.Text("gone"))), (md("~~gone~~")[0] as Block.Paragraph).lines[0][0])
        assertEquals(listOf(Inline.Text("snake_case_name")), (md("snake_case_name")[0] as Block.Paragraph).lines[0])
    }

    @Test
    fun frontmatterSplitsOffALeadingYamlBlock() {
        val s = Markdown.splitFrontmatter("---\ncategories: [Ideas]\n---\n\n# Title\n")
        assertEquals(listOf("categories: [Ideas]"), s.frontmatter)
        assertEquals("\n# Title\n", s.body)
    }

    @Test
    fun aLoneRuleIsNotFrontmatter() {
        val src = "---\njust a rule above\n"
        assertEquals(src, Markdown.splitFrontmatter(src).body)
        assertEquals(emptyList<String>(), Markdown.splitFrontmatter(src).frontmatter)
    }

    @Test
    fun theDotsClosingFenceWorks() {
        assertEquals("body\n", Markdown.splitFrontmatter("---\na: 1\n...\nbody\n").body)
    }

    @Test
    fun frontmatterIsNotRendered() {
        val b = md("---\ncategories: [Ideas, Work]\n---\n\n# Real title\n")
        assertEquals(listOf(Block.Heading(1, listOf(Inline.Text("Real title")))), b)
    }

    @Test
    fun aRuleInsideABlockquoteIsStillARule() {
        val q = md("> above\n>\n> ---\n>\n> below\n")[0] as Block.Quote
        assertTrue(all(q.blocks).contains(Block.Rule))
    }
}
