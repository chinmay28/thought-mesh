package io.github.chinmay28.thoughtmesh.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import io.github.chinmay28.thoughtmesh.core.mesh.Folder
import io.github.chinmay28.thoughtmesh.core.mesh.Merge
import io.github.chinmay28.thoughtmesh.core.mesh.Note
import io.github.chinmay28.thoughtmesh.core.mesh.NoteInfo
import io.github.chinmay28.thoughtmesh.core.mesh.NotFoundException
import io.github.chinmay28.thoughtmesh.core.mesh.RelativeTime
import io.github.chinmay28.thoughtmesh.core.mesh.StaleException
import io.github.chinmay28.thoughtmesh.core.mesh.VaultPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

private enum class SaveState { SAVED, SAVING, UNSAVED, CONFLICT, MERGED }

/**
 * One note (pages/NotePage.tsx): its folder, the rendered markdown with
 * wikilinks solid or dashed, Edit with autosave, and the linked mentions.
 *
 * A save says which version it was made against, so a sync that changed the
 * file meanwhile is caught: then the three ways out, as everywhere — load
 * theirs, keep mine, or merge (core/mesh/Merge, against the version the edit
 * started from), never a silent pick.
 */
@Composable
fun NoteScreen(phone: PhoneVault, nav: NavHostController, path: String, startEditing: Boolean) {
    val t = LocalTokens.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var note by remember(path) { mutableStateOf<Note?>(null) }
    var missing by remember(path) { mutableStateOf(false) }
    var error by remember(path) { mutableStateOf("") }
    var editing by remember(path) { mutableStateOf(startEditing) }
    var draft by remember(path) { mutableStateOf(TextFieldValue("")) }
    var save by remember(path) { mutableStateOf(SaveState.SAVED) }
    var mergeNotice by remember(path) { mutableStateOf<Int?>(null) }
    val baseMtime = remember(path) { mutableLongStateOf(0L) }
    var baseContent by remember(path) { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var all by remember { mutableStateOf<List<NoteInfo>>(emptyList()) }
    var folders by remember { mutableStateOf<List<Folder>>(emptyList()) }

    suspend fun load() {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val snap = phone.mesh.snapshot()
                Triple(phone.notes.get(path), snap.notes, snap.folders())
            }
        }
        r.onSuccess { (n, ns, fs) ->
            note = n
            all = ns
            folders = fs
            draft = TextFieldValue(n.content)
            baseMtime.longValue = n.info.mtimeMs
            baseContent = n.content
            save = SaveState.SAVED
            mergeNotice = null
            missing = false
        }.onFailure { if (it is NotFoundException) missing = true else error = it.say() }
    }

    suspend fun doSave(content: String, force: Boolean = false) {
        save = SaveState.SAVING
        val r = withContext(Dispatchers.IO) { runCatching { phone.notes.save(path, content, if (force) null else baseMtime.longValue) } }
        r.onSuccess { info ->
            baseMtime.longValue = info.mtimeMs
            baseContent = content
            note = note?.copy(info = info, content = content)
            save = SaveState.SAVED
            mergeNotice = null
            phone.changed()
        }.onFailure { save = if (it is StaleException) SaveState.CONFLICT else SaveState.UNSAVED.also { _ -> error = it.say() } }
    }

    LaunchedEffect(path) { load() }

    // A sync or the share sheet wrote meanwhile: reread, unless an edit is in flight.
    val rev by phone.revision.collectAsState()
    LaunchedEffect(rev) {
        if (!editing && note != null) {
            val fresh = withContext(Dispatchers.IO) { runCatching { phone.notes.get(path) }.getOrNull() }
            if (fresh != null && fresh != note) {
                note = fresh
                baseMtime.longValue = fresh.info.mtimeMs
                baseContent = fresh.content
                draft = TextFieldValue(fresh.content)
            } else if (fresh == null) {
                missing = true
            }
        }
    }

    // Autosave a beat after the last keystroke; a conflict or a marked merge waits for the person.
    LaunchedEffect(draft.text, editing, save) {
        val n = note ?: return@LaunchedEffect
        if (!editing || draft.text == n.content || save == SaveState.CONFLICT || save == SaveState.MERGED) return@LaunchedEffect
        save = SaveState.UNSAVED
        delay(900)
        doSave(draft.text)
    }

    // Leaving with unsaved words: they are written, not dropped.
    DisposableEffect(path) {
        onDispose {
            val n = note
            if (n != null && editing && draft.text != n.content && save != SaveState.CONFLICT && save != SaveState.MERGED) {
                runBlocking(Dispatchers.IO) { runCatching { phone.notes.save(path, draft.text, baseMtime.longValue) } }
                phone.changed()
            }
        }
    }

    if (missing) {
        val name = VaultPaths.nameOf(path)
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("“$name” doesn’t exist yet.", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = t.text)
            PrimaryButton("Create it", modifier = Modifier.padding(top = 12.dp)) { nav.go(Routes.new(name)) }
        }
        return
    }
    val n = note
    if (n == null) {
        Column(Modifier.padding(16.dp)) {
            if (error.isNotEmpty()) Banner(error, warn = true) else Text("Loading…", color = t.muted)
        }
        return
    }

    val wiki = remember(n) {
        val map = n.links.mapNotNull { l -> l.path?.let { l.target.lowercase() to it } }.toMap()
        WikiActions(
            resolve = { map[it.lowercase()] },
            open = { nav.go(Routes.note(it)) },
            create = { nav.go(Routes.new(it)) },
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp)) {
        // The head: folder, name, when; one primary action, the rest behind ⋯.
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                if (n.info.dir.isNotEmpty()) Text(n.info.dir + "/", color = t.muted, fontSize = 13.sp, fontFamily = Mono)
                Text(n.info.name, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = t.text)
                Text("edited ${RelativeTime.of(n.info.mtimeMs)}", color = t.muted, fontSize = 12.sp)
            }
            if (editing) {
                PrimaryButton("Done") {
                    scope.launch {
                        if (draft.text != n.content && save != SaveState.MERGED && save != SaveState.CONFLICT) doSave(draft.text)
                        if (save != SaveState.CONFLICT) editing = false
                    }
                }
            } else {
                PrimaryButton("Edit") { editing = true }
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(TmIcons.More, "More actions for this note", tint = t.muted) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Copy text") }, onClick = {
                        menu = false
                        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(n.info.name, if (editing) draft.text else n.content))
                        Toast.makeText(ctx, "Copied note text", Toast.LENGTH_SHORT).show()
                    })
                    DropdownMenuItem(text = { Text("Rename…") }, onClick = { menu = false; renaming = true })
                    DropdownMenuItem(text = { Text("Delete note…", color = t.danger) }, onClick = { menu = false; deleting = true })
                }
            }
        }

        // The folder, under the title: one chip, and the way to move it.
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (n.info.dir.isNotEmpty()) Chip(n.info.dir) { nav.notesIn(n.info.dir) }
            Row(
                Modifier.clip(RoundedCornerShape(999.dp)).background(t.primaryTint(0.16f))
                    .border(1.dp, androidx.compose.ui.graphics.lerp(t.border, t.primary, 0.45f), RoundedCornerShape(999.dp))
                    .clickable { moving = true }.padding(horizontal = 11.dp, vertical = 5.dp),
            ) {
                Text(if (n.info.dir.isEmpty()) "+ File in a folder" else "→ Move", color = t.onTint, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
        }

        if (error.isNotEmpty()) Banner(error, warn = true)

        if (save == SaveState.CONFLICT) {
            Banner("This note changed on this phone while you were editing — a sync, or another app.", warn = true) {
                PlainButton("Load theirs") { scope.launch { load() } }
                PlainButton("Keep mine") { scope.launch { doSave(draft.text, force = true) } }
                PrimaryButton("Merge") {
                    scope.launch {
                        val theirs = withContext(Dispatchers.IO) { runCatching { phone.notes.get(path) } }.getOrElse { error = it.say(); return@launch }
                        val m = Merge.merge(baseContent, draft.text, theirs.content, hasBase = true)
                        note = theirs
                        baseMtime.longValue = theirs.info.mtimeMs
                        baseContent = theirs.content
                        draft = TextFieldValue(m.text)
                        mergeNotice = m.conflicts
                        save = if (m.conflicts > 0) SaveState.MERGED else SaveState.UNSAVED
                        editing = true
                    }
                }
            }
        }
        mergeNotice?.let { c ->
            if (save != SaveState.CONFLICT) {
                if (c == 0) {
                    Banner("Both sets of edits were merged — nothing collided.")
                } else {
                    Banner(
                        "Merged, with $c ${if (c == 1) "region" else "regions"} both sides rewrote. Each is marked <<<<<<< mine … >>>>>>> theirs in the editor — delete the half you don’t want, then save.",
                        warn = true,
                    ) {
                        PrimaryButton(if (Merge.hasConflictMarkers(draft.text)) "Save anyway" else "Save merged note") { scope.launch { doSave(draft.text) } }
                    }
                }
            }
        }

        Box(Modifier.padding(top = 16.dp)) {
            if (editing) {
                Column {
                    EditorView(draft, { draft = it }, all, n.info.path)
                    Text(
                        when (save) {
                            SaveState.SAVED -> "Saved"
                            SaveState.SAVING -> "Saving…"
                            SaveState.UNSAVED -> "Unsaved changes"
                            SaveState.CONFLICT -> "Not saved — resolve the conflict above"
                            SaveState.MERGED -> "Merged — review the marked regions, then save"
                        },
                        color = t.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            } else if (n.content.isBlank()) {
                Text("This note is empty — start writing.", color = t.muted, modifier = Modifier.clickable { editing = true })
            } else {
                MarkdownView(n.content, wiki)
            }
        }

        // Linked mentions.
        HorizontalDivider(color = t.border, modifier = Modifier.padding(top = 28.dp))
        SectionTitle("Linked mentions" + if (n.backlinks.isNotEmpty()) " (${n.backlinks.size})" else "")
        if (n.backlinks.isEmpty()) {
            Text("No other note links here yet. Reference this one as [[${n.info.name}]] and it will show up.", color = t.muted, fontSize = 14.sp)
        } else {
            for (b in n.backlinks) {
                NoteCard(b.name + if (b.count > 1) "  ×${b.count}" else "", onClick = { nav.go(Routes.note(b.path)) }) {
                    Text(b.snippet, color = t.muted, fontSize = 13.sp)
                }
            }
        }
        Box(Modifier.heightIn(min = 72.dp))
    }

    if (renaming) {
        var entered by remember { mutableStateOf(n.info.path.removeSuffix(".md")) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename note") },
            text = {
                Column {
                    Text("Folders allowed, e.g. “ideas/New name”. Links to it are updated everywhere.", color = t.muted, fontSize = 13.sp)
                    TextInput(entered, { entered = it }, Modifier.padding(top = 10.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    renaming = false
                    if (entered.isBlank() || entered == n.info.path.removeSuffix(".md")) return@TextButton
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { phone.mesh.rename(n.info.path, entered) } }
                            .onSuccess { (info, _) ->
                                phone.changed()
                                nav.navigate(Routes.note(info.path)) { popUpTo(nav.currentBackStackEntry!!.destination.id) { inclusive = true } }
                            }
                            .onFailure { error = it.say() }
                    }
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }

    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete “${n.info.name}”?") },
            text = { Text("The markdown file is removed.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    editing = false
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { phone.vault.delete(n.info.path) } }
                            .onSuccess { phone.changed(); nav.tab(Routes.notes()) }
                            .onFailure { error = it.say() }
                    }
                }) { Text("Delete", color = t.danger) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
        )
    }

    if (moving) {
        FolderPicker(
            current = n.info.dir,
            known = folders,
            onDismiss = { moving = false },
        ) { dest ->
            moving = false
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { phone.mesh.moveNote(n.info.path, dest) } }
                    .onSuccess { (info, _) ->
                        phone.changed()
                        nav.navigate(Routes.note(info.path)) { popUpTo(nav.currentBackStackEntry!!.destination.id) { inclusive = true } }
                    }
                    .onFailure {
                        error = if (it is io.github.chinmay28.thoughtmesh.core.mesh.ExistsException) "A note called “${n.info.name}” is already in that folder." else it.say()
                    }
            }
        }
    }
}

