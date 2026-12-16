package io.github.chinmay28.thoughtmesh

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import io.github.chinmay28.thoughtmesh.core.AppLinks
import io.github.chinmay28.thoughtmesh.core.AppConfig
import io.github.chinmay28.thoughtmesh.core.AppMode
import io.github.chinmay28.thoughtmesh.core.Capture
import io.github.chinmay28.thoughtmesh.core.FailoverEvent
import io.github.chinmay28.thoughtmesh.core.Health
import io.github.chinmay28.thoughtmesh.core.NotesHttp
import io.github.chinmay28.thoughtmesh.core.Origin
import io.github.chinmay28.thoughtmesh.core.ServerProbe
import io.github.chinmay28.thoughtmesh.core.ServerRef
import io.github.chinmay28.thoughtmesh.core.ServerState
import io.github.chinmay28.thoughtmesh.core.SharedText
import io.github.chinmay28.thoughtmesh.core.WriteTarget
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * "Thought Mesh" in the share sheet: text or a link shared from another app
 * becomes a new note, or a new paragraph in today's journal note.
 *
 * The question is asked natively, over whatever app it came from, and the
 * note is written through the server's own API ([Capture]) — the server
 * still names, files and links it — then opened in the app. On the phone's
 * own server, the server is started first if it is not running.
 *
 * Connected to servers, it goes to the one in use, and when that one does
 * not answer, to the next in the list that does (core/WriteTarget) — which
 * then becomes the one in use, as a failover, announced and journalled. A
 * note no server took is reported as not saved; it is never dropped quietly.
 */
class ShareActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // the dialog comes back by itself
        val body = if (intent?.action == Intent.ACTION_SEND) {
            SharedText.body(intent.getStringExtra(Intent.EXTRA_SUBJECT), intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
        } else {
            null
        }
        if (body == null) return done(getString(R.string.capture_empty))
        val config = ConfigStore(this).load()
        val origin = config.origin().getOrNull() ?: return done(getString(R.string.capture_not_set_up))

        AlertDialog.Builder(this)
            .setTitle(R.string.capture_title)
            .setMessage(if (body.length > PREVIEW) body.take(PREVIEW) + "…" else body)
            .setPositiveButton(R.string.capture_new) { _, _ -> save(origin, config, body, today = false) }
            .setNeutralButton(R.string.capture_today) { _, _ -> save(origin, config, body, today = true) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun save(origin: Origin, config: AppConfig, body: String, today: Boolean) {
        Toast.makeText(this, R.string.capture_saving, Toast.LENGTH_SHORT).show()
        val onPhone = config.mode == AppMode.ON_PHONE
        if (onPhone && LocalServer.state !is ServerState.Running) LocalServer.start(this)
        thread(name = "thoughtmesh-capture") {
            fun write(o: Origin): String {
                val capture = Capture(HttpNotes(o))
                return if (today) capture.appendToToday(body) else capture.newNote(body)
            }
            var moved: String? = null
            val result = runCatching {
                if (onPhone) {
                    Health.await(timeoutMs = 60_000) { LocalServer.probe(origin) }
                        ?: error(getString(R.string.server_failed))
                    write(origin)
                } else {
                    val landed = WriteTarget.run(config.servers, { ServerProbe.check(it) }, ::write).getOrElse { e ->
                        if (e is WriteTarget.NoneReachable) error(noneTookIt(config, e)) else throw e
                    }
                    moved = failedOver(config, landed)
                    landed.value
                }
            }
            runOnUiThread {
                result.fold(
                    onSuccess = { path ->
                        Toast.makeText(this, if (today) R.string.capture_saved_today else R.string.capture_saved_new, Toast.LENGTH_SHORT).show()
                        moved?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                        startActivity(
                            Intent(this, MainActivity::class.java)
                                .putExtra(MainActivity.EXTRA_PATH, AppLinks.note(path))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        )
                        finish()
                    },
                    onFailure = { done(getString(R.string.capture_failed, it.message ?: it.javaClass.simpleName)) },
                )
            }
        }
    }

    /**
     * When the note landed on another server than the one in use, that one
     * is in use from now on — the note opens there — and it is a failover
     * like any other: journalled and announced. The notice's words, or null.
     */
    private fun failedOver(config: AppConfig, landed: WriteTarget.Landed<String>): String? {
        val list = config.servers
        if (landed.index == list.active) return null
        val from = list.current ?: return null
        val reason = landed.skipped.firstOrNull { it.first == list.active }?.second ?: getString(R.string.failover_no_answer)
        val event = FailoverEvent(
            System.currentTimeMillis(), FailoverEvent.Kind.FAILOVER,
            ServerRef.of(from), ServerRef.of(list.entries[landed.index]), reason,
        )
        val store = ConfigStore(this)
        store.saveServers(store.load().servers.let { now -> now.indexOf(list.entries[landed.index].origin!!)?.let(now::use) ?: now })
        FailoverNotices.announce(this, event)
        return FailoverNotices.text(this, event)
    }

    private fun noneTookIt(config: AppConfig, e: WriteTarget.NoneReachable): String =
        getString(R.string.capture_none_reachable) + " " +
            e.skipped.joinToString("; ") { (i, why) -> config.servers.entries[i].label + ": " + why }

    private fun done(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }

    /** [NotesHttp] over HttpURLConnection, to [origin] only. */
    private class HttpNotes(private val origin: Origin) : NotesHttp {
        override fun call(method: String, path: String, body: String?): NotesHttp.Reply {
            val conn = URL(origin.url(path)).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = 10_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Accept", "application/json")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val status = conn.responseCode
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                return NotesHttp.Reply(status, text)
            } finally {
                conn.disconnect()
            }
        }
    }

    private companion object {
        /** How much of the shared text the question shows. */
        const val PREVIEW = 400
    }
}
