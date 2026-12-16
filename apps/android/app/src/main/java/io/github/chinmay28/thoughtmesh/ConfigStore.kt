package io.github.chinmay28.thoughtmesh

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import io.github.chinmay28.thoughtmesh.core.AppConfig
import io.github.chinmay28.thoughtmesh.core.AppMode
import io.github.chinmay28.thoughtmesh.core.FailoverEvent
import io.github.chinmay28.thoughtmesh.core.FailoverJournal
import io.github.chinmay28.thoughtmesh.core.MachineName
import io.github.chinmay28.thoughtmesh.core.Origin
import io.github.chinmay28.thoughtmesh.core.ServerList

/**
 * The settings, kept in the shared preferences the settings screen edits
 * directly — one store, so the screen and the rest of the app never disagree.
 *
 * The thin client's servers are one JSON value ([KEY_SERVERS], core/ServerList).
 * Before there was a list there was one address ([KEY_ADDRESS]); the first
 * load after the update reads it as the list's only entry and saves the list.
 * The address of the server in use is still written there too, so an older
 * build installed over this one opens the same server.
 */
class ConfigStore(context: Context) {
    private val app = context.applicationContext
    val prefs: SharedPreferences = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): AppConfig = AppConfig(
        mode = when (prefs.getString(KEY_MODE, null)) {
            MODE_REMOTE -> AppMode.REMOTE
            MODE_ON_PHONE -> AppMode.ON_PHONE
            else -> null
        },
        servers = servers(),
        localPort = prefs.getString(KEY_PORT, null)?.toIntOrNull() ?: Origin.DEFAULT_PORT,
        shareOnNetwork = prefs.getBoolean(KEY_SHARE, false),
        keepRunning = prefs.getBoolean(KEY_KEEP, false),
        deviceName = prefs.getString(KEY_NAME, "") ?: "",
    )

    fun save(c: AppConfig) {
        prefs.edit()
            .putString(KEY_MODE, c.mode?.let(::modeValue))
            .putString(KEY_SERVERS, c.servers.toJson())
            .putString(KEY_ADDRESS, c.serverAddress)
            .putString(KEY_PORT, c.localPort.toString())
            .putBoolean(KEY_SHARE, c.shareOnNetwork)
            .putBoolean(KEY_KEEP, c.keepRunning)
            .putString(KEY_NAME, c.deviceName)
            .apply()
    }

    private fun servers(): ServerList {
        val stored = prefs.getString(KEY_SERVERS, null)
        val list = ServerList.load(stored, prefs.getString(KEY_ADDRESS, "") ?: "")
        if (stored == null && !list.isEmpty()) {
            // The upgrade from one address, done once and silently.
            prefs.edit().putString(KEY_SERVERS, list.toJson()).apply()
        }
        return list
    }

    /** Only the servers changed: the list and which one is in use. */
    fun saveServers(list: ServerList) {
        prefs.edit()
            .putString(KEY_SERVERS, list.toJson())
            .putString(KEY_ADDRESS, list.current?.address.orEmpty())
            .apply()
    }

    /** The last failovers, newest first; a corrupt store reads as none. */
    fun journal(): FailoverJournal = FailoverJournal.parse(prefs.getString(KEY_JOURNAL, null))

    fun record(e: FailoverEvent) {
        synchronized(LOCK) { prefs.edit().putString(KEY_JOURNAL, journal().add(e).toJson()).apply() }
    }

    fun clearJournal() {
        prefs.edit().remove(KEY_JOURNAL).apply()
    }

    /** The name the server announces: the person's, else the phone's own. */
    fun deviceName(c: AppConfig = load()): String =
        c.deviceName.trim().ifEmpty { defaultDeviceName() }

    fun defaultDeviceName(): String = MachineName.of(
        runCatching { Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull(),
        Build.MANUFACTURER,
        Build.MODEL,
    )

    companion object {
        const val FILE = "thoughtmesh"
        const val KEY_MODE = "mode"
        /** The single address of builds before the list; kept as the server in use. */
        const val KEY_ADDRESS = "server_address"
        const val KEY_SERVERS = "servers"
        const val KEY_JOURNAL = "failover_journal"
        const val KEY_PORT = "local_port"
        const val KEY_SHARE = "share_on_network"
        const val KEY_KEEP = "keep_running"
        const val KEY_NAME = "device_name"
        const val MODE_REMOTE = "remote"
        const val MODE_ON_PHONE = "on_phone"

        private val LOCK = Any()

        fun modeValue(m: AppMode) = if (m == AppMode.REMOTE) MODE_REMOTE else MODE_ON_PHONE
    }
}
