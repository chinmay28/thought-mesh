package io.github.chinmay28.thoughtmesh

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.chinmay28.thoughtmesh.core.AppMode
import io.github.chinmay28.thoughtmesh.core.OneTapSwitch
import io.github.chinmay28.thoughtmesh.core.ServerList
import io.github.chinmay28.thoughtmesh.core.SwitchAction
import kotlin.concurrent.thread

/**
 * "Connect to a server": the servers the app can open, in the order failover
 * tries them. Add, edit, remove, move up or down, and pick one to use now —
 * every rule (duplicates, the last server) is core/ServerList's; this saves
 * what it answers. A pick here is the person's own and is not journalled.
 */
class ServersActivity : AppCompatActivity() {
    private lateinit var store: ConfigStore
    private lateinit var list: LinearLayout

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_servers)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.pref_servers)
        insets()

        store = ConfigStore(this)
        list = findViewById(R.id.list)
        findViewById<View>(R.id.add).setOnClickListener { edit(null) }
        findViewById<View>(R.id.find).setOnClickListener { discover() }
        findViewById<View>(R.id.history).setOnClickListener { startActivity(Intent(this, FailoverHistoryActivity::class.java)) }
        render()
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_ADD, false) && store.load().servers.isEmpty()) edit(null)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun insets() {
        val appBar = findViewById<View>(R.id.app_bar)
        val scroll = findViewById<View>(R.id.scroll)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            appBar.setPadding(bars.left, bars.top, bars.right, 0)
            scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun servers(): ServerList = store.load().servers

    private fun render() {
        val l = servers()
        list.removeAllViews()
        findViewById<View>(R.id.empty).visibility = if (l.isEmpty()) View.VISIBLE else View.GONE
        val pad = dp(16)
        l.entries.forEachIndexed { i, e ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, dp(10), pad, dp(10))
                val tv = TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                setBackgroundResource(tv.resourceId)
                isClickable = true
                isFocusable = true
                setOnClickListener { actions(i) }
            }
            row.addView(TextView(this).apply {
                text = getString(R.string.servers_row, i + 1, e.label)
                setTextColor(getColor(R.color.thoughtmesh_text))
                textSize = 16f
            })
            val detail = buildList {
                if (e.name.isNotBlank()) add(e.address)
                if (i == l.active) add(getString(R.string.servers_in_use))
            }
            if (detail.isNotEmpty()) {
                row.addView(TextView(this).apply {
                    text = detail.joinToString(" · ")
                    setTextColor(getColor(if (i == l.active) R.color.thoughtmesh_accent else R.color.thoughtmesh_muted))
                    textSize = 13f
                })
            }
            list.addView(row)
        }
    }

    /** What can be done to entry [i]: the choices that apply to where it is. */
    private fun actions(i: Int) {
        val l = servers()
        if (i !in l.entries.indices) return
        val choices = buildList<Pair<Int, () -> Unit>> {
            if (i != l.active) add(R.string.servers_use to { save(l.use(i)) })
            add(R.string.servers_edit to { edit(i) })
            if (i > 0) add(R.string.servers_up to { save(l.moveUp(i)) })
            if (i < l.size - 1) add(R.string.servers_down to { save(l.moveDown(i)) })
            add(R.string.servers_remove to { removeServer(i) })
        }
        AlertDialog.Builder(this)
            .setTitle(l.entries[i].label)
            .setItems(choices.map { getString(it.first) }.toTypedArray()) { _, which -> choices[which].second() }
            .show()
    }

    private fun save(next: ServerList) {
        val before = servers().size
        store.saveServers(next)
        render()
        // Two servers: failover is now possible, and it says so in a notification.
        if (before < 2 && next.size >= 2) askForNotifications()
    }

    private fun removeServer(i: Int) {
        val config = store.load()
        config.servers.remove(i, keepOne = config.mode == AppMode.REMOTE).fold(
            onSuccess = { save(it) },
            onFailure = { lastOne() },
        )
    }

    /**
     * The last server, while the app connects to one: it stays. The way out
     * is the one the app always had — the phone's own Thought Mesh — when
     * this phone can run it.
     */
    private fun lastOne() {
        val config = store.load()
        val toPhone = OneTapSwitch.to(AppMode.ON_PHONE, config, LocalServer.available(this))
        val b = AlertDialog.Builder(this).setMessage(R.string.servers_last)
        if (toPhone is SwitchAction.Switch) {
            b.setMessage(getString(R.string.servers_last) + "\n\n" + getString(R.string.servers_last_phone))
            b.setPositiveButton(R.string.switch_to_phone) { _, _ ->
                // Saves the mode and nothing else, as every switch does.
                store.save(store.load().copy(mode = toPhone.to))
                finish()
            }
            b.setNegativeButton(android.R.string.cancel, null)
        } else {
            b.setPositiveButton(android.R.string.ok, null)
        }
        b.show()
    }

    /** Add ([index] null) or edit a server, in a dialog that stays open until it is accepted. */
    private fun edit(index: Int?, address: String = "", name: String = "") {
        val view = LayoutInflater.from(this).inflate(R.layout.server_dialog, null)
        val addressLayout = view.findViewById<TextInputLayout>(R.id.address_layout)
        val addressField = view.findViewById<TextInputEditText>(R.id.address)
        val nameField = view.findViewById<TextInputEditText>(R.id.name)
        val current = index?.let { servers().entries.getOrNull(it) }
        addressField.setText(current?.address ?: address)
        nameField.setText(current?.name ?: name)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (index == null) R.string.servers_add else R.string.servers_edit)
            .setView(view)
            .setPositiveButton(R.string.servers_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val l = servers()
                val a = addressField.text.toString()
                val n = nameField.text.toString()
                val result = if (index == null) l.add(a, n) else l.edit(index, a, n)
                result.fold(
                    onSuccess = {
                        save(it)
                        dialog.dismiss()
                    },
                    onFailure = { addressLayout.error = it.message },
                )
            }
        }
        dialog.show()
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        AlertDialog.Builder(this)
            .setMessage(R.string.failover_permission_why)
            .setPositiveButton(R.string.failover_permission_ok) { _, _ -> askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
            .setNegativeButton(R.string.failover_permission_no, null)
            .show()
    }

    private fun discover() {
        val waiting = AlertDialog.Builder(this).setMessage(R.string.setup_finding).show()
        thread(name = "thoughtmesh-discovery") {
            val found = LanDiscovery.find(this)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                waiting.dismiss()
                if (found.isEmpty()) {
                    AlertDialog.Builder(this).setMessage(R.string.setup_found_none).setPositiveButton(android.R.string.ok, null).show()
                    return@runOnUiThread
                }
                AlertDialog.Builder(this)
                    .setTitle(R.string.pref_find)
                    .setItems(found.map { "${it.name}\n${it.origin}" }.toTypedArray()) { _, i ->
                        // Into the add dialog, so the name can be changed and a duplicate is caught there.
                        edit(null, found[i].origin.toString(), found[i].name)
                    }
                    .show()
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        /** Opened because a server is needed now: go straight to adding one when there are none. */
        const val EXTRA_ADD = "io.github.chinmay28.thoughtmesh.ADD_SERVER"
    }
}
