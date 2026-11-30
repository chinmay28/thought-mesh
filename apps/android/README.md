# Thought Mesh for Android — how it is built

The app (`apps/android`) has two modes, chosen on SAND Vault's two-card first
screen and switched with one tap at any time:

- **Connect to a server** — Thought Mesh's own web client, in a web view, from
  a server on another machine (thin client).
- **Run on this phone** — a native Kotlin/Compose Thought Mesh over a vault of
  plain markdown files in the app's private storage. No server process and no
  web view in this mode.

Using it is in the [guide](../../docs/android.md). It is modelled on SAND
Vault for Android in SAND Harbor, by way of its siblings HomeAPI and HostMan.

```
 ┌──────────────────────────────── the phone ─────────────────────────────────┐
 │  SetupActivity (first screen)        Modes ── core/ModeSwitch (one tap)    │
 │        │                                 │                                 │
 │        ▼                                 ▼                                 │
 │  MainActivity — server            phone.NativeActivity — Compose           │
 │   strip: "Server · pi.local"        top bar: "On this phone"               │
 │   WebView ── the server's page       Notes · Note · Editor · Folders       │
 │   thoughtmesh-bridge.js ⇄ PageBridge  Graph · Today · Sync                 │
 │        │                                 │                                 │
 │        │                         PhoneVault ── :core (mesh/*, sync/*)      │
 │        │                          files/thoughtmesh/vault/      ← the notes│
 │        │                          files/thoughtmesh/thoughtmesh-cloud.json │
 │        │                          (+ -sync-state.json, -sync-base/, zips)  │
 │  ShareActivity ── core/Capture (HTTP)  or  core/mesh/Notes (the vault)     │
 └────────┼─────────────────────────────────┼─────────────────────────────────┘
          ▼                                 ▼
   http(s)://server:8881              Dropbox (two-way sync, paste-a-code)
   UDP 8882 THOUGHTMESH-DISCOVER/1 (Find on this network)
```

## Why native on the phone

Until v2026.11.21 the phone mode ran the real `thoughtmesh` server on the
phone (`libthoughtmesh.so`, a foreground service, a DNS watcher) and showed
its web client. That is gone: the phone mode is now an app of its own, so
nothing runs in the background, there is no loopback port for other apps to
reach, and the APK needs neither Go nor Node to build.

The cost is a second implementation of the domain, which is exactly what the
server's rule — "the server owns the logic" — warns about. So the port is
held to the server's answers, not to its spirit:

- **Everything that decides lives in `:core`** (plain Kotlin, no Android
  imports), ported from the Go server and the web client file by file, with
  their own test cases ported as JUnit tests — same inputs, same answers:

  | `:core` | ported from | tests ported from |
  | --- | --- | --- |
  | `mesh/Paths`, `mesh/Vault` | `server/internal/vault` (CleanPath, SanitizeName, CleanFilePath, write-then-rename, pruning) | `vault_test.go` |
  | `mesh/Links`, `mesh/Mesh` | `server/internal/mesh` (wikilinks outside code fences, resolution, backlinks, graph, search, rename with link rewriting, folders) | `mesh_test.go`, `folders_test.go` |
  | `mesh/Merge` | `server/internal/merge` (diff3) | `merge_test.go` |
  | `mesh/Notes` | `server/internal/api` (create, save with `base_mtime_ms`), `/today`, the composer | — (new) |
  | `mesh/VaultArchive` | `vault.Zip` / `RestoreZip` (layout, hostile-archive refusals) | `archive_test.go`'s guarantees |
  | `mesh/Markdown` | `apps/web/src/lib/markdown.tsx` (as a tree the app draws) | `markdown.test.tsx` |
  | `mesh/EditorOps` | `components/Editor.tsx` (toolbar, `[[` autocomplete) | — (new) |
  | `mesh/GraphLayout`, `mesh/RelativeTime` | `lib/graph.ts`, `lib/time.ts` | `graph.test.ts`, `time.test.ts` |
  | `sync/Plan` | `cloud.decide()` / `buildPlan` | `TestPlanDecisions`, `TestContentHash…` |
  | `sync/CloudSync` | `cloud.Service` + `sync.go` (the run, conflicts, resolve, backups) | `sync_test.go`, `service_test.go` |
  | `sync/Dropbox` | `cloud/dropbox.go` | `dropbox_test.go` |
  | `sync/CloudSettings`, `sync/SyncState` | `cloud/store.go`, `cloud/state.go` — the same JSON files | a test that reads a server-written file |

  A change to one of those server files is a change to its port: update both,
  and the ported test with them.
- **The data is the same data.** The phone's vault is the server's on-disk
  format — a folder of `.md` files and nothing else — so it moves by copying:
  the Sync page exports it as a zip in the server's archive layout (unzip it
  into `--vault`) and imports one (an export, a server's pre-sync backup, a
  zipped Obsidian vault). The Dropbox settings, sync state and base cache are
  the server's own files, beside the vault (`core/PhoneData`), at the paths
  the full-stack server used — so a phone that ran it keeps its notes and its
  Dropbox connection.
- **The screens draw; they don't decide.** `phone/*` is Compose over
  `PhoneVault` (one per process: the mesh's parse cache is shared, and a
  `revision` flow tells open screens to reload). The web's design tokens are
  in `phone/Theme.kt` under their CSS names, light and dark; its icons are in
  `phone/Icons.kt`, the same strokes.

## Sync on the phone

