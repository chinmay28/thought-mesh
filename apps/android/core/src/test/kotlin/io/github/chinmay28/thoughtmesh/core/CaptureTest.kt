package io.github.chinmay28.thoughtmesh.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class CaptureTest {
    /** A server of notes in memory, answering as server/internal/api does. */
    private class FakeServer : NotesHttp {
        val notes = linkedMapOf<String, Pair<String, Long>>()
        val calls = mutableListOf<String>()
        var clock = 1_000L

        /** Runs once, between a GET and the PUT after it: another device's edit. */
        var meddle: (() -> Unit)? = null

        override fun call(method: String, path: String, body: String?): NotesHttp.Reply {
            calls += "$method $path"
            val json = body?.let(::JSONObject)
            return when {
                method == "POST" && path == "/api/notes" -> {
                    val p = json!!.optString("path").ifEmpty { json.getString("name") + ".md" }
                    if (p in notes) return reply(409, JSONObject().put("error", "exists"))
                    notes[p] = json.getString("content") to clock++
                    reply(201, note(p))
                }
                method == "GET" && path.startsWith("/api/notes/") -> {
                    val p = path.removePrefix("/api/notes/")
                    if (p !in notes) return reply(404, JSONObject().put("error", "not found"))
                    val r = reply(200, note(p))
                    meddle?.also { meddle = null }?.invoke()
                    r
                }
                method == "PUT" && path.startsWith("/api/notes/") -> {
                    val p = path.removePrefix("/api/notes/")
                    val (_, mtime) = notes[p] ?: return reply(404, JSONObject())
                    if (json!!.getLong("base_mtime_ms") != mtime) return reply(409, JSONObject().put("error", "stale"))
                    notes[p] = json.getString("content") to clock++
                    reply(200, note(p))
                }
                else -> reply(500, JSONObject().put("error", "unexpected $method $path"))
            }
        }

        fun edit(p: String, content: String) {
            notes[p] = content to clock++
        }

        private fun note(p: String) = JSONObject().put("path", p).put("content", notes[p]!!.first).put("mtime_ms", notes[p]!!.second)
        private fun reply(status: Int, body: JSONObject) = NotesHttp.Reply(status, body.toString())
    }

    private val day = LocalDate.of(2026, 11, 28)

    @Test
    fun sharedTextBecomesANoteBody() {
        assertEquals("Some article\n\nhttps://x.test/a", SharedText.body("Some  article", "https://x.test/a"))
        assertEquals("just text", SharedText.body(null, "  just text \n"))
        assertEquals("Title in text\nmore", SharedText.body("Title in text", "Title in text\nmore"))
        assertEquals("Only a subject", SharedText.body("Only a subject", " "))
        assertEquals("a\nb", SharedText.body("", "a\r\nb"))
        assertNull(SharedText.body(" ", null))
    }

    @Test
    fun aNewNoteIsNamedFromItsFirstLineAndStepsPastTakenNames() {
        val server = FakeServer()
        server.notes["Some article.md"] = "older" to 1
        val path = Capture(server).newNote("Some article\n\nhttps://x.test/a", LocalDateTime.of(2026, 11, 28, 9, 0))
        assertEquals("Some article 2.md", path)
        assertEquals("Some article\n\nhttps://x.test/a\n", server.notes[path]!!.first)
    }

    @Test
    fun todayIsCreatedAsTodayPageWouldWithTheTextInIt() {
        val server = FakeServer()
        val path = Capture(server).appendToToday("a thought", day)
        assertEquals("journal/2026-11-28.md", path)
        assertEquals("# 2026-11-28\n\na thought\n", server.notes[path]!!.first)
    }

    @Test
    fun anExistingTodayGetsANewParagraph() {
        val server = FakeServer()
        server.edit("journal/2026-11-28.md", "# 2026-11-28\n\nmorning\n\n\n")
        Capture(server).appendToToday("afternoon", day)
        assertEquals("# 2026-11-28\n\nmorning\n\nafternoon\n", server.notes["journal/2026-11-28.md"]!!.first)
    }

    /** An edit that lands between the read and the save is kept, not overwritten. */
    @Test
    fun aRaceReadsAgainRatherThanOverwriting() {
        val server = FakeServer()
        val p = "journal/2026-11-28.md"
        server.edit(p, "# 2026-11-28\n\none\n")
        server.meddle = { server.edit(p, "# 2026-11-28\n\none\n\ntwo, from the laptop\n") }
        Capture(server).appendToToday("three", day)
        assertEquals("# 2026-11-28\n\none\n\ntwo, from the laptop\n\nthree\n", server.notes[p]!!.first)
        assertEquals(listOf("GET", "PUT", "GET", "PUT"), server.calls.map { it.substringBefore(' ') })
    }

    @Test
    fun serverErrorsSayWhatTheServerSaid() {
        val capture = Capture { _, _, _ -> NotesHttp.Reply(400, """{"error":"name has no characters left"}""") }
        try {
            capture.newNote("x")
            fail("expected a CaptureError")
        } catch (e: CaptureError) {
            assertTrue(e.message, e.message!!.contains("no characters left"))
        }
    }
}
