# Thought Mesh — Design & Architecture

This is the reasoning document: what the system is, how the pieces fit, and
why the decisions that are meant to last were made. `CLAUDE.md` at the repo
root is the working summary for day-to-day changes; `docs/FEATURES.md`
compares the product against Obsidian.

## 1. What it is

An interconnected note-taking app — the Obsidian model (a *vault* of markdown
files joined by `[[wikilinks]]`) rebuilt as a **client-server** app so every
device shares one vault. A small Go server owns a folder of `.md` files and
serves both a REST API and an installable PWA from one origin.

```
┌─────────────┐   HTTP/REST    ┌──────────────┐   os.ReadFile/WriteFile
│ browser PWA │ ─────────────> │  Go server   │ ────────────────────────> vault/*.md
│  (apps/web) │ <───────────── │  (server/)   │ ──── zip on schedule ───> Dropbox
└─────────────┘                └──────────────┘
```

The deployable artifact is **one static Go binary** (`CGO_ENABLED=0`) with the
built web client embedded: no runtime dependencies, one process, one origin,
no CORS. Node exists only at build time, to compile the PWA with Vite.

### Repository layout

```
thought-mesh/
├── server/                     # the Go backend
│   ├── cmd/thoughtmesh/        #   CLI + composition root; embeds webdist/
│   └── internal/
│       ├── vault/              #   the note store: a folder of .md files
│       ├── mesh/               #   derived link structure: backlinks, graph, search
│       ├── cloud/              #   the three-way sync engine, and Dropbox sync on it
│       ├── peer/               #   sync with another Thought Mesh, on the same engine
│       ├── api/                #   the HTTP layer (wire contract pinned by tests)
│       ├── history/            #   version history: the vault as a git repository
│       ├── merge/              #   line-level diff3 for conflicts
│       ├── discovery/          #   UDP answer to the Android app's network search
│       ├── hostenv/            #   DNS + time zone on Android (inert elsewhere)
│       └── version/            #   vYEAR.MONTH.<commit count>
├── apps/web/                   # the PWA client (Vite + React)
├── apps/android/               # the Android app: thin client or full stack
├── scripts/                    #   version.mjs, quickstart.sh
├── deploy/                     #   reference systemd unit
└── docs/                       #   this document, FEATURES.md
```

## 2. The files are the data

The single most load-bearing decision: **the vault is a plain folder of
markdown files, and nothing else.**

- No database. No on-disk index. No sidecar metadata, ever.
- A vault must stay openable in Obsidian, greppable, syncable (git, Syncthing,
  rsync), and portable — with Thought Mesh entirely out of the loop.
- Consequence: everything derived (backlinks, the graph, search results) is
  computed in memory and can always be recomputed from the files alone.

This is why the server tolerates the vault changing behind its back. The mesh
index (`internal/mesh`) is rebuilt per request from a stat-walk, with per-file
parse results cached by `(mtime, size)` — correctness first, and the cost of a
request is only reparsing files that actually changed. For vaults in the
thousands of notes this is comfortably fast; if it ever isn't, the fix is a
filesystem watcher feeding the same cache, not persistence.

### The vault store (`internal/vault`)

- A note is identified by its vault-relative path with forward slashes, always
  ending `.md` (`journal/2026-08-23.md`). `Name` is the file stem; `Dir` the
  parent folder.
- Paths are validated hard at this boundary: no escaping the root, no `.`/`..`
  or dot-prefixed segments (which also keeps `.git`, `.obsidian`, `.trash`
  invisible), none of `# | [ ] \ : * ? " < >` — the first four break wikilink
  syntax, the rest break Windows and common sync targets. Control characters
  and over-long segments are rejected.
- Writes are write-to-temp-then-rename, so a crash can never truncate a note.
- Deletes and renames prune emptied parent folders.
- `Zip()` snapshots the whole vault (every non-hidden file, not just `.md`,
  structure preserved) — now used for the local pre-sync backups.
- **A folder is a category** (`mesh/folders.go`). A note's category is the
  directory the file is in — one per note, because a file lives in one
  directory. Nothing is stored to say so: `ls`, `grep` and Obsidian already
  agree with the app, and the grouping travels with the file to any machine it
  is copied to. There is no registry, no sidecar and no "create a folder" step
  — a folder exists exactly as long as a note is in it.

  This replaced a `categories:` frontmatter key. Two ways to name the same
  thing meant a note filed under `Money/` and *also* labelled "Money" showed
  the word twice with nothing to tell the two apart, and "rename" meant
  different operations depending on which you touched. `frontmatter.go`
  survives only to migrate vaults off the old key: on startup every note still
  carrying it is filed into a folder named for its **first** category (the only
  one that can survive) and the key is removed. The pass is idempotent,
  checkpoints history first, and logs what it moved and what it had to drop.
