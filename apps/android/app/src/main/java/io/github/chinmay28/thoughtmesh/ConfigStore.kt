package io.github.chinmay28.thoughtmesh

import android.content.Context
import android.content.SharedPreferences
import io.github.chinmay28.thoughtmesh.core.AppConfig
import io.github.chinmay28.thoughtmesh.core.AppMode

/**
 * The settings, kept in the shared preferences the settings screen edits
 * directly — one store, so the screen and the rest of the app never disagree.
 * Both modes' state sits side by side: the server address is kept while the
 * app runs on the phone, so a switch back is one tap.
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
        serverAddress = prefs.getString(KEY_ADDRESS, "") ?: "",
    )

    fun save(c: AppConfig) {
        prefs.edit()
            .putString(KEY_MODE, c.mode?.let(::modeValue))
            .putString(KEY_ADDRESS, c.serverAddress)
            .apply()
    }

    companion object {
        const val FILE = "thoughtmesh"
        const val KEY_MODE = "mode"
        const val KEY_ADDRESS = "server_address"
        const val MODE_REMOTE = "remote"

        /** The stored value predates the native mode (it meant the server on the phone, in the same storage). */
        const val MODE_ON_PHONE = "on_phone"

        fun modeValue(m: AppMode) = if (m == AppMode.REMOTE) MODE_REMOTE else MODE_ON_PHONE
    }
}
