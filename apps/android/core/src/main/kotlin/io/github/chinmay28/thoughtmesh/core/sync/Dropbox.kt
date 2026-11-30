package io.github.chinmay28.thoughtmesh.core.sync

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.OffsetDateTime
import java.time.ZonedDateTime

/** One HTTP exchange; the Dropbox client is written against this so tests can answer for Dropbox. */
fun interface Http {
    fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Response

    class Response(val status: Int, val body: ByteArray) {
        val text: String get() = String(body, Charsets.UTF_8)
    }
}

/** [Http] over HttpURLConnection. */
class UrlConnectionHttp(private val timeoutMs: Int = 60_000) : Http {
    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Http.Response {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            val stream = if (status >= 400) c.errorStream else c.inputStream
            return Http.Response(status, stream?.use { it.readBytes() } ?: ByteArray(0))
        } finally {
            c.disconnect()
        }
    }
}

/** An OAuth grant. A null [expiresAt] means the provider did not say. */
data class Token(val accessToken: String, val refreshToken: String, val expiresAt: ZonedDateTime?)

/** A folder in the account: [id] is the Dropbox path, stored as `folder_id`. */
data class RemoteFolder(val id: String, val name: String, val path: String)

/** One file in the synced folder: [rel] is its path inside it — the vault-relative path. */
data class RemoteFile(val rel: String, val hash: String, val rev: String, val size: Long, val modifiedMs: Long = 0)

/** A conditional upload refused because the remote moved on: a conflict, not a failure. */
class RevisionConflictException : Exception("the file in the cloud changed while syncing")

/** A setup gap the person can close. */
class ConfigException(message: String) : Exception(message)

/** A failure that came from Dropbox rather than from us. */
class ProviderException(val provider: String, cause: Throwable) : Exception("$provider: ${cause.message}", cause)

/** The cloud as sync needs it — the server's `cloud.Provider`, less the redirect flow. */
interface Provider {
    val id: String
    val name: String
    val configured: Boolean
    fun withCredentials(c: Credentials): Provider

    /** Paste mode: no redirect URI, Dropbox shows a code to copy back. */
    fun authorizeUrl(codeChallenge: String): String
    fun exchange(code: String, verifier: String): Pair<Token, String>
    fun refresh(refreshToken: String): Token
    fun listFolders(accessToken: String, folderId: String): List<RemoteFolder>
    fun listTree(accessToken: String, folderId: String): List<RemoteFile>
    fun uploadFile(accessToken: String, folderId: String, rel: String, data: ByteArray, rev: String): RemoteFile
    fun downloadFile(accessToken: String, folderId: String, rel: String): ByteArray
    fun deleteFile(accessToken: String, folderId: String, rel: String)
}

/**
 * Dropbox, ported from server/internal/cloud/dropbox.go: PKCE with an offline
 * grant (a refresh token, so a schedule keeps working), the paste-a-code flow
 * (no redirect URI — and a code issued without one is redeemed without one),
 * recursive listing with paging, and uploads made conditional on the revision
 * last seen, so an edit made in Dropbox mid-sync becomes a conflict.
 */
