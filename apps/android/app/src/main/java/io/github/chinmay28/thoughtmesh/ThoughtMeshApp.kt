package io.github.chinmay28.thoughtmesh

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class ThoughtMeshApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        // The server's channel is gone with the server; drop it from old installs.
        nm.deleteNotificationChannel("server")
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DOWNLOADS, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW),
        )
        Modes.publishShortcut(this)
    }

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"
    }
}