- **File-level access** (`files.go`) sits beside the note API for the callers
  that care about the folder rather than the notes in it — cloud sync mirrors
  the whole tree, attachments included. `CleanFilePath` is looser than
  `CleanPath` (an attachment's name is not ours to choose) and just as strict
  about escaping the root or touching hidden state.

## 3. Links and the mesh (`internal/mesh`)

Wikilink syntax is Obsidian's: `[[Target]]`, `[[Target|shown text]]`,
`[[Target#heading]]`. Parsing skips fenced code blocks. Resolution:

1. A target containing `/` is tried as a vault path (case-insensitive), then
   falls back to its final segment as a name.
2. A bare name matches any note with that file name, case-insensitively.
   Shortest path wins a tie (the "closest to the root" note is almost always
   the intended one), then lexicographic order for determinism.
3. No match → a *missing* link: rendered dashed in notes, drawn as a ghost
   node in the graph, one tap from becoming a real note.

Derived views, all computed from one consistent `Snapshot()`:

- **Links** — a note's outgoing wikilinks, resolved, deduplicated by target.
- **Backlinks** — one entry per referring note with the first mention's line
  as a snippet and the total mention count ("linked mentions").
- **Graph** — nodes for every note plus ghost nodes for missing targets;
  deduplicated directed edges; per-node in/out degree.
- **Search** — case-insensitive substring over names (ranked first) and
  content (with the first matching line as a snippet), capped at 100 results.
- **Folders** — the tree the note paths add up to, sorted by path, with the
  notes directly in each and the total below it. Folders that hold only other
  folders are included, or a browser could not show a path down to a nested
  one. Derived like everything else here: the files are the only source of
  truth, and here they are literally the answer.

**Renaming a folder moves its notes through `Mesh.Rename`**, one at a time, so
every wikilink that pointed into it is rewritten exactly as it would be for a
single note — a folder rename can never leave a link dangling. Deleting a
folder moves its notes up one level instead of deleting them: "delete this
category" only ever meant "stop filing things under it", and it means the same
here. Matching is case-insensitive, renaming onto an existing folder merges the
two, and a note whose name is already taken at the destination stays where it
is and is reported rather than overwritten — one blocked note doesn't abort the
rest of the move.

**Renames rewrite links.** `Mesh.Rename` moves the file and rewrites every
wikilink that resolved to the old path — preserving aliases and headings,
leaving code fences alone — using the bare name if it is unambiguous after the
move and the full path otherwise. This is the one operation where the server
must be in the loop (a bare `mv` orphans the mesh), and the reason the API has
a rename endpoint instead of treating rename as delete+create.

## 4. The API (`internal/api`)

Small and boring on purpose. Snake_case JSON, integer flags, explicit `""`/
`[]` over nulls where the value is a collection, `{"error": …}` bodies,
statuses 200/201/204/400/404/409 (+502 for cloud). The contract is pinned by
`api_test.go` / `cloud_test.go` and mirrored by the client's
`src/api/client.ts` / `src/api/cloud.ts` — change them only together.

| Endpoint | Purpose |
| --- | --- |
| `GET /api/health` | status, version, note count |
| `GET /api/notes` | list every note (info only); `?folder=` narrows it to one folder (`?folder=` alone is the root) |
| `POST /api/notes` | create (`path`, or `name`+`dir`, name sanitized) |
| `GET /api/notes/{path}` | content + resolved links + backlinks |
| `PUT /api/notes/{path}` | save content (optional `base_mtime_ms`) |
| `DELETE /api/notes/{path}` | delete the file |
| `POST /api/rename` | move + rewrite referring wikilinks |
| `GET /api/search?q=` | name matches first, then content matches |
| `GET /api/graph` | nodes (ghosts included) + deduplicated edges |
| `GET /api/folders` | the vault's folder tree, sorted by path, with note counts |
| `POST /api/folders/move` | file one note under a folder (`""` unfiles it) |
| `POST /api/folders/rename` | rename a folder and everything under it (onto an existing one merges) |
| `POST /api/folders/delete` | unfile a folder — its notes move up one level; none are deleted |
| `POST /api/merge` | three-way merge of `base`/`mine`/`theirs` → merged text + conflict count |
| `GET /api/history` | the vault's versions, newest first (`available: 0` where there is none) |
| `GET /api/history/notes/{path}` | the versions that touched one note |
| `GET /api/history/version/{path}?ref=` | a note's content as of one version |
| `POST /api/history/restore` | put one note back to a version (the rest of the vault untouched) |
| `POST /api/history/checkpoint` | mark this moment, with an optional message |
| `POST /api/history/rollback` | put the whole vault back to a version, as a new version |
| `GET/PATCH /api/cloud/sync` | cloud sync settings (tokens redacted) |
| `POST /api/cloud/sync/connect · /complete · /disconnect` | OAuth lifecycle |
| `GET /api/cloud/sync/callback` | OAuth redirect landing (→ `/sync?cloud=…`) |
| `GET /api/cloud/sync/folders` | folder picker listing |
| `POST /api/cloud/sync/run` | sync now: push, pull, propagate deletions (optional `message`) |
| `GET /api/cloud/sync/conflicts` | paths both sides changed, awaiting a decision |
| `GET /api/cloud/sync/conflicts/{path}` | both versions, the base, and a merge of them |
| `POST /api/cloud/sync/resolve` | settle one conflict (`keep_local` / `keep_remote` / `merge`) |
| `GET /api/cloud/sync/backups` | local pre-sync copies of the vault, newest first |
| `POST /api/cloud/sync/backups/restore` | undo a sync from one of those backups |
| `PUT/DELETE /api/cloud/sync/providers/{id}` | per-deployment OAuth app setup |
| `GET /api/peer/sync` | sync with another Thought Mesh: who, last run, callers, every waiting conflict |
| `PUT /api/peer/sync/peer` | pair with the Thought Mesh at `address` and run the first sync |
| `DELETE /api/peer/sync/peer` | stop syncing (both keep what they hold) |
| `POST /api/peer/sync/run` | sync now |
| `GET /api/peer/sync/conflicts/{path}?peer_id=` | both versions, the base, and a merge of them |
| `POST /api/peer/sync/resolve` | settle one conflict (`keep_local` / `keep_remote` / `merge`), from either side |
| `DELETE /api/peer/sync/callers/{id}` | drop what is held for a server that used to call this one |
| `GET /api/peer/tree` | *server to server:* this vault's files with content hashes, and who this is |
| `GET/PUT/DELETE /api/peer/files/{path}?rev=` | *server to server:* one file; writes and deletes conditional on `rev` (409 when it moved) |
| `PUT /api/peer/conflicts` | *server to server:* the caller's parked conflicts in, decisions made here out |
| `PUT /api/peer/blobs/{hash}` | *server to server:* a version the called side needs to show or merge a conflict |

Concurrency is optimistic and file-native: a save may carry `base_mtime_ms`,
the mtime the edit started from. If the file moved beneath the editor (another
device, another program), the server answers 409 and the client offers three
ways out — **load theirs**, **keep mine**, or **merge**. The merge posts the
three texts to `/api/merge` (only the browser still holds the version the edit
started from) and puts the result back in the editor, marked where the two
sides genuinely collided. No locks, no CRDTs — honest optimistic concurrency
with a real third option, which matches the reality of a personal notes app on
a LAN.

Domain errors map centrally in `handleErr`: `ValidationError`→400,
`NotFoundError`→404, `ExistsError`→409, `cloud.ConfigError`→400,
`cloud.ProviderError`→502, `cloud.ErrRevisionConflict`→409 (a conditional
peer write that found the file moved), anything else→500.

## 5. The client (`apps/web`)

A Vite + React PWA with the same chrome conventions as its sibling project
CountRoster: sticky header with the brand/version lockup, desktop nav that
collapses into a bottom tab bar + FAB on phones, the developer mark in the
header corner. Installable (service worker + manifest); the worker never
caches `/api` — notes must be live.

Decisions worth keeping:

- **Markdown renders to React elements, not HTML.** The renderer
  (`src/lib/markdown.tsx`) is hand-rolled: ~250 lines covering the subset that
  matters for notes (headings, emphasis, code, lists incl. tasks, quotes,
  rules, links, images, wikilinks; single newlines become line breaks).
  Because output is built from text, note content cannot inject markup, and
  wikilinks are real router links carrying their resolution state.
  Dependency-free is a feature — don't swap in a markdown-to-HTML library.
- **The editor is a textarea.** Mobile keyboards, autocorrect, undo and IMEs
  all behave; a contenteditable "live preview" is where mobile editors go to
  die. Formatting comes from a small toolbar; typing `[[` pops a suggestion
  chip bar fed by the note list. Autosave debounces at ~1s against the loaded
  mtime; a 409 surfaces the theirs/mine choice.
- **The client holds no business logic.** Link resolution shown in a note
  comes from the server's own `links` array; search, backlinks, rename
  rewriting and the graph are all server-computed.
- **The graph settles up front.** A deterministic Fruchterman–Reingold layout
  run to completion, then rendered as static SVG — calm, cheap on phones, and
  the same vault always draws the same map. Ghost nodes are dashed and create
  the note on tap.
- **Daily notes are a route** (`/today` → `journal/YYYY-MM-DD.md`), so the tab
  bar can carry them and they're linkable.
- **One primary action per header, the rest behind "…".** A note is opened to
  read or write it, so Edit/Done is the only button in the note header;
  version history, rename and delete live in an overflow menu
  (`src/components/Menu.tsx`). Four peer buttons in a row wrapped on a phone
  and left nothing looking like the thing you came to press — and the
  destructive one sat a thumb's width from the one you actually wanted.

## 6. Cloud sync (`internal/cloud`)

A **two-way sync** between the vault and a folder in the user's Dropbox. The
folder holds the vault as a plain directory tree — same notes, same folders,
same names, ordinary markdown readable without Thought Mesh — not an archive of
it. On a user-chosen schedule (hourly / daily / weekly / monthly, or on demand)
each run pushes local changes up, pulls remote ones down, propagates deletions
in both directions, and surfaces anything that changed in both places as a
conflict for the user to settle.

### Why a run needs three versions, not two

Comparing the vault against the folder cannot decide anything on its own. "This
note differs from the one in Dropbox" looks identical whether it was edited
here, edited there, or edited in both places — and a file present on one side
only is equally an addition there or a deletion here. What tells them apart is a
third description: what both sides held when they last agreed.

That record is `internal/cloud/state.go` — a content hash (Dropbox's own
algorithm, so a listing answers "did this change?" with no download) and the
provider's revision handle, per path. Against it, each run derives:

| local vs base | remote vs base | outcome |
| --- | --- | --- |
| unchanged | changed | pull (or delete locally) |
| changed | unchanged | push (or delete remotely) |
| — | — (identical to each other) | nothing; record that they agree |
| changed | changed, differently | **conflict** — touch neither side |

The state lives beside the settings file, **outside the vault**, for the same
reason the tokens do: the vault is exactly what users copy and version by other
means, and bookkeeping that rode along would be restored onto machines it does
not describe. Losing it is survivable — the next run simply has no base, so
anything that differs comes back as a conflict for a human.

### Conflicts are parked, never guessed

A contested path is left exactly as it is on both sides and skipped by every
subsequent run until it is resolved; the rest of the tree syncs normally, so one
argued-over note never blocks the other nine hundred. The user then picks:

- **keep mine** — this server's version is pushed over the remote one (or the
  deletion is re-applied, when this is the side that deleted it);
