# Thought Mesh for Android

One app, two places your notes can be:

- **Connect to a server** — Thought Mesh runs on another machine, a Raspberry
  Pi or a home server, and every device shares its vault. The phone shows the
  server's own web client, as a browser would, and adds a few things a
  browser can't.
- **Run on this phone** — Thought Mesh as a native app, with the vault in the
  app's private storage: a folder of plain markdown files, the same files a
  server keeps. No other machine, and no server running in the background.
  Dropbox sync shares it with your other devices; a zip export moves it
  anywhere.

Download: **[`thought-mesh.apk`](https://github.com/chinmay28/thought-mesh/releases/latest/download/thought-mesh.apk)**
from the latest release (Android 10 or newer). Allow your browser to install
apps when Android asks. Each release is signed with the same key, so a newer
APK installs over the old one and keeps your settings and notes.

## First run

The first screen asks where your notes are: two cards, then **Continue**.
The version is in small text under it; the badge at the bottom is the
developer's — tap it.

**Connect to a server.** Type the address, or tap **Find on this network**:
servers on the same Wi-Fi answer with their name and address (Thought Mesh
answers a UDP broadcast on port 8882 — see `--discovery-port`; a server bound
to `127.0.0.1` never answers). An address without `http://` means plain HTTP
on Thought Mesh's port, 8881: `pi.local` is `http://pi.local:8881`. An
`https://` address over Tailscale Serve or a reverse proxy works too; a private
CA works once it is installed in Android's settings.

**Run on this phone.** The phone's own Thought Mesh opens, on its own vault.
If you used the earlier app's "keep the notes on this phone" (which ran the
server on the phone), your notes and your Dropbox connection are still there:
the native app reads the same folder and the same settings file.

## Switching between the two

Switching is one tap, instant, and changes nothing but which one opens. The
phone's vault and the server address are each kept exactly as they were.

- **On the phone**, the top bar says **On this phone**. Its ⋯ menu has **Use
  the server · *address*** (or **Use a server…** when none is set yet).
- **On a server**, the strip above the page says **Server · *address***, with
  **Use this phone** beside it.
- **Long-press the app icon** for **Switch to server** / **Switch to phone**.
- **Settings → Run on this phone** does the same.

Switching to a server for the first time asks for its address (the same
address and discovery screen as the first run). Back from there leaves the
phone's app exactly as it was; only an address that works switches.

## On a server

It is the same app as in a browser: notes, wikilinks and backlinks, folders,
the graph, Today, version history and Sync. **App settings** is the ⚙ in the
page's header, inside the app only. Links to other sites open in your
browser — Dropbox's sign-in included. If the server can't be reached, the
screen offers **Retry**, **Use this phone instead** and **App settings**.

## On the phone

The same pages as the web client, under the same names, in the same colours:

- **Notes** — the composer first (the first line names the note; **Save
  note** keeps you there for the next thought), the folders as a filter,
  search across names and text, and every note newest first.
- **A note** — its folder, the rendered markdown (a single newline is a line
  break; frontmatter is not shown), wikilinks solid when the note exists and
  dashed when it doesn't (tap to create it), and its **Linked mentions** with
  the line each mention is on. **Edit** opens the editor: plain markdown, a
  formatting toolbar, and `[[` brings up the notes to link to. It saves a
  moment after you stop typing. ⋯ has **Copy text**, **Rename…** (links to
  it are rewritten everywhere) and **Delete note…**; **File in a folder** /
  **Move** under the title moves it — a note's folder is its category.
- **Folders** — rename one (everything in it moves and links follow) or
  remove one (its notes move up a level; nothing is ever deleted).
- **Graph** — notes as dots, wikilinks as threads, hollow dashed dots for notes
  linked to but not written yet. Pinch to zoom, drag to pan, tap to open.
- **Today** — `journal/YYYY-MM-DD.md`, created on the day's first visit.
- **Sync** — Dropbox, backups and the zip (below).

If a note changes underneath the editor (a sync brought a new version down),
saving stops and offers the same three ways out as the web client: **Load
theirs**, **Keep mine** or **Merge** — edits to different parts combine, and
only lines both sides rewrote are marked for you to settle.

### Dropbox sync

The same two-way sync a server runs, ported to the phone: edits on either
side come across, deletions too, and a note changed in both places waits on
the Sync page with **Keep mine**, **Take theirs** and **Merge…** — nothing is
overwritten. Point the phone and a server at the same Dropbox folder and they
share one vault.

1. Register a Dropbox app of your own (scoped access, `files.content.read`,
   `files.content.write`, `account_info.read`) at
   dropbox.com/developers/apps — Thought Mesh ships no Dropbox identity — and
   paste its **App key** on the Sync page.
2. **Connect Dropbox**: Dropbox opens in the browser; approve, copy the code
   it shows, and paste it back.
3. Choose the folder, and **Sync now** or a schedule. A scheduled sync runs
   when the app is opened and one is due.

Before a sync replaces or deletes anything on the phone, the vault is zipped
beside it — listed under **Backups on this phone**, each restorable.

### The vault as a zip

**Export** writes every note at its path, the layout a server keeps: unzip it
into a server's vault folder and it is that server's vault. **Import…** takes
an export, a server's pre-sync backup or a zipped Obsidian vault, and
replaces the phone's vault with it — backing up what was there first.

### Where things are

The vault is a plain folder of markdown files in the app's private storage;
the Dropbox settings, tokens, sync state and backups sit *beside* it, never
inside it, as on a server. Uninstalling the app deletes them — sync or
export first if the notes matter.

### Not in the phone app yet

- **Version history** — it is git, and a phone has none. The pre-sync backups
  are the undo.
- **Syncing on a schedule while the app is closed** — a due sync runs when
  the app opens.
- **Dropbox sign-in by redirect** — the phone uses the paste-a-code sign-in.
- **"Add backlinks" mode, "Copy as code", and attachments** — attachments sync
  and export with the vault, but only markdown is shown.

Connect to a server for these; the phone's vault is kept as it is.

## Both modes

- **Share to Thought Mesh.** Share text or a link from any app and pick
  Thought Mesh: **New note** (named from the first line — a shared page's
  title — exactly as the composer names one) or **Add to today's note** (a new
  paragraph at the end of `journal/YYYY-MM-DD.md`, created if needed). It goes
  to wherever the app is pointed — the server, or the phone's vault — and the
  note opens afterwards. An edit to today's note made at the same moment is
  kept; yours goes after it.
- **Shortcuts.** Long-press the app icon for **Today**, **New note** (the
  composer, with the keyboard up), **Settings** and the mode switch.

## Settings

| Setting | What it does |
| --- | --- |
| Run on this phone | Switch between a server and the phone; each keeps its own state |
| Server address / Find servers | The server, kept while you use the phone |
| Not in the phone app yet | The list above |

How the app is built is in [`apps/android/README.md`](../apps/android/README.md).
