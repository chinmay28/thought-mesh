package io.github.chinmay28.thoughtmesh.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import io.github.chinmay28.thoughtmesh.core.NoteName
import io.github.chinmay28.thoughtmesh.core.mesh.Folder
import io.github.chinmay28.thoughtmesh.core.mesh.NoteInfo
import io.github.chinmay28.thoughtmesh.core.mesh.RelativeTime
import io.github.chinmay28.thoughtmesh.core.mesh.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reads from the vault off the main thread, again whenever it changed or a key did. */
@Composable
fun <T> rememberLoad(phone: PhoneVault, vararg keys: Any?, block: suspend () -> T): State<Result<T>?> {
    val rev by phone.revision.collectAsState()
    return produceState<Result<T>?>(null, rev, *keys) {
        value = withContext(Dispatchers.IO) { runCatching { block() } }
    }
}

/** The person-readable message of a failure. */
fun Throwable.say(): String = message ?: javaClass.simpleName

/**
 * Home, as on the web (pages/NotesPage.tsx): the composer first — capture is
 * what the app is opened for — then the folders as a filter, search, and the
 * notes newest first.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotesScreen(phone: PhoneVault, nav: NavHostController, folder: String?, composeTick: Int) {
    val t = LocalTokens.current
    var filter by rememberSaveable(folder) { mutableStateOf(folder) }
    var query by rememberSaveable { mutableStateOf("") }
    val snapshot by rememberLoad(phone) { phone.mesh.snapshot() }
    val notes = snapshot?.getOrNull()?.notes
    val folders: List<Folder> = remember(snapshot) { snapshot?.getOrNull()?.folders().orEmpty() }
    var results by remember { mutableStateOf<List<SearchResult>?>(null) }
    val rev by phone.revision.collectAsState()

    // Debounced search; a blank query goes back to browsing.
    LaunchedEffect(query, rev) {
        val q = query.trim()
        if (q.isEmpty()) {
            results = null
            return@LaunchedEffect
        }
        delay(250)
        results = withContext(Dispatchers.IO) { runCatching { phone.mesh.search(q) }.getOrDefault(emptyList()) }
    }

    val shown = remember(notes, filter) {
        notes.orEmpty().filter { filter == null || it.dir.equals(filter, ignoreCase = true) }.sortedByDescending { it.mtimeMs }
    }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 14.dp, bottom = 96.dp)) {
        item { QuickCapture(phone, nav, filter, composeTick) }

        if (folders.any { it.path.isNotEmpty() }) {
            item {
                FlowRow(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("All", active = filter == null) { filter = null }
                    for (f in folders) {
                        if (f.path.isEmpty()) {
                            if (f.count > 0) Chip("Unfiled", active = filter == "", count = f.count) { filter = "" }
                        } else {
                            Chip(f.path, active = f.path.equals(filter, ignoreCase = true), count = f.count) { filter = f.path }
                        }
                    }
                    Chip("⋯ Manage") { nav.go(Routes.FOLDERS) }
                }
            }
        }

        item { SearchBar(query) { query = it } }

        snapshot?.exceptionOrNull()?.let { e -> item { Banner(e.say(), warn = true) } }

        val r = results
        when {
            r != null -> {
                item { SectionTitle(if (r.isEmpty()) "No matches" else "${r.size} match${if (r.size == 1) "" else "es"}") }
                items(r, key = { "s:" + it.path }) { hit ->
                    NoteCard(hit.name, onClick = { nav.go(Routes.note(hit.path)) }) {
                        Text(hit.snippet.ifEmpty { hit.path }, color = t.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            notes == null -> item { Text("Loading…", color = t.muted, modifier = Modifier.padding(top = 16.dp)) }

            shown.isEmpty() -> item {
                Column(Modifier.padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (filter != null) {
                        Text(if (filter == "") "Nothing unfiled yet." else "Nothing in “$filter” yet.", fontWeight = FontWeight.SemiBold, color = t.text)
                        Text("Open a note and file it there, or show every note.", color = t.muted, modifier = Modifier.padding(top = 6.dp).clickable { filter = null })
                    } else {
                        Text("Your mesh is empty.", fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = t.text)
                        Text(
                            "Write the first note above. Notes are plain markdown files — link them with [[double brackets]] and Thought Mesh keeps track of what connects to what.",
                            color = t.muted, modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }

            else -> {
                item {
                    val where = when (filter) {
                        null -> ""
                        "" -> " unfiled"
                        else -> " in “$filter”"
                    }
                    SectionTitle("${shown.size} note${if (shown.size == 1) "" else "s"}$where")
                }
                items(shown, key = { it.path }) { n -> NoteRow(n) { nav.go(Routes.note(n.path)) } }
            }
        }
    }
}

@Composable
fun NoteCard(name: String, onClick: () -> Unit, meta: @Composable () -> Unit) {
    CardBox(Modifier.padding(bottom = 8.dp), onClick = onClick) {
        Column {
            Text(name, fontWeight = FontWeight.SemiBold, color = LocalTokens.current.text, fontSize = 16.sp)
            Spacer(Modifier.size(2.dp))
            meta()
        }
    }
}

@Composable
private fun NoteRow(n: NoteInfo, onClick: () -> Unit) {
    val t = LocalTokens.current
    NoteCard(n.name, onClick) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // One chip: the folder is the category.
            if (n.dir.isNotEmpty()) {
                Text(
                    n.dir, fontSize = 11.sp, color = t.muted, maxLines = 1,
                    modifier = Modifier.border(1.dp, t.border, RoundedCornerShape(999.dp)).padding(horizontal = 7.dp),
                )
            }
            Text(RelativeTime.of(n.mtimeMs), fontSize = 12.sp, color = t.muted)
        }
    }
}

@Composable
private fun SearchBar(query: String, onChange: (String) -> Unit) {
    val t = LocalTokens.current
    Row(
        Modifier.fillMaxWidth().clip(Radius).background(t.surface).border(1.dp, t.border, Radius).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(TmIcons.Search, null, tint = t.muted, modifier = Modifier.size(18.dp))
        Box(Modifier.padding(start = 8.dp).weight(1f)) {
            if (query.isEmpty()) Text("Search notes…", color = t.muted, fontSize = 15.sp)
            BasicTextField(
                query, onChange, singleLine = true, textStyle = TextStyle(color = t.text, fontSize = 15.sp),
                cursorBrush = SolidColor(t.primary), modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) Icon(TmIcons.Close, "Clear", tint = t.muted, modifier = Modifier.size(18.dp).clickable { onChange("") })
    }
}

/**
 * The composer (components/QuickCapture.tsx): no name field — the first line
 * is the name — and Save keeps you in place for the next thought.
 */
