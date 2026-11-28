package io.github.chinmay28.thoughtmesh.core

import java.time.LocalDateTime

/**
 * Naming a note that was shared, not titled — the same rules as the web
 * client's composer (apps/web/src/lib/noteName.ts), so a note made from the
 * share sheet is named the way one typed on the home page would be.
 *
 * The first line with a word on it, minus the markdown that would only be
 * noise in a file name. The server has the last word: `vault.SanitizeName`
 * replaces what a path may not carry.
 */
object NoteName {
    /** Long enough to stay recognizable, short enough to read in a list. */
    const val MAX = 60

    fun fromBody(body: String, now: LocalDateTime = LocalDateTime.now()): String {
        for (raw in body.split('\n')) {
            val line = stripMarkup(raw)
            if (line.isNotEmpty()) return truncate(line, MAX)
        }
        return fallback(now)
    }

    private val blockMarkers = Regex("""^(?:[>\-*+]\s+|\d+[.)]\s+)+""")
    private val heading = Regex("""^#{1,6}\s+""")
    private val closingHashes = Regex("""\s+#+$""")
    private val taskBox = Regex("""^\[[ xX]\]\s+""")
    private val wikilink = Regex("""\[\[([^\]]+)\]\]""")
    private val mdLink = Regex("""\[([^\]]*)\]\([^)]*\)""")
    private val emphasis = Regex("""[*_`~]""")
    private val spaces = Regex("""\s+""")
    private val word = Regex("""[\p{L}\p{N}]""")

    private fun stripMarkup(line: String): String {
        val out = line.trim()
            .replace(blockMarkers, "")
            .replace(heading, "")
            .replace(closingHashes, "")
            .replace(taskBox, "")
            .replace(wikilink) { it.groupValues[1].split('|').last() }
            .replace(mdLink) { it.groupValues[1] }
            .replace(emphasis, "")
            .replace(spaces, " ")
            .trim()
        return if (word.containsMatchIn(out)) out else ""
    }

    private fun truncate(s: String, max: Int): String {
        if (s.length <= max) return s
        val cut = s.substring(0, max)
        val space = cut.lastIndexOf(' ')
        return (if (space > max / 2) cut.substring(0, space) else cut).trimEnd()
    }

    /** "Note 2026-08-24 09.04" — ":" is not allowed in a vault path. */
    private fun fallback(now: LocalDateTime): String =
        "Note %04d-%02d-%02d %02d.%02d".format(now.year, now.monthValue, now.dayOfMonth, now.hour, now.minute)
}
