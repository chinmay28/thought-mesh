# Thought Mesh for Android — how it is built

The app (`apps/android`) is Thought Mesh's own web client in a web view, in
front of one of two servers: a server on another machine (thin client), or the
real `thoughtmesh` binary running on the phone (full stack). Using it is in the
[guide](../../docs/android.md). It is modelled file for file on SAND Vault for
Android in SAND Harbor, by way of its siblings HomeAPI and HostMan.

```
 ┌──────────────────────── the phone ───────────────────────────────┐
 │  MainActivity                                    ShareActivity    │
 │   WebView ── Thought Mesh's web client,          (share sheet)    │
 │     ▲        from Origin only                    Capture ──┐      │
 │     │  thoughtmesh-bridge.js (document start, Origin only)  │      │
 │     │  ThoughtMeshAndroid ⇄ PageBridge: settings, save, share     │
 │     │                                       POST/PUT /api/notes   │
 │     │ thin client            full stack                    │      │
 │     │     │               http://127.0.0.1:8881  ◄──────────┘      │
 │     │     │                     ▲                                 │
 │     │     │  ServerService ── ServerSupervisor ── libthoughtmesh.so│
 │     │     │  (foreground)       restart, log    serve --vault …   │
 │     │     │                     ▲  THOUGHTMESH_DNS_FILE ← DnsWatcher
 └─────┼─────┼─────────────────────┼─────────────────────────────────┘
       │     ▼                     ▼
       │  http(s)://server:8881    Dropbox (two-way sync)
       └── UDP 8882 THOUGHTMESH-DISCOVER/1 (Find on this network)
```

## One interface, two servers

The web client already does everything, and is built for a phone. A native
client would have to be written again for each screen and would fall behind
the moment the web gained one, so the app shows the server's page and adds
only what a web view lacks. The two modes differ in one thing, the origin the
web view opens: the configured server, or `http://127.0.0.1:<port>`. The
bridge, navigation rules and the share target are the same code keyed on that
origin.

## Several servers, and failing over between them

"Connect to a server" holds an ordered list of servers, not one address
(`core/ServerList`: add, edit, remove, move up/down, use; duplicates — the
same origin however it was typed — refused; the last one kept while the app
is connecting to a server). Its order is the order failover tries them; the
entry shown is *the server in use*, and the web view's origin lock, the bridge
and the share target are all keyed on that one origin, exactly as they were on
the single address. The list is one JSON value in the settings (`servers`);
the first load after the update reads the old `server_address` as its only
entry and saves it, and the address of the server in use is still written
there so an older build installed over this one opens the same server. The
phone's own server is never an entry: failover is "Connect to a server" only.

Why: servers that sync with each other (`internal/peer`) usually hold the same
vault, so either can serve the phone.

- **Watching** (`FailoverWatcher`, glue; `core/Failover`, every decision). While
  `MainActivity` is started (onStart → onStop) in server mode, the server in use
  gets a `GET /api/health` every 15 s (`core/ServerProbe`: plain
  `HttpURLConnection`, 5 s connect + 5 s read, read by `Health`, failures worded
  by `core/Reasons` — "timed out", "connection refused", "name not found",
  "HTTP 503", "not a Thought Mesh server"). A main-frame load error that means
  unreachable (`core/PageError`: host lookup, connect, timeout, I/O, unknown —
  never an HTTP status, which the server itself sent) counts as a failed probe
  and asks for another at once. Two failures in a row declare it unreachable.
- **Failing over.** The other entries are probed in list order, the one in use
  skipped; the first healthy one becomes the server in use and the activity is
  recreated on its **start page** (a note's path on one vault need not exist on
  another — they may not have synced yet), which re-locks the origin. The list
  is never reordered. If none answers, the page shows "cannot reach" with
  Retry and every entry — the one in use first — is tried every 15 s; the first
  to answer is switched to (a failover) or, if it is the one in use, simply
  reloaded. **No automatic fail-back**: an earlier server coming back does not
  move the page under the person (`Failover.FAIL_BACK`, one constant).