- **use theirs** — the cloud's version replaces the local one (or the local
  file goes);
- **merge** — `internal/merge` runs a line-level diff3 against the cached base
  version, combining edits to different regions silently and marking only what
  both sides rewrote. The result lands in an editable box, not on disk: a merge
  that guesses is worse than one that asks.

Every resolution ends with **both** sides holding the same bytes and that
agreement recorded — including the merge — because fixing one side alone would
bring the conflict straight back on the next run. The same merge engine backs
`POST /api/merge`, so an editor save conflict and a sync conflict resolve
identically.

The last race a two-way sync has to survive is a write landing in Dropbox
between this run's listing and its upload. Uploads are therefore conditional on
the revision we last saw (`update` mode); a refusal is turned into an ordinary
conflict rather than a failed run.

### Safety

Cloud sync is the one thing here that changes notes the user did not just edit,
so a run that is about to overwrite or delete anything locally zips the vault
first, beside the settings file (never inside it — a backup swept into the next
sync would upload the vault into itself). Those backups are listable and
restorable from the Sync page: the undo button for "the cloud sent down
something I didn't want". Restoring one clears the sync state, since the vault
now holds something the cloud has never seen.

A file-level failure is recorded and the run continues — a note that couldn't
upload is no reason to leave the rest out of step.

