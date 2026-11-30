package io.github.chinmay28.thoughtmesh.phone

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import io.github.chinmay28.thoughtmesh.core.mesh.VaultArchive
import io.github.chinmay28.thoughtmesh.core.sync.CloudSettings
import io.github.chinmay28.thoughtmesh.core.sync.CloudSync
import io.github.chinmay28.thoughtmesh.core.sync.Conflict
import io.github.chinmay28.thoughtmesh.core.sync.ConflictDetail
import io.github.chinmay28.thoughtmesh.core.sync.Dropbox
import io.github.chinmay28.thoughtmesh.core.sync.Iso
import io.github.chinmay28.thoughtmesh.core.sync.RemoteFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * pages/SyncPage.tsx for the phone: two-way Dropbox sync (core/sync — the
 * server's engine, ported), its conflicts with all three ways out, the
 * pre-sync backups, and the vault as a zip in and out.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncScreen(phone: PhoneVault, nav: NavHostController) {
    val t = LocalTokens.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sync = phone.sync
    var tick by remember { mutableIntStateOf(0) }
    data class View(val settings: CloudSettings, val hasKey: Boolean, val conflicts: List<Conflict>, val backups: List<io.github.chinmay28.thoughtmesh.core.sync.Backup>)
    val loaded by rememberLoad(phone, tick) { View(sync.settings(), sync.credentials() != null, sync.conflicts(), sync.backups()) }
    var busy by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var appKey by remember { mutableStateOf("") }
    var appSecret by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var awaitingCode by remember { mutableStateOf(false) }
    var browsing by remember { mutableStateOf<Pair<String, List<RemoteFolder>>?>(null) }
    var resolving by remember { mutableStateOf<ConflictDetail?>(null) }
    var importing by remember { mutableStateOf<Uri?>(null) }
    var restoring by remember { mutableStateOf<String?>(null) }

    fun act(label: String, work: suspend () -> String?) {
        busy = label
        error = ""
        scope.launch {
            val r = runCatching { work() }
            busy = ""
            r.onSuccess { msg -> if (msg != null) notice = msg }.onFailure { error = it.say() }
            tick++
        }
    }

    suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) act("export") {
            io { ctx.contentResolver.openOutputStream(uri)!!.use { VaultArchive.write(phone.vault, it) } }
            "Exported the vault."
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> importing = uri }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        PageTitle("Sync")
        Text(
            "Keep this phone’s vault and a folder in your Dropbox in step: edits on either side come across, deletions too, and a note changed in both places waits for you to choose — nothing is overwritten.",
            color = t.muted, fontSize = 14.sp,
        )
        if (error.isNotEmpty()) Banner(error, warn = true)
        if (notice.isNotEmpty()) Banner(notice)

        val v = loaded?.getOrNull()
        if (v == null) {
            loaded?.exceptionOrNull()?.let { Banner(it.say(), warn = true) } ?: Text("Loading…", color = t.muted)
            return@Column
        }
        val s = v.settings

        SectionTitle("Dropbox")
        when {
            !v.hasKey -> CardBox {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Set up Dropbox", fontWeight = FontWeight.SemiBold, color = t.text)
                    Text(
                        "Thought Mesh ships no Dropbox identity: register a Dropbox app of your own (scoped access, files.content.read and .write, account_info.read) and paste its App key here. The secret is optional.",
                        color = t.muted, fontSize = 13.sp,
                    )
                    Text(Dropbox.SETUP_URL, color = t.primary, fontSize = 13.sp, modifier = Modifier.clickable { open(ctx, Dropbox.SETUP_URL) })
                    TextInput(appKey, { appKey = it }, placeholder = "App key", mono = true)
                    TextInput(appSecret, { appSecret = it }, placeholder = "App secret (optional)", mono = true)
                    PrimaryButton("Save", enabled = appKey.isNotBlank() && busy.isEmpty()) {
                        act("key") { io { sync.setCredentials(appKey, appSecret) }; "Saved. Now connect your account." }
                    }
                }
            }

            !s.connected -> CardBox {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Connect Dropbox", fontWeight = FontWeight.SemiBold, color = t.text)
                    Text(
                        "Dropbox opens in the browser; approve, and it shows a code. Copy it, come back, and paste it here.",
                        color = t.muted, fontSize = 13.sp,
                    )
                    PrimaryButton(if (awaitingCode) "Open Dropbox again" else "Connect Dropbox", enabled = busy.isEmpty()) {
                        act("connect") {
                            val url = io { sync.startConnect() }
                            awaitingCode = true
                            open(ctx, url)
                            null
                        }
                    }
                    if (awaitingCode) {
                        TextInput(code, { code = it }, placeholder = "Paste the code", mono = true)
                        PrimaryButton("Finish connecting", enabled = code.isNotBlank() && busy.isEmpty()) {
                            act("complete") {
                                val set = io { sync.completeConnect(code) }
                                awaitingCode = false
                                code = ""
                                "Connected as ${set.accountLabel}. Choose a folder for the vault."
                            }
                        }
                    }
                    TextButton(onClick = { act("forget") { io { sync.clearCredentials() }; null } }) { Text("Use a different app key", color = t.muted) }
                }
            }

            else -> CardBox {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Connected · ${s.accountLabel}", fontWeight = FontWeight.SemiBold, color = t.text)
                    Row {
                        Text("Folder  ", color = t.muted, fontSize = 13.sp)
                        Text(s.folderPath ?: "not chosen yet", fontFamily = Mono, fontSize = 13.sp, color = t.text)
                    }
                    PlainButton(if (s.folderId == null) "Choose a folder" else "Change folder", enabled = busy.isEmpty()) {
                        act("browse") { browsing = "" to io { sync.listFolders("") }; null }
                    }
                    if (s.folderId != null) {
                        Text("Sync automatically", color = t.muted, fontSize = 13.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (f in CloudSettings.FREQUENCIES) {
                                Chip(f.replaceFirstChar { it.uppercase() }, active = s.frequency == f) {
                                    act("freq") { io { sync.update(frequency = f) }; null }
                                }
                            }
                        }
                        if (s.frequency != CloudSettings.FREQ_OFF) {
                            Text("Runs when the app is open and a sync is due" + (s.nextRunAt?.let { " — next ${when_(it)}" } ?: "") + ".", color = t.muted, fontSize = 12.sp)
                        }
                        PrimaryButton(if (busy == "sync") "Syncing…" else "Sync now", enabled = busy.isEmpty()) {
                            act("sync") {
                                val r = io { sync.sync() }
                                phone.changed()
                                describe(r)
                            }
                        }
                    }
                    s.lastRunAt?.let { at ->
                        val res = s.lastResult
                        Text(
                            "Last run ${when_(at)}" + (if (s.lastStatus == CloudSettings.STATUS_ERROR) " — failed: ${s.lastError}" else "") +
                                (res?.let { " · ${it.uploaded} up, ${it.downloaded} down, ${it.deletedLocal + it.deletedRemote} deleted, ${it.unchanged} in step" } ?: ""),
                            color = if (s.lastStatus == CloudSettings.STATUS_ERROR) t.warnInk else t.muted, fontSize = 12.sp,
                        )
                    }
                    TextButton(onClick = { act("disconnect") { io { sync.disconnect() }; "Disconnected. Nothing in the vault changed." } }) {
                        Text("Disconnect", color = t.danger)
                    }
                }
            }
        }

        if (v.conflicts.isNotEmpty()) {
            SectionTitle("Needs a decision (${v.conflicts.size})")
            for (c in v.conflicts) {
                NoteCard(c.path, onClick = {
                    act("detail") { resolving = io { sync.conflictDetail(c.path) }; null }
                }) {
                    Text(
                        when {
                            c.localMissing -> "Deleted here, edited in Dropbox"
                            c.remoteMissing -> "Edited here, deleted in Dropbox"
                            else -> "Changed here and in Dropbox"
                        },
                        color = t.muted, fontSize = 13.sp,
                    )
                }
            }
        }

        SectionTitle("The vault as a zip")
        Text(
            "The same layout a Thought Mesh server keeps: every note at its path. Unzip an export into a server’s vault folder to carry the notes over, or import a server’s (or Obsidian’s) vault here. An import replaces this phone’s vault, and backs it up first.",
            color = t.muted, fontSize = 13.sp,
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PlainButton("Export (.zip)", enabled = busy.isEmpty()) { export.launch("thought-mesh-vault.zip") }
            PlainButton("Import…", enabled = busy.isEmpty()) { pick.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
        }

        if (v.backups.isNotEmpty()) {
            SectionTitle("Backups on this phone")
            Text("Taken before a sync or an import changed anything here. Restoring one is itself backed up first.", color = t.muted, fontSize = 13.sp)
            for (b in v.backups) {
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text(b.name, fontFamily = Mono, fontSize = 12.sp, color = t.text, modifier = Modifier.weight(1f).padding(top = 8.dp))
                    TextButton(onClick = { restoring = b.name }) { Text("Restore") }
                }
            }
        }
        Box(Modifier.heightIn(min = 72.dp))
    }

    browsing?.let { (at, folders) ->
        AlertDialog(
            onDismissRequest = { browsing = null },
            title = { Text(if (at.isEmpty()) "Dropbox" else at, fontFamily = Mono) },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    if (folders.isEmpty()) Text("No folders here.", color = t.muted)
                    for (f in folders) {
                        Text(
                            "▸ " + f.name, color = t.text,
                            modifier = Modifier.fillMaxWidth().clickable { act("browse") { browsing = f.id to io { sync.listFolders(f.id) }; null } }.padding(vertical = 10.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = at.isNotEmpty(), onClick = {
                    browsing = null
                    act("folder") { io { sync.update(folderId = at, folderPath = at) }; "The vault syncs with $at." }
                }) { Text("Use this folder") }
            },
            dismissButton = { TextButton(onClick = { browsing = null }) { Text("Cancel") } },
        )
    }

    resolving?.let { d -> ResolveDialog(d, onDismiss = { resolving = null }) { how, merged ->
        resolving = null
        act("resolve") {
            io { sync.resolve(d.conflict.path, how, merged) }
            phone.changed()
            "Settled ${d.conflict.path}: both sides now hold the same version."
        }
    } }

    importing?.let { uri ->
        AlertDialog(
            onDismissRequest = { importing = null },
            title = { Text("Replace this phone’s vault?") },
            text = { Text("Afterwards the vault holds exactly what the zip holds. What is there now is saved as a backup beside it first, and Dropbox sync starts afresh.") },
            confirmButton = {
                TextButton(onClick = {
                    importing = null
                    act("import") {
                        val (n, backup) = io { ctx.contentResolver.openInputStream(uri)!!.use { sync.importArchive(it) } }
                        phone.changed()
                        "Imported $n file${if (n == 1) "" else "s"}. The previous vault is $backup."
                    }
                }) { Text("Replace", color = t.danger) }
            },
            dismissButton = { TextButton(onClick = { importing = null }) { Text("Cancel") } },
        )
    }

    restoring?.let { name ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text("Restore $name?") },
            text = { Text("The vault is put back as it was then. What is there now is backed up first.") },
            confirmButton = {
                TextButton(onClick = {
                    restoring = null
                    act("restore") {
                        val n = io { sync.restoreBackup(name) }
                        phone.changed()
                        "Restored $n file${if (n == 1) "" else "s"}."
                    }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text("Cancel") } },
        )
    }
}