- **Telling the person** (`FailoverNotices`). Every automatic switch is a
  snackbar on the main screen — "Couldn't reach A — switched to B", with a
  *Failover history* action — a notification on the *Server failover* channel
  (default importance; tapping opens the app) and an entry in the journal.
  "No server answered" is announced the same way, once, when it starts (only
  with two or more servers: with one there is nothing to fail over to, and
  the page's own "cannot reach" says it). Notifications need
  `POST_NOTIFICATIONS` on Android 13+: `ServersActivity` asks, with a one-line
  reason, when a second server is saved; refused, the snackbar still shows.
- **The journal** (`core/FailoverJournal`): the last 20 events, newest first,
  as JSON in the settings (`failover_journal`) — time, kind (`failover` /
  `none-reachable`), from, to, reason. Anything unreadable in it is dropped,
  never thrown. `FailoverHistoryActivity` lists it in the phone's date format
  and zone, with Clear. A server picked by hand is not a failover and is not
  journalled.
- **The share target fails over too** (`core/WriteTarget`). A note shared from
  another app goes to the server in use if it answers its health check, else
  to the next in list order that does; a write that got no answer at all moves
  on, a server that answered and refused is final. Landing elsewhere makes that
  server the one in use (so the note opens where it is) and is announced and
  journalled like any failover; no server taking it is reported as *Not saved*,
  with each server's reason. Today's note keeps `base_mtime_ms` on whichever
  server it lands.

`FailoverTest`, `ServerListTest` and `FailoverJournalTest` hold every rule as a
case; `ServerProbeTest` runs the probe against real HTTP servers on loopback
(healthy, another app, 503, a closed port, one that never answers). There is
no emulator in CI, so the Android half is build- and lint-checked only.

## The server on the phone

- **The binary.** Gradle's `buildThoughtmeshServer-arm64-v8a` (before
  `preBuild`) runs `go build` with `CGO_ENABLED=0 GOOS=android GOARCH=arm64`,
  stamped with the version, into `lib/arm64-v8a/libthoughtmesh.so`. Android
  executes files only from an app's native library directory, and only when
  they are installed as files (`useLegacyPackaging`), hence the name.
  `GOOS=android` rather than a static linux binary, as SAND Vault does:
  Thought Mesh has no SQLite and no C at all, so the android port builds
  without cgo and reads the system's zone database. The binary embeds the web
  client, so the build first runs `npm run build --workspace @thoughtmesh/web`
  (skipped when `apps/web` is unchanged) and syncs `apps/web/dist` into
  `server/cmd/thoughtmesh/webdist`, as the release workflow and quickstart do.
  `-PappServer=false` builds a thin client without Go or Node;
  `-PappServerAbis=arm64-v8a,x86_64` adds an emulator build (static linux,
  `timetzdata`).
- **The files are the data — still.** `core/ServerLaunch` passes
  `--vault <files>/thoughtmesh/vault` and `--cloud-settings
  <files>/thoughtmesh/thoughtmesh-cloud.json`: the vault holds notes and
  nothing else, and the Dropbox settings, tokens, sync state and pre-sync
  backups live beside it, never in it — the server's own rule, which a test in
  `ServerLaunchTest` pins.
- **What Android lacks**, and how the server is told (all additive; each is
  inert unset, so it is the same binary as everywhere else):
  - `/etc/resolv.conf`. Dropbox sync needs names resolved. `DnsWatcher` writes
    the current network's DNS servers to a file on every network change and
    names it in `THOUGHTMESH_DNS_FILE`;
    [`server/internal/hostenv`](../../server/internal/hostenv) installs a
    resolver that re-reads it (`THOUGHTMESH_DNS`, 1.1.1.1 and 8.8.8.8, only
    while the phone names none). Ported from HostMan.
  - The local zone: Go on Android starts in UTC; `THOUGHTMESH_TZ` carries the
    phone's, which history subjects, sync times and the log are written in.
  - `git`. Version history shells out to it, and a phone has none: the server
    turns history off by itself (`history.Repo.Available()` is false, every
    call a no-op, the API says `available: 0`), exactly as on any machine
    without git — `cmd/thoughtmesh`'s `TestHistoryWithoutGitIsOffNotAnError`
    pins that it starts. Cloud sync then keeps its pre-sync zip backups, the
    undo it uses wherever history is missing. Dropbox sync is how a phone
    vault is backed up and shared.
  - `HOME` and `TMPDIR` point at the app's own directories (`/sdcard` and
    `/data/local/tmp` are not writable).