@Composable
private fun QuickCapture(phone: PhoneVault, nav: NavHostController, folder: String?, composeTick: Int) {
    val t = LocalTokens.current
    var text by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf<NoteInfo?>(null) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(composeTick) { if (composeTick > 0) runCatching { focus.requestFocus() } }

    Column(Modifier.padding(bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 96.dp).clip(Radius).background(t.surface).border(1.dp, t.border, Radius)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            if (text.isEmpty()) Text("Write a note… the first line names it.", color = t.muted, fontSize = 16.sp)
            BasicTextField(
                text, { text = it }, textStyle = TextStyle(color = t.text, fontSize = 16.sp, lineHeight = 25.sp),
                cursorBrush = SolidColor(t.primary), modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        if (error.isNotEmpty()) Banner(error, warn = true)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton(if (busy) "Saving…" else "Save note", enabled = !busy && text.isNotBlank()) {
                busy = true
                error = ""
                val body = text
                scope.launch {
                    val r = withContext(Dispatchers.IO) {
                        runCatching { phone.notes.newFromBody(body) }
                    }
                    busy = false
                    r.onSuccess {
                        text = ""
                        saved = it
                        phone.changed()
                    }.onFailure { error = it.say() }
                }
            }
            val name = if (text.isNotBlank()) NoteName.fromBody(text) else ""
            when {
                name.isNotEmpty() -> Text(
                    buildAnnotatedString {
                        append("Saves as ")
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = t.text)) { append(name) }
                    },
                    color = t.muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )

                saved != null -> Text(
                    buildAnnotatedString {
                        append("Saved ")
                        withStyle(SpanStyle(color = t.primary, fontWeight = FontWeight.Medium)) { append(saved!!.name) }
                    },
                    color = t.muted, fontSize = 13.sp, modifier = Modifier.clickable { nav.go(Routes.note(saved!!.path)) },
                )

                else -> Text("Name it or file it in a folder →", color = t.primary, fontSize = 13.sp, modifier = Modifier.clickable { nav.go(Routes.new()) })
            }
        }
    }
}
