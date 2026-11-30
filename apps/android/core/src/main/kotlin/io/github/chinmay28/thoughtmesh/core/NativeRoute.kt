package io.github.chinmay28.thoughtmesh.core

import java.net.URLDecoder

/**
 * The web client's page paths, read as places in the native app — so a
 * launcher shortcut ("/today", "/?new=1") or a note the share sheet just wrote
 * ("/notes/journal/2026-11-28.md") opens the same page in either mode.
 */
sealed interface NativeRoute {
    /** The notes list; [compose] puts the caret in the composer, as "?new=1" does. */
    data class Home(val compose: Boolean = false, val folder: String? = null) : NativeRoute
    data object Today : NativeRoute
    data class Note(val path: String) : NativeRoute
    data object Folders : NativeRoute
    data object Graph : NativeRoute
    data object Sync : NativeRoute

    companion object {
        fun parse(path: String?): NativeRoute {
            val safe = AppLinks.safe(path)
            val bare = safe.substringBefore('?').substringBefore('#')
            val query = safe.substringAfter('?', "").substringBefore('#').split('&').filter { it.isNotEmpty() }.associate {
                decode(it.substringBefore('=')) to decode(it.substringAfter('=', ""))
            }
            return when {
                bare == "/today" -> Today
                bare == "/folders" -> Folders
                bare == "/graph" -> Graph
                bare == "/sync" -> Sync
                bare.startsWith("/notes/") && bare.length > "/notes/".length ->
                    Note(bare.removePrefix("/notes/").split('/').joinToString("/") { decode(it) })
                else -> Home(compose = query["new"] == "1", folder = query["folder"])
            }
        }

        private fun decode(s: String): String = try {
            URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            s
        }
    }
}
