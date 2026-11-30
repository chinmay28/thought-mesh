package io.github.chinmay28.thoughtmesh.core.mesh

/**
 * The web client's hand-rolled markdown renderer (apps/web/src/lib/markdown.tsx),
 * split in two for the phone: this parses a note into a small tree, by exactly
 * the web's rules, and the app draws the tree in Compose. Nothing in a note can
 * become markup either way — the tree holds text.
 *
 * The rules that matter, as on the web: a single newline inside a paragraph is
 * a line break (the note-taking convention); frontmatter is stripped at the top
 * level only, so a `---` inside a blockquote is still a rule; wikilinks inside
 * code are literal; `[[T]]`, `[[T|alias]]` and `[[T#h]]` name the note T, and
 * the renderer draws a resolved one solid and a missing one dashed.
 */
object Markdown {
    sealed interface Inline {
        data class Text(val text: String) : Inline
        data class Code(val text: String) : Inline
        data class Bold(val children: List<Inline>) : Inline
        data class Italic(val children: List<Inline>) : Inline
        data class Strike(val children: List<Inline>) : Inline
        data class Link(val url: String, val children: List<Inline>) : Inline
        data class Image(val alt: String, val url: String) : Inline

        /** [target] is the note it names ("" for `[[#heading]]`); [label] what it shows. */
        data class Wiki(val target: String, val label: String) : Inline
    }

    sealed interface Block {
        data class Heading(val level: Int, val inlines: List<Inline>) : Block

        /** Each element is one source line; lines are separated by a line break. */
        data class Paragraph(val lines: List<List<Inline>>) : Block
        data class CodeBlock(val lang: String, val text: String) : Block
        data class Quote(val blocks: List<Block>) : Block
        data class ListBlock(val ordered: Boolean, val items: List<Item>) : Block
        data object Rule : Block
    }

    /** [task] is null for a plain item, else whether it is ticked. */
    data class Item(val task: Boolean?, val inlines: List<Inline>, val children: Block.ListBlock? = null)

    /** "Note#Heading|shown" → "Note". */
    fun wikiTarget(inner: String): String = Links.target(inner)

    /** The alias if given, else the whole inside. */
    fun wikiLabel(inner: String): String {
        val pipe = inner.indexOf('|')
        if (pipe >= 0) return inner.substring(pipe + 1).trim().ifEmpty { wikiTarget(inner) }
        return inner.trim()
    }

    data class Split(val frontmatter: List<String>, val body: String)

    private const val MAX_FRONTMATTER_LINES = 200

    /** A leading `---` block closed by `---` or `...`; without a close it is a rule. */
    fun splitFrontmatter(src: String): Split {
        val text = src.removePrefix("﻿")
        val lines = text.split('\n')
        if (lines[0].trimEnd() != "---") return Split(emptyList(), src)
        var i = 1
        while (i < lines.size && i <= MAX_FRONTMATTER_LINES) {
            val fence = lines[i].trimEnd()
            if (fence == "---" || fence == "...") {
                return Split(lines.subList(1, i), lines.subList(i + 1, lines.size).joinToString("\n"))
            }
            i++
        }
        return Split(emptyList(), src)
    }

    /** A note, frontmatter stripped. */
    fun parse(src: String): List<Block> = blocks(splitFrontmatter(src).body)

    // --- inline ---

    private class Pattern(val re: Regex, val make: (MatchResult) -> Inline)

    // Tried at each position; the earliest match wins, ties broken by this order.
    private val INLINE = listOf(
        Pattern(Regex("""\[\[([^\[\]]+)\]\]""")) { m ->
            val inner = m.groupValues[1]
            Inline.Wiki(wikiTarget(inner), wikiLabel(inner))
        },
        Pattern(Regex("""!\[([^\]]*)\]\(([^)\s]+)\)""")) { m -> Inline.Image(m.groupValues[1], m.groupValues[2]) },
        Pattern(Regex("""\[([^\]]+)\]\(([^)\s]+)\)""")) { m -> Inline.Link(m.groupValues[2], inline(m.groupValues[1])) },
        Pattern(Regex("""`([^`]+)`""")) { m -> Inline.Code(m.groupValues[1]) },
        Pattern(Regex("""\*\*([^*]+)\*\*""")) { m -> Inline.Bold(inline(m.groupValues[1])) },
        Pattern(Regex("""~~([^~]+)~~""")) { m -> Inline.Strike(inline(m.groupValues[1])) },
        Pattern(Regex("""\*([^*]+)\*""")) { m -> Inline.Italic(inline(m.groupValues[1])) },
        Pattern(Regex("""(?<![\w])_([^_]+)_(?![\w])""")) { m -> Inline.Italic(inline(m.groupValues[1])) },
    )

