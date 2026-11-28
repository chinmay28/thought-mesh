package io.github.chinmay28.thoughtmesh.core

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime

/** What the share sheet handed the app, reduced to the note text it becomes. */
object SharedText {
    /**
     * The note body for a share: the text, with the subject (a page's title,
     * an email's subject) as its first line when it adds something — a
     * shared link arrives as subject "Some article", text "https://…", and
     * the title is what the note should be called. Null when there is
     * nothing to keep.
     */
    fun body(subject: String?, text: String?): String? {
        val t = text?.replace("\r\n", "\n")?.trim().orEmpty()
        val s = subject?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        return when {
            t.isEmpty() && s.isEmpty() -> null
            t.isEmpty() -> s
            s.isEmpty() || t.contains(s) -> t
            else -> "$s\n\n$t"
        }
    }
}

/** The daily note, as the web client's /today keeps it. */
object Journal {
    fun path(day: LocalDate): String = "journal/$day.md"

    /** What /today writes on the first visit of a day. */
    fun fresh(day: LocalDate): String = "# $day\n\n"

    /** [existing] with [addition] as a new paragraph at the end. */
    fun append(existing: String, addition: String): String {
        val head = existing.trimEnd()
        return if (head.isEmpty()) addition.trim() + "\n" else head + "\n\n" + addition.trim() + "\n"
    }
}

/** One HTTP exchange with the server, as [Capture] needs it. */
fun interface NotesHttp {
    /** [method] [path] (on the origin) with an optional JSON [body]. Throws on no answer at all. */
    fun call(method: String, path: String, body: String?): Reply

    data class Reply(val status: Int, val body: String)
}

/** Why a capture did not land. */
class CaptureError(message: String) : Exception(message)

/**
 * Writes shared text into the vault through the server's API — the same
 * calls the web client makes, so the server stays the one place notes are
 * named, filed and linked:
 *
 * - [newNote]: `POST /api/notes` with a name taken from the text, walking
 *   " 2", " 3" … suffixes past names already taken (a 409), as the home
 *   page's composer does.
 * - [appendToToday]: today's `journal/YYYY-MM-DD.md` — created as /today
 *   would if it is not there — gets the text as a new paragraph, saved with
 *   `base_mtime_ms`, so an edit that lands meanwhile is never overwritten: a
 *   409 reads the note again and appends to what is there now.
 *
 * Each returns the vault path it wrote.
 */
class Capture(private val http: NotesHttp) {

    fun newNote(body: String, now: LocalDateTime = LocalDateTime.now()): String {
        val base = NoteName.fromBody(body, now)
        val content = body.trimEnd() + "\n"
        for (i in 0 until MAX_NAME_TRIES) {
            val name = if (i == 0) base else "$base ${i + 1}"
            val reply = http.call("POST", "/api/notes", JSONObject().put("name", name).put("content", content).toString())
            when (reply.status) {
                201, 200 -> return pathOf(reply)
                409 -> continue
                else -> throw failure(reply)
            }
        }
        throw CaptureError("Too many notes are already called “$base”.")
    }

    fun appendToToday(text: String, today: LocalDate = LocalDate.now()): String {
        val path = Journal.path(today)
        val api = "/api/notes/" + AppLinks.encodePath(path)
        repeat(MAX_RACES) {
            val got = http.call("GET", api, null)
            when (got.status) {
                200 -> {
                    val note = JSONObject(got.body)
                    val next = Journal.append(note.optString("content"), text)
                    val body = JSONObject().put("content", next).put("base_mtime_ms", note.getLong("mtime_ms"))
                    val saved = http.call("PUT", api, body.toString())
                    when (saved.status) {
                        200 -> return pathOf(saved, path)
                        409 -> return@repeat // changed under us: read it again
                        else -> throw failure(saved)
                    }
                }
                404 -> {
                    val content = Journal.append(Journal.fresh(today), text)
                    val made = http.call("POST", "/api/notes", JSONObject().put("path", path).put("content", content).toString())
                    when (made.status) {
                        201, 200 -> return pathOf(made, path)
                        409 -> return@repeat // made meanwhile, by another device: append to that
                        else -> throw failure(made)
                    }
                }
                else -> throw failure(got)
            }
        }
        throw CaptureError("Today’s note kept changing while saving; try again.")
    }

    private fun pathOf(reply: NotesHttp.Reply, fallback: String? = null): String =
        runCatching { JSONObject(reply.body).optString("path") }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: fallback
            ?: throw CaptureError("The server's answer named no note.")

    private fun failure(reply: NotesHttp.Reply): CaptureError {
        val msg = runCatching { JSONObject(reply.body).optString("error") }.getOrNull().orEmpty()
        return CaptureError(msg.ifEmpty { "The server answered ${reply.status}." })
    }

    private companion object {
        /** As the web composer: twenty notes opening with the same line is a sign to stop. */
        const val MAX_NAME_TRIES = 20

        /** Saves that lost a race with another writer before giving up. */
        const val MAX_RACES = 3
    }
}
