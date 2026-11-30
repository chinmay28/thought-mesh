package io.github.chinmay28.thoughtmesh.core.sync

import io.github.chinmay28.thoughtmesh.core.mesh.FileVault
import io.github.chinmay28.thoughtmesh.core.mesh.Merge
import io.github.chinmay28.thoughtmesh.core.mesh.NotFoundException
import io.github.chinmay28.thoughtmesh.core.mesh.ValidationException
import io.github.chinmay28.thoughtmesh.core.mesh.VaultArchive
import io.github.chinmay28.thoughtmesh.core.mesh.VaultPaths
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64

/** What one run did. */
data class SyncResult(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val deletedLocal: Int = 0,
    val deletedRemote: Int = 0,
    val unchanged: Int = 0,
    val conflicts: List<Conflict> = emptyList(),
    /** The pre-sync backup, when the run was about to overwrite or delete something here. */
    val backupFile: String = "",
    val failed: Int = 0,
    val error: String = "",
) {
    val moved: Boolean get() = uploaded + downloaded + deletedLocal + deletedRemote + failed + conflicts.size > 0
}

/** Both versions of a contested note, the one they diverged from, and a merge already made. */
data class ConflictDetail(
    val conflict: Conflict,
    val local: String = "",
    val remote: String = "",
    val base: String = "",
    val merged: String = "",
    val mergeConflicts: Int = 0,
    val mergeable: Boolean = conflict.mergeable,
    val hasBase: Boolean = false,
)

/** A local pre-sync copy of the vault — the undo for a sync. */
data class Backup(val name: String, val size: Long, val modifiedMs: Long)

/**
 * Two-way Dropbox sync for the phone's vault — server/internal/cloud's
 * Service and sync engine, ported whole: the same three-way plan
 * ([Plan.decide]), conditional uploads, conflicts parked and never guessed
 * (keep mine / take theirs / merge, each leaving both sides with the same
 * bytes), a file-level failure never aborting the run, and the same files on
 * disk beside the vault (settings, sync state, base cache, backups).
 *
 * What differs from the server is what a phone lacks: no git, so there is no
 * history commit before a run — the pre-sync zip backup is the undo, exactly
 * as on a server without git; no redirect origin, so the connection is always
 * the paste-a-code flow; and no ticking goroutine — the app calls [runIfDue].
 */