class Dropbox(
    private val creds: Credentials,
    private val http: Http,
    private val now: () -> ZonedDateTime,
    val authBase: String = "https://www.dropbox.com",
    val apiBase: String = "https://api.dropboxapi.com",
    val contentBase: String = "https://content.dropboxapi.com",
) : Provider {
    override val id = ID
    override val name = "Dropbox"
    override val configured get() = creds.set

    override fun withCredentials(c: Credentials): Provider = Dropbox(c, http, now, authBase, apiBase, contentBase)

    override fun authorizeUrl(codeChallenge: String): String = authBase + "/oauth2/authorize?" + form(
        "client_id" to creds.clientId,
        "response_type" to "code",
        "token_access_type" to "offline",
        "scope" to SCOPES,
        "code_challenge" to codeChallenge,
        "code_challenge_method" to "S256",
    )

    override fun exchange(code: String, verifier: String): Pair<Token, String> {
        if (!configured) throw ConfigException("Dropbox is not set up: enter your Dropbox app's key first.")
        val pairs = mutableListOf(
            "code" to code, "grant_type" to "authorization_code",
            "client_id" to creds.clientId, "code_verifier" to verifier,
        )
        if (creds.clientSecret.isNotEmpty()) pairs += "client_secret" to creds.clientSecret
        val token = tokenFrom(postForm(pairs, "Dropbox token exchange"), "")
        val label = runCatching { account(token.accessToken) }.getOrDefault("Dropbox")
        return token to label
    }

    override fun refresh(refreshToken: String): Token {
        if (!configured) throw ConfigException("Dropbox is not set up.")
        val pairs = mutableListOf("grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to creds.clientId)
        if (creds.clientSecret.isNotEmpty()) pairs += "client_secret" to creds.clientSecret
        return tokenFrom(postForm(pairs, "Dropbox token refresh"), refreshToken)
    }

    private fun tokenFrom(o: JSONObject, previousRefresh: String): Token {
        val access = o.optString("access_token")
        if (access.isEmpty()) throw IllegalStateException("Dropbox returned no access token")
        val refresh = o.optString("refresh_token").ifEmpty { previousRefresh }
        val expiresIn = o.optLong("expires_in")
        return Token(access, refresh, if (expiresIn > 0) now().plusSeconds(expiresIn) else null)
    }

    private fun account(token: String): String {
        val o = rpc(token, "/2/users/get_current_account", "null", "Dropbox account lookup")
        return o.optString("email").ifEmpty { o.optJSONObject("name")?.optString("display_name").orEmpty() }.ifEmpty { "Dropbox" }
    }

    private fun entries(token: String, folderId: String, recursive: Boolean): List<JSONObject> {
        var endpoint = "/2/files/list_folder"
        var payload = JSONObject().put("path", normalize(folderId)).put("recursive", recursive).put("limit", 1000).toString()
        val out = ArrayList<JSONObject>()
        repeat(MAX_LIST_PAGES) {
            val o = rpc(token, endpoint, payload, "Dropbox folder listing")
            val arr = o.optJSONArray("entries")
            if (arr != null) for (i in 0 until arr.length()) out += arr.getJSONObject(i)
            val cursor = o.optString("cursor")
            if (!o.optBoolean("has_more") || cursor.isEmpty()) return out
            endpoint = "/2/files/list_folder/continue"
            payload = JSONObject().put("cursor", cursor).toString()
        }
        return out
    }

    private fun JSONObject.path(): String = optString("path_display").ifEmpty { optString("path_lower") }

    override fun listFolders(accessToken: String, folderId: String): List<RemoteFolder> =
        entries(accessToken, folderId, false).filter { it.optString(".tag") == "folder" }
            .map { RemoteFolder(it.path(), it.optString("name"), it.path()) }

    override fun listTree(accessToken: String, folderId: String): List<RemoteFile> {
        val prefix = normalize(folderId)
        return entries(accessToken, folderId, true).mapNotNull { e ->
            if (e.optString(".tag") != "file") return@mapNotNull null
            val rel = relative(prefix, e.path())
            if (rel.isEmpty() || rel.split('/').any { it.startsWith(".") }) return@mapNotNull null
            RemoteFile(rel, e.optString("content_hash"), e.optString("rev"), e.optLong("size"), modified(e))
        }
    }

    override fun uploadFile(accessToken: String, folderId: String, rel: String, data: ByteArray, rev: String): RemoteFile {
        val mode: Any = if (rev.isEmpty()) "overwrite" else JSONObject().put(".tag", "update").put("update", rev)
        val arg = JSONObject().put("path", join(folderId, rel)).put("mode", mode).put("autorename", false).put("mute", true)
        val res = http.send(
            "POST", "$contentBase/2/files/upload",
            mapOf("Authorization" to "Bearer $accessToken", "Content-Type" to "application/octet-stream", "Dropbox-API-Arg" to ascii(arg.toString())),
            data,
        )
        if (res.status !in 200..299) {
            val msg = failure("Dropbox upload", res)
            if (msg.contains("conflict") && msg.contains("path")) throw RevisionConflictException()
            throw IllegalStateException(msg)
        }
        val e = JSONObject(res.text)
        var hash = e.optString("content_hash")
        var size = e.optLong("size")
        if (hash.isEmpty()) {
            hash = ContentHash.of(data)
            size = data.size.toLong()
        }
        return RemoteFile(rel, hash, e.optString("rev"), size, modified(e))
    }

    override fun downloadFile(accessToken: String, folderId: String, rel: String): ByteArray {
        val arg = JSONObject().put("path", join(folderId, rel))
        val res = http.send(
            "POST", "$contentBase/2/files/download",
            mapOf("Authorization" to "Bearer $accessToken", "Dropbox-API-Arg" to ascii(arg.toString())),
            null,
        )
        if (res.status !in 200..299) throw IllegalStateException(failure("Dropbox download", res))
        return res.body
    }

    override fun deleteFile(accessToken: String, folderId: String, rel: String) {
        try {
            rpc(accessToken, "/2/files/delete_v2", JSONObject().put("path", join(folderId, rel)).toString(), "Dropbox delete")
        } catch (e: IllegalStateException) {
            if (e.message.orEmpty().contains("not_found")) return // it is absent, as wanted
            throw e
        }
    }

    private fun rpc(token: String, endpoint: String, json: String, what: String): JSONObject {
        val res = http.send(
            "POST", apiBase + endpoint,
            mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json"),
            json.toByteArray(),
        )
        if (res.status !in 200..299) throw IllegalStateException(failure(what, res))
        return if (res.body.isEmpty()) JSONObject() else JSONObject(res.text)
    }

    private fun postForm(pairs: List<Pair<String, String>>, what: String): JSONObject {
        val res = http.send(
            "POST", "$apiBase/oauth2/token",
            mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            form(*pairs.toTypedArray()).toByteArray(),
        )
        if (res.status !in 200..299) throw IllegalStateException(failure(what, res))
        return JSONObject(res.text)
    }

    private fun modified(e: JSONObject): Long =
        runCatching { OffsetDateTime.parse(e.optString("server_modified")).toInstant().toEpochMilli() }.getOrDefault(0L)

    companion object {
        const val ID = "dropbox"
        const val SCOPES = "account_info.read files.metadata.read files.content.read files.content.write"
        const val SETUP_URL = "https://www.dropbox.com/developers/apps"
        private const val MAX_LIST_PAGES = 2000

        fun normalize(folderId: String): String = folderId.trim().trim('/').let { if (it.isEmpty()) "" else "/$it" }

        fun join(folderId: String, rel: String): String = normalize(folderId) + "/" + rel.trim('/')

        /** Case-insensitively inside [prefix], as Dropbox is; "" when not. */
        fun relative(prefix: String, full: String): String {
            if (prefix.isEmpty()) return full.removePrefix("/")
            if (!full.lowercase().startsWith(prefix.lowercase() + "/")) return ""
            return full.substring(prefix.length + 1)
        }

        private fun form(vararg pairs: Pair<String, String>) =
            pairs.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }

        /** Dropbox-API-Arg is a header: anything past ASCII goes as a \u escape, as Dropbox documents. */
        fun ascii(json: String): String = buildString {
            for (c in json) if (c.code < 0x7f) append(c) else append("\\u%04x".format(c.code))
        }

        private fun failure(what: String, res: Http.Response): String {
            val msg = res.text.take(2048).trim().ifEmpty { "HTTP ${res.status}" }
            return "$what failed (${res.status}): $msg"
        }
    }
}