`core/sync/CloudSync` is the server's engine: the three-way plan against what
both sides last agreed on, uploads conditional on the revision last seen (a
refusal is a conflict, not a failure), conflicts parked and settled by keep
mine / take theirs / merge (each leaving both sides holding the same bytes),
and a file-level failure never aborting the run. What a phone lacks:

- **git** — so no history commit before a run; the pre-sync zip backup is the
  undo, exactly as on a server without git.
- **an https origin** — so the connection is always paste-a-code (PKCE, no
  redirect URI, and the code redeemed without one). The pending verifier is
  kept in a 0600 file beside the settings for its 15 minutes, since Android
  may stop the app while the person is in the browser.
- **a goroutine** — a scheduled run happens when the app comes to the front
  and one is due (`runIfDue`). Background sync while closed is not built.

## Switching modes

`core/ModeSwitch` is the one decision behind every switch (the native top
bar's ⋯, the strip above the web view, the launcher shortcut, Settings):
to the phone always applies; to a server applies when an address is
remembered, and otherwise asks for one *without saving the mode*, so Back
returns to the phone unchanged. `Modes` acts on it and re-publishes the
dynamic launcher shortcut, whose label ("Switch to server" / "Switch to
phone") follows the mode. Both modes' state is kept side by side in
`ConfigStore`; a switch moves no data.

## Native where it pays, in both modes

- **A share target** (`ShareActivity`, `core/SharedText`, `core/NoteName`).
  Shared text becomes a new note (named by the composer's rules —
  `NoteNameTest` holds `noteName.test.ts`'s cases) or a paragraph in today's
  note: through a server's API (`core/Capture`, with `base_mtime_ms`), or into
  the phone's vault by the same rules (`core/mesh/Notes`).
- **Launcher shortcuts**: Today (`/today`), New note (`/?new=1`), Settings, and
  the mode switch. `MainActivity.EXTRA_PATH` takes a web client path, never an
  address: `core/AppLinks.safe` keeps it to one, and `core/NativeRoute` reads
  it as a place in the native app, so the same shortcut works in both modes.
- **Find on this network** (`LanDiscovery`, `core/DiscoveryProtocol`, the Go
  responder in [`server/internal/discovery`](../../server/internal/discovery)).
  `DiscoveryProtocolTest` checks the constants against the Go source.
- **Downloads and the share sheet** for a server's page (the bridge,
  `Downloads`, `Sharing`, `SaveToDownloadsActivity`).
- **The developer badge** on the first screen, in settings and in the native
  top bar, with the web client's full-screen flash (`core/DevFlash`).

## Navigation and the bridge (server mode)

`core/NavigationPolicy` keeps only the server's pages (and `blob:`/`data:`) in
the web view; other `http(s)` goes to the phone's browser; `intent:` is
launched only after dropping any component or selector; `javascript:`,
`file:`, `content:` and the like are refused. `assets/thoughtmesh-bridge.js`
and the `ThoughtMeshAndroid` object are given to that origin alone. Messages
are `core/Bridge.kt`; the script defines `window.thoughtmeshApp`, which is how
the web client shows its ⚙ **App settings** button.

## Icons

Every icon is derived from `apps/web/public/icon.svg` by
[`server/cmd/thoughtmesh-icons`](../../server/cmd/thoughtmesh-icons)
(`npm run icons`); `go test ./cmd/thoughtmesh-icons` fails when a committed
copy has drifted or a `@drawable`/`@mipmap` reference names nothing. The
developer badge PNGs are copies of `apps/web/public/dev-badge*.png`.

## Code layout and checks

```
apps/android/
├── core/   plain Kotlin, JVM-tested, no Android:
│           mesh/  Paths, Vault, Links, Mesh, Merge, Notes, VaultArchive,
│                  Markdown, EditorOps, GraphLayout, RelativeTime
│           sync/  Plan, CloudSync, Dropbox, CloudSettings, SyncState
│           AppConfig (+ ModeSwitch, PhoneData), NativeRoute, Origin,
│           NavigationPolicy, AppLinks, Capture (+ SharedText, Journal),
│           NoteName, Bridge, Transfers, FileNames, AcceptTypes,
│           DiscoveryProtocol, DevFlash
└── app/    the Android shell: SetupActivity, Modes (+ SwitchModeActivity),
            MainActivity, PageBridge + assets/thoughtmesh-bridge.js,
            SettingsActivity, ShareActivity, Downloads, Sharing,
            SaveToDownloadsActivity, LanDiscovery, DevBadge, ConfigStore;
            phone/ the native app: NativeActivity, PhoneVault, Theme, Icons,
            NotesScreen, NoteScreen, EditorView, MarkdownView, PageScreens
            (New note, Today, Folders, Graph), SyncScreen
```

```bash
cd apps/android
./gradlew --no-daemon --max-workers=2 -PcoreOnly :core:test   # no Android SDK needed
./gradlew --no-daemon --max-workers=2 :core:test :app:lintDebug :app:assembleRelease
```

The full build needs JDK 17+ and the Android SDK — no Go, no Node.

Version: `-PappVersionName` and `-PappVersionCode` (the commit count), from
`scripts/version.mjs`, as the release workflow passes them; without them the
app is `dev`. CI is `.github/workflows/android.yml`; the release attaches the
APK as `thought-mesh.apk`.

## Signing

Releases are signed with one fixed key, read from the `ANDROID_KEYSTORE_BASE64`
and `ANDROID_KEYSTORE_PASSWORD` repository secrets (a PKCS12 keystore, alias
`harbor`, shared by every Harbor app), so each release installs over the last.
A build without them, any local build included, falls back to the debug key.