- **Binding.** `--host 127.0.0.1 --discovery-port 0` by default: only this
  phone's apps can reach it. *Serve other devices* passes `--host 0.0.0.0
  --discovery-port 8882`.
- **Keeping it running.** `ServerService` is a foreground service
  (`specialUse`) owning one `core/ServerSupervisor`, exactly as SAND Vault's:
  health wait on `/api/health`, restart with backoff, left down after five
  exits in two minutes (with the log's tail), SIGTERM then SIGKILL (a note
  write is write-then-rename, so none is left half written), and a server an
  earlier run left behind found in `/proc` by its program path and ended first.

`core/ServerLaunch.kt` is the whole command line and environment, tested on
its own — including that every flag it passes is one `cmd/thoughtmesh`
declares and every variable one `hostenv` reads.

## Native where it pays

- **A share target** (`ShareActivity`, `core/Capture`, `core/SharedText`,
  `core/NoteName`). Text or a link shared from another app becomes a new note
  or a paragraph in today's journal note, written through the server's own
  API — `POST /api/notes`, or `GET` + `PUT` with `base_mtime_ms` — so the
  server still names, files and links it. A new note is named from its first
  line by the web composer's rules (`NoteNameTest` holds the cases of
  `noteName.test.ts`), stepping past taken names on a 409 as the composer does;
  today's note is created as `/today` creates it, and a 409 on the save reads
  it again rather than overwriting an edit made meanwhile. On the phone's own
  server, the server is started first. The note then opens in the app.
- **One tap between the modes** (`core/OneTapSwitch`, `ModeShortcut`). The
  first section of Settings (*Where your notes are*) names the current mode —
  *On this phone* or the server in use — with "Switch to this phone" /
  "Switch to *host*"; a dynamic launcher shortcut does the same. Both send
  `MainActivity.ACTION_SWITCH` carrying the target mode (so a stale pinned
  copy is a no-op), and Settings closes as it sends it. Nothing of the app's
  sits above the web view; the page has the whole screen. A switch
  saves only the mode and goes through the path Settings takes (server on the
  phone started or stopped, page reopened); the remembered server list and the
  one in use are kept as they are on the phone. With no server remembered it
  opens the setup screen for the address only, saving nothing until it
  succeeds. `OneTapSwitchTest` covers every state.
- **Settings is always reachable**: the page's ⚙, the static Settings
  launcher shortcut, the status screen's button, and — over a page with no ⚙
  of its own (a server older than it) — a small translucent button the app
  draws in the page's header, just inside the developer mark. The page's ⚙
  calls `settingsShown()` over the bridge when it mounts — it sits in the app
  shell's header (`AppLayout`), on every route, and mounts once per load; `core/SettingsFallback`
  (tested) shows the app's button only once a page has finished loading
  without saying so, after a 1.5 s grace, and never over the status
  screen. A new page load starts the question afresh.
- **Launcher shortcuts**: Today (`/today`), New note (`/?new=1`, the composer
  the web's "+" opens) and Settings, plus the dynamic switch above. `MainActivity.EXTRA_PATH` takes a path,
  never an address: `core/AppLinks.safe` keeps it to one on the configured
  origin.
- **Find on this network** (`LanDiscovery`, `core/DiscoveryProtocol`, the Go
  responder in [`server/internal/discovery`](../../server/internal/discovery)):
  a UDP broadcast of `THOUGHTMESH-DISCOVER/1` to port 8882, answered with port,
  name and version, only to private addresses and never on a loopback bind.
  `DiscoveryProtocolTest` checks the constants against the Go source.
- **Downloads and the share sheet** (the bridge, `Downloads`, `Sharing`,
  `SaveToDownloadsActivity`): ported whole. Thought Mesh's page downloads
  nothing today; `<a download>` and `navigator.share({files})` work the day it
  does, into *Downloads/Thought Mesh*.
- **The developer badge** on the setup screen and in settings, with the web
  client's full-screen flash (`core/DevFlash`, checked against `styles.css`'s
  keyframes by a test).

Not built, on purpose: a native editor (the web client is the interface),
version history on the phone (it would mean shipping git), and full stack on
32-bit ARM.

## Navigation and the bridge

`core/NavigationPolicy` keeps only the origin's pages (and `blob:`/`data:`) in
the app; other `http(s)` — Dropbox's sign-in among them — goes to the phone's
browser; `intent:` is launched only after dropping any component or selector
and limiting it to browsable apps; `javascript:`, `file:`, `content:` and the
like are refused.

`assets/thoughtmesh-bridge.js` and the `ThoughtMeshAndroid` object are given
to the origin alone (`addDocumentStartJavaScript` and `addWebMessageListener`
with that origin as the only rule). Messages are `core/Bridge.kt`: `hello`,
`settings`, `settings_shown` (the page's ⚙ is on screen), and the chunked file transfer (`begin`/`chunk`/`end`, `fetch`,
`share`) whose limits `core/Transfers.kt` enforces. The script defines
`window.thoughtmeshApp`, which is how the web client knows to show its ⚙
**App settings** button (`apps/web/src/lib/nativeApp.ts`, tested in
`AppSettingsButton.test.tsx`), which calls `settingsShown()` when it mounts
if the app offers it; a browser has no such object and sees no change.
`BridgeTest` reads the script and checks every message type it sends is one
`BridgeRequest.parse` knows.

## Icons

Every icon is derived from `apps/web/public/icon.svg`, the mark the web client
already shows, by [`server/cmd/thoughtmesh-icons`](../../server/cmd/thoughtmesh-icons)
(`npm run icons`): the 48dp `mipmap-*/ic_launcher.png`, the adaptive icon's
108dp foreground with the artwork in the 72dp safe zone over
`ic_launcher_background` (the SVG's plate colour), its white silhouette as the
themed (monochrome) icon and as the 24dp notification icon
`drawable-*/ic_stat_thoughtmesh.png`, and `drawable-nodpi/thoughtmesh_logo.png`.
It reads the SVG's small subset (rounded rects, round-capped lines, circles,
groups that hand down paint) and renders it by signed distance, supersampled;
anything outside that subset is an error, not a guess. `go test
./cmd/thoughtmesh-icons` (part of `npm test`) fails when a committed copy has
drifted, or a `@drawable`/`@mipmap` reference names nothing. The developer
badge PNGs are copies of `apps/web/public/dev-badge*.png`.

## Code layout and checks

```
apps/android/
├── core/   plain Kotlin, JVM-tested, no Android:
│           Origin, NavigationPolicy, AppConfig, ServerList, ModeSwitch (+ OneTapSwitch), SettingsFallback,
│           Failover (+ WriteTarget), FailoverJournal, ServerProbe (+ Reasons, PageError), ServerLaunch
│           (+ DnsList, MachineName), ServerSupervisor (+ RestartPolicy,
│           StaleServers), Health, AppLinks, Capture (+ SharedText, Journal),
│           NoteName, Bridge, Transfers, FileNames, AcceptTypes,
│           DiscoveryProtocol, DevFlash
└── app/    the Android shell: MainActivity, PageBridge + assets/thoughtmesh-bridge.js,
            ServerService + LocalServer + DnsWatcher, ShareActivity, Downloads,
            Sharing, SaveToDownloadsActivity, SetupActivity, SettingsActivity, ModeShortcut,
            ServersActivity, FailoverWatcher, FailoverNotices, FailoverHistoryActivity,
            LanDiscovery, DevBadge, ConfigStore
```

```bash
cd apps/android
./gradlew --no-daemon -PcoreOnly :core:test          # no Android SDK needed
./gradlew --no-daemon :core:test :app:lintDebug :app:assembleRelease
```

The full build needs Go and Node (`npm ci` in the repository root first) as
well as JDK 17+ and the Android SDK.

Version: `-PappVersionName`, `-PappVersionCode` (the commit count) and
`-PappVersionDate`, from `scripts/version.mjs`, as the release workflow passes
them; without them the app is `dev`. CI is `.github/workflows/android.yml`;
the release attaches the APK as `thought-mesh.apk`.

## Signing

Releases are signed with one fixed key, read from the `ANDROID_KEYSTORE_BASE64`
and `ANDROID_KEYSTORE_PASSWORD` repository secrets (a PKCS12 keystore, alias
`harbor`, shared by every Harbor app), so each release installs over the last.
A build without them, any local build included, falls back to the debug key.
