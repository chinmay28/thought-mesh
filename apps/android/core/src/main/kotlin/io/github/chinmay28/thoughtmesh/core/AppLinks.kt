package io.github.chinmay28.thoughtmesh.core

/**
 * Where on the server's own pages the app opens: the launcher shortcuts and
 * a note the share sheet just wrote. Always a path on the configured origin,
 * never an address — so nothing an intent carries can point the web view
 * anywhere else.
 */
object AppLinks {
    /** The daily note (the web client's /today creates it on first visit). */
    const val TODAY = "/today"

    /** The home page's composer with the caret in it: what the web client's "+" opens. */
    const val NEW_NOTE = "/?new=1"

    const val HOME = "/"

    /**
     * [path] if it is a plain path on the origin, else [HOME]: it must start
     * with one "/" (so "//evil.test" — another host — is out), carry no
     * backslash, whitespace or control characters, and no dot segment.
     */
    fun safe(path: String?): String {
        if (path.isNullOrEmpty() || !path.startsWith("/") || path.startsWith("//")) return HOME
        if (path.any { it == '\\' || it.isWhitespace() || it.isISOControl() }) return HOME
        val segments = path.substringBefore('?').substringBefore('#').split('/')
        if (segments.any { it == "." || it == ".." || it.equals("%2e", true) || it.equals("%2e%2e", true) }) return HOME
        return path
    }

    /** The page of the note at vault path [notePath], e.g. "journal/2026-11-28.md". */
    fun note(notePath: String): String = "/notes/" + encodePath(notePath)

    /** Each segment percent-encoded as encodeURIComponent does, slashes kept. */
    fun encodePath(path: String): String = path.split('/').joinToString("/") { encodeComponent(it) }

    private const val UNRESERVED = "-_.!~*'()"

    /** JavaScript's encodeURIComponent, which the web client's paths use. */
    fun encodeComponent(s: String): String = buildString {
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xff).toChar()
            if (c.isLetterOrDigit() && c.code < 0x80 || c in UNRESERVED) append(c) else append("%%%02X".format(b.toInt() and 0xff))
        }
    }
}