Three layers, and only one of them knows a third party exists:

- **`Provider`** — everything account-specific: the OAuth dance, folder
  browsing, listing the remote tree, and per-file upload/download/delete. Each
  provider converts to and from vault-relative paths itself, so the sync engine
  never has to know what a Dropbox path looks like. Base URLs are struct fields
  so tests point them at `httptest` servers. Dropbox today; the registry keeps
  room for more.
- **`Service`** — the provider-agnostic domain: settings, sync state,
  credential resolution, PKCE flows, token refresh (with a 2-minute skew), the
  comparison and its application, conflict resolution, and outcome recording.
- **`Scheduler`** — a goroutine polling once a minute. Deliberately a poller,
  not a timer per schedule: `next_run_at` is persisted, so a server that was
  off over its deadline finds the run overdue on the first tick after waking.

Rules that must hold:

- **Settings and tokens live OUTSIDE the vault** in a 0600, atomically
  written JSON file (`cloud.Store`; default `thoughtmesh-cloud.json` beside
  the vault directory, `--cloud-settings` to move it). The vault is exactly
  what users sync by other means — a token inside it would leak with the
  first `git push`. Tokens are likewise redacted from every API response.
- **No shipped OAuth identity.** Providers pre-register redirect URIs and a
  self-hosted origin is unpredictable, so each deployment registers its own
  Dropbox app. The client id is entered on the Sync page (stored in the
  settings file) with `--dropbox-client-id` as the fallback; the settings
  entry wins. Changing the effective client id disconnects the account —
  tokens belong to the client that minted them.
