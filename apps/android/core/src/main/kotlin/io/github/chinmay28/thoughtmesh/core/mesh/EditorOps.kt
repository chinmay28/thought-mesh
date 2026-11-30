package io.github.chinmay28.thoughtmesh.core.mesh

/** Text and the selection in it, as an edit leaves them. */
data class TextEdit(val text: String, val selectionStart: Int, val selectionEnd: Int = selectionStart)

/**
 * The note editor's operations — apps/web/src/components/Editor.tsx, minus the
 * textarea: the formatting toolbar and the `[[` autocomplete, as functions of
 * (text, selection), so the Compose editor is a thin view over them.
 */
object EditorOps {
    const val MAX_SUGGESTIONS = 6

    /**
     * The characters typed after an unclosed `[[` just before the caret, or
     * null when the caret is not in one (closed, across a line, or too long).
     */
    fun linkContext(text: String, caret: Int): String? {
        if (caret < 2) return null
        val open = text.lastIndexOf("[[", caret - 1)
        if (open < 0 || open + 2 > caret) return null
        val between = text.substring(open + 2, caret)
        if (between.contains("]]") || between.contains('\n') || between.length > 80) return null
        return between
    }

    /** Notes whose name starts with [prefix] first, then those containing it; never [currentPath]. */
    fun suggestions(prefix: String, notes: List<NoteInfo>, currentPath: String): List<NoteInfo> {
        val q = prefix.lowercase()
        val starts = ArrayList<NoteInfo>()
        val contains = ArrayList<NoteInfo>()
        for (n in notes) {
            if (n.path == currentPath) continue
            val name = n.name.lowercase()
            if (q.isEmpty() || name.startsWith(q)) starts += n else if (name.contains(q)) contains += n
        }
        return (starts + contains).take(MAX_SUGGESTIONS)
    }

    /** Completes the open `[[` at [caret] with [name] and closes it, skipping a `]]` already typed. */
    fun insertSuggestion(text: String, caret: Int, name: String): TextEdit {
        val open = text.lastIndexOf("[[", caret - 1)
        if (open < 0) return TextEdit(text, caret)
        val after = text.substring(caret)
        val rest = if (after.startsWith("]]")) after.substring(2) else after
        val next = text.substring(0, open + 2) + name + "]]" + rest
        return TextEdit(next, open + 2 + name.length + 2)
    }

    /** Wraps the selection (or a placeholder) in [before]/[after], selecting what is inside. */
    fun wrap(text: String, start: Int, end: Int, before: String, after: String, placeholder: String): TextEdit {
        val s = minOf(start, end).coerceIn(0, text.length)
        val e = maxOf(start, end).coerceIn(0, text.length)
        val selected = text.substring(s, e).ifEmpty { placeholder }
        val next = text.substring(0, s) + before + selected + after + text.substring(e)
        return TextEdit(next, s + before.length, s + before.length + selected.length)
    }

    /** Toggles [prefix] on every line of the selection (heading, list, task, quote). */
    fun prefixLines(text: String, start: Int, end: Int, prefix: String): TextEdit {
        val s = minOf(start, end).coerceIn(0, text.length)
        val e = maxOf(start, end).coerceIn(0, text.length)
        val lineStart = if (s == 0) 0 else text.lastIndexOf('\n', s - 1) + 1
        val sliceEnd = if (e > lineStart) e else lineStart
        val block = text.substring(lineStart, sliceEnd)
        val prefixed = block.split('\n').joinToString("\n") { if (it.startsWith(prefix)) it.removePrefix(prefix) else prefix + it }
        val next = text.substring(0, lineStart) + prefixed + text.substring(sliceEnd)
        val caret = sliceEnd + (prefixed.length - block.length)
        return TextEdit(next, caret)
    }

    /** The toolbar, in the web's order: label, what it does. */
    enum class Tool(val label: String, val title: String) {
        LINK("[[ ]]", "Wikilink"),
        BOLD("B", "Bold"),
        ITALIC("I", "Italic"),
        CODE("<>", "Inline code"),
        HEADING("H", "Heading"),
        BULLET("•—", "Bulleted list"),
        TASK("☑", "Task"),
        QUOTE("❝", "Quote"),
    }

    fun apply(tool: Tool, text: String, start: Int, end: Int): TextEdit = when (tool) {
        Tool.LINK -> wrap(text, start, end, "[[", "]]", "Note name")
        Tool.BOLD -> wrap(text, start, end, "**", "**", "bold")
        Tool.ITALIC -> wrap(text, start, end, "*", "*", "italic")
        Tool.CODE -> wrap(text, start, end, "`", "`", "code")
        Tool.HEADING -> prefixLines(text, start, end, "## ")
        Tool.BULLET -> prefixLines(text, start, end, "- ")
        Tool.TASK -> prefixLines(text, start, end, "- [ ] ")
        Tool.QUOTE -> prefixLines(text, start, end, "> ")
    }
}
