package io.github.chinmay28.thoughtmesh

import android.os.Bundle
import android.text.format.DateFormat
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import io.github.chinmay28.thoughtmesh.core.FailoverEvent
import io.github.chinmay28.thoughtmesh.core.ServerRef
import java.util.Date

/**
 * Failover history: the last 20 times the app moved away from a server that
 * stopped answering (core/FailoverJournal), newest first, in the phone's own
 * date format and zone. Clear empties it.
 */
class FailoverHistoryActivity : AppCompatActivity() {
    private lateinit var store: ConfigStore

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_failover_history)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.failover_history)
        val appBar = findViewById<View>(R.id.app_bar)
        val scroll = findViewById<View>(R.id.scroll)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            appBar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        store = ConfigStore(this)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.failover_history, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != R.id.clear) return super.onOptionsItemSelected(item)
        store.clearJournal()
        render()
        return true
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun render() {
        val events = store.journal().events
        val list = findViewById<LinearLayout>(R.id.list)
        list.removeAllViews()
        findViewById<View>(R.id.empty).visibility = if (events.isEmpty()) View.VISIBLE else View.GONE
        val date = DateFormat.getMediumDateFormat(this)
        val time = DateFormat.getTimeFormat(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        for (e in events) {
            val at = Date(e.atMs)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, pad / 2)
            }
            row.addView(TextView(this).apply {
                text = getString(
                    R.string.failover_entry_head,
                    date.format(at) + " " + time.format(at),
                    getString(if (e.kind == FailoverEvent.Kind.FAILOVER) R.string.failover_kind_failover else R.string.failover_kind_none),
                )
                setTextColor(getColor(R.color.thoughtmesh_muted))
                textSize = 12f
            })
            row.addView(TextView(this).apply {
                text = e.to?.let { getString(R.string.failover_entry_moved, describe(e.from), describe(it)) }
                    ?: getString(R.string.failover_entry_none, describe(e.from))
                setTextColor(getColor(R.color.thoughtmesh_text))
                textSize = 15f
            })
            row.addView(TextView(this).apply {
                text = getString(R.string.failover_because, e.reason)
                setTextColor(getColor(R.color.thoughtmesh_muted))
                textSize = 13f
            })
            list.addView(row)
        }
    }

    /** "Attic (http://a.local:8881)", or just the address when it has no name. */
    private fun describe(r: ServerRef): String = if (r.name.isBlank()) r.address else "${r.name} (${r.address})"
}