- **Two connect modes.** *Redirect* (provider → `cloud.CallbackPath`, which
  bounces the browser to `/sync?cloud=…`) needs a pre-registered https
  origin; *paste-a-code* asks for no redirect URI at all and is the escape
  hatch for plain-http LAN servers. A code issued without a redirect URI must
  be redeemed without one, so the pending record threads the exact URI (or
  its absence) through to the exchange. PKCE (S256) either way; pending
  authorizations are in-memory, single-use, and expire after 15 minutes.
- **Failures re-schedule, never tight-retry.** The usual causes (revoked
  access, deleted folder) need a human; the outcome is recorded and shown on
  the Sync page.
- **Changing the destination folder resets the sync state**, and so does
  disconnecting. The same path in a different folder is a different file;
  treating the old hashes as a base there would read as "every note was deleted
  remotely" and push that deletion.

## 7. Sync with another Thought Mesh (`internal/peer`)

Two servers — a Pi and a phone, a laptop and a home server — keep their
vaults the same over the network. It is the Dropbox design pointed at a
different remote, not a second sync algorithm: `cloud.Engine` holds the
comparison (`decide()`), its application, the parked conflicts and their
resolution, and works against a `cloud.Remote` — list, upload, download,
delete. Dropbox is one `Remote`; a Thought Mesh serving `/api/peer/*` is
another. Each has its **own** state file and base cache, so the two kinds of
sync know nothing of each other and a vault can do both.

### One calls, the other answers

Pairing is typing one server's address into the other's Sync page. The one
that was given the address is the **caller** (`peer.Service`): it holds the
address, the last-agreed state, and a loop that runs every 30 seconds and when
kicked. The other is the **called** side (`peer.Receiver`): it serves its tree
and files to whoever asks and needs nothing configured, which is what "the
other needs nothing" means. Only the caller ever opens a connection — so a
phone bound to loopback can sync with a server it can reach, and nothing has
to be reachable in both directions.

Each server has a random `instance_id` (in `thoughtmesh-peer.json`), sent as
`X-Thoughtmesh-Instance`. It is identification, not authentication: it stops a
server pairing with itself and lets the called side keep what it holds per
caller.

A run: fetch the peer's tree (paths + content hashes; the hash doubles as the
revision) → apply any decisions waiting → `Engine.Run` → report conflicts.
"The other is down" is simply a run that fails at the first step; it is
recorded, shown on the Sync page, and the next tick tries again. Nothing is
queued while apart — the comparison against the last-agreed state *is* the
catch-up, however long it has been.

- **Writes on the peer are conditional.** An upload or delete carries the
  revision the caller's listing showed (`absent` for "only if it isn't
  there"); the called side re-hashes under its lock and answers 409 when the
  file moved in between, which the engine parks as an ordinary conflict.