class CloudSync(
    val vault: FileVault,
    settingsFile: File,
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
    /** Dropbox bound to the app key the person entered; a test passes a fake. */
    private val makeProvider: (Credentials) -> Provider = { Dropbox(it, UrlConnectionHttp(), now) },
) {
    val store = CloudStore(settingsFile)
    val state = StateStore(settingsFile)
    private val dir: File = settingsFile.parentFile
    private val pendingFile = File(dir, settingsFile.name.substringBeforeLast('.') + "-pending.json")
    private val runLock = Any()

    private fun nowIso() = Iso.format(now())

    fun settings(): CloudSettings = store.settings()

    fun credentials(): Credentials? = store.credentials(Dropbox.ID)

    fun provider(): Provider = makeProvider(credentials() ?: Credentials(""))

    // --- setup ---

    /** The Dropbox app key (and optional secret). A different key disconnects: tokens belong to the app that minted them. */
    fun setCredentials(clientId: String, clientSecret: String = "") {
        val id = clientId.trim()
        val secret = clientSecret.trim()
        when {
            id.isEmpty() -> throw ValidationException("a client id is required")
            id.length > MAX_CREDENTIAL -> throw ValidationException("that client id is implausibly long — check what was pasted")
            id.any { it.isWhitespace() || it.isISOControl() } ->
                throw ValidationException("the client id contains a space or line break; paste just the id itself")
            secret.length > MAX_CREDENTIAL -> throw ValidationException("that client secret is implausibly long — check what was pasted")
            secret.any { it.isWhitespace() || it.isISOControl() } ->
                throw ValidationException("the client secret contains a space or line break; paste just the secret itself")
        }
        val before = credentials()?.clientId
        store.saveCredentials(Dropbox.ID, Credentials(id, secret), nowIso())
        if (before != null && before != id && settings().connected) disconnect()
    }

    fun clearCredentials() {
        store.deleteCredentials(Dropbox.ID)
        if (settings().connected) disconnect()
    }

    /** The schedule and the folder; null leaves each alone. A new folder resets the sync state. */
    fun update(frequency: String? = null, folderId: String? = null, folderPath: String? = null): CloudSettings {
        val current = settings()
        val t = now()
        if (frequency != null) {
            if (frequency !in CloudSettings.FREQUENCIES) {
                throw ValidationException("invalid frequency \"$frequency\"; expected off, hourly, daily, weekly, or monthly")
            }
            if (frequency != CloudSettings.FREQ_OFF && !current.connected) throw ConfigException("Connect a cloud account before scheduling sync.")
        }
        if (folderId != null && current.folderId != folderId) state.reset(folderId, Iso.format(t))
        return store.update(Iso.format(t)) { s ->
            var n = s
            if (frequency != null) n = n.copy(frequency = frequency, nextRunAt = CloudSettings.nextRun(t, frequency)?.let(Iso::format))
            if (folderId != null) {
                n = n.copy(folderId = folderId, folderPath = folderPath)
                if (n.frequency != CloudSettings.FREQ_OFF && n.nextRunAt == null) {
                    n = n.copy(nextRunAt = CloudSettings.nextRun(t, n.frequency)?.let(Iso::format))
                }
            }
            n
        }
    }

    /** Starts a paste-a-code connection: the URL to open; Dropbox then shows a code to bring back. */
    fun startConnect(): String {
        val p = provider()
        if (!p.configured) throw ConfigException("Enter your Dropbox app's key first.")
        val verifier = random(48)
        Atomic.write(pendingFile, JSONObject().put("verifier", verifier).put("expires_at", Iso.format(now().plusMinutes(15))).toString().toByteArray())
        return p.authorizeUrl(challenge(verifier))
    }

    /** Trades the pasted code for a token. Reconnecting the same account keeps its folder and schedule. */
    fun completeConnect(code: String): CloudSettings {
        val pending = runCatching { JSONObject(pendingFile.readText()) }.getOrNull()
        pendingFile.delete()
        val expires = pending?.optString("expires_at")?.let(Iso::parse)
        if (pending == null || expires == null || expires.isBefore(now())) {
            throw ConfigException("This sign-in has expired — start the connection again.")
        }
        val p = provider()
        val (token, label) = try {
            p.exchange(code.trim(), pending.getString("verifier"))
        } catch (e: ConfigException) {
            throw e
        } catch (e: Exception) {
            throw ProviderException(p.name, e)
        }
        val current = settings()
        val same = current.provider == p.id && current.accountLabel == label
        store.update(nowIso()) {
            val fresh = CloudSettings(
                provider = p.id,
                accountLabel = label,
                accessToken = token.accessToken,
                refreshToken = token.refreshToken.ifEmpty { null },
                tokenExpiresAt = token.expiresAt?.let(Iso::format),
            )
            if (!same) {
                fresh
            } else {
                fresh.copy(
                    folderId = current.folderId, folderPath = current.folderPath, frequency = current.frequency,
                    nextRunAt = current.nextRunAt, lastRunAt = current.lastRunAt, lastStatus = current.lastStatus,
                    lastError = current.lastError, lastResult = current.lastResult,
                )
            }
        }
        return settings()
    }

    /** Forgets the account, its tokens and the sync state. Nothing in the vault changes. */
    fun disconnect(): CloudSettings {
        store.update(nowIso()) { CloudSettings() }
        state.reset("", nowIso())
        return settings()
    }

    fun listFolders(folderId: String): List<RemoteFolder> {
        val (p, token) = authorize()
        return try {
            p.listFolders(token, folderId)
        } catch (e: Exception) {
            throw ProviderException(p.name, e)
        }
    }

    private fun authorize(): Pair<Provider, String> {
        val s = settings()
        if (!s.connected) throw ConfigException("No cloud account is connected.")
        val p = provider()
        val expiring = s.tokenExpiresAt?.let { Iso.parse(it)?.let { at -> !at.isAfter(now().plusMinutes(1)) } ?: true } ?: false
        if (!expiring) return p to s.accessToken!!
        val refresh = s.refreshToken ?: throw ConfigException("${p.name} access has expired and there is no refresh token — reconnect the account.")
        val t = try {
            p.refresh(refresh)
        } catch (e: ConfigException) {
            throw e
        } catch (e: Exception) {
            throw ProviderException(p.name, e)
        }
        store.update(nowIso()) {
            it.copy(accessToken = t.accessToken, tokenExpiresAt = t.expiresAt?.let(Iso::format), refreshToken = t.refreshToken.ifEmpty { it.refreshToken })
        }
        return p to t.accessToken
    }

    // --- the run ---

    /** Runs a scheduled sync when one is owed; whether it ran. */
    fun runIfDue(): Boolean {
        if (!settings().due(now())) return false
        runCatching { sync() }
        return true
    }

    fun sync(): SyncResult = synchronized(runLock) {
        val s = settings()
        if (!s.connected) throw ConfigException("No cloud account is connected.")
        val folder = s.folderId ?: throw ConfigException("Choose a folder in the connected account first.")
        var result: SyncResult? = null
        var error: Exception? = null
        try {
            result = run(folder)
            if (result.error.isNotEmpty()) error = IllegalStateException(result.error)
        } catch (e: Exception) {
            error = e
        }
        record(result, error)
        // A run that started reports its file-level failures in the result
        // (it still did everything else); only a run that never got going throws.
        result ?: throw error!!
    }

    private fun record(result: SyncResult?, error: Exception?) {
        val t = now()
        store.update(Iso.format(t)) {
            it.copy(
                lastRunAt = Iso.format(t),
                lastStatus = if (error != null) CloudSettings.STATUS_ERROR else CloudSettings.STATUS_OK,
                lastError = error?.message,
                lastResult = result?.let { r ->
                    RunSummary(r.uploaded, r.downloaded, r.deletedLocal, r.deletedRemote, r.unchanged, r.conflicts.size, r.failed)
                },
                nextRunAt = CloudSettings.nextRun(t, it.frequency)?.let(Iso::format),
            )
        }
    }

    private fun run(folderId: String): SyncResult {
        val (p, token) = authorize()
        var st = state.state()
        if (st.folderId != folderId) {
            state.reset(folderId, nowIso())
            st = state.state()
        }
        val remoteList = try {
            p.listTree(token, folderId)
        } catch (e: Exception) {
            throw ProviderException(p.name, e)
        }
        val remote = LinkedHashMap<String, RemoteFile>()
        for (r in remoteList) {
            val rel = runCatching { VaultPaths.cleanFilePath(r.rel) }.getOrNull() ?: continue
            remote[rel] = r.copy(rel = rel)
        }
        val local = localFiles(st)
        return apply(p, token, folderId, Plan.build(local, remote, st), st)
    }

    /** The vault side, rehashing only what changed since (mtime, size) were recorded. */
    private fun localFiles(st: SyncState): Map<String, Plan.Local> {
        val out = LinkedHashMap<String, Plan.Local>()
        for (f in vault.files()) {
            val rel = runCatching { VaultPaths.cleanFilePath(f.path) }.getOrNull() ?: continue
            val known = st.files[rel]
            val hash = if (known != null && known.size == f.size && known.mtimeMs == f.mtimeMs) {
                known.hash
            } else {
                ContentHash.of(runCatching { vault.readFile(rel) }.getOrNull() ?: continue)
            }
            out[rel] = Plan.Local(rel, f.size, f.mtimeMs, hash)
        }
        return out
    }

    private fun apply(p: Provider, token: String, folderId: String, plan: List<Plan.Item>, st: SyncState): SyncResult {
        val nowIso = nowIso()
        val updates = HashMap<String, FileState>()
        val removals = HashMap<String, Boolean>()
        val conflicts = LinkedHashMap<String, Conflict>()
        var r = SyncResult()
        var firstErr: Exception? = null
        fun fail(e: Exception) {
            r = r.copy(failed = r.failed + 1)
            if (firstErr == null) firstErr = e
        }

        // No git on a phone: anything that would overwrite or delete a file
        // here gets a zip of the vault first.
        val touches = plan.any { it.kind == Plan.Kind.DELETE_LOCAL || (it.kind == Plan.Kind.PULL && it.local != null) }
        if (touches) r = r.copy(backupFile = writeBackup())

        for (item in plan) {
            val existing = st.conflicts[item.rel]
            if (existing != null) {
                if (item.kind == Plan.Kind.NOTHING) {
                    removals[item.rel] = false
                } else {
                    conflicts[item.rel] = existing
                    continue
                }
            }
            when (item.kind) {
                Plan.Kind.NOTHING -> {
                    if (item.local == null && item.remote == null) {
                        removals[item.rel] = true
                    } else {
                        r = r.copy(unchanged = r.unchanged + 1)
                        updates[item.rel] = agreed(item)
                    }
                }

                Plan.Kind.PUSH -> {
                    val data = try {
                        vault.readFile(item.rel)
                    } catch (e: Exception) {
                        fail(e); continue
                    }
                    val up = try {
                        p.uploadFile(token, folderId, item.rel, data, item.remote?.rev.orEmpty())
                    } catch (_: RevisionConflictException) {
                        conflicts[item.rel] = conflictOf(item, nowIso); continue
                    } catch (e: Exception) {
                        fail(ProviderException(p.name, e)); continue
                    }
                    state.putBase(up.hash, data)
                    updates[item.rel] = FileState(up.hash, up.rev, item.local!!.size, item.local.mtimeMs)
                    r = r.copy(uploaded = r.uploaded + 1)
                }

                Plan.Kind.PULL -> {
                    val data = try {
                        p.downloadFile(token, folderId, item.rel)
                    } catch (e: Exception) {
                        fail(ProviderException(p.name, e)); continue
                    }
                    val hash = ContentHash.of(data)
                    val info = try {
                        vault.writeFile(item.rel, data)
                    } catch (e: Exception) {
                        fail(e); continue
                    }
                    state.putBase(hash, data)
                    updates[item.rel] = FileState(hash, item.remote!!.rev, info.size, info.mtimeMs)
                    r = r.copy(downloaded = r.downloaded + 1)
                }

                Plan.Kind.DELETE_REMOTE -> {
                    try {
                        p.deleteFile(token, folderId, item.rel)
                    } catch (e: Exception) {
                        fail(ProviderException(p.name, e)); continue
                    }
                    removals[item.rel] = true
                    r = r.copy(deletedRemote = r.deletedRemote + 1)
                }

                Plan.Kind.DELETE_LOCAL -> {
                    try {
                        vault.removeFile(item.rel)
                    } catch (e: Exception) {
                        fail(e); continue
                    }
                    removals[item.rel] = true
                    r = r.copy(deletedLocal = r.deletedLocal + 1)
                }

                Plan.Kind.CONFLICT -> conflicts[item.rel] = conflictOf(item, nowIso)
            }
        }

        state.update(nowIso) { s ->
            val files = LinkedHashMap(s.files)
            val cs = LinkedHashMap(s.conflicts)
            files.putAll(updates)
            for ((rel, drop) in removals) {
                if (drop) files.remove(rel)
                cs.remove(rel)
            }
            for ((rel, c) in conflicts) {
                cs[rel] = c
                files.remove(rel)
            }
            val keep = files.values.map { it.hash }.toMutableSet()
            cs.values.mapNotNullTo(keep) { it.baseHash.ifEmpty { null } }
            state.pruneBase(keep)
            s.copy(folderId = folderId, files = files, conflicts = cs)
        }
        r = r.copy(conflicts = conflicts.values.sortedBy { it.path }, error = firstErr?.message.orEmpty())
        return r
    }

    private fun agreed(item: Plan.Item): FileState {
        var fs = FileState("", "", 0, 0)
        item.local?.let { fs = fs.copy(hash = it.hash, size = it.size, mtimeMs = it.mtimeMs) }
        item.remote?.let {
            fs = fs.copy(rev = it.rev)
            if (fs.hash.isEmpty()) fs = fs.copy(hash = it.hash, size = it.size)
        }
        return fs
    }

    private fun conflictOf(item: Plan.Item, nowIso: String): Conflict {
        var c = Conflict(path = item.rel, detectedAt = nowIso)
        c = item.local?.let { c.copy(localHash = it.hash, localSize = it.size) } ?: c.copy(localMissing = true)
        c = item.remote?.let { c.copy(remoteHash = it.hash, remoteRev = it.rev, remoteSize = it.size) } ?: c.copy(remoteMissing = true)
        if (!c.localMissing && !c.remoteMissing && c.localSize <= StateStore.MAX_BASE_BYTES && c.remoteSize <= StateStore.MAX_BASE_BYTES) {
            c = c.copy(mergeable = true)
        }
        item.base?.let { c = c.copy(baseHash = it.hash, hasBase = state.base(it.hash) != null) }
        return c
    }

    // --- conflicts ---

    fun conflicts(): List<Conflict> = state.state().conflicts.values.sortedWith(compareBy({ it.detectedAt }, { it.path }))

    /** Both versions in full (downloading the remote one now), and the merge already made. */
    fun conflictDetail(rel: String): ConflictDetail {
        val st = state.state()
        val c = st.conflicts[rel] ?: throw NotFoundException(rel)
        if (!c.mergeable) return ConflictDetail(c)
        val local = if (c.localMissing) ByteArray(0) else vault.readFile(rel)
        val remote = if (c.remoteMissing) {
            ByteArray(0)
        } else {
            val (p, token) = authorize()
            try {
                p.downloadFile(token, settings().folderId ?: throw ConfigException("No cloud folder is connected."), rel)
            } catch (e: ConfigException) {
                throw e
            } catch (e: Exception) {
                throw ProviderException(p.name, e)
            }
        }
        if (!isText(local) || !isText(remote)) return ConflictDetail(c, mergeable = false)
        val baseHash = st.files[rel]?.hash ?: c.baseHash
        val base = state.base(baseHash)?.takeIf(::isText)
        val l = String(local, Charsets.UTF_8)
        val rt = String(remote, Charsets.UTF_8)
        val b = base?.let { String(it, Charsets.UTF_8) }.orEmpty()
        val m = Merge.merge(b, l, rt, base != null)
        return ConflictDetail(c, l, rt, b, m.text, m.conflicts, true, base != null)
    }

    enum class Resolution(val wire: String) { KEEP_LOCAL("keep_local"), KEEP_REMOTE("keep_remote"), MERGE("merge") }

    /** Applies the person's decision; afterwards both sides hold the same bytes and that agreement is recorded. */
    fun resolve(rel: String, how: Resolution, merged: String = "") {
        val c = state.state().conflicts[rel] ?: throw NotFoundException(rel)
        val folder = settings().takeIf { it.connected }?.folderId ?: throw ConfigException("No cloud folder is connected.")
        val (p, token) = authorize()
        fun push(data: ByteArray): FileState {
            val up = try {
                p.uploadFile(token, folder, rel, data, "")
            } catch (e: Exception) {
                throw ProviderException(p.name, e)
            }
            val info = vault.writeFile(rel, data)
            state.putBase(up.hash, data)
            return FileState(up.hash, up.rev, info.size, info.mtimeMs)
        }
        val applied: FileState? = when (how) {
            Resolution.KEEP_LOCAL -> if (c.localMissing) {
                try {
                    p.deleteFile(token, folder, rel)
                } catch (e: Exception) {
                    throw ProviderException(p.name, e)
                }
                null
            } else {
                push(vault.readFile(rel))
            }

            Resolution.KEEP_REMOTE -> if (c.remoteMissing) {
                vault.removeFile(rel)
                null
            } else {
                val data = try {
                    p.downloadFile(token, folder, rel)
                } catch (e: Exception) {
                    throw ProviderException(p.name, e)
                }
                val hash = ContentHash.of(data)
                val info = vault.writeFile(rel, data)
                state.putBase(hash, data)
                FileState(hash, c.remoteRev, info.size, info.mtimeMs)
            }

            Resolution.MERGE -> {
                if (!c.mergeable) throw ConfigException("That conflict can't be merged — one side is missing or isn't text. Keep one version instead.")
                val data = merged.toByteArray(Charsets.UTF_8)
                vault.writeFile(rel, data)
                push(data)
            }
        }
        state.update(nowIso()) { s ->
            val files = LinkedHashMap(s.files)
            if (applied == null) files.remove(rel) else files[rel] = applied
            s.copy(files = files, conflicts = s.conflicts - rel)
        }
    }

    // --- pre-sync backups ---

    private fun writeBackup(): String {
        val stamp = "thoughtmesh-pre-sync-" + now().format(STAMP)
        // Two runs inside one second must not overwrite the first backup with the second.
        var name = stamp + BACKUP_SUFFIX
        var n = 2
        while (File(dir, name).exists()) name = stamp + "-" + n++ + BACKUP_SUFFIX
        val f = File(dir, name)
        f.outputStream().use { VaultArchive.write(vault, it) }
        backups().drop(KEEP_BACKUPS).forEach { File(dir, it.name).delete() }
        return name
    }

    /** Newest first. */
    fun backups(): List<Backup> = dir.listFiles().orEmpty()
        .filter { it.isFile && it.name.endsWith(BACKUP_SUFFIX) }
        .map { Backup(it.name, it.length(), it.lastModified()) }
        .sortedWith(compareByDescending<Backup> { it.modifiedMs }.thenByDescending { it.name })

    /** Puts a backup back — itself backed up first — and forgets the sync state. */
    fun restoreBackup(name: String): Int {
        if (name.contains('/') || name.contains('\\') || !name.endsWith(BACKUP_SUFFIX)) throw ValidationException("that is not a pre-sync backup")
        val f = File(dir, name)
        if (!f.isFile) throw NotFoundException(name)
        writeBackup()
        val n = f.inputStream().use { VaultArchive.restore(vault, it) }
        state.reset(settings().folderId.orEmpty(), nowIso())
        return n
    }

    /**
     * Replaces the vault with a zip in the server's layout (an export, a
     * server's pre-sync backup, a zipped Obsidian vault). What it replaces is
     * backed up first, beside the vault, and the sync state is forgotten — the
     * vault now holds something the cloud has never seen, so the next run
     * works the difference out afresh. Returns the files and the backup's name.
     */
    fun importArchive(input: java.io.InputStream): Pair<Int, String> {
        val backup = writeBackup()
        val n = VaultArchive.restore(vault, input)
        state.reset(settings().folderId.orEmpty(), nowIso())
        return n to backup
    }

    companion object {
        const val BACKUP_SUFFIX = ".vault.zip"
        const val KEEP_BACKUPS = 5
        private const val MAX_CREDENTIAL = 512
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")
        private val rng = SecureRandom()

        fun random(n: Int): String {
            val b = ByteArray(n)
            rng.nextBytes(b)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        }

        fun challenge(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

        fun isText(data: ByteArray): Boolean {
            val dec = Charsets.UTF_8.newDecoder()
            return try {
                !dec.decode(java.nio.ByteBuffer.wrap(data)).contains('\u0000')
            } catch (_: Exception) {
                false
            }
        }
    }
}
