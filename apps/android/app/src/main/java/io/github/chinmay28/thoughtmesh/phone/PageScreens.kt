package io.github.chinmay28.thoughtmesh.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import io.github.chinmay28.thoughtmesh.core.mesh.Folder
import io.github.chinmay28.thoughtmesh.core.mesh.GraphLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** pages/NewNotePage.tsx: a name, an optional folder, straight into the editor. */
@Composable
fun NewNoteScreen(phone: PhoneVault, nav: NavHostController, prefill: String) {
    val t = LocalTokens.current
    var name by remember { mutableStateOf(prefill) }
    var dir by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dirs by rememberLoad(phone) { phone.mesh.snapshot().notes.map { it.dir }.filter { it.isNotEmpty() }.distinct().sorted() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        PageTitle("New note")
        Text("Name", fontWeight = FontWeight.SemiBold, color = t.text, fontSize = 14.sp)
        TextInput(name, { name = it }, Modifier.padding(top = 6.dp, bottom = 14.dp), placeholder = "What is this note about?")
        Row {
            Text("Folder", fontWeight = FontWeight.SemiBold, color = t.text, fontSize = 14.sp)
            Text(" (optional)", color = t.muted, fontSize = 14.sp)
        }
        Text("A note’s folder is its category — it has one, and this is it.", color = t.muted, fontSize = 13.sp)
        TextInput(dir, { dir = it }, Modifier.padding(top = 6.dp), placeholder = "e.g. ideas or journal")
        val known = dirs?.getOrNull().orEmpty().filter { dir.isBlank() || it.contains(dir.trim(), ignoreCase = true) && it != dir.trim() }
        if (known.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (d in known.take(12)) Chip(d) { dir = d }
            }
        }
        if (error.isNotEmpty()) Banner(error, warn = true)
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton(if (busy) "Creating…" else "Create note", enabled = !busy && name.isNotBlank()) {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { phone.notes.create(name = name, dir = dir) } }
                        .onSuccess { info ->
                            phone.changed()
                            nav.navigate(Routes.note(info.path, edit = true)) { popUpTo(nav.currentBackStackEntry!!.destination.id) { inclusive = true } }
                        }
                        .onFailure { error = it.say(); busy = false }
                }
            }
            PlainButton("Cancel") { nav.popBackStack() }
        }
        val d = dir.trim()
        Text(
            "The note becomes a markdown file in your vault" + (if (d.isNotEmpty()) " under “$d/”" else "") +
                ". Link to it from any other note with [[" + name.trim().ifEmpty { "its name" } + "]]" +
                (if (d.isNotEmpty()) ", and the folder is the category — it travels with the file to any other tool" else "") + ".",
            color = t.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 18.dp),
        )
    }
}

/** pages/TodayPage.tsx: journal/YYYY-MM-DD.md, made on the first visit of the day, then opened. */
@Composable
fun TodayScreen(phone: PhoneVault, nav: NavHostController) {
    var error by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { runCatching { phone.notes.today() } }
            .onSuccess { (info, created) ->
                if (created) phone.changed()
                nav.navigate(Routes.note(info.path, edit = created)) { popUpTo(nav.currentBackStackEntry!!.destination.id) { inclusive = true } }
            }
            .onFailure { error = it.say() }
    }
    Column(Modifier.padding(16.dp)) {
        if (error.isNotEmpty()) Banner(error, warn = true) else Text("Opening today’s note…", color = LocalTokens.current.muted)
    }
}

