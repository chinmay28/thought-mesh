package io.github.chinmay28.thoughtmesh

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import io.github.chinmay28.thoughtmesh.core.AppLinks
import io.github.chinmay28.thoughtmesh.core.AppMode
import io.github.chinmay28.thoughtmesh.core.Capture
import io.github.chinmay28.thoughtmesh.core.NotesHttp
import io.github.chinmay28.thoughtmesh.core.Origin
import io.github.chinmay28.thoughtmesh.core.SharedText
import io.github.chinmay28.thoughtmesh.phone.PhoneVault
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * "Thought Mesh" in the share sheet: text or a link shared from another app
 * becomes a new note, or a new paragraph in today's journal note.
 *
 * The question is asked natively, over whatever app it came from. Connected
 * to a server, the note is written through the server's own API ([Capture]),
 * so the server still names, files and links it; on the phone it is written
 * into the phone's vault by the same rules (core/mesh/Notes). Then it opens.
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
        if (!config.configured) return done(getString(R.string.capture_not_set_up))
        val origin = config.origin().getOrNull()
        if (config.mode == AppMode.REMOTE && origin == null) return done(getString(R.string.capture_not_set_up))

        AlertDialog.Builder(this)
            .setTitle(R.string.capture_title)
            .setMessage(if (body.length > PREVIEW) body.take(PREVIEW) + "…" else body)
            .setPositiveButton(R.string.capture_new) { _, _ -> save(origin, config.mode, body, today = false) }
            .setNeutralButton(R.string.capture_today) { _, _ -> save(origin, config.mode, body, today = true) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun save(origin: Origin?, mode: AppMode?, body: String, today: Boolean) {
        Toast.makeText(this, R.string.capture_saving, Toast.LENGTH_SHORT).show()
        thread(name = "thoughtmesh-capture") {
            val result = runCatching {
                if (mode == AppMode.ON_PHONE || origin == null) {
                    val phone = PhoneVault.get(this)
                    val notes = phone.notes
                    (if (today) notes.appendToToday(body) else notes.newFromBody(body)).path.also { phone.changed() }
                } else {
                    val capture = Capture(HttpNotes(origin))
                    if (today) capture.appendToToday(body) else capture.newNote(body)
                }
            }
            runOnUiThread {
                result.fold(
                    onSuccess = { path ->
                        Toast.makeText(this, if (today) R.string.capture_saved_today else R.string.capture_saved_new, Toast.LENGTH_SHORT).show()
                        // MainActivity hands over to the phone's app in that mode.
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
