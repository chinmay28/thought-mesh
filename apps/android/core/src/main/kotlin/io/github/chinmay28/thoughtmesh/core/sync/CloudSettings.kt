package io.github.chinmay28.thoughtmesh.core.sync

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Dropbox sync's settings, in the server's own file format
 * (server/internal/cloud/store.go): `{"settings": {…}, "credentials":
 * {"dropbox": {"client_id": …}}}`, snake_case, explicit nulls, written 0600
 * and atomically. The same format on purpose — a phone that ran the server
 * before keeps its connection, folder and schedule.
 *
 * It lives OUTSIDE the vault, beside it, as on the server: it holds OAuth
 * tokens, and the vault is exactly what gets zipped, copied and synced.
 */
data class CloudSettings(
    val provider: String? = null,
    val accountLabel: String? = null,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val tokenExpiresAt: String? = null,
    val folderId: String? = null,
    val folderPath: String? = null,
    val frequency: String = FREQ_OFF,
    val nextRunAt: String? = null,
    val lastRunAt: String? = null,
    val lastStatus: String? = null,
    val lastError: String? = null,
    val lastResult: RunSummary? = null,
    val updatedAt: String? = null,
) {
    val connected: Boolean get() = !provider.isNullOrEmpty() && !accessToken.isNullOrEmpty()
    val scheduled: Boolean get() = connected && frequency != FREQ_OFF && folderId != null

    /** Whether a scheduled run is owed at [now]; no next_run_at means now. */
    fun due(now: ZonedDateTime): Boolean {
        if (!scheduled) return false
        val at = nextRunAt?.let(Iso::parse) ?: return true
        return !at.isAfter(now)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("provider", provider.orNull())
        .put("account_label", accountLabel.orNull())
        .put("access_token", accessToken.orNull())
        .put("refresh_token", refreshToken.orNull())
        .put("token_expires_at", tokenExpiresAt.orNull())
        .put("folder_id", folderId.orNull())
        .put("folder_path", folderPath.orNull())
        .put("frequency", frequency)
        .put("next_run_at", nextRunAt.orNull())
        .put("last_run_at", lastRunAt.orNull())
        .put("last_status", lastStatus.orNull())
        .put("last_error", lastError.orNull())
        .put("last_result", lastResult?.toJson() ?: JSONObject.NULL)
        .put("updated_at", updatedAt.orNull())

    companion object {
        const val FREQ_OFF = "off"
        const val FREQ_HOURLY = "hourly"
        const val FREQ_DAILY = "daily"
        const val FREQ_WEEKLY = "weekly"
        const val FREQ_MONTHLY = "monthly"
        val FREQUENCIES = listOf(FREQ_OFF, FREQ_HOURLY, FREQ_DAILY, FREQ_WEEKLY, FREQ_MONTHLY)

        const val STATUS_OK = "ok"
        const val STATUS_ERROR = "error"

        fun fromJson(o: JSONObject?): CloudSettings {
            if (o == null) return CloudSettings()
            return CloudSettings(
                provider = o.str("provider"),
                accountLabel = o.str("account_label"),
                accessToken = o.str("access_token"),
                refreshToken = o.str("refresh_token"),
                tokenExpiresAt = o.str("token_expires_at"),
                folderId = o.str("folder_id"),
                folderPath = o.str("folder_path"),
                frequency = o.str("frequency")?.takeIf { it.isNotEmpty() } ?: FREQ_OFF,
                nextRunAt = o.str("next_run_at"),
                lastRunAt = o.str("last_run_at"),
                lastStatus = o.str("last_status"),
                lastError = o.str("last_error"),
                lastResult = o.optJSONObject("last_result")?.let(RunSummary::fromJson),
                updatedAt = o.str("updated_at"),
            )
        }

        /** When a run on [frequency] after one at [from] is due; null when off. Months calendar-wise. */
        fun nextRun(from: ZonedDateTime, frequency: String): ZonedDateTime? = when (frequency) {
            FREQ_HOURLY -> from.plusHours(1)
            FREQ_DAILY -> from.plusDays(1)
            FREQ_WEEKLY -> from.plusDays(7)
            FREQ_MONTHLY -> from.plusMonths(1)
            else -> null
        }
    }
}

/** What one run moved — the settings file's `last_result`. */
data class RunSummary(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val deletedLocal: Int = 0,
    val deletedRemote: Int = 0,
    val unchanged: Int = 0,
    val conflicts: Int = 0,
    val failed: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("uploaded", uploaded).put("downloaded", downloaded)
        .put("deleted_local", deletedLocal).put("deleted_remote", deletedRemote)
        .put("unchanged", unchanged).put("conflicts", conflicts).put("failed", failed)

    companion object {
        fun fromJson(o: JSONObject) = RunSummary(
            o.optInt("uploaded"), o.optInt("downloaded"), o.optInt("deleted_local"),
            o.optInt("deleted_remote"), o.optInt("unchanged"), o.optInt("conflicts"), o.optInt("failed"),
        )
    }
}

/** A Dropbox app the person registered: Thought Mesh ships no OAuth identity. */
data class Credentials(val clientId: String, val clientSecret: String = "") {
    val set: Boolean get() = clientId.isNotEmpty()
}

/** The settings file. Every change is a locked read-modify-write. */
class CloudStore(val file: File) {
    private val lock = Any()

    private fun load(): JSONObject {
        if (!file.isFile) return JSONObject()
        return try {
            JSONObject(file.readText())
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun save(o: JSONObject) = Atomic.write(file, (o.toString(2) + "\n").toByteArray())

    fun settings(): CloudSettings = synchronized(lock) { CloudSettings.fromJson(load().optJSONObject("settings")) }

    fun update(nowIso: String, fn: (CloudSettings) -> CloudSettings): CloudSettings = synchronized(lock) {
        val o = load()
        val next = fn(CloudSettings.fromJson(o.optJSONObject("settings"))).copy(updatedAt = nowIso)
        o.put("settings", next.toJson())
        save(o)
        next
    }

    fun credentials(provider: String): Credentials? = synchronized(lock) {
        val c = load().optJSONObject("credentials")?.optJSONObject(provider) ?: return null
        Credentials(c.optString("client_id"), c.optString("client_secret")).takeIf { it.set }
    }

    fun saveCredentials(provider: String, creds: Credentials, nowIso: String) = synchronized(lock) {
        val o = load()
        val all = o.optJSONObject("credentials") ?: JSONObject()
        val c = JSONObject().put("client_id", creds.clientId)
        if (creds.clientSecret.isNotEmpty()) c.put("client_secret", creds.clientSecret)
        all.put(provider, c.put("updated_at", nowIso))
        o.put("credentials", all)
        if (!o.has("settings")) o.put("settings", CloudSettings().toJson())
        save(o)
    }

    fun deleteCredentials(provider: String) = synchronized(lock) {
        val o = load()
        o.optJSONObject("credentials")?.remove(provider)
        save(o)
    }
}

/** ISO 8601 with milliseconds and the local offset — the server's `toISO`. */
object Iso {
    private val FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx")

    fun format(t: ZonedDateTime): String = t.format(FORMAT)

    fun parse(s: String): ZonedDateTime? = try {
        OffsetDateTime.parse(s).toZonedDateTime()
    } catch (_: Exception) {
        null
    }
}

/** Write-then-rename, 0600: what every bookkeeping file outside the vault is written with. */
object Atomic {
    fun write(file: File, data: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp~")
        tmp.writeBytes(data)
        tmp.setReadable(false, false); tmp.setReadable(true, true)
        tmp.setWritable(false, false); tmp.setWritable(true, true)
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw java.io.IOException("could not replace ${file.path}")
        }
    }
}

/**
 * Dropbox's content hash: SHA-256 of each 4 MiB block, concatenated, then
 * SHA-256 of that — the provider's own algorithm, so a listing says whether a
 * file changed without downloading it.
 */
object ContentHash {
    private const val BLOCK = 4 * 1024 * 1024

    fun of(data: ByteArray): String {
        val outer = MessageDigest.getInstance("SHA-256")
        var start = 0
        while (start < data.size) {
            val end = minOf(start + BLOCK, data.size)
            val inner = MessageDigest.getInstance("SHA-256")
            inner.update(data, start, end - start)
            outer.update(inner.digest())
            start = end
        }
        return outer.digest().joinToString("") { "%02x".format(it) }
    }
}

internal fun String?.orNull(): Any = this ?: JSONObject.NULL

internal fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key)