/** pages/FoldersPage.tsx: the tree, each folder renamed or removed through the mesh. */
@Composable
fun FoldersScreen(phone: PhoneVault, nav: NavHostController) {
    val t = LocalTokens.current
    val loaded by rememberLoad(phone) { phone.mesh.snapshot().folders() }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Folder?>(null) }
    var removing by remember { mutableStateOf<Folder?>(null) }
    val scope = rememberCoroutineScope()

    fun report(verb: String, moved: Int, updated: Int): String {
        val notes = "$moved note${if (moved == 1) "" else "s"}"
        return if (updated == 0) "$verb — $notes moved." else "$verb — $notes moved, $updated link${if (updated == 1) "" else "s"} updated."
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        PageTitle("Folders")
        Text(
            "A folder is a category — a note has exactly one, and it’s the folder the file is really in. Renaming one moves the notes and updates the links that point into it.",
            color = t.muted, fontSize = 14.sp,
        )
        if (error.isNotEmpty()) Banner(error, warn = true)
        if (notice.isNotEmpty()) Banner(notice)
        val folders = loaded?.getOrNull()
        if (folders == null) {
            Text("Loading…", color = t.muted, modifier = Modifier.padding(top = 12.dp))
            return@Column
        }
        Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            folders.firstOrNull { it.path.isEmpty() }?.takeIf { it.count > 0 }?.let { root ->
                FolderRow("Unfiled", root.count.toString(), 0, muted = true, onOpen = { nav.notesIn("") })
            }
            for (f in folders.filter { it.path.isNotEmpty() }) {
                FolderRow(
                    f.name, if (f.count > 0) f.count.toString() else "${f.total} below", f.depth - 1,
                    onOpen = { nav.notesIn(f.path) },
                    onRename = { renaming = f }, onRemove = { removing = f },
                )
            }
        }
        if (folders.none { it.path.isNotEmpty() }) {
            Text("No folders yet. Open a note and file it somewhere, or create one in a folder.", color = t.muted, modifier = Modifier.padding(top = 12.dp).clickable { nav.go(Routes.new()) })
        }
    }

    renaming?.let { f ->
        var entered by remember(f) { mutableStateOf(f.path) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename “${f.path}”") },
            text = {
                Column {
                    Text("Everything inside moves with it, and links that point into it are updated. Use “/” to nest, e.g. “Reading/2026”.", color = t.muted, fontSize = 13.sp)
                    TextInput(entered, { entered = it }, Modifier.padding(top = 10.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    renaming = null
                    if (entered.isBlank() || entered == f.path) return@TextButton
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { phone.mesh.renameFolder(f.path, entered) } }
                            .onSuccess { phone.changed(); error = ""; notice = report("Renamed to “$entered”", it.moved, it.updated) }
                            .onFailure { error = it.say() }
                    }
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    removing?.let { f ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove the folder “${f.path}”?") },
            text = { Text("The ${f.total} note${if (f.total == 1) "" else "s"} inside are kept — they move up one level. Nothing is deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { phone.mesh.deleteFolder(f.path) } }
                            .onSuccess { phone.changed(); error = ""; notice = report("Removed “${f.path}”", it.moved, it.updated) }
                            .onFailure { error = it.say() }
                    }
                }) { Text("Remove folder", color = t.danger) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FolderRow(
    name: String,
    count: String,
    depth: Int,
    muted: Boolean = false,
    onOpen: () -> Unit,
    onRename: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
) {
    val t = LocalTokens.current
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.padding(start = (depth * 18).dp), verticalAlignment = Alignment.CenterVertically) {
        CardBox(Modifier.weight(1f), onClick = onOpen) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(TmIcons.Folder, null, tint = t.muted, modifier = Modifier.padding(end = 8.dp))
                Text(name, color = if (muted) t.muted else t.text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(count, color = t.muted, fontSize = 13.sp)
            }
        }
        if (onRename != null && onRemove != null) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(TmIcons.More, "More actions for the folder $name", tint = t.muted) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Rename…") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Remove folder…", color = t.danger) }, onClick = { menu = false; onRemove() })
                }
            }
        }
    }
}

/**
 * pages/GraphPage.tsx on a Canvas: notes are dots, wikilinks the threads;
 * hollow dashed dots are notes linked to but not written yet. Laid out once by
 * core/mesh/GraphLayout (deterministic), then pinch to zoom, drag to pan, tap
 * to open — or to create a missing one.
 */
