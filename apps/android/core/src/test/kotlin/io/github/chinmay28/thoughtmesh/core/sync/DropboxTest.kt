package io.github.chinmay28.thoughtmesh.core.sync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** server/internal/cloud/dropbox_test.go, with a scripted [Http] in place of httptest. */
class DropboxTest {
    private val fixed = ZonedDateTime.of(2026, 8, 20, 10, 0, 0, 0, ZoneOffset.UTC)

    private class Call(val url: String, val headers: Map<String, String>, val body: String)

    private class Script(val answer: (Call) -> Http.Response) : Http {
        val calls = ArrayList<Call>()
        override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Http.Response {
            val c = Call(url, headers, body?.let { String(it) }.orEmpty())
            calls += c
            return answer(c)
        }
    }

    private fun ok(json: Any) = Http.Response(200, json.toString().toByteArray())

    private fun form(body: String) = body.split('&').associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }

    private fun query(url: String) = form(URI(url).rawQuery)

    private fun dropbox(http: Http) = Dropbox(Credentials("app-key"), http, { fixed })

    @Test
    fun authorizeUrlIsPasteModePkceWithAnOfflineGrant() {
        val q = query(dropbox(Script { error("no calls expected") }).authorizeUrl("challenge"))
        assertEquals("app-key", q["client_id"])
        assertEquals("offline", q["token_access_type"])
        assertEquals("challenge", q["code_challenge"])
        assertEquals("S256", q["code_challenge_method"])
        assertEquals(Dropbox.SCOPES, q["scope"])
        assertFalse("paste mode carries no redirect_uri", q.containsKey("redirect_uri"))
        assertFalse(q.containsKey("state"))
    }

    @Test
    fun exchangeInPasteModeSendsNoRedirectUri() {
        val http = Script { c ->
            when {
                c.url.endsWith("/oauth2/token") -> ok(JSONObject().put("access_token", "at").put("refresh_token", "rt").put("expires_in", 14400))
                c.url.endsWith("/2/users/get_current_account") -> ok(JSONObject().put("email", "user@example.com"))
                else -> Http.Response(404, ByteArray(0))
            }
        }
        val (token, label) = dropbox(http).exchange("the-code", "verifier")
        val f = form(http.calls[0].body)
        assertFalse(f.containsKey("redirect_uri"))
        assertEquals("verifier", f["code_verifier"])
        assertEquals("the-code", f["code"])
        assertFalse("PKCE-only app sent a secret", f.containsKey("client_secret"))
        assertEquals(Token("at", "rt", fixed.plusSeconds(14400)), token)
        assertEquals("user@example.com", label)
    }

    @Test
    fun refreshKeepsTheRefreshToken() {
        val t = dropbox(Script { ok(JSONObject().put("access_token", "new-at").put("expires_in", 14400)) }).refresh("old-refresh")
        assertEquals("new-at", t.accessToken)
        assertEquals("old-refresh", t.refreshToken)
    }

    @Test
    fun listTreeFollowsPagesAndSkipsHidden() {
        val http = Script { c ->
            if (c.url.endsWith("/2/files/list_folder")) {
                val req = JSONObject(c.body)
                assertEquals("/Notes", req.getString("path"))
                assertTrue(req.getBoolean("recursive"))
                ok(
                    """{"entries":[{".tag":"file","name":"Idea.md","path_display":"/Notes/Idea.md","size":12,"rev":"0123","content_hash":"aaa","server_modified":"2026-08-20T10:00:00Z"},
                    {".tag":"folder","name":"journal","path_display":"/Notes/journal"}],"cursor":"next","has_more":true}""",
                )
            } else {
                assertEquals("next", JSONObject(c.body).getString("cursor"))
                ok(
                    """{"entries":[{".tag":"file","name":"2026-08-23.md","path_display":"/Notes/journal/2026-08-23.md","size":3,"rev":"0456","content_hash":"bbb"},
                    {".tag":"file","name":"config","path_display":"/Notes/.obsidian/config","size":1,"rev":"0789","content_hash":"ccc"}],"has_more":false}""",
                )
            }
        }
        val files = dropbox(http).listTree("token", "/Notes")
        assertEquals(2, http.calls.size)
        assertEquals(
            listOf(
                RemoteFile("Idea.md", "aaa", "0123", 12, Instant.parse("2026-08-20T10:00:00Z").toEpochMilli()),
                RemoteFile("journal/2026-08-23.md", "bbb", "0456", 3, 0),
            ),
            files,
        )
        assertEquals("Bearer token", http.calls[0].headers["Authorization"])
    }

    @Test
    fun downloadAndDeleteNameTheFileInsideTheFolder() {
        val http = Script { c -> if (c.url.contains("content.")) Http.Response(200, "note bytes".toByteArray()) else ok("{}") }
        val d = dropbox(http)
        assertEquals("note bytes", String(d.downloadFile("token", "/Notes", "journal/2026-08-23.md")))
        assertEquals("/Notes/journal/2026-08-23.md", JSONObject(http.calls[0].headers.getValue("Dropbox-API-Arg")).getString("path"))
        d.deleteFile("token", "/Notes", "Idea.md")
        assertEquals("/Notes/Idea.md", JSONObject(http.calls[1].body).getString("path"))
    }

    @Test
    fun deletingAMissingFileSucceeds() {
        dropbox(Script { Http.Response(409, """{"error_summary":"path_lookup/not_found/..."}""".toByteArray()) }).deleteFile("token", "/Notes", "gone.md")
    }

    @Test
    fun listFoldersAndUploadUnconditionallyOrConditionally() {
        val http = Script { c ->
            if (c.url.endsWith("/2/files/list_folder")) {
                assertEquals("", JSONObject(c.body).getString("path")) // the account root is ""
                ok("""{"entries":[{".tag":"folder","name":"Notes","path_display":"/Notes"},{".tag":"file","name":"readme.txt","path_display":"/readme.txt"}]}""")
            } else {
                ok(JSONObject().put("rev", "0abc").put("size", 8).put("content_hash", "hash-from-dropbox"))
            }
        }
        val d = dropbox(http)
        assertEquals(listOf(RemoteFolder("/Notes", "Notes", "/Notes")), d.listFolders("token", ""))
        val out = d.uploadFile("token", "/Notes", "sub/Idea.md", "idea...".toByteArray(), "")
        assertEquals("0abc", out.rev)
        assertEquals("hash-from-dropbox", out.hash)
        val arg = JSONObject(http.calls[1].headers.getValue("Dropbox-API-Arg"))
        assertEquals("/Notes/sub/Idea.md", arg.getString("path"))
        assertEquals("overwrite", arg.getString("mode"))
        assertFalse(arg.getBoolean("autorename"))
        assertEquals("idea...", http.calls[1].body)
        d.uploadFile("token", "/Notes", "Idea.md", "x".toByteArray(), "0123")
        val mode = JSONObject(http.calls[2].headers.getValue("Dropbox-API-Arg")).getJSONObject("mode")
        assertEquals("update", mode.getString(".tag"))
        assertEquals("0123", mode.getString("update"))
    }

    @Test
    fun aRefusedConditionalUploadIsARevisionConflict() {
        try {
            dropbox(Script { Http.Response(409, """{"error_summary":"path/conflict/file/..."}""".toByteArray()) })
                .uploadFile("token", "/Notes", "Idea.md", "x".toByteArray(), "0123")
            fail("expected a revision conflict")
        } catch (_: RevisionConflictException) {
        }
    }

    @Test
    fun theApiArgHeaderIsAscii() {
        assertEquals("{\"path\":\"/Notes/Caf\\u00e9.md\"}", Dropbox.ascii("{\"path\":\"/Notes/Café.md\"}"))
    }
}
