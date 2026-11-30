package io.github.chinmay28.thoughtmesh

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.chinmay28.thoughtmesh.core.AppMode
import io.github.chinmay28.thoughtmesh.core.DiscoveryProtocol
import io.github.chinmay28.thoughtmesh.core.ModeSwitch
import kotlin.concurrent.thread

/**
 * The first screen: is Thought Mesh on another machine, or on this phone?
 *
 * Only the choice is made here: a server's own web client comes next, or the
 * phone's native app. The developer badge sits at the bottom, as it does in
 * the web client's header, and throws itself up full screen when tapped.
 *
 * Opened with [EXTRA_PICK_SERVER] it is the address screen of a switch to a
 * server from the phone: the server card is chosen, nothing is saved until
 * an address parses, and Back returns to the phone's app as it was.
 */
class SetupActivity : AppCompatActivity() {
    private var mode: AppMode? = null

    private lateinit var remote: MaterialCardView
    private lateinit var phone: MaterialCardView
    private lateinit var remoteFields: View
    private lateinit var addressLayout: TextInputLayout
    private lateinit var address: TextInputEditText
    private lateinit var found: LinearLayout
    private lateinit var find: MaterialButton
    private lateinit var go: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        remote = findViewById(R.id.card_remote)
        phone = findViewById(R.id.card_phone)
        remoteFields = findViewById(R.id.remote_fields)
        addressLayout = findViewById(R.id.address_layout)
        address = findViewById(R.id.address)
        found = findViewById(R.id.found)
        find = findViewById(R.id.find)
        go = findViewById(R.id.go)
        findViewById<android.widget.TextView>(R.id.version).text =
            getString(R.string.setup_version, BuildConfig.VERSION_NAME)
        DevBadge.circle(findViewById(R.id.dev_badge))
        findViewById<View>(R.id.dev).setOnClickListener { DevBadge.flash(this) }

        val store = ConfigStore(this)
        val existing = store.load()
        address.setText(existing.serverAddress)

        val pickServer = intent.getBooleanExtra(EXTRA_PICK_SERVER, false)

        remote.setOnClickListener { choose(AppMode.REMOTE) }
        phone.setOnClickListener { choose(AppMode.ON_PHONE) }
        address.doAfterTextChanged { addressLayout.error = null; refresh() }
        find.setOnClickListener { discover() }
        go.setOnClickListener {
            val m = mode ?: return@setOnClickListener
            val current = store.load()
            val next = if (m == AppMode.REMOTE) {
                ModeSwitch.withAddress(current, address.text.toString()).getOrElse {
                    addressLayout.error = it.message
                    return@setOnClickListener
                }
            } else {
                current.copy(mode = AppMode.ON_PHONE)
            }
            store.save(next)
            Modes.publishShortcut(this)
            Modes.open(this, next)
            finish()
        }
        choose(if (pickServer) AppMode.REMOTE else existing.mode)
    }

    private fun choose(m: AppMode?) {
        mode = m
        remote.isChecked = m == AppMode.REMOTE
        phone.isChecked = m == AppMode.ON_PHONE
        remoteFields.visibility = if (m == AppMode.REMOTE) View.VISIBLE else View.GONE
        refresh()
    }

    private fun refresh() {
        go.isEnabled = when (mode) {
            AppMode.REMOTE -> !address.text.isNullOrBlank()
            AppMode.ON_PHONE -> true
            null -> false
        }
    }

    companion object {
        /** Switching to a server with no address yet: ask for one, change nothing on Back. */
        const val EXTRA_PICK_SERVER = "io.github.chinmay28.thoughtmesh.PICK_SERVER"
    }

    private fun discover() {
        find.isEnabled = false
        find.setText(R.string.setup_finding)
        found.removeAllViews()
        thread(name = "thoughtmesh-discovery") {
            val servers = LanDiscovery.find(this)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                find.isEnabled = true
                find.setText(R.string.setup_find)
                showFound(servers)
            }
        }
    }

    private fun showFound(servers: List<DiscoveryProtocol.Found>) {
        found.removeAllViews()
        if (servers.isEmpty()) {
            found.addView(android.widget.TextView(this).apply {
                setText(R.string.setup_found_none)
                setTextColor(getColor(R.color.thoughtmesh_muted))
            })
            return
        }
        for (s in servers) {
            found.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.setup_found_item, s.name, s.origin.toString())
                isAllCaps = false
                setOnClickListener { address.setText(s.origin.toString()) }
            })
        }
    }
}