/** The three ways out, each ending with both sides holding the same bytes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResolveDialog(d: ConflictDetail, onDismiss: () -> Unit, onResolve: (CloudSync.Resolution, String) -> Unit) {
    val t = LocalTokens.current
    var merged by remember(d) { mutableStateOf(d.merged) }
    var merging by remember(d) { mutableStateOf(false) }
    val c = d.conflict
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(c.path, fontFamily = Mono, fontSize = 15.sp) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    when {
                        c.localMissing -> "You deleted this note here; it was edited in Dropbox. Keep the deletion, or take the edited version back."
                        c.remoteMissing -> "It was deleted in Dropbox; you edited it here. Keep your version, or let the deletion stand."
                        !d.mergeable -> "Both sides changed it, and it can’t be merged (it isn’t text, or it is too big). Keep one version."
                        d.mergeConflicts == 0 -> "Both sides changed it, in different places — the merge below combines both, with nothing to decide."
                        else -> "Both sides changed it. The merge below keeps everything it can; ${d.mergeConflicts} region${if (d.mergeConflicts == 1) "" else "s"} both sides rewrote are marked — delete the half you don’t want."
                    },
                    color = t.muted, fontSize = 13.sp,
                )
                if (d.mergeable) {
                    if (merging) {
                        Box(Modifier.fillMaxWidth().clip(Radius).background(t.surface).border(1.dp, t.border, Radius).padding(10.dp)) {
                            BasicTextField(
                                merged, { merged = it },
                                textStyle = TextStyle(fontFamily = Mono, fontSize = 12.sp, color = t.text),
                                cursorBrush = SolidColor(t.primary), modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else {
                        Text("This phone", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = t.text)
                        Text(d.local.take(1200), fontFamily = Mono, fontSize = 11.sp, color = t.muted)
                        Text("Dropbox", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = t.text)
                        Text(d.remote.take(1200), fontFamily = Mono, fontSize = 11.sp, color = t.muted)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PlainButton(if (c.localMissing) "Keep the deletion" else "Keep mine") { onResolve(CloudSync.Resolution.KEEP_LOCAL, "") }
                    PlainButton(if (c.remoteMissing) "Let it be deleted" else "Take theirs") { onResolve(CloudSync.Resolution.KEEP_REMOTE, "") }
                    if (d.mergeable) {
                        if (merging) {
                            PrimaryButton("Save the merge") { onResolve(CloudSync.Resolution.MERGE, merged) }
                        } else {
                            PrimaryButton("Merge…") { merging = true }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}

private fun describe(r: io.github.chinmay28.thoughtmesh.core.sync.SyncResult): String {
    val parts = ArrayList<String>()
    if (r.uploaded > 0) parts += "${r.uploaded} up"
    if (r.downloaded > 0) parts += "${r.downloaded} down"
    if (r.deletedLocal + r.deletedRemote > 0) parts += "${r.deletedLocal + r.deletedRemote} deleted"
    if (r.conflicts.isNotEmpty()) parts += "${r.conflicts.size} needing a decision"
    if (r.failed > 0) parts += "${r.failed} failed (${r.error})"
    return "Synced — " + (if (parts.isEmpty()) "everything was already in step" else parts.joinToString(", ")) + "."
}

private fun when_(iso: String): String =
    Iso.parse(iso)?.withZoneSameInstant(java.time.ZoneId.systemDefault())?.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)) ?: iso

private fun open(ctx: android.content.Context, url: String) {
    runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { Toast.makeText(ctx, "No app on this phone opens that link.", Toast.LENGTH_SHORT).show() }
}
