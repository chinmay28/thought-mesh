package io.github.chinmay28.thoughtmesh.core.sync

import org.json.JSONObject
import java.io.File

/** One file as of the last sync that left both sides agreeing on it. */
data class FileState(val hash: String, val rev: String, val size: Long, val mtimeMs: Long) {
    fun toJson(): JSONObject = JSONObject().put("hash", hash).put("rev", rev).put("size", size).put("mtime_ms", mtimeMs)

    companion object {
        fun fromJson(o: JSONObject) = FileState(o.optString("hash"), o.optString("rev"), o.optLong("size"), o.optLong("mtime_ms"))
    }
}

/**
 * A path both sides changed since they last agreed, parked until the person
 * picks keep mine / take theirs / merge. Neither side is touched meanwhile.
 * Field for field the server's `cloud.Conflict`.
 */
data class Conflict(
    val path: String,
    val localHash: String = "",
    val remoteHash: String = "",
    val remoteRev: String = "",
    val baseHash: String = "",
    val localSize: Long = 0,
    val remoteSize: Long = 0,
    val localMissing: Boolean = false,
    val remoteMissing: Boolean = false,
    val mergeable: Boolean = false,
    val hasBase: Boolean = false,
    val detectedAt: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("path", path).put("local_hash", localHash).put("remote_hash", remoteHash)
        .put("remote_rev", remoteRev).put("base_hash", baseHash)
        .put("local_size", localSize).put("remote_size", remoteSize)
        .put("local_missing", if (localMissing) 1 else 0).put("remote_missing", if (remoteMissing) 1 else 0)
        .put("mergeable", if (mergeable) 1 else 0).put("has_base", if (hasBase) 1 else 0)
        .put("detected_at", detectedAt)

    companion object {
        fun fromJson(o: JSONObject) = Conflict(
            path = o.optString("path"), localHash = o.optString("local_hash"), remoteHash = o.optString("remote_hash"),
            remoteRev = o.optString("remote_rev"), baseHash = o.optString("base_hash"),
            localSize = o.optLong("local_size"), remoteSize = o.optLong("remote_size"),
            localMissing = o.optInt("local_missing") == 1, remoteMissing = o.optInt("remote_missing") == 1,
            mergeable = o.optInt("mergeable") == 1, hasBase = o.optInt("has_base") == 1,
            detectedAt = o.optString("detected_at"),
        )
    }
}

/** The bookkeeping: what the two sides looked like when they last agreed. */
data class SyncState(
    val folderId: String = "",
    val files: Map<String, FileState> = emptyMap(),
    val conflicts: Map<String, Conflict> = emptyMap(),
    val updatedAt: String = "",
) {
    fun toJson(): JSONObject {
        val f = JSONObject()
        files.forEach { (k, v) -> f.put(k, v.toJson()) }
        val c = JSONObject()
        conflicts.forEach { (k, v) -> c.put(k, v.toJson()) }
        return JSONObject().put("folder_id", folderId).put("files", f).put("conflicts", c).put("updated_at", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): SyncState {
            val files = LinkedHashMap<String, FileState>()
            o.optJSONObject("files")?.let { f -> f.keys().forEach { k -> f.optJSONObject(k)?.let { files[k] = FileState.fromJson(it) } } }
            val conflicts = LinkedHashMap<String, Conflict>()
            o.optJSONObject("conflicts")?.let { c -> c.keys().forEach { k -> c.optJSONObject(k)?.let { conflicts[k] = Conflict.fromJson(it) } } }
            return SyncState(o.optString("folder_id"), files, conflicts, o.optString("updated_at"))
        }
    }
}

/**
 * The sync state file and the base-version cache, beside the settings file
 * and named from it as the server names them (`<stem>-sync-state.json`,
 * `<stem>-sync-base/`) — outside the vault, for the same reason as the tokens.
 * Losing either is survivable: the next run has no base, so whatever differs
 * comes back as a conflict to settle.
 */
class StateStore(settingsFile: File) {
    private val stem = settingsFile.name.substringBeforeLast('.')
    val file = File(settingsFile.parentFile, "$stem-sync-state.json")
    val baseDir = File(settingsFile.parentFile, "$stem-sync-base")
    private val lock = Any()

    private fun load(): SyncState = try {
        if (file.isFile) SyncState.fromJson(JSONObject(file.readText())) else SyncState()
    } catch (_: Exception) {
        SyncState() // a corrupt state is a first sync: every difference a conflict
    }

    fun state(): SyncState = synchronized(lock) { load() }

    fun update(nowIso: String, fn: (SyncState) -> SyncState): SyncState = synchronized(lock) {
        val next = fn(load()).copy(updatedAt = nowIso)
        Atomic.write(file, (next.toJson().toString(2) + "\n").toByteArray())
        next
    }

    /** Forgets everything about a folder: a new destination, a disconnect, a restore. */
    fun reset(folderId: String, nowIso: String) = synchronized(lock) {
        Atomic.write(file, (SyncState(folderId, updatedAt = nowIso).toJson().toString(2) + "\n").toByteArray())
        baseDir.deleteRecursively()
    }

    private fun basePath(hash: String): File? = if (hash.length < 4) null else File(File(baseDir, hash.substring(0, 2)), hash)

    /** Remembers agreed content, so a later conflict can be merged three-way. A cache: failures are silent. */
    fun putBase(hash: String, data: ByteArray) {
        if (data.size > MAX_BASE_BYTES || hash.isEmpty()) return
        val p = basePath(hash) ?: return
        if (p.exists()) return
        runCatching { Atomic.write(p, data) }
    }

    fun base(hash: String): ByteArray? = basePath(hash)?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }

    fun pruneBase(keep: Set<String>) {
        for (shard in baseDir.listFiles().orEmpty()) {
            if (!shard.isDirectory) continue
            var remaining = 0
            for (e in shard.listFiles().orEmpty()) {
                if (e.name in keep) remaining++ else e.delete()
            }
            if (remaining == 0) shard.delete()
        }
    }

    companion object {
        /** A merge is a line-level operation on text; bigger files can only be kept or replaced. */
        const val MAX_BASE_BYTES = 1 shl 20
    }
}
