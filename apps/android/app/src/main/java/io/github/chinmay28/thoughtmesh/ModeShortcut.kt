package io.github.chinmay28.thoughtmesh

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.chinmay28.thoughtmesh.core.AppConfig
import io.github.chinmay28.thoughtmesh.core.AppMode
import io.github.chinmay28.thoughtmesh.core.OneTapSwitch
import io.github.chinmay28.thoughtmesh.core.Place

/**
 * The words for the one-tap switch — at the top of Settings, and on the
 * launcher shortcut that carries it: "Switch to this phone" or "Switch to
 * <server>", beside the static Today, New note and Settings — and the intent
 * both send. What a tap does is core/OneTapSwitch's decision, made by
 * MainActivity when the intent arrives.
 */
object ModeShortcut {
    private const val ID = "switch_mode"

    /** Which Thought Mesh the app is showing: "On this phone" or the server's name. */
    fun currentLabel(context: Context, config: AppConfig): String = when (val p = OneTapSwitch.current(config)) {
        Place.Phone -> context.getString(R.string.where_on_phone)
        is Place.Server -> p.host ?: context.getString(R.string.where_no_server)
        null -> ""
    }

    /** Asks MainActivity to switch to [target]; it decides with core/OneTapSwitch. */
    fun switchIntent(context: Context, target: AppMode): Intent = Intent(MainActivity.ACTION_SWITCH)
        .setClassName(context, MainActivity::class.java.name)
        .putExtra(MainActivity.EXTRA_MODE, ConfigStore.modeValue(target))

    /** "Switch to …" for [to]. */
    fun switchLabel(context: Context, to: Place): String = when (to) {
        Place.Phone -> context.getString(R.string.switch_to_phone)
        is Place.Server -> to.host?.let { context.getString(R.string.switch_to_server, it) }
            ?: context.getString(R.string.switch_to_a_server)
    }

    /** Points the shortcut at the mode a switch from [config] would go to, or removes it. */
    fun update(context: Context, config: AppConfig) {
        val to = OneTapSwitch.target(config, LocalServer.available(context))
        val mode = config.mode
        runCatching {
            if (to == null || mode == null) {
                ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(ID))
                return
            }
            val target = OneTapSwitch.other(mode)
            val intent = switchIntent(context, target)
            val info = ShortcutInfoCompat.Builder(context, ID)
                .setShortLabel(
                    context.getString(if (target == AppMode.ON_PHONE) R.string.shortcut_switch_phone else R.string.shortcut_switch_server),
                )
                .setLongLabel(switchLabel(context, to))
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(intent)
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(context, info)
        }
    }
}
