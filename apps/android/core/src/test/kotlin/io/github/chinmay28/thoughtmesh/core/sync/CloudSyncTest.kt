package io.github.chinmay28.thoughtmesh.core.sync

import io.github.chinmay28.thoughtmesh.core.mesh.FileVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * server/internal/cloud/sync_test.go and service_test.go's schedule cases,
 * against a fake Dropbox: the same runs, the same answers.
 */
class CloudSyncTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** A Dropbox folder in memory. */
    class FakeProvider : Provider {
        val files = sortedMapOf<String, ByteArray>()
        private val revs = HashMap<String, Int>()
        val uploads = ArrayList<String>()
        var staleRev: String? = null
        var failUpload = false
        var exchanged: Pair<String, String>? = null

        fun put(rel: String, body: String) {
            files[rel] = body.toByteArray()
            revs[rel] = (revs[rel] ?: 0) + 1
        }

        fun remote(rel: String) = files[rel]?.let { String(it) }

        fun drop(rel: String) {
            files.remove(rel)
        }

        override val id = Dropbox.ID
        override val name = "Dropbox"
        override var configured = true
        override fun withCredentials(c: Credentials) = this
        override fun authorizeUrl(codeChallenge: String) = "https://dropbox.test/authorize?code_challenge=$codeChallenge"
        override fun exchange(code: String, verifier: String): Pair<Token, String> {
            exchanged = code to verifier
            return Token("access", "refresh", null) to "me@example.com"
        }

        override fun refresh(refreshToken: String) = Token("access2", refreshToken, null)
        override fun listFolders(accessToken: String, folderId: String) = listOf(RemoteFolder("/Notes", "Notes", "/Notes"))
        override fun listTree(accessToken: String, folderId: String) =
            files.map { (rel, data) -> RemoteFile(rel, ContentHash.of(data), "r${revs[rel]}", data.size.toLong()) }

        override fun uploadFile(accessToken: String, folderId: String, rel: String, data: ByteArray, rev: String): RemoteFile {
            if (failUpload) {
                failUpload = false
                throw java.io.IOException("deadline exceeded")
            }
            if (rel == staleRev && rev.isNotEmpty()) throw RevisionConflictException()
            if (rev.isNotEmpty() && rev != "r${revs[rel]}") throw RevisionConflictException()
            uploads += rel
            files[rel] = data
            revs[rel] = (revs[rel] ?: 0) + 1
            return RemoteFile(rel, ContentHash.of(data), "r${revs[rel]}", data.size.toLong())
        }

        override fun downloadFile(accessToken: String, folderId: String, rel: String) = files[rel] ?: throw java.io.FileNotFoundException(rel)
        override fun deleteFile(accessToken: String, folderId: String, rel: String) {
            files.remove(rel)
        }
    }

    private var clock = ZonedDateTime.of(2026, 11, 30, 12, 0, 0, 0, ZoneId.of("Europe/Berlin"))

    private class Setup(val svc: CloudSync, val f: FakeProvider, val v: FileVault, val dir: File)

    private fun setup(connect: Boolean = true, folder: Boolean = true): Setup {
        val dir = tmp.newFolder()
        val v = FileVault(File(dir, "vault"))
        val f = FakeProvider()
        val svc = CloudSync(v, File(dir, "thoughtmesh-cloud.json"), { clock }, { c -> f.apply { configured = c.set } })
        if (connect) {
            svc.setCredentials("appkey")
            svc.startConnect()
            svc.completeConnect("the-code")
            if (folder) svc.update(folderId = "/Notes", folderPath = "/Notes")
        }
        return Setup(svc, f, v, dir)
    }

    private fun FileVault.note(path: String) = String(readFile(path))

    @Test
    fun firstRunMirrorsBothWays() {
        val s = setup()
        s.v.write("Idea.md", "a local thought\n")
        s.v.write("journal/2026-08-23.md", "today\n")
        s.f.put("Remote.md", "written on the phone\n")
        val r = s.svc.sync()
        assertEquals(2, r.uploaded); assertEquals(1, r.downloaded); assertTrue(r.conflicts.isEmpty())
        assertNotNull(s.f.remote("journal/2026-08-23.md"))
        assertEquals("written on the phone\n", s.v.note("Remote.md"))
        val again = s.svc.sync()
        assertEquals(0, again.uploaded); assertEquals(0, again.downloaded); assertEquals(3, again.unchanged)
    }

    @Test
    fun propagatesOneSidedEdits() {
        val s = setup()
        s.v.write("Idea.md", "first\n")
        s.svc.sync()
        s.v.write("Idea.md", "edited here\n")
        assertEquals(1, s.svc.sync().uploaded)
        assertEquals("edited here\n", s.f.remote("Idea.md"))
        s.f.put("Idea.md", "edited over there\n")
        assertEquals(1, s.svc.sync().downloaded)
        assertEquals("edited over there\n", s.v.note("Idea.md"))
    }

    @Test
    fun propagatesDeletionsBothWays() {
        val s = setup()
        s.v.write("Gone.md", "bye\n")
        s.v.write("Stays.md", "here\n")
        s.svc.sync()
        s.v.removeFile("Gone.md")
        assertEquals(1, s.svc.sync().deletedRemote)
        assertNull(s.f.remote("Gone.md"))
        s.f.drop("Stays.md")
        assertEquals(1, s.svc.sync().deletedLocal)
        assertFalse(File(s.v.root, "Stays.md").exists())
    }

    @Test
    fun bothSidesEditedIsAConflictAndStaysOne() {
        val s = setup()
        s.v.write("Idea.md", "shared start\n")
        s.svc.sync()
        s.v.write("Idea.md", "my version\n")
        s.f.put("Idea.md", "their version\n")
        val r = s.svc.sync()
        assertEquals(listOf("Idea.md"), r.conflicts.map { it.path })
        assertTrue(r.conflicts[0].mergeable && r.conflicts[0].hasBase)
        assertEquals("my version\n", s.v.note("Idea.md"))
        assertEquals("their version\n", s.f.remote("Idea.md"))
        val again = s.svc.sync()
        assertEquals(1, again.conflicts.size)
        assertEquals("my version\n", s.v.note("Idea.md"))
    }

    private fun conflicted(): Setup {
        val s = setup()
        s.v.write("Idea.md", "line one\nline two\n")
        s.svc.sync()
        s.v.write("Idea.md", "line one edited here\nline two\n")
        s.f.put("Idea.md", "line one\nline two edited there\n")
        assertEquals(1, s.svc.sync().conflicts.size)
        return s
    }

    private fun assertSettled(s: Setup, want: String) {
        assertEquals(want, s.v.note("Idea.md"))
        assertTrue(s.svc.conflicts().isEmpty())
        val r = s.svc.sync()
        assertEquals(0, r.uploaded); assertEquals(0, r.downloaded); assertTrue(r.conflicts.isEmpty())
    }

    @Test
    fun resolveKeepLocal() {
        val s = conflicted()
        s.svc.resolve("Idea.md", CloudSync.Resolution.KEEP_LOCAL)
        assertEquals("line one edited here\nline two\n", s.f.remote("Idea.md"))
        assertSettled(s, "line one edited here\nline two\n")
    }

    @Test
    fun resolveKeepRemote() {
        val s = conflicted()
        s.svc.resolve("Idea.md", CloudSync.Resolution.KEEP_REMOTE)
        assertSettled(s, "line one\nline two edited there\n")
    }

    @Test
    fun resolveMergeWritesBothSides() {
        val s = conflicted()
        val d = s.svc.conflictDetail("Idea.md")
        assertEquals(0, d.mergeConflicts)
        val want = "line one edited here\nline two edited there\n"
        assertEquals(want, d.merged)
        assertTrue(d.hasBase)
        s.svc.resolve("Idea.md", CloudSync.Resolution.MERGE, d.merged)
        assertEquals(want, s.f.remote("Idea.md"))
        assertSettled(s, want)
    }

    @Test
    fun deleteVersusEditIsNotMergeable() {
        val s = setup()
        s.v.write("Idea.md", "start\n")
        s.svc.sync()
        s.v.removeFile("Idea.md")
        s.f.put("Idea.md", "edited over there\n")
        val c = s.svc.sync().conflicts.single()
        assertTrue(c.localMissing)
        assertFalse(c.mergeable)
        try {
            s.svc.resolve("Idea.md", CloudSync.Resolution.MERGE, "x")
            fail("merging a deletion must be refused")
        } catch (_: ConfigException) {
        }
        s.svc.resolve("Idea.md", CloudSync.Resolution.KEEP_REMOTE)
        assertEquals("edited over there\n", s.v.note("Idea.md"))
    }

    @Test
    fun conflictClearsWhenBothSidesDeleteThePath() {
        val s = setup()
        s.v.write("Idea.md", "start\n")
        s.svc.sync()
        s.v.write("Idea.md", "my version\n")
        s.f.put("Idea.md", "their version\n")
        assertEquals(1, s.svc.sync().conflicts.size)
        s.v.removeFile("Idea.md")
        s.f.drop("Idea.md")
        assertTrue(s.svc.sync().conflicts.isEmpty())
        assertTrue(s.svc.conflicts().isEmpty())
    }

    @Test
    fun uploadRefusedByStaleRevisionBecomesAConflict() {
        val s = setup()
        s.v.write("Idea.md", "start\n")
        s.svc.sync()
        s.v.write("Idea.md", "edited here\n")
        s.f.staleRev = "Idea.md"
        val r = s.svc.sync()
        assertEquals(listOf("Idea.md"), r.conflicts.map { it.path })
        assertEquals(0, r.failed)
    }

    @Test
    fun continuesPastAFileLevelFailure() {
        val s = setup()
        s.v.write("A.md", "one\n")
        s.v.write("B.md", "two\n")
        s.f.failUpload = true
        val r = s.svc.sync()
        assertEquals(1, r.failed)
        assertTrue(r.error.isNotEmpty())
        assertEquals(1, s.f.uploads.size)
        val set = s.svc.settings()
        assertEquals(CloudSettings.STATUS_ERROR, set.lastStatus)
        assertEquals(1, set.lastResult!!.failed)
        assertEquals(1, set.lastResult!!.uploaded)
    }

    @Test
    fun preSyncBackupOnlyWhenTheRunTouchesLocalFiles() {
        val s = setup()
        s.v.write("Idea.md", "start\n")
        assertEquals("", s.svc.sync().backupFile)
        s.f.put("Idea.md", "replaced from the cloud\n")
        val r = s.svc.sync()
        assertTrue(r.backupFile.startsWith("thoughtmesh-pre-sync-"))
        assertEquals(listOf(r.backupFile), s.svc.backups().map { it.name })
        // Beside the settings file, never inside the vault.
        assertTrue(File(s.dir, r.backupFile).isFile)
        assertFalse(s.v.files().any { it.path.endsWith(".zip") })
    }

    @Test
    fun changingFolderResetsSyncState() {
        val s = setup()
        s.v.write("Idea.md", "start\n")
        s.svc.sync()
        assertEquals(1, s.svc.state.state().files.size)
        s.svc.update(folderId = "/Other", folderPath = "/Other")
        val st = s.svc.state.state()
        assertEquals(0, st.files.size)
        assertEquals("/Other", st.folderId)
        s.f.files.clear()
        val r = s.svc.sync()
        assertEquals(1, r.uploaded); assertEquals(0, r.deletedLocal)
    }

    @Test
    fun restoreBackupReplacesTheVaultAndResetsState() {
        val s = setup()
        s.v.write("Idea.md", "the version I want back\n")
        s.svc.sync()
        s.f.put("Idea.md", "something unwelcome\n")
        val r = s.svc.sync()
        assertEquals("something unwelcome\n", s.v.note("Idea.md"))
        assertEquals(1, s.svc.restoreBackup(r.backupFile))
        assertEquals("the version I want back\n", s.v.note("Idea.md"))
        assertTrue(s.svc.state.state().files.isEmpty())
        for (bad in listOf("../escape.vault.zip", "notes.md", "sub/x.vault.zip")) {
            try {
                s.svc.restoreBackup(bad)
                fail("$bad should be refused")
            } catch (_: Exception) {
            }
        }
    }

    @Test
    fun importReplacesTheVaultBacksUpWhatWasThereAndForgetsTheState() {
        val s = setup()
        s.v.write("Mine.md", "kept in the backup\n")
        s.svc.sync()
        val zip = java.io.ByteArrayOutputStream()
        val other = FileVault(File(tmp.newFolder(), "vault"))
        other.write("From the server.md", "hello\n")
        io.github.chinmay28.thoughtmesh.core.mesh.VaultArchive.write(other, zip)
        val (n, backup) = s.svc.importArchive(java.io.ByteArrayInputStream(zip.toByteArray()))
        assertEquals(1, n)
        assertEquals(listOf("From the server.md"), s.v.files().map { it.path })
        assertTrue(File(s.dir, backup).isFile)
        assertTrue(s.svc.state.state().files.isEmpty())
    }

    @Test
    fun syncNeedsAccountAndFolder() {
        val none = setup(connect = false)
        expectConfig { none.svc.sync() }
        val noFolder = setup(folder = false)
        expectConfig { noFolder.svc.sync() }
    }

    // --- the connection and the schedule (service_test.go) ---

    @Test
    fun pasteCodeConnectionRedeemsTheVerifierItStartedWith() {
        val s = setup(connect = false)
        expectConfig { s.svc.startConnect() } // no app key yet
        s.svc.setCredentials("appkey")
        val url = s.svc.startConnect()
        val challenge = url.substringAfter("code_challenge=")
        s.svc.completeConnect("  the-code  ")
        val (code, verifier) = s.f.exchanged!!
        assertEquals("the-code", code)
        assertEquals(CloudSync.challenge(verifier), challenge)
        assertTrue(s.svc.settings().connected)
        assertEquals("me@example.com", s.svc.settings().accountLabel)
        // The pending sign-in is single use.
        expectConfig { s.svc.completeConnect("again") }
    }

    @Test
    fun anExpiredSignInIsRefused() {
        val s = setup(connect = false)
        s.svc.setCredentials("appkey")
        s.svc.startConnect()
        clock = clock.plusMinutes(16)
        expectConfig { s.svc.completeConnect("late") }
    }

    @Test
    fun scheduleRequiresAConnectionAndRunsWhenDue() {
        val none = setup(connect = false)
        expectConfig { none.svc.update(frequency = CloudSettings.FREQ_DAILY) }
        val s = setup()
        s.svc.update(frequency = CloudSettings.FREQ_HOURLY)
        assertFalse("not due for an hour", s.svc.runIfDue())
        clock = clock.plusMinutes(61)
        s.v.write("Idea.md", "x\n")
        assertTrue(s.svc.runIfDue())
        assertEquals("x\n", s.f.remote("Idea.md"))
        assertEquals(CloudSettings.STATUS_OK, s.svc.settings().lastStatus)
        assertFalse("rescheduled from the run", s.svc.runIfDue())
    }

    @Test
    fun changingTheClientIdDisconnects_andDisconnectDropsTokens() {
        val s = setup()
        s.svc.setCredentials("appkey") // same key: still connected
        assertTrue(s.svc.settings().connected)
        s.svc.setCredentials("another")
        assertFalse(s.svc.settings().connected)
        val t = setup()
        t.svc.disconnect()
        val set = t.svc.settings()
        assertNull(set.accessToken); assertNull(set.refreshToken); assertNull(set.folderId)
    }

    @Test
    fun badCredentialsAreRefusedOnTheForm() {
        val s = setup(connect = false)
        for (bad in listOf("", "two words", "line\nbreak", "x".repeat(600))) {
            try {
                s.svc.setCredentials(bad)
                fail("\"$bad\" should be refused")
            } catch (_: io.github.chinmay28.thoughtmesh.core.mesh.ValidationException) {
            }
        }
    }

    // The settings, the state and the base cache are beside the vault, and in
    // the server's own file format.
    @Test
    fun bookkeepingLivesBesideTheVaultInTheServersFormat() {
        val s = conflicted()
        val names = s.dir.list()!!.toSet()
        assertTrue(names.containsAll(listOf("vault", "thoughtmesh-cloud.json", "thoughtmesh-cloud-sync-state.json", "thoughtmesh-cloud-sync-base")))
        assertEquals(listOf("Idea.md"), s.v.files().map { it.path })
        val settings = org.json.JSONObject(File(s.dir, "thoughtmesh-cloud.json").readText())
        assertEquals("dropbox", settings.getJSONObject("settings").getString("provider"))
        assertEquals("appkey", settings.getJSONObject("credentials").getJSONObject("dropbox").getString("client_id"))
        val state = org.json.JSONObject(File(s.dir, "thoughtmesh-cloud-sync-state.json").readText())
        assertEquals(1, state.getJSONObject("conflicts").getJSONObject("Idea.md").getInt("mergeable"))
    }

    @Test
    fun settingsWrittenByTheServerReadBack() {
        val dir = tmp.newFolder()
        File(dir, "thoughtmesh-cloud.json").writeText(
            """{"settings":{"provider":"dropbox","account_label":"me","access_token":"t","refresh_token":"r",
              |"token_expires_at":null,"folder_id":"/Notes","folder_path":"/Notes","frequency":"daily",
              |"next_run_at":"2026-12-01T09:00:00.000+01:00","last_run_at":null,"last_status":null,
              |"last_error":null,"last_result":null,"updated_at":"2026-11-30T09:00:00.000+01:00"},
              |"credentials":{"dropbox":{"client_id":"k","updated_at":"x"}}}""".trimMargin(),
        )
        val store = CloudStore(File(dir, "thoughtmesh-cloud.json"))
        val set = store.settings()
        assertTrue(set.connected && set.scheduled)
        assertEquals("daily", set.frequency)
        assertFalse(set.due(ZonedDateTime.parse("2026-12-01T08:59:00+01:00")))
        assertTrue(set.due(ZonedDateTime.parse("2026-12-01T09:00:00+01:00")))
        assertEquals("k", store.credentials("dropbox")!!.clientId)
    }

    private fun expectConfig(block: () -> Unit) {
        try {
            block()
            fail("expected a ConfigException")
        } catch (_: ConfigException) {
        }
    }
}
