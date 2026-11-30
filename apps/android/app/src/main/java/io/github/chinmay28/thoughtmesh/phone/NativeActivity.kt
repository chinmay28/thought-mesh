package io.github.chinmay28.thoughtmesh.phone

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.chinmay28.thoughtmesh.BuildConfig
import io.github.chinmay28.thoughtmesh.ConfigStore
import io.github.chinmay28.thoughtmesh.DevBadge
import io.github.chinmay28.thoughtmesh.MainActivity
import io.github.chinmay28.thoughtmesh.Modes
import io.github.chinmay28.thoughtmesh.R
import io.github.chinmay28.thoughtmesh.SettingsActivity
import io.github.chinmay28.thoughtmesh.core.AppMode
import io.github.chinmay28.thoughtmesh.core.ModeSwitch
import io.github.chinmay28.thoughtmesh.core.NativeRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Run on this phone: Thought Mesh as a native app, over the vault in the
 * app's own storage (PhoneVault). The same pages as the web client — Notes
 * with its composer and search, a note with its links and backlinks, the
 * editor, Folders, Graph, Today and Sync — under the same names, in the same
 * colours.
 *
 * The top bar says which mode this is ("On this phone") and carries the
 * one-tap switch to a server. [MainActivity.EXTRA_PATH] — a web client path,
 * from a launcher shortcut or the share sheet — opens the same page here.
 */
class NativeActivity : ComponentActivity() {
    private val pending = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (ConfigStore(this).load().mode != AppMode.ON_PHONE) {
            Modes.open(this, ConfigStore(this).load(), intent?.getStringExtra(MainActivity.EXTRA_PATH))
            finish()
            return
        }
        if (savedInstanceState == null) pending.value = intent?.getStringExtra(MainActivity.EXTRA_PATH)
        val phone = PhoneVault.get(this)
        setContent {
            ThoughtMeshTheme {
                PhoneApp(phone, pending, this)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(MainActivity.EXTRA_PATH)?.let { pending.value = it }
    }

    override fun onResume() {
        super.onResume()
        // No goroutine on a phone: a scheduled Dropbox sync runs when the app
        // comes to the front and one is due.
        val phone = PhoneVault.get(this)
        lifecycleScope.launch(Dispatchers.IO) {
            if (runCatching { phone.sync.runIfDue() }.getOrDefault(false)) phone.changed()
        }
    }

    fun switchMode() = Modes.toggle(this)

    fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    fun devBadge() = DevBadge.flash(this)
}

// --- routes ---

object Routes {
    const val NOTES = "notes?folder={folder}"
    const val NOTE = "note?path={path}&edit={edit}"
    const val NEW = "new?name={name}"
    const val FOLDERS = "folders"
    const val GRAPH = "graph"
    const val TODAY = "today"
    const val SYNC = "sync"

    fun notes(folder: String? = null) = "notes?folder=${Uri.encode(folder ?: NO_FOLDER)}"

    fun note(path: String, edit: Boolean = false) = "note?path=${Uri.encode(path)}&edit=$edit"
    fun new(name: String = "") = "new?name=${Uri.encode(name)}"

