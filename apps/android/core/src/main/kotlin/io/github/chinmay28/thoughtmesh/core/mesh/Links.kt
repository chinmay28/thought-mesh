package io.github.chinmay28.thoughtmesh.core.mesh

/**
 * Wikilinks, as server/internal/mesh reads and rewrites them — Obsidian's
 * syntax: `[[Target]]`, `[[Target|shown text]]`, `[[Target#heading]]`. Links
 * inside fenced code blocks (``` or ~~~) are literal text and don't count.
 */
object Links {
    /** One wikilink occurrence in a note. */
    data class Raw(
        /** The note it names: alias and heading stripped, trimmed. */
        val target: String,
        /** 1-based. */
        val line: Int,
        /** The line it is on, trimmed and capped — a backlink's context. */
        val snippet: String,
    )

    /** `[[…]]` with no nested brackets. */
    val WIKI = Regex("""\[\[([^\[\]]+)\]\]""")

    const val SNIPPET_MAX = 200

    /** "Note#Heading|shown" → "Note"; "" when only a heading or alias was given. */
    fun target(inner: String): String {
        var t = inner
        t.indexOf('|').takeIf { it >= 0 }?.let { t = t.substring(0, it) }
        t.indexOf('#').takeIf { it >= 0 }?.let { t = t.substring(0, it) }
        return t.trim()
    }

    fun parse(content: String): List<Raw> {
        val out = ArrayList<Raw>()
        forEachProseLine(content) { lineNo, line ->
            for (m in WIKI.findAll(line)) {
                val t = target(m.groupValues[1])
                if (t.isEmpty()) continue
                out += Raw(t, lineNo + 1, line.trim().take(SNIPPET_MAX))
            }
            line
        }
        return out
    }

    /**
     * Every wikilink in [content] whose target [resolves] is changed to name
     * [newTarget], keeping any heading and alias. Returns the content and
     * whether anything changed.
     */
    fun rewrite(content: String, resolves: (String) -> Boolean, newTarget: String): Pair<String, Boolean> {
        var changed = false
        val out = mapProseLines(content) { line ->
            WIKI.replace(line) { m ->
                val inner = m.groupValues[1]
                val t = target(inner)
                if (t.isEmpty() || !resolves(t)) {
                    m.value
                } else {
                    changed = true
                    val rest = inner.substring(inner.indexOf(t) + t.length)
                    "[[" + newTarget + rest + "]]"
                }
            }
        }
        return if (changed) out to true else content to false
    }

    /** Lines outside fenced code, with their 0-based number. */
    private inline fun forEachProseLine(content: String, f: (Int, String) -> String) {
        mapProseLinesIndexed(content, f)
    }

    private inline fun mapProseLines(content: String, f: (String) -> String): String =
        mapProseLinesIndexed(content) { _, l -> f(l) }

    private inline fun mapProseLinesIndexed(content: String, f: (Int, String) -> String): String {
        val lines = content.split('\n').toMutableList()
        var fence: String? = null
        for (i in lines.indices) {
            val trimmed = lines[i].trim()
            if (fence != null) {
                if (trimmed.startsWith(fence)) fence = null
                continue
            }
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                fence = trimmed.substring(0, 3)
                continue
            }
            lines[i] = f(i, lines[i])
        }
        return lines.joinToString("\n")
    }
}
