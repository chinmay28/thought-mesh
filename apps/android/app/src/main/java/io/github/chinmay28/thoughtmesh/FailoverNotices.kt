package io.github.chinmay28.thoughtmesh

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.chinmay28.thoughtmesh.core.FailoverEvent

/**
 * Telling the person the app moved by itself: the event goes into the
 * journal (Failover history) and out as a notification on the "Server
 * failover" channel. The in-app notice is the screen's own (MainActivity's
 * snackbar, ShareActivity's toast); its words are [text].
 */
object FailoverNotices {
    private const val NOTIFICATION_ID = 50

    /** "Couldn't reach A — switched to B", or "— no other server answered". */
    fun text(context: Context, e: FailoverEvent): String = when (val to = e.to) {
        null -> context.getString(R.string.failover_none_notice, e.from.label)
        else -> context.getString(R.string.failover_notice, e.from.label, to.label)
    }

    /** Journals [e] and posts its notification (silently skipped without the permission). */
    fun announce(context: Context, e: FailoverEvent) {
        val app = context.applicationContext
        ConfigStore(app).record(e)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val open = PendingIntent.getActivity(
            app, 2, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val text = text(app, e)
        val n = NotificationCompat.Builder(app, ThoughtMeshApp.CHANNEL_FAILOVER)
            .setSmallIcon(R.drawable.ic_stat_thoughtmesh)
            .setContentTitle(app.getString(R.string.failover_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text + "\n" + app.getString(R.string.failover_because, e.reason)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setWhen(e.atMs)
            .setShowWhen(true)
            .build()
        runCatching { NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, n) }
    }
}