@Composable
fun GraphScreen(phone: PhoneVault, nav: NavHostController) {
    val t = LocalTokens.current
    val loaded by rememberLoad(phone) { phone.mesh.snapshot().graph() }
    val data = loaded?.getOrNull()
    val components = remember(data) { data?.let { GraphLayout.components(it.first, it.second) }.orEmpty() }
    val linked = remember(components) { components.filter { it.nodes.size > 1 } }
    val unlinked = remember(components) { components.filter { it.nodes.size == 1 } }
    var view by remember { mutableStateOf("all") }
    var picker by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        if (data == null) {
            loaded?.exceptionOrNull()?.let { Banner(it.say(), warn = true) } ?: Text("Loading the mesh…", color = t.muted)
            return@Column
        }
        if (components.isEmpty()) {
            Text("Nothing to map yet.", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = t.text)
            Text("Write a couple of notes and link them with [[wikilinks]].", color = t.muted)
            return@Column
        }
        val stats = "${data.first.count { !it.missing }} notes · ${data.second.size} links" + if (components.size > 1) " · ${components.size} clusters" else ""
        PageTitle("Graph", stats)
        val noteWord = { n: Int -> if (n == 1) "note" else "notes" }
        val showPicker = linked.size > 1 || (linked.size == 1 && unlinked.isNotEmpty())
        if (showPicker) {
            Box(Modifier.padding(bottom = 10.dp)) {
                val label = when (view) {
                    "all" -> "All clusters"
                    "unlinked" -> "Unlinked · ${unlinked.size} ${noteWord(unlinked.size)}"
                    else -> linked[view.toInt()].let { "${it.label} · ${it.noteCount} ${noteWord(it.noteCount)}" }
                }
                Chip("$label  ▾", active = true) { picker = true }
                DropdownMenu(expanded = picker, onDismissRequest = { picker = false }) {
                    DropdownMenuItem(text = { Text("All clusters") }, onClick = { view = "all"; picker = false })
                    linked.forEachIndexed { i, c ->
                        DropdownMenuItem(text = { Text("${c.label} · ${c.noteCount} ${noteWord(c.noteCount)}") }, onClick = { view = i.toString(); picker = false })
                    }
                    if (unlinked.isNotEmpty()) {
                        DropdownMenuItem(text = { Text("Unlinked · ${unlinked.size} ${noteWord(unlinked.size)}") }, onClick = { view = "unlinked"; picker = false })
                    }
                }
            }
        }
        val shown = when (view) {
            "all" -> components
            "unlinked" -> unlinked
            else -> listOfNotNull(linked.getOrNull(view.toInt()))
        }
        val placed = remember(shown) { GraphLayout.layout(shown) }
        val edges = remember(shown) { shown.flatMap { it.edges } }
        Box(Modifier.weight(1f).fillMaxWidth().clip(Radius).background(t.surface).border(1.dp, t.border, Radius)) {
            GraphCanvas(placed, edges, placed.size <= 80) { p ->
                if (p.node.missing) nav.go(Routes.new(p.node.name)) else nav.go(Routes.note(p.id))
            }
        }
        Text(
            "Tap a dot to open its note. Hollow dots are notes that are linked to but not written yet — tap to create them." +
                (if (showPicker) " Pick a cluster above to see it full size." else "") + " Pinch to zoom.",
            color = t.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun GraphCanvas(
    placed: List<GraphLayout.Placed>,
    edges: List<io.github.chinmay28.thoughtmesh.core.mesh.GraphEdge>,
    labels: Boolean,
    onTap: (GraphLayout.Placed) -> Unit,
) {
    val t = LocalTokens.current
    val measurer: TextMeasurer = rememberTextMeasurer()
    var zoom by remember(placed) { mutableFloatStateOf(1f) }
    var pan by remember(placed) { mutableStateOf(Offset.Zero) }
    val byId = remember(placed) { placed.associateBy { it.id } }
    // The web's viewBox: the drawing's bounds, padded, with a floor so two dots don't fill the screen.
    val bounds = remember(placed) {
        val pad = 40.0
        var minX = placed.minOf { it.x } - pad
        var maxX = placed.maxOf { it.x } + pad
        var minY = placed.minOf { it.y } - pad
        var maxY = placed.maxOf { it.y } + pad
        if (maxX - minX < 480) { val g = (480 - (maxX - minX)) / 2; minX -= g; maxX += g }
        if (maxY - minY < 300) { val g = (300 - (maxY - minY)) / 2; minY -= g; maxY += g }
        doubleArrayOf(minX, minY, maxX - minX, maxY - minY)
    }
    val edgeColor = t.muted.copy(alpha = 0.4f)
    val nodeStroke = lerp(t.primary, t.primaryInk, 0.3f)
    Canvas(
        Modifier.fillMaxSize()
            .pointerInput(placed) {
                detectTransformGestures { _, p, z, _ ->
                    zoom = (zoom * z).coerceIn(0.5f, 6f)
                    pan += p
                }
            }
            .pointerInput(placed, zoom, pan) {
                detectTapGestures { tap ->
                    val scale = minOf(size.width / bounds[2], size.height / bounds[3]).toFloat() * zoom
                    val ox = (size.width - bounds[2].toFloat() * scale) / 2 + pan.x
                    val oy = (size.height - bounds[3].toFloat() * scale) / 2 + pan.y
                    val hit = placed.minByOrNull {
                        val dx = (it.x - bounds[0]).toFloat() * scale + ox - tap.x
                        val dy = (it.y - bounds[1]).toFloat() * scale + oy - tap.y
                        dx * dx + dy * dy
                    } ?: return@detectTapGestures
                    val dx = (hit.x - bounds[0]).toFloat() * scale + ox - tap.x
                    val dy = (hit.y - bounds[1]).toFloat() * scale + oy - tap.y
                    val reach = maxOf(hit.r.toFloat() * scale, 22.dp.toPx())
                    if (dx * dx + dy * dy <= reach * reach) onTap(hit)
                }
            },
    ) {
        val scale = minOf(size.width / bounds[2], size.height / bounds[3]).toFloat() * zoom
        val ox = (size.width - bounds[2].toFloat() * scale) / 2 + pan.x
        val oy = (size.height - bounds[3].toFloat() * scale) / 2 + pan.y
        withTransform({
            translate(ox, oy)
            scale(scale, scale, Offset.Zero)
            translate((-bounds[0]).toFloat(), (-bounds[1]).toFloat())
        }) {
            for (e in edges) {
                val a = byId[e.from] ?: continue
                val b = byId[e.to] ?: continue
                drawLine(edgeColor, Offset(a.x.toFloat(), a.y.toFloat()), Offset(b.x.toFloat(), b.y.toFloat()), strokeWidth = 1.5f)
            }
            for (p in placed) {
                val c = Offset(p.x.toFloat(), p.y.toFloat())
                if (p.node.missing) {
                    drawCircle(t.surface, p.r.toFloat(), c)
                    drawCircle(t.muted, p.r.toFloat(), c, style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 3f))))
                } else {
                    drawCircle(t.primary, p.r.toFloat(), c)
                    drawCircle(nodeStroke, p.r.toFloat(), c, style = Stroke(2f))
                }
                if (labels) {
                    val layout = measurer.measure(p.node.name, TextStyle(color = t.muted, fontSize = 12f.toSp()))
                    drawText(layout, topLeft = Offset(c.x - layout.size.width / 2f, c.y + p.r.toFloat() + 4f))
                }
            }
        }
    }
}
