# Changelog

Release notes, newest first. The version is `vYEAR.MONTH.PATCH`: YEAR.MONTH is
the month of the release commit (its committer date) and PATCH the
repository's commit count, so every commit has a version and none is written
by hand (`node scripts/version.mjs` prints it).

A `## <version>` section here is what releases a commit: the release workflow
(`.github/workflows/release.yml`) publishes when a push to `main` — or a `v*`
tag — is a commit whose version has a section, and uses that section as the
release body. A push without one is an ordinary commit; a tag without one
fails. Work in progress goes under `## Unreleased`, which never matches a
version; rename it to the version when cutting the release. Keep the format:

```
## v2026.11.42 — short title

- bullet points
```

## Unreleased

- **Linking a note no longer throws you to the top of it.** Picking a `[[`
  suggestion, or using a toolbar button, part-way down a long note scrolled
  the page away from where you were typing; it now stays put.
- **The `[[` suggestions appear where you are.** They hang under the toolbar,
  which follows you down the note, instead of sitting at the top of the editor
  out of sight — and showing them no longer nudges the text down.

## v2026.12.26 — Settings instead of the strip

- **Android: the strip above the page is gone; its job is in Settings.** The
  page now fills the screen. Which Thought Mesh the app shows — this phone,
  or the server in use — and the one-tap **Switch to this phone** /
  **Switch to *server*** are the first section of the app's Settings
  (*Where your notes are*), next to **Servers**; switching closes Settings
  and opens the other one, and still moves nothing. The launcher shortcuts
  (including **Settings** and the switch) are unchanged. Against a server
  whose page has no ⚙ of its own (one older than that button), the app shows
  a small settings button in the page's header, so Settings is always one
  tap away; a newer page tells the app it has its ⚙ and gets nothing drawn
  over it.

## v2026.12.25 — several servers with failover on Android

- **Android: several servers, with automatic failover.** Settings → Servers
  holds a list of Thought Mesh servers instead of one address — add, edit,
  name, remove, reorder, and pick the one to use. While the app is open it
  checks the server in use every 15 seconds; when it stops answering (twice
  in a row), the app opens the first server further down the list that does,
  says so on screen and in a notification, and records it in **Failover
  history** (the last 20). If none answers it keeps trying all of them. It
  never moves back by itself. Sharing text to Thought Mesh falls back the same
  way, and says *not saved* if no server answers. An existing server address
  becomes the list's only entry on update.

## v2026.12.24 — sync with another Thought Mesh

- **Sync one Thought Mesh with another.** On the Sync page of either one, type
  the other's address (`pi.local`, `192.168.1.5:8881`) and the two vaults are
  kept the same from then on — notes, folders and attachments, checked every
  half minute. The other one needs nothing set. Each keeps working by itself
  while the other is off or out of reach, and they catch up when it is back:
  edits, new notes, renames and deletions all cross, in both directions.
- **A note changed on both while they were apart is asked about, on both.**
  Neither version is overwritten. The Sync page of either one lists it with
  the same three ways out as everywhere else — keep mine, use theirs, merge —
  and every other page shows a prompt until it is settled. An answer given on
  one settles it on both, also when the other is off at the time.
