package io.github.chinmay28.thoughtmesh.core

import java.io.File

/** Where the notes are. */
enum class AppMode {
    /** Connect to a server: Thought Mesh runs on another machine and the app shows its web client. */
    REMOTE,

    /** Run on this phone: the native app, with the vault in this app's own storage. */
    ON_PHONE,
}

/**
 * Everything the person chose. Both modes' state is kept side by side — the
 * server address survives a spell on the phone, the phone's vault survives a
 * spell on a server — so switching is instant and loses nothing.
 */
data class AppConfig(
    /** Null until the first screen has been answered. */
    val mode: AppMode? = null,

    /** REMOTE: the server, as typed; [Origin.parse] reads it. Kept while on the phone. */
    val serverAddress: String = "",
) {
    val configured: Boolean get() = mode != null

    /** The server the web view opens, or why there is none. */
    fun origin(): Result<Origin> = when (mode) {
        null -> Result.failure(IllegalStateException("Choose where your notes are first."))
        AppMode.REMOTE -> Origin.parse(serverAddress)
        AppMode.ON_PHONE -> Result.failure(IllegalStateException("On this phone, the notes are the app's own: there is no server to open."))
    }

    /** The remembered server, whatever the mode; null when none is set or it does not parse. */
    fun rememberedServer(): Origin? = Origin.parse(serverAddress).getOrNull()
}

/** What switching to the other mode does. */
sealed interface ModeChange {
    /** Nothing stands in the way: save [next] and open it. */
    data class Apply(val next: AppConfig) : ModeChange

    /**
     * To a server with no address yet: ask for one (the address and discovery
     * screen). The mode is NOT saved meanwhile — Back leaves the app on the
     * phone exactly as it was; only an address that parses switches.
     */
    data object NeedsAddress : ModeChange
}

/**
 * The mode switch — one decision, used by the switch in the native app's top
 * bar, the strip above the web view, the launcher shortcut and Settings, so
 * they can never disagree.
 */
object ModeSwitch {
    /** The mode a one-tap switch goes to from [current]. */
    fun other(current: AppMode?): AppMode = if (current == AppMode.REMOTE) AppMode.ON_PHONE else AppMode.REMOTE

    fun check(target: AppMode, config: AppConfig): ModeChange = when (target) {
        AppMode.ON_PHONE -> ModeChange.Apply(config.copy(mode = AppMode.ON_PHONE))
        AppMode.REMOTE ->
            if (config.rememberedServer() != null) ModeChange.Apply(config.copy(mode = AppMode.REMOTE)) else ModeChange.NeedsAddress
    }

    /** The address screen's answer: the server it names, switched to, or why not. */
    fun withAddress(config: AppConfig, typed: String): Result<AppConfig> =
        Origin.parse(typed).map { config.copy(mode = AppMode.REMOTE, serverAddress = it.toString()) }

    /** What the current mode is called wherever it is shown: "On this phone", or the server. */
    fun currentLabel(config: AppConfig): String = when (config.mode) {
        AppMode.ON_PHONE -> ON_PHONE_LABEL
        AppMode.REMOTE -> config.rememberedServer()?.let(::display) ?: "No server set"
        null -> "Not set up"
    }

    /** The switch's own label: where a tap takes the app. */
    fun switchLabel(config: AppConfig): String = when (other(config.mode)) {
        AppMode.ON_PHONE -> "Use this phone"
        AppMode.REMOTE -> config.rememberedServer()?.let { "Use the server · ${display(it)}" } ?: "Use a server…"
    }

    /** The launcher shortcut's label (it has to be short). */
    fun shortcutLabel(config: AppConfig): String =
        if (other(config.mode) == AppMode.ON_PHONE) "Switch to phone" else "Switch to server"

    /** An origin as a person reads it: the host, and the port unless it is the scheme's. */
    fun display(o: Origin): String = o.toString().substringAfter("://")

    const val ON_PHONE_LABEL = "On this phone"
}

/**
 * Where the phone's own Thought Mesh keeps its data, under the app's private
 * files: the vault — an ordinary folder of markdown files and nothing else —
 * and BESIDE it, never in it, the Dropbox settings and tokens, the sync state,
 * the base-version cache and pre-sync backups.
 *
 * The same paths the full-stack server used, so a phone that ran the server
 * before keeps its notes and its Dropbox connection.
 */
class PhoneData(val dataDir: File) {
    val vault: File get() = File(dataDir, "vault")
    val cloudSettings: File get() = File(dataDir, "thoughtmesh-cloud.json")
}