    /** "No filter" — distinct from "" (the vault root, a real filter); "*" is no folder's name. */
    const val NO_FOLDER = "*"
}

fun NavHostController.go(route: String) = navigate(route) { launchSingleTop = true }

/** Notes filtered to one folder ("" is the root): a fresh Notes, so the filter is the one asked for. */
fun NavHostController.notesIn(folder: String) = navigate(Routes.notes(folder)) {
    popUpTo(graph.startDestinationId) { inclusive = true }
}

/** One of the five tabs: back to it from anywhere, not a new copy on the stack. */
fun NavHostController.tab(route: String) = navigate(route) {
    popUpTo(graph.startDestinationId) { saveState = false }
    launchSingleTop = true
}

private data class Tab(val route: String, val base: String, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector)

private val TABS = listOf(
    Tab(Routes.notes(), "notes", "Notes", TmIcons.Notes),
    Tab(Routes.FOLDERS, "folders", "Folders", TmIcons.Folder),
    Tab(Routes.GRAPH, "graph", "Graph", TmIcons.Graph),
    Tab(Routes.TODAY, "today", "Today", TmIcons.Today),
    Tab(Routes.SYNC, "sync", "Sync", TmIcons.Sync),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneApp(phone: PhoneVault, pending: MutableStateFlow<String?>, host: NativeActivity) {
    val t = LocalTokens.current
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination?.route.orEmpty()
    var menu by remember { mutableStateOf(false) }
    var notYet by remember { mutableStateOf(false) }
    // Each bump puts the caret in the composer — the "+" and "New note".
    var composeTick by remember { mutableIntStateOf(0) }
    fun compose() {
        composeTick++
        nav.tab(Routes.notes())
    }

    // A shortcut or a share: the web client's path, opened here.
    val path by pending.collectAsState()
    LaunchedEffect(path) {
        val p = path ?: return@LaunchedEffect
        pending.value = null
        when (val r = NativeRoute.parse(p)) {
            is NativeRoute.Home -> { val f = r.folder; if (r.compose) compose() else if (f != null) nav.notesIn(f) else nav.tab(Routes.notes()) }
            NativeRoute.Today -> nav.tab(Routes.TODAY)
            is NativeRoute.Note -> nav.go(Routes.note(r.path))
            NativeRoute.Folders -> nav.tab(Routes.FOLDERS)
            NativeRoute.Graph -> nav.tab(Routes.GRAPH)
            NativeRoute.Sync -> nav.tab(Routes.SYNC)
        }
    }

    Scaffold(
        containerColor = t.bg,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = t.bg, titleContentColor = t.text),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { nav.tab(Routes.notes()) }) {
                            Image(painterResource(R.drawable.thoughtmesh_logo), null, Modifier.size(26.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)))
                            Column(Modifier.padding(start = 8.dp)) {
                                Text("Thought Mesh", fontWeight = FontWeight.Bold, fontSize = 19.sp, color = t.text)
                                // The mode, always on screen.
                                Text(
                                    "${ModeSwitch.ON_PHONE_LABEL} · ${BuildConfig.VERSION_NAME}",
                                    fontFamily = Mono, fontSize = 10.sp, color = t.muted, letterSpacing = 0.5.sp,
                                )
                            }
                        }
                    },
                    actions = {
                        Box(
                            Modifier.size(44.dp).clip(CircleShape).clickable { host.devBadge() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(painterResource(R.drawable.dev_badge), "Show the developer badge", Modifier.size(30.dp).clip(CircleShape))
                        }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(TmIcons.More, "More", tint = t.muted) }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(ModeSwitch.switchLabel(ConfigStore(host).load())) },
                                    onClick = { menu = false; host.switchMode() },
                                )
                                DropdownMenuItem(text = { Text("App settings") }, onClick = { menu = false; host.openSettings() })
                                DropdownMenuItem(text = { Text("Not in the phone app yet") }, onClick = { menu = false; notYet = true })
                            }
                        }
                    },
                )
                HorizontalDivider(color = t.border)
            }
        },
        bottomBar = {
            NavigationBar(containerColor = t.surface, tonalElevation = 0.dp) {
                for (tab in TABS) {
                    val selected = current.startsWith(tab.base) ||
                        (tab.base == "notes" && (current.startsWith("note?") || current.startsWith("new")))
                    NavigationBarItem(
                        selected = selected,
                        onClick = { nav.tab(tab.route) },
                        icon = { Icon(tab.icon, null) },
                        label = { Text(tab.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = t.primary, selectedTextColor = t.primary,
                            unselectedIconColor = t.muted, unselectedTextColor = t.muted,
                            indicatorColor = t.primaryTint(0.14f),
                        ),
                    )
                }
            }
        },
        floatingActionButton = {
            // The "+" is the composer at the top of Notes, as on the web.
            if (!current.startsWith("new") && !current.startsWith("note?")) {
                FloatingActionButton(onClick = { compose() }, containerColor = t.primary, contentColor = t.primaryInk, shape = CircleShape) {
                    Icon(TmIcons.Plus, "New note")
                }
            }
        },
    ) { pad ->
        NavHost(nav, startDestination = Routes.NOTES, modifier = Modifier.padding(pad).fillMaxSize()) {
            composable(
                Routes.NOTES,
                arguments = listOf(
                    navArgument("folder") { type = NavType.StringType; defaultValue = Routes.NO_FOLDER },
                ),
            ) { e ->
                val f = e.arguments?.getString("folder")
                NotesScreen(phone, nav, folder = f.takeIf { it != Routes.NO_FOLDER }, composeTick = composeTick)
            }
            composable(
                Routes.NOTE,
                arguments = listOf(
                    navArgument("path") { type = NavType.StringType; defaultValue = "" },
                    navArgument("edit") { type = NavType.BoolType; defaultValue = false },
                ),
            ) { e -> NoteScreen(phone, nav, e.arguments?.getString("path").orEmpty(), e.arguments?.getBoolean("edit") == true) }
            composable(Routes.NEW, arguments = listOf(navArgument("name") { type = NavType.StringType; defaultValue = "" })) { e ->
                NewNoteScreen(phone, nav, e.arguments?.getString("name").orEmpty())
            }
            composable(Routes.FOLDERS) { FoldersScreen(phone, nav) }
            composable(Routes.GRAPH) { GraphScreen(phone, nav) }
            composable(Routes.TODAY) { TodayScreen(phone, nav) }
            composable(Routes.SYNC) { SyncScreen(phone, nav) }
        }
    }

    if (notYet) {
        AlertDialog(
            onDismissRequest = { notYet = false },
            title = { Text("Not in the phone app yet") },
            text = { Text(host.getString(R.string.not_yet_body)) },
            confirmButton = { TextButton(onClick = { notYet = false }) { Text("OK") } },
        )
    }
}