- Works in the browser, the installed PWA and the Android app alike (it is the
  server's doing; the page only shows it). A phone running its own Thought
  Mesh can pair with a server without being shared on the network, because
  only the one that was given the address ever opens a connection.
- Before a sync changes anything in a vault, that vault's history gets a
  commit (or, where there is no git — a phone — a zip beside the settings, at
  most one an hour), on whichever side is about to change.
- New `--peer-settings` flag / `THOUGHTMESH_PEER_SETTINGS`: where this is
  kept. The default is beside the cloud settings, outside the vault.
- Dropbox sync is unchanged and independent of this; the two share an engine
  (`cloud.Engine`) and nothing else.

## v2026.12.23 — one-tap switching on Android

- **Android: switch between a server and the phone in one tap.** A thin strip
  above the page shows which Thought Mesh you are on, with **Switch** to the
  other; long-press the icon for the same as a shortcut. Each mode keeps its
  address and notes; nothing moves.

## v2026.11.21 — Thought Mesh for Android

**Downloads:** [`thought-mesh.apk`](https://github.com/chinmay28/thought-mesh/releases/latest/download/thought-mesh.apk)
(Android 10+, always at `…/releases/latest/download/thought-mesh.apk`), and
the server as `thoughtmesh-linux-arm64` / `thoughtmesh-linux-amd64` as before;
`SHA256SUMS` covers them all.

- **Thought Mesh for Android.** One app, two ways to run. *Connect to a
  server*: your Thought Mesh on a Pi or a home server, opened in the app —
  type its address or tap **Find on this network**. *Keep the notes on this
  phone*: the whole server runs on the phone, with the vault as plain
  markdown files in the app's private storage and the Dropbox settings beside
  it, never in it. Version history is off on a phone (it needs git); Dropbox
  sync is how a phone vault is backed up and shared, with the usual zip
  backup before any sync that would change a note. *Serve other devices on
  this network* lets a laptop open the phone's notes. See
  [`docs/android.md`](docs/android.md).
- **Share to Thought Mesh.** Text or a link shared from any Android app
  becomes a new note (named from its first line, as the composer does) or a
  new paragraph in today's journal note — created if it isn't there, and
  never overwriting an edit made at the same moment. Long-press the app icon
  for **Today**, **New note** and **Settings**. Inside the app the page's
  header has a ⚙ for the app's own settings; a browser sees no change.
- **The server answers "Find on this network"** on UDP 8882
  (`--discovery-port`, 0 turns it off; `--name` sets what it is listed as),
  only to private addresses and never when bound to loopback. It also reads
  `THOUGHTMESH_DNS_FILE`/`THOUGHTMESH_DNS`/`THOUGHTMESH_TZ` where a host has
  no `/etc/resolv.conf` or zone of its own (the phone); unset, nothing changes.
- **The version's month comes from the commit.** `vYEAR.MONTH` is now the
  month of the commit being built, so nothing is bumped by hand and a rebuild
  of an old commit still names what it shipped as. Releases are cut by a
  `## <version>` section in this file on `main`, as well as by a tag.

- **One line uninstalls, too.** The quick-start installer takes
  `--uninstall` (`curl … | sudo bash -s -- --uninstall`): it stops and
  removes the service and the installed code, and leaves the vault, its
  history, cloud sync settings and backups where they are, with the command
  to delete them printed at the end. Running it twice, or with nothing
  installed, is harmless.

- **The graph draws each cluster properly.** A vault is rarely one connected
  web — it's several clusters plus a few notes that link to nothing. One force
  layout over all of that let the clusters repel each other into the corners,
  and fitting the result on screen shrank every one of them to dust. Each
  connected cluster now gets its own layout at full size, tiled side by side.
  A picker above the graph (shown when there's a real choice) focuses one
  cluster — named for its best-connected note — or the unlinked strays, or
  shows everything at once.

- **Folders and categories are now one thing: a note's folder is its
  category.** A note used to be able to sit in `Money/` *and* carry a "Money"
  category, which showed the same word twice on the same card with nothing to
  tell the two apart — and "rename" meant different things depending on which
  one you touched. The folder won, because it was already real: `ls`, `grep`
  and Obsidian all see it, and it travels with the file with no metadata to
  keep in step.

  **Your existing categories are converted on the next start.** Each note
  carrying `categories:` moves into a folder named for its first one and loses
  the frontmatter key. A note with several keeps the first — a file lives in
  one directory — and the server's log names every category it had to drop, and
  every note it left alone because the destination name was taken. History is
  checkpointed first, so the whole rearrangement is one entry you can roll
  back. Any other frontmatter your notes carry is copied through untouched.

  The trade is deliberate: **one category per note**. Many-per-note grouping
  belongs to tags (`#tag`), which are still on the list and are a different
  idea rather than a second spelling of this one.

- **Browse and manage your folders.** A new Folders tab shows the whole tree
  with note counts, including folders that only hold other folders. Rename one
  and its notes move with it — every wikilink pointing into it is rewritten, so
  nothing dangles. Remove one and its notes move up a level; no note is ever
  deleted. A note's own page files it, moves it between folders, or unfiles it.

- **The note header is one button again.** A note used to carry Edit, History,
  Rename and Delete side by side, which on a phone wrapped into a row of
  look-alike buttons with Delete a thumb's width from the one you wanted. Edit
  (or Done) is now the only button; version history, rename and delete moved
  into a "…" menu beside it. The control that files a note moved too — it's a
  chip beside the note's own folder instead of a separate button, and opening
  it puts the picker in a panel of its own.

- **Your vault is now a git repository, and every version of every note is
  kept.** The server commits it a couple of minutes after you stop writing, and
  around every sync — so a note can show you what it said last week and put
  that version back, and the whole vault can be rolled back to any recorded
  point. Nothing is ever rewritten: a rollback is itself recorded as a new
  version, so it can be undone the same way, and `git log` in your vault reads
  the lot without Thought Mesh in the loop. Commit messages carry the time and
  what moved; a manual sync can carry a note of your own ("before the trip"),
  which is the only thing that will tell one of them apart six months later.
  You can also mark a moment deliberately from the Sync tab.

  It needs `git` on the server. Without it the startup log says so and
  everything else works as before — cloud sync keeps writing zip backups
  instead. `--history=off` (or `THOUGHTMESH_HISTORY=off`) turns it off.
  A vault that is already your own git repository is used as it is: its history
  isn't restarted and its `.gitignore` isn't touched.

  The repository stays on the server — `.git` is hidden, so cloud sync already
  skips it. Syncing a `.git` directory through a file-sync service is a known
  way to corrupt one, and with one server owning the vault there is nothing to
  gain by it.
- Where there is a history, cloud sync no longer writes a zip of the vault
  before a run that would replace notes locally: the commit it takes instead is
  the same safety copy and a better one — incremental, diffable, and per-note
  rather than all-or-nothing. The zips remain on servers without git.
- Notes can carry **categories**. Give a note any number of them from the note
  screen or the new-note form, and filter the vault by one from the home page
  (the filter lives in the URL, so it's a place you can link to and go back
  to). They are stored in the note's own YAML frontmatter — the same place
  Obsidian looks — so a category travels with the file, shows up in `grep`, and
  survives the note leaving Thought Mesh entirely. There is no registry and no
  "create a category" step: a category exists as long as some note claims it.
  Renaming one rewrites every note that carries it, the way renaming a note
  already rewrites its wikilinks; renaming onto a name already in use merges
  the two. Frontmatter written by other tools is copied through untouched.
- **Dropbox sync is now a real two-way sync.** The chosen folder holds your
  vault as an ordinary directory tree — same notes, same folders, same names —
  instead of a pile of periodic `.vault.zip` snapshots. Notes edited on another
  device come back down, deletions propagate in both directions, and each run
  reports what it moved. The server remembers what both sides held when they
  last agreed (outside the vault, beside the settings file), which is what lets
  it tell "edited here" from "edited there" from "deleted" rather than
  restoring notes you meant to remove.
- **Conflicts are yours to settle.** When the same note changed in both places,
  neither version is touched: the path is parked, the rest of the tree syncs,
  and the Sync page shows both versions with three ways out — keep mine, use
  the cloud's, or merge. The merge is a three-way one against the version they
  diverged from: edits to different parts of a note combine by themselves, and
  only the lines both sides rewrote come back marked for you to settle, in a
  box you can edit before saving. Whichever you pick, both sides end up holding
  it. The same three choices now appear in the editor when a save lands on a
  note that moved underneath it — previously it was load-theirs or keep-mine.
- Before any sync that would replace or delete a note in your vault, the server
  zips the vault as it was. "Undo a sync" on the Sync tab puts one back; the
  five most recent are kept. They live beside the settings file, never inside
  the vault.
- Frontmatter is no longer rendered as note content — a categorised note used
  to open with a stray horizontal rule and a line of YAML above its title.
- The home page opens on a composer: type a note and save it, without a form
  or a name field in the way. The first line becomes the file name (markdown
  stripped, links reduced to the words they show); a name already in the
  vault picks up a " 2", " 3" … suffix rather than failing, and an
  unnameable note falls back to a timestamp. "New note" and the "+" button
  now put the caret in that box; `/new` remains for a note that wants a name
  or folder of its own, linked from under the composer.
- Phone keyboards no longer zoom the page in: the note editor's textarea was
  under 16px, which makes iOS Safari scale the viewport on focus and leave it
  there, so the layout ran off the right edge afterwards. Every control that
  takes a caret is pinned to 16px on narrow screens, as in CountRoster.
- Notched phones: the header no longer sits under the status bar when the
  PWA is installed. The shell asked for `viewport-fit=cover` but never inset
  itself, so the clock and battery painted over the brand lockup. Adopted
  CountRoster's safe-area block — the header pads by
  `env(safe-area-inset-top)`, the shell by the left/right insets, the footer
  by the bottom one, and the editor toolbar's sticky offset follows the
  header's new height.
- Restore from cloud: the Sync tab lists the `.vault.zip` snapshots in the
  connected Dropbox folder and restores the vault from any of them. The
  server validates the archive (zip-slip and size guards), writes a local
  pre-restore backup beside the settings file, and stages to a temp
  directory before swapping — so a failed restore leaves the vault
  untouched and a successful one is undoable. The Dropbox scope now
  includes `files.content.read`; accounts connected before this need a
  reconnect before restoring.
- Automatic cloud sync to Dropbox, ported from CountRoster's cloud backup:
  the server zips the whole vault and uploads it to a chosen Dropbox folder
  on a schedule (hourly/daily/weekly/monthly) or on demand from the new Sync
  tab. OAuth via redirect or paste-a-code (PKCE), per-deployment app
  registration from the UI, tokens kept in a 0600 settings file outside the
  vault, schedule persisted so missed deadlines run on the next tick.
- Calendar versioning (`vYEAR.MONTH.<commit count>`), adopted from sand-vault.
- Initial implementation: Go server over a markdown vault (wikilinks,
  backlinks, rename-with-rewrite, search, graph) + installable PWA client
  (editor with `[[` autocomplete, linked mentions, graph view, daily notes),
  CountRoster-style versioning, quickstart installer and release workflow.
