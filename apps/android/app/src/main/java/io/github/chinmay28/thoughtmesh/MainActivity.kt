package io.github.chinmay28.thoughtmesh

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.snackbar.Snackbar
import io.github.chinmay28.thoughtmesh.core.AcceptTypes
import io.github.chinmay28.thoughtmesh.core.AppLinks
import io.github.chinmay28.thoughtmesh.core.AppConfig
import io.github.chinmay28.thoughtmesh.core.AppMode
import io.github.chinmay28.thoughtmesh.core.FailoverStep
import io.github.chinmay28.thoughtmesh.core.Navigation
import io.github.chinmay28.thoughtmesh.core.NavigationPolicy
import io.github.chinmay28.thoughtmesh.core.OneTapSwitch
import io.github.chinmay28.thoughtmesh.core.Origin
import io.github.chinmay28.thoughtmesh.core.PageError
import io.github.chinmay28.thoughtmesh.core.ServerState
import io.github.chinmay28.thoughtmesh.core.SettingsFallback
import io.github.chinmay28.thoughtmesh.core.SwitchAction

/**
 * The app: Thought Mesh's own web client, in a web view, from whichever server
 * the settings name — another machine's, or the one on this phone.
 *
 * Everything Thought Mesh does in a browser it does here, because it is the
 * same page: notes, wikilinks and backlinks, folders, the graph, today's note,
 * history and Dropbox sync. The app supplies what a browser would have and a
 * web view does not: a file picker, Downloads, the share sheet, and the phone's
 * browser for links that leave the server — Dropbox's sign-in among them.
 *
 * [EXTRA_PATH] opens a page of the server rather than its home: the launcher
 * shortcuts (Today, New note) and a note the share sheet just wrote. It is
 * only ever a path, kept to one by core/AppLinks, joined to the configured
 * origin — an intent cannot point the web view anywhere else.
 *
 * The page fills the screen: nothing of the app's sits above it. Which
 * Thought Mesh it is, and the one-tap switch to the other, are at the top of
 * Settings; that switch and the dynamic launcher shortcut (see ModeShortcut)
 * both arrive here as [ACTION_SWITCH]. Both ask core/OneTapSwitch, and a
 * switch changes only the saved mode, so each mode's settings and data stay
 * exactly where they were.
 *
 * Settings is reached from the page's own ⚙, the launcher shortcut, or the
 * status screen; over a page with no ⚙ (a server older than it) the app draws
 * a small settings button of its own — core/SettingsFallback decides.
 *
 * Connected to a server, a [FailoverWatcher] looks at it every 15 seconds
 * while the app is on screen; when it stops answering, the next server in
 * the list that does is opened in its place (core/Failover decides), with a
 * notice here, a notification and an entry in the failover history.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var store: ConfigStore
    private lateinit var config: AppConfig
    private var origin: Origin? = null

    private lateinit var web: WebView
    private lateinit var statusPanel: View
    private lateinit var statusText: TextView
    private lateinit var statusDetail: TextView
    private lateinit var statusProgress: ProgressBar
    private lateinit var statusButtons: LinearLayout
    private lateinit var fullscreen: FrameLayout
    private lateinit var settingsFallback: View

    private var bridge: PageBridge? = null
    private var watcher: FailoverWatcher? = null
    private var unobserve: (() -> Unit)? = null
    private var loaded = false

    /** The page on screen has finished loading (reset as each one starts). */
    private var pageFinished = false

    /** The page on screen said it shows its own settings button. */
    private var pageHasSettings = false
    private val renderFallback = Runnable { renderSettingsFallback() }
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var pendingFiles: ValueCallback<Array<Uri>>? = null

    /** The page to open once the server answers; null for whatever is showing. */
    private var pendingPath: String? = null

    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val cb = pendingFiles ?: return@registerForActivityResult
        pendingFiles = null
        val data = result.data
        val uris = if (result.resultCode != RESULT_OK || data == null) {
            null
        } else {
            val clip = data.clipData
            if (clip != null && clip.itemCount > 0) Array(clip.itemCount) { clip.getItemAt(it).uri } else data.data?.let { arrayOf(it) }
        }
        cb.onReceiveValue(uris)
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        store = ConfigStore(this)
        config = store.load()
        pendingPath = intent?.getStringExtra(EXTRA_PATH)?.let(AppLinks::safe)
        if (!config.configured) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        // Opened from the switch shortcut: change mode before anything starts,
        // so the app comes up in the new one. Asking for an address waits
        // until the page is set up, so Back from that screen lands on it.
        val requested = switchRequest(intent)
        if (requested is SwitchAction.Switch) {
            // Leaving the phone stops a server that was kept running, as Settings does.
            if (config.mode == AppMode.ON_PHONE) LocalServer.stop(this)
            config = config.copy(mode = requested.to)
            store.save(config)
        }
        ModeShortcut.update(this, config)

        setContentView(R.layout.activity_main)
        web = findViewById(R.id.web)
        statusPanel = findViewById(R.id.status)
        statusText = findViewById(R.id.status_text)
        statusDetail = findViewById(R.id.status_detail)
        statusProgress = findViewById(R.id.status_progress)
        statusButtons = findViewById(R.id.status_buttons)
        fullscreen = findViewById(R.id.fullscreen)
        findViewById<View>(R.id.retry).setOnClickListener { retry() }
        findViewById<View>(R.id.settings).setOnClickListener { openSettings() }
        settingsFallback = findViewById(R.id.settings_fallback)
        settingsFallback.setOnClickListener { openSettings() }

        // The page lays itself out for the screen it is given; the bars and
        // the keyboard are kept out of it here.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> exitFullscreen()
                    loaded && web.canGoBack() -> web.goBack()
                    else -> finish()
                }
            }
        })

        val o = config.origin().getOrElse {
            showProblem(it.message ?: "The settings name no server.", null, retry = false)
            return
        }
        origin = o
        setUpWebView(o)

        when (config.mode) {
            AppMode.ON_PHONE -> startOnPhone()
            else -> {
                watcher = FailoverWatcher({ store.load().servers }, ::onFailoverStep)
                load()
            }
        }
        if (requested != null && requested !is SwitchAction.Switch) perform(requested)
        // Reopened on another server by a failover: say so, once.
        intent?.getStringExtra(EXTRA_NOTICE)?.let { text ->
            intent.removeExtra(EXTRA_NOTICE)
            showFailoverNotice(text)
        }
    }

    override fun onStart() {
        super.onStart()
        watcher?.start()
    }

    override fun onStop() {
        watcher?.stop()
        super.onStop()
    }

    /** singleTask: a shortcut or a share while the app is open lands here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        switchRequest(intent)?.let { perform(it); return }
        val path = intent.getStringExtra(EXTRA_PATH)?.let(AppLinks::safe) ?: return
        val o = origin ?: return
        if (loaded) {
            web.loadUrl(o.url(path))
        } else {
            // Still starting or connecting: open it when the page loads.
            pendingPath = path
        }
    }

    override fun onResume() {
        super.onResume()
        pickUpSettings()
    }

    /**
     * Back from settings or the address screen, or a switch just made: start,
     * stop or restart the server on the phone as the change needs, and reopen
     * the page if it now lives somewhere else.
     */
    private fun pickUpSettings() {
        if (!::config.isInitialized || !config.configured) return
        val now = store.load()
        if (now == config) return
        // Back from settings with something changed.
        val before = config
        config = now
        when {
            now.mode == AppMode.REMOTE && before.mode == AppMode.ON_PHONE -> LocalServer.stop(this)
            now.mode == AppMode.ON_PHONE && before.serverChanged(now) -> LocalServer.restart(this)
        }
        ModeShortcut.update(this, now)
        if (now.origin().getOrNull() != origin || now.mode != before.mode) {
            recreate()
        } else {
            // The list changed around the server in use: failover counts afresh.
            if (now.servers != before.servers) watcher?.reset()
        }
    }

    // --- failover between the servers in the list ---

    private fun onFailoverStep(step: FailoverStep) {
        if (isFinishing || isDestroyed) return
        when (step) {
            is FailoverStep.SwitchTo -> {
                val list = store.load().servers
                if (step.index !in list.entries.indices) return
                FailoverNotices.announce(this, step.event)
                store.saveServers(list.use(step.index))
                // The new server's start page, not the path that was open:
                // a note's address on one server means nothing on another.
                pendingPath = null
                intent.removeExtra(EXTRA_PATH)
                intent.putExtra(EXTRA_NOTICE, FailoverNotices.text(this, step.event))
                recreate()
            }
            is FailoverStep.NoneReachable -> {
                loaded = false
                val o = origin ?: return
                showProblem(getString(R.string.cannot_reach, o.toString()), getString(R.string.failover_still_trying), retry = true)
                step.event?.let {
                    FailoverNotices.announce(this, it)
                    showFailoverNotice(FailoverNotices.text(this, it))
                }
            }
            FailoverStep.Recovered -> load()
            FailoverStep.Wait, is FailoverStep.Probe -> Unit
        }
    }

    private fun showFailoverNotice(text: String) {
        Snackbar.make(findViewById(R.id.root), text, NOTICE_MS)
            .setAction(R.string.failover_history) { startActivity(Intent(this, FailoverHistoryActivity::class.java)) }
            .show()
    }

    // --- one tap between the two modes ---

    /** What an [ACTION_SWITCH] intent asks for; null for any other intent. */
    private fun switchRequest(intent: Intent?): SwitchAction? {
        if (intent?.action != ACTION_SWITCH) return null
        val target = when (intent.getStringExtra(EXTRA_MODE)) {
            ConfigStore.MODE_ON_PHONE -> AppMode.ON_PHONE
            ConfigStore.MODE_REMOTE -> AppMode.REMOTE
            else -> return null
        }
        // Handled once: a recreate or a rotation must not switch again.
        intent.action = Intent.ACTION_MAIN
        return OneTapSwitch.to(target, store.load(), LocalServer.available(this))
    }

    private fun perform(action: SwitchAction) {
        when (action) {
            is SwitchAction.Switch -> {
                store.save(store.load().copy(mode = action.to))
                pickUpSettings()
            }
            SwitchAction.AskAddress -> startActivity(
                Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_ASK_ADDRESS, true),
            )
            SwitchAction.Unavailable -> Toast.makeText(this, R.string.setup_phone_unavailable, Toast.LENGTH_LONG).show()
            SwitchAction.Setup -> startActivity(Intent(this, SetupActivity::class.java))
            SwitchAction.Stay -> Unit
        }
    }

    // --- the way into Settings over a page without one ---

    /** The page's ⚙ announced itself: nothing of the app's goes over it. */
    private fun onPageSettingsShown() {
        pageHasSettings = true
        renderSettingsFallback()
    }

    private fun renderSettingsFallback() {
        if (!::settingsFallback.isInitialized) return
        val pageLoaded = pageFinished && loaded && statusPanel.visibility != View.VISIBLE
        settingsFallback.visibility = if (SettingsFallback.show(pageLoaded, pageHasSettings)) View.VISIBLE else View.GONE
    }

    /**
     * Shown only after a moment: the page's ⚙ announces itself as it mounts,
     * which can land just after the page reports finished, and a button that
     * flashes up and vanishes on every load would be worse than none.
     */
    private fun renderSettingsFallbackSoon() {
        web.removeCallbacks(renderFallback)
        web.postDelayed(renderFallback, FALLBACK_GRACE_MS)
    }

    override fun onDestroy() {
        watcher?.close()
        unobserve?.invoke()
        if (::web.isInitialized) web.removeCallbacks(renderFallback)
        bridge?.close()
        if (::web.isInitialized) {
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        // Leaving the app (not turning the phone): the server goes too,
        // unless it was asked to keep running.
        if (isFinishing && ::config.isInitialized && config.mode == AppMode.ON_PHONE && !store.load().keepRunning) {
            LocalServer.stop(this)
        }
        super.onDestroy()
    }

    // --- Thought Mesh on this phone ---

    private fun startOnPhone() {
        if (!LocalServer.available(this)) {
            showProblem(getString(R.string.setup_phone_unavailable), null, retry = false)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        showWaiting(getString(R.string.starting_server))
        unobserve = LocalServer.observe { s -> runOnUiThread { onServerState(s) } }
        LocalServer.start(this)
    }

    private fun onServerState(s: ServerState) {
        if (isFinishing || isDestroyed) return
        when (s) {
            is ServerState.Running -> if (!loaded) load() else hideStatus()
            is ServerState.Starting -> if (!loaded) showWaiting(getString(R.string.starting_server))
            is ServerState.Restarting -> showWaiting(getString(R.string.restarting_server))
            is ServerState.Failed -> showProblem(getString(R.string.server_failed), s.logTail.takeLast(3_000), retry = true)
            is ServerState.Stopped -> Unit
        }
    }

    private fun retry() {
        if (config.mode == AppMode.ON_PHONE && LocalServer.state !is ServerState.Running) {
            showWaiting(getString(R.string.starting_server))
            LocalServer.restart(this)
        } else {
            load()
            watcher?.probeNow()
        }
    }

    // --- the web view ---

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUpWebView(o: Origin) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            builtInZoomControls = false
            // The page is laid out for the phone (its viewport tag says
            // device-width). Overview mode would instead zoom out to whatever
            // is widest on it, so a single element a few pixels too wide
            // rescaled the whole app and set every width on it moving.
            loadWithOverviewMode = false
            useWideViewPort = true
        }
        // Says which app and build is asking, in the server's request log.
        web.settings.userAgentString = web.settings.userAgentString + " ThoughtMeshApp/" + BuildConfig.VERSION_NAME

        bridge = PageBridge(this, o, config.mode ?: AppMode.REMOTE, ::openSettings, ::onPageSettingsShown).also { it.install(web) }

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                route(request.url.toString())

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                // A new document: whether it has a ⚙ is for it to say afresh.
                pageFinished = false
                pageHasSettings = false
                renderSettingsFallback()
                bridge?.onPageStarted(view, url)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (o.contains(url) && statusButtons.visibility != View.VISIBLE) {
                    loaded = true
                    pageFinished = true
                    hideStatus()
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                loaded = false
                showProblem(getString(R.string.cannot_reach, o.toString()), error.description?.toString(), retry = true)
                // Not reaching the server counts towards failing over; an error
                // page from the server itself never arrives here.
                if (PageError.counts(error.errorCode)) {
                    watcher?.pageFailed(PageError.reason(error.errorCode, error.description?.toString()))
                }
            }

            @SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                loaded = false
                showProblem(getString(R.string.bad_certificate, o.toString()), null, retry = true)
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                pendingFiles?.onReceiveValue(null)
                pendingFiles = callback
                val types = AcceptTypes.mimeTypes(params.acceptTypes.orEmpty().toList()) {
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)
                }
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = types.singleOrNull() ?: "*/*"
                    if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
                    if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                return try {
                    pickFiles.launch(intent)
                    true
                } catch (_: ActivityNotFoundException) {
                    pendingFiles = null
                    false
                }
            }

            // window.open: a link opened in a new tab. Unless it is Thought Mesh's
            // own page, it does not belong in the app; it goes to the phone.
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val catcher = WebView(this@MainActivity)
                catcher.webViewClient = object : WebViewClient() {
                    private var done = false

                    private fun take(v: WebView, url: String) {
                        if (done || url == "about:blank") return
                        done = true
                        v.stopLoading()
                        // A window that opens Thought Mesh itself is a tab of it.
                        if (!route(url)) web.loadUrl(url)
                        v.post { v.destroy() }
                    }

                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        take(v, request.url.toString())
                        return true
                    }

                    // Some web views load a new window's first address without asking.
                    override fun onPageStarted(v: WebView, url: String, favicon: android.graphics.Bitmap?) = take(v, url)
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = catcher
                resultMsg.sendToTarget()
                return true
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                customView?.let { exitFullscreen() }
                customView = view
                customViewCallback = callback
                fullscreen.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                fullscreen.visibility = View.VISIBLE
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }

            override fun onHideCustomView() = exitFullscreen()
        }

        web.setDownloadListener { url, _, contentDisposition, mime, _ ->
            when {
                o.contains(url) -> Downloads.fetch(
                    this, o, url,
                    io.github.chinmay28.thoughtmesh.core.FileNames.fromContentDisposition(contentDisposition),
                    mime,
                )
                url.startsWith("http") -> openExternally(url)
            }
        }
    }

    private fun load() {
        val o = origin ?: return
        showWaiting(getString(R.string.connecting, o.toString()))
        web.visibility = View.VISIBLE
        val path = pendingPath
        pendingPath = null
        val current = web.url
        when {
            path != null -> web.loadUrl(o.url(path))
            current != null && o.contains(current) -> web.reload()
            else -> web.loadUrl(o.url(AppLinks.HOME))
        }
    }

    /** Where a navigation goes; true when the web view must not follow it. */
    private fun route(url: String): Boolean {
        val o = origin ?: return true
        return when (NavigationPolicy.decide(o, url)) {
            Navigation.IN_APP -> false
            Navigation.EXTERNAL -> {
                openExternally(url)
                true
            }
            Navigation.INTENT -> {
                openIntent(url)
                true
            }
            Navigation.BLOCK -> true
        }
    }

    private fun openExternally(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_app_for_link, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * An intent: link. The page may name an app and a type, never a
     * component: only apps that take links from a browser can be reached
     * this way, exactly as from Chrome.
     */
    private fun openIntent(url: String) {
        val intent = try {
            Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
        } catch (_: Exception) {
            return
        }
        intent.component = null
        intent.selector = null
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.flags = 0
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            val pkg = intent.`package`
            if (pkg != null) openExternally("market://details?id=$pkg") else Toast.makeText(this, R.string.no_app_for_link, Toast.LENGTH_SHORT).show()
        }
    }

    private fun exitFullscreen() {
        val v = customView ?: return
        fullscreen.removeView(v)
        fullscreen.visibility = View.GONE
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    // --- the panel in front of the page ---

    private fun showWaiting(text: String) {
        statusPanel.visibility = View.VISIBLE
        statusProgress.visibility = View.VISIBLE
        statusText.text = text
        statusDetail.visibility = View.GONE
        statusButtons.visibility = View.GONE
        renderSettingsFallback()
    }

    private fun showProblem(text: String, detail: String?, retry: Boolean) {
        statusPanel.visibility = View.VISIBLE
        statusProgress.visibility = View.GONE
        statusText.text = text
        statusDetail.text = detail.orEmpty()
        statusDetail.visibility = if (detail.isNullOrBlank()) View.GONE else View.VISIBLE
        statusButtons.visibility = View.VISIBLE
        findViewById<View>(R.id.retry).visibility = if (retry) View.VISIBLE else View.GONE
        if (::web.isInitialized) web.visibility = View.INVISIBLE
        renderSettingsFallback()
    }

    private fun hideStatus() {
        statusPanel.visibility = View.GONE
        web.visibility = View.VISIBLE
        renderSettingsFallbackSoon()
    }

    companion object {
        /** A path on the server to open, e.g. "/today" (see core/AppLinks). */
        const val EXTRA_PATH = "io.github.chinmay28.thoughtmesh.PATH"

        /** Switch to the mode in [EXTRA_MODE] (the dynamic launcher shortcut). */
        const val ACTION_SWITCH = "io.github.chinmay28.thoughtmesh.SWITCH_MODE"

        /** ConfigStore.MODE_ON_PHONE or MODE_REMOTE: the mode to switch to. */
        const val EXTRA_MODE = "io.github.chinmay28.thoughtmesh.MODE"

        /** A failover notice to show once the page is back (MainActivity's own recreate). */
        private const val EXTRA_NOTICE = "io.github.chinmay28.thoughtmesh.NOTICE"

        /** How long the failover notice stays up. */
        private const val NOTICE_MS = 8_000

        /** How long a finished page has to announce its own ⚙ before the app draws one. */
        private const val FALLBACK_GRACE_MS = 1_500L
    }
}
