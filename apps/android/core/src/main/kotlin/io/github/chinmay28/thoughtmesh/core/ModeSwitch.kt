package io.github.chinmay28.thoughtmesh.core

/** What happens when the person flips the app between its two modes. */
sealed interface ModeChange {
    /** Nothing stands in the way: save the new mode. */
    data object Apply : ModeChange

    /** Thought Mesh cannot run here: this build or this processor has no server. */
    data object Unavailable : ModeChange

    /**
     * Thin client with no server in its list yet. The mode is still
     * saved — the other mode's settings are kept either way — but the
     * address has to be asked for before the app can open anything.
     */
    data object NeedsAddress : ModeChange
}

/**
 * Whether the app can go to a mode from where it is, kept here so it is the
 * same wherever a switch is offered and can be tested without Android;
 * [OneTapSwitch] is built on it.
 */
object ModeSwitch {
    fun check(target: AppMode, config: AppConfig, canRunHere: Boolean): ModeChange = when (target) {
        AppMode.ON_PHONE -> if (canRunHere) ModeChange.Apply else ModeChange.Unavailable
        AppMode.REMOTE -> if (config.servers.activeOrigin().isSuccess) ModeChange.Apply else ModeChange.NeedsAddress
    }
}

/** What one tap on "Switch to …" (at the top of Settings, or the launcher shortcut) does. */
sealed interface SwitchAction {
    /** Save [to] as the mode and reopen the app in it. Each mode keeps its own settings. */
    data class Switch(val to: AppMode) : SwitchAction

    /**
     * Going to a server with none remembered: open the address screen.
     * Nothing is saved until it succeeds, so Back leaves the app where it was.
     */
    data object AskAddress : SwitchAction

    /** Already in the mode asked for (a shortcut pinned before the last switch). */
    data object Stay : SwitchAction

    /** This build or this processor has no server for the phone. */
    data object Unavailable : SwitchAction

    /** The first-run screen has not been answered yet. */
    data object Setup : SwitchAction
}

/** Where the app points, as Settings and the shortcut name it. */
sealed interface Place {
    data object Phone : Place

    /**
     * The server in use from the remembered list, by its name or else its
     * host; null when the list is empty.
     */
    data class Server(val host: String?) : Place
}

/**
 * The one-tap switch: what it does from each state, and what the top of
 * Settings and the dynamic launcher shortcut say.
 */
object OneTapSwitch {
    /** The mode the other side of the switch is. */
    fun other(mode: AppMode): AppMode = if (mode == AppMode.ON_PHONE) AppMode.REMOTE else AppMode.ON_PHONE

    /** Switching to [target] from [config]. */
    fun to(target: AppMode, config: AppConfig, canRunHere: Boolean): SwitchAction = when {
        config.mode == null -> SwitchAction.Setup
        config.mode == target -> SwitchAction.Stay
        else -> when (ModeSwitch.check(target, config, canRunHere)) {
            ModeChange.Apply -> SwitchAction.Switch(target)
            ModeChange.Unavailable -> SwitchAction.Unavailable
            ModeChange.NeedsAddress -> SwitchAction.AskAddress
        }
    }

    /** The switch in Settings and the shortcut: whichever mode the app is not in. */
    fun toggle(config: AppConfig, canRunHere: Boolean): SwitchAction =
        config.mode?.let { to(other(it), config, canRunHere) } ?: SwitchAction.Setup

    /** What Settings says the app is showing; null before the first-run screen. */
    fun current(config: AppConfig): Place? = config.mode?.let { place(it, config) }

    /**
     * Where a switch would go, for the button and the shortcut's label; null
     * when there is nowhere to switch to (a thin client on a phone that
     * cannot run the server), so neither is offered.
     */
    fun target(config: AppConfig, canRunHere: Boolean): Place? {
        val mode = config.mode ?: return null
        val to = other(mode)
        return when (toggle(config, canRunHere)) {
            is SwitchAction.Switch, SwitchAction.AskAddress -> place(to, config)
            else -> null
        }
    }

    private fun place(mode: AppMode, config: AppConfig): Place = when (mode) {
        AppMode.ON_PHONE -> Place.Phone
        AppMode.REMOTE -> Place.Server(config.servers.current?.shortLabel)
    }
}