/** components/FolderPicker.tsx: the folders there are, the root, or a new one. */
@Composable
fun FolderPicker(current: String, known: List<Folder>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val t = LocalTokens.current
    var typed by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (current.isEmpty()) "File in a folder" else "Move to a folder") },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item {
                    Text("A note’s folder is its category — it has one, and this is it.", color = t.muted, fontSize = 13.sp)
                    TextInput(typed, { typed = it }, Modifier.padding(vertical = 10.dp), placeholder = "New folder, e.g. ideas or Reading/2026")
                }
                if (current.isNotEmpty()) {
                    item { PickRow("Unfiled (the vault root)", false) { onPick("") } }
                }
                items(known.filter { it.path.isNotEmpty() }) { f ->
                    PickRow(f.path, f.path == current) { onPick(f.path) }
                }
            }
        },
        confirmButton = { TextButton(enabled = typed.isNotBlank(), onClick = { onPick(typed.trim()) }) { Text("Move here") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Leave it where it is") } },
    )
}

@Composable
private fun PickRow(label: String, current: Boolean, onClick: () -> Unit) {
    val t = LocalTokens.current
    Text(
        label + if (current) "  (here now)" else "", color = if (current) t.muted else t.text,
        modifier = Modifier.fillMaxWidth().clickable(enabled = !current, onClick = onClick).padding(vertical = 10.dp),
    )
}

/** `.field__input`. */
@Composable
fun TextInput(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "", mono: Boolean = false) {
    val t = LocalTokens.current
    Box(modifier.fillMaxWidth().clip(Radius).background(t.surface).border(1.dp, t.border, Radius).padding(horizontal = 12.dp, vertical = 10.dp)) {
        if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = t.muted, fontSize = 15.sp)
        BasicTextField(
            value, onChange, singleLine = true,
            textStyle = TextStyle(color = t.text, fontSize = 15.sp, fontFamily = if (mono) Mono else null),
            cursorBrush = SolidColor(t.primary), modifier = Modifier.fillMaxWidth(),
        )
    }
}