    fun inline(text: String): List<Inline> {
        val out = ArrayList<Inline>()
        var rest = text
        while (rest.isNotEmpty()) {
            var best: Pair<MatchResult, Pattern>? = null
            for (p in INLINE) {
                val m = p.re.find(rest) ?: continue
                if (best == null || m.range.first < best.first.range.first) best = m to p
            }
            if (best == null) {
                out += Inline.Text(rest)
                break
            }
            val (m, p) = best
            if (m.range.first > 0) out += Inline.Text(rest.substring(0, m.range.first))
            out += p.make(m)
            rest = rest.substring(m.range.last + 1)
        }
        return out
    }

    // --- blocks ---

    private class Entry(val indent: Int, val ordered: Boolean, val task: Boolean?, val text: String)

    private val LIST = Regex("""^(\s*)([-*+]|\d+[.)])\s+(.*)$""")
    private val TASK = Regex("""^\[([ xX])\]\s+(.*)$""")
    private val HEADING = Regex("""^(#{1,6})\s+(.*)$""")
    private val HR = Regex("""^ {0,3}(?:(?:- *){3,}|(?:\* *){3,}|(?:_ *){3,})$""")

    private fun entry(line: String): Entry? {
        val m = LIST.find(line) ?: return null
        val ws = m.groupValues[1].replace("\t", "  ")
        val task = TASK.find(m.groupValues[3])
        return Entry(
            indent = ws.length / 2,
            ordered = m.groupValues[2][0].isDigit(),
            task = task?.let { it.groupValues[1] != " " },
            text = task?.groupValues?.get(2) ?: m.groupValues[3],
        )
    }

    private fun list(entries: List<Entry>): Block.ListBlock {
        var pos = 0
        fun walk(level: Int): Block.ListBlock {
            val items = ArrayList<Item>()
            val ordered = entries[pos].ordered
            while (pos < entries.size && entries[pos].indent >= level) {
                val e = entries[pos]
                if (e.indent > level) {
                    val children = walk(e.indent)
                    val last = items.removeLastOrNull()
                    // Children of the item just emitted belong in it; with none
                    // before them, the web makes an empty item to hold them.
                    items += Item(last?.task, last?.inlines.orEmpty(), children)
                    continue
                }
                pos++
                items += Item(e.task, inline(e.text))
            }
            return Block.ListBlock(ordered, items)
        }
        return walk(entries[0].indent)
    }

    private fun blocks(src: String): List<Block> {
        val lines = src.split('\n')
        val out = ArrayList<Block>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> i++

                trimmed.startsWith("```") || trimmed.startsWith("~~~") -> {
                    val fence = trimmed.substring(0, 3)
                    val lang = trimmed.substring(3).trim()
                    val buf = ArrayList<String>()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                        buf += lines[i]
                        i++
                    }
                    i++
                    out += Block.CodeBlock(lang, buf.joinToString("\n"))
                }

                HEADING.find(trimmed) != null -> {
                    val h = HEADING.find(trimmed)!!
                    out += Block.Heading(h.groupValues[1].length, inline(h.groupValues[2]))
                    i++
                }

                HR.matches(line) -> {
                    out += Block.Rule
                    i++
                }

                trimmed.startsWith(">") -> {
                    val buf = ArrayList<String>()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        buf += lines[i].trim().replace(Regex("^> ?"), "")
                        i++
                    }
                    out += Block.Quote(blocks(buf.joinToString("\n")))
                }

                entry(line) != null -> {
                    val entries = ArrayList<Entry>()
                    while (i < lines.size) {
                        entries += entry(lines[i]) ?: break
                        i++
                    }
                    out += list(entries)
                }

                else -> {
                    val buf = arrayListOf(trimmed)
                    i++
                    while (i < lines.size) {
                        val next = lines[i]
                        val nt = next.trim()
                        if (nt.isEmpty() || nt.startsWith("```") || nt.startsWith("~~~") || nt.startsWith(">") ||
                            HEADING.containsMatchIn(nt) || HR.matches(next) || entry(next) != null
                        ) break
                        buf += nt
                        i++
                    }
                    out += Block.Paragraph(buf.map(::inline))
                }
            }
        }
        return out
    }
}