- **Renames arrive as what they are on disk**: a deletion, a new file, and
  edits to every note whose wikilinks `Mesh.Rename` rewrote. A rename on one
  side against an edit of the same note on the other is an edit-vs-delete
  conflict, and is asked about.
- **Paths are validated on both ends** with `vault.CleanFilePath`; a hidden
  segment or traversal is refused before it reaches the filesystem, so `.git`
  can neither be listed nor written.

### A conflict is asked about on both, and answered once

The caller's engine parks a conflict; after each run it reports its parked
conflicts to the called side (`PUT /api/peer/conflicts`), along with the
versions needed to show and merge them (`PUT /api/peer/blobs/{hash}`, only
those asked for). The called side keeps them in its `Inbox`, flipped so that
"mine" there means its own version. Both Sync pages therefore list the same
conflict, and every other page shows a prompt while one waits.

A decision is recorded, not executed: `Engine.Settle` rewrites the agreed base
for that path to the *losing* side's current hash (for a merge, writes the
merged text locally and sets the base to the remote's hash). The next ordinary
run then sees "one side moved, the other didn't" and carries the winner
across, through the same conditional writes as everything else. Three things
follow:

- it works while the other server is off — the decision waits in the state;
- if either side changed again after the decision was made, the hashes no
  longer match and it is a conflict again rather than a lost edit;
- a decision made on the called side is held in its inbox until the caller
  collects it at the start of its next run and settles it the same way,
  acknowledging it in the following report.

### Safety

- **Settings, state, inbox and caches live outside the vault**, beside the
  cloud settings (`thoughtmesh-peer*.json` and two blob directories), 0600 and
  written atomically. `--peer-settings` moves them.
- **A vault about to be changed is checkpointed first**, on whichever side:
  the caller commits "Local edits before sync with …" before a run that will
  touch its vault and "Sync with …" after; the called side commits once per
  caller run before the first write lands. Without git (a phone), a zip is
  written beside the settings instead — at most one an hour, since runs are
  half a minute apart.
- **An idle pair writes nothing**: a run that moves nothing rewrites neither
  the state nor the settings file.
- **Unpairing, rolling history back, or restoring a backup forgets the
  agreed state**, as with Dropbox: the next run is a fresh merge in which
  nothing is deleted for being on one side only.
- **No auth**, like the rest of the API (§10): any server that can reach this
  one can sync with it. That is the existing trust model, not a new hole —
  the same client could already `PUT /api/notes/…`.

Not done: more than one *outgoing* peer per server (any number may call one;
chains like A→B→C converge over successive runs), and finding nearby servers
by LAN discovery — the address is typed.

## 8. Version history (`internal/history`)

The vault is kept as an ordinary **git repository**, in the vault folder
itself. Git rather than a scheme of our own for the same reason the notes are
plain markdown: the folder stays something other tools understand. Whatever
Thought Mesh records, `git log`, `git diff` and `git checkout` read — and
someone who stops using this app keeps every version of every note.

It **shells out to the `git` binary** rather than linking a git
implementation. That keeps the single static build (no cgo, no large dependency
tree) and guarantees the repository is exactly what the git on the machine
considers valid rather than approximately so. Where git is missing the feature
is simply off: `Available()` reports it, every call is a no-op, and the API
answers `available: 0` rather than 404 so a client can tell "no history here"
from "a server too old to have it". `--history=off` disables it outright.

**The repository is local to this server.** `.git` is a hidden entry, which
every vault walk and the cloud sync tree listing already skip, so it never
rides along to Dropbox — syncing a `.git` directory through a file-sync service
is a well-known way to corrupt one, and with one server owning the vault there
is nothing to gain. Point a second server at the same Dropbox folder and it
keeps its own history of what it sees.

**History is append-only.** Rolling back writes the old tree as a *new* commit
(`read-tree -u --reset`, then commit) rather than rewriting or discarding
anything: the state being replaced stays reachable, so a rollback is itself
undoable and the log is a truthful record of what happened. Nothing here
rewrites history, touches branches or remotes, or pushes.

What gets recorded, and when:

| Moment | Kind | Subject |
| --- | --- | --- |
| Editing settled (the watcher, once a minute) | `edit` | `Notes edited at <time>` |
| Just before a sync applies anything | `local` | `Local edits before sync at <time>` |
| A sync that moved something | `sync` | `Sync <time> — 3 up, 1 down` + the user's note |
| A conflict settled | `conflict` | `Resolve <path> — took the cloud's version, at <time>` |
| The user marked a moment | `checkpoint` | `Checkpoint at <time>` + their message |
| A rollback | `rollback` | `Roll back to <short> — <subject>` |

