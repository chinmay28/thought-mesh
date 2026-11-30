package io.github.chinmay28.thoughtmesh

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.chinmay28.thoughtmesh.core.AppConfig
import io.github.chinmay28.thoughtmesh.core.AppMode
import io.github.chinmay28.thoughtmesh.core.ModeChange
import io.github.chinmay28.thoughtmesh.core.ModeSwitch
import io.github.chinmay28.thoughtmesh.phone.NativeActivity

/**
 * Switching between "Connect to a server" and "Run on this phone": the one
 * place the app acts on [ModeSwitch]'s decision, wherever the switch was
 * pressed — the native top bar, the strip above the web view, Settings or the
 * launcher shortcut. A switch only flips which mode opens; the phone's vault
 * and the server address are each left exactly as they were.
 */
object Modes {
    /** Opens whichever mode [config] names (the first screen when it names none). */
    fun open(from: Activity, config: AppConfig, path: String? = null) {
        val target = when (config.mode) {
            AppMode.ON_PHONE -> NativeActivity::class.java
            AppMode.REMOTE -> MainActivity::class.java
            null -> SetupActivity::class.java
        }
        val intent = Intent(from, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (path != null) intent.putExtra(MainActivity.EXTRA_PATH, path)
        from.startActivity(intent)
    }

    /** The one-tap switch: to the other mode, or to the address screen when no server is known yet. */
    fun toggle(from: Activity) = switchTo(from, ModeSwitch.other(ConfigStore(from).load().mode))

    fun switchTo(from: Activity, target: AppMode) {
        val store = ConfigStore(from)
        when (val change = ModeSwitch.check(target, store.load())) {
            is ModeChange.Apply -> {
                store.save(change.next)
                publishShortcut(from)
                open(from, change.next)
                from.finish()
            }
            // Nothing is saved: Back from the address screen is the phone, unchanged.
            ModeChange.NeedsAddress -> from.startActivity(
                Intent(from, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_PICK_SERVER, true),
            )
        }
    }

    /**
     * The launcher shortcut that switches mode, labelled with where it goes.
     * A dynamic shortcut, re-published on every switch, since its label moves.
     */
    fun publishShortcut(context: Context) {
        val config = ConfigStore(context).load()
        if (!config.configured) {
            ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(SHORTCUT_SWITCH))
            return
        }
        val label = ModeSwitch.shortcutLabel(config)
        val shortcut = ShortcutInfoCompat.Builder(context, SHORTCUT_SWITCH)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(Intent(context, SwitchModeActivity::class.java).setAction(Intent.ACTION_VIEW))
            .build()
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, shortcut) }
    }

    private const val SHORTCUT_SWITCH = "switch_mode"
}

/** The launcher's "Switch to server / Switch to phone": flips, opens, and is gone. */
class SwitchModeActivity : Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ConfigStore(this).load().configured) {
            Modes.open(this, AppConfig())
            finish()
            return
        }
        val config = ConfigStore(this).load()
        if (ModeSwitch.check(ModeSwitch.other(config.mode), config) == ModeChange.NeedsAddress) {
            // No server known yet: the address screen, over the phone's own
            // app, so Back lands there unchanged.
            startActivities(
                arrayOf(
                    Intent(this, NativeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                    Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_PICK_SERVER, true),
                ),
            )
        } else {
            Modes.toggle(this)
        }
        finish()
    }
}