The kind rides in a `Thought-Mesh-Kind` trailer so the UI can label an entry
without parsing (or translating) a subject line. A commit made by the user
themselves has no kind and is shown as what it is — their history is this one.

Two design points worth keeping:

- **The watcher commits when writing *stops*, not when it happens.** Each tick
  hashes the tree the vault would commit to and commits only when that hash is
  unchanged since the previous tick. A commit per keystroke would bury the log;
  a commit per tick would cut sentences in half. It is a tree hash rather than
  `git status` output precisely because status reports *which* files are dirty
  and so stops moving after the first keystroke.
- **History replaces the pre-sync zip, it does not join it.** The commit taken
  at the top of a sync is the same safety copy and a better one — incremental,
  diffable, per-note. `cloud.Service` writes the zip only where history is
  unavailable, so there is one undo path, whichever the machine can offer.
- **Every operation is serialized.** Three callers reach the repository at once
  — the watcher goroutine, the sync scheduler, and any HTTP handler — and they
  all stage into the same index. Git refuses the collision rather than
  corrupting anything, but a refusal is a lost commit and an error somebody has
  to read, so a mutex on `Repo` makes them queue instead.

An idle sync writes nothing: on an hourly schedule most runs move nothing, and
an entry every hour saying so would bury the ones that matter. A run that
actually moved something is recorded even when the vault itself is unchanged —
an upload-only sync leaves the vault exactly as it was and is still the moment
the notes went to Dropbox. So is a run the user annotated.

## 9. Versioning, releases, deployment

- **Calendar versioning `vYEAR.MONTH.<commit count>`** (the scheme from
  sand-vault): YEAR.MONTH is the month of HEAD's committer date, in the
  committer's own timezone — nothing to bump, and deliberately not the build
  clock, which would move the version without a commit — and the patch number
  is the git commit count. `scripts/version.mjs` is the only assembler; its
  `--ldflags` stamps `version.Patch` and `version.Date` into the binary, Vite's
  `define` inlines the string into the bundle, and the release passes it to
  Gradle for the APK, so the app header, `/api/health` and the Android app
  always agree. An unstamped `go build` reports the build clock's month and
  patch `0`. The month is never zero-padded (that
  keeps tags valid semver); shallow clones are refused (they'd silently
  report patch 1); patch `0` marks an unstamped dev build.
- **Releases** (`.github/workflows/release.yml`): a push to `main` whose
  version has a `## <version>` section in `CHANGELOG.md` — or a `v*` tag, a
  `release/v*` branch, or a manual dispatch, which fail without one — builds
  static `linux/{arm64,amd64}` binaries with the PWA embedded and the Android
  app (`thought-mesh.apk`, a fixed name, signed with the shared Harbor release
  key when the secrets are there), publishes them with `.sha256` files and a
  `SHA256SUMS`, takes the body from that changelog section, and refuses patch
  0 and a tag that doesn't equal the version that commit builds. Work in
  progress is described under `## Unreleased`, which never matches.
- **Deployment** (`scripts/quickstart.sh`): one command installs or upgrades
  a hardened systemd service, from source or from a release asset. Idempotent
  and data-safe: the vault lives outside the source tree, is tar-snapshotted
  before every upgrade while the service is quiesced, and a failed health
  check rolls back to the previous commit or binary. `--uninstall` undoes the
  service and the installed code but never the data directory — deleting
  notes is left to a command the user types. The reference unit is
  `deploy/thoughtmesh.service`.

### The Android app

`apps/android` is the web client in a web view, in front of either a server on
another machine or the same `thoughtmesh` binary run on the phone
(`GOOS=android GOARCH=arm64 CGO_ENABLED=0`, packaged as `libthoughtmesh.so`
and supervised by a foreground service). Its design is in
[`apps/android/README.md`](../apps/android/README.md), its guide in
[`android.md`](./android.md). What the server gained for it is additive and
inert unless used:

- `--discovery-port` (`THOUGHTMESH_DISCOVERY_PORT`, default 8882; 0 turns it
  off) and `--name` (`THOUGHTMESH_NAME`): `internal/discovery` answers the
  app's UDP broadcast `THOUGHTMESH-DISCOVER/1` with the web port, a name and
  the version — only to private addresses, never on a loopback bind. It
  authorizes nothing, and gives away nothing a port scan wouldn't.
- `THOUGHTMESH_DNS_FILE` / `THOUGHTMESH_DNS` / `THOUGHTMESH_TZ`
  (`internal/hostenv`): a phone has no `/etc/resolv.conf` and Go starts there
  in UTC, so the app names the network's DNS servers in a file it keeps
  current and passes the phone's zone. Without them Dropbox sync could not
  resolve a name.

The phone keeps the server's rules: the vault is `--vault <app files>/vault`,
the cloud settings `--cloud-settings` beside it, never in it. A phone has no
`git`, so history is off there exactly as on any machine without it — the
server degrades by itself (§8) and cloud sync keeps its pre-sync zip backups
instead. The app adds a share target (text or a link → a new note, or a
paragraph appended to today's note, via `POST`/`PUT /api/notes` with
`base_mtime_ms`, so a concurrent edit is never overwritten) and launcher
shortcuts to `/today` and the composer; no new endpoint was needed.

## 10. Trust model

There is **no auth**, by design, matching CountRoster: the server is meant
for a trusted network — a LAN, a Tailscale tailnet, a VPN. Anyone who can
reach it can read and write every note. What the server still refuses to do:

- hand out OAuth tokens (redacted from the API, 0600 on disk, outside the
  vault and therefore outside everything sync, copy or `git push` carries);
- serve or accept paths outside the vault root;
- render note content as HTML (the client builds React elements from text).

Operators wanting HTTPS or exposure beyond the LAN should front it with
Tailscale Serve or a reverse proxy — the PWA install prefers https anyway,
and the OAuth redirect flow requires it.

## 11. Testing strategy

- Go tests live next to the code, one suite per package, each building a
  fresh vault in `t.TempDir()`. The API tests pin the wire contract the PWA
  compiles against; the cloud tests drive a scriptable fake provider — holding
  the remote folder in memory, with the same revision semantics — against a
  *real* vault on disk, through connect → folder → schedule → sync, and the
  Dropbox provider against `httptest` servers (paste-mode exchange must send no
  `redirect_uri`; refresh must keep the refresh token; a recursive listing must
  follow its cursor; a stale-revision upload must report a conflict, not a
  failure). The comparison table itself is tested directly, case by case, with
  no I/O at all.
- Peer sync is tested at three levels: the engine's decision-recording
  (`Settle`) and the inbox's bookkeeping as pure functions; and, in
  `api/peer_test.go`, **two whole servers** wired to each other through a
  transport the test can cut, budget or interrupt — pairing, catching up after
  time apart, the peer dying mid-run, renames, a conflict shown on both and
  settled from either (also while the other is down), a write landing
  mid-run, and the path refusals.
- The history tests drive the real `git` binary against a real vault, which is
  the only way to check what that package promises: that what it writes is a
  repository git itself agrees with. They skip where git is missing, which is
  also the configuration the server supports. One of them runs six goroutines
  at the repository to pin the serialization — without it, git reports
  `Unable to create index.lock` and a commit is silently lost.
- Web tests (vitest, jsdom, globals off) cover the markdown renderer —
  including "raw HTML never renders", "code fences stay literal" and
  "frontmatter is not content" — the folder picker, the time helpers, and
  the peer-sync card and prompt against a stubbed server.
- The Android app's decisions live in `apps/android/core`, plain Kotlin with
  JUnit tests, several of which read the other side's source to stay honest:
  the server's flags and variables (`ServerLaunchTest`), the discovery
  constants, the web composer's note-naming cases (`NoteNameTest`) and the
  developer badge's keyframes. `cmd/thoughtmesh-icons` fails when a committed
  Android icon drifts from `icon.svg`.
- Golden rule inherited from the versioning scheme: never assert the literal
  version string; its *shape* is pinned by `internal/version/version_test.go`.

## 12. Non-goals (for now)

- **Auth/multi-user** — trusted-network deployment (see §10).
- **Attachments/images served from the vault** — the renderer shows remote
  images; serving vault-local files is future work in the server's static
  layer (cloud sync already carries them).
- **Real-time collaborative editing** — 409-on-conflict, with a merge offered,
  is the intended model.
- **Sub-file sync granularity** — a sync run compares whole files. Two people
  typing into one note at the same time is what §12's first bullet rules out,
  not what this is for.
- **Plugins/themes** — the mesh primitives (files, links, graph) come first.
  See `docs/FEATURES.md` for the full product comparison with Obsidian.
