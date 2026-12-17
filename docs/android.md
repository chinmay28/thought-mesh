# Thought Mesh for Android

The Android app is Thought Mesh's own web client in an app of its own, in
front of one of two servers:

- **Connect to a server** (thin client) — Thought Mesh runs on another
  machine, a Raspberry Pi or a home server, and every device shares its
  vault. The phone opens it, as a browser would, and adds a few things a
  browser can't.
- **Keep the notes on this phone** (full stack) — the real `thoughtmesh`
  server runs on the phone itself, with the vault in the app's private
  storage. No other machine needed.

Download: **[`thought-mesh.apk`](https://github.com/chinmay28/thought-mesh/releases/latest/download/thought-mesh.apk)**
from the latest release (Android 10 or newer; full stack needs a 64-bit ARM
phone, which is nearly all of them). Allow your browser to install apps when
Android asks. Each release is signed with the same key, so a newer APK
installs over the old one and keeps your settings and notes.

## First run

The first screen asks where your notes are.

**Connect to a server.** Type the address, or tap **Find on this network**:
servers on the same Wi-Fi answer with their name and address (Thought Mesh
answers a UDP broadcast on port 8882 — see `--discovery-port`; a server bound
to `127.0.0.1` never answers). An address without `http://` means plain HTTP
on Thought Mesh's port, 8881: `pi.local` is `http://pi.local:8881`. An
`https://` address over Tailscale Serve or a reverse proxy works too; a private
CA works once it is installed in Android's settings.

You can add more servers later — see *Several servers* below.

**Keep the notes on this phone.** The server starts in the background and the
app opens it at `http://127.0.0.1:8881`, reachable from this phone only. A
notification says it is running, with a **Stop** button.

The version is in small text under **Continue**. The badge at the bottom is
the developer's; tap it.

## Using it

It is the same app as in a browser: notes, wikilinks and backlinks, folders,
the graph, Today, Sync. On top of that:

- **Share to Thought Mesh.** Share text or a link from any app and pick
  Thought Mesh: choose **New note** (named from the first line — a shared
  page's title — exactly as the home page's composer names one) or **Add to
  today's note** (a new paragraph at the end of `journal/YYYY-MM-DD.md`,
  created if it isn't there yet). The note opens in the app afterwards. If
  someone else edits today's note at the same moment, their edit is kept and
  yours goes after it.
- **Switch in one tap.** The top of the app's Settings, *Where your notes
  are*, says which Thought Mesh you are looking at — *On this phone* or the
  server in use — and **Switch to this phone** / **Switch to *server*** goes
  to the other one: Settings closes and the app opens it. Nothing is moved or
  deleted: your list of servers and the phone's vault both stay where they
  are, and the server on the phone starts or stops with the switch. With no
  server remembered yet, the switch asks for one (Back leaves you on the
  phone). On a phone that cannot run Thought Mesh there is nothing to switch
  to, so only the server is named.
- **Shortcuts.** Long-press the app icon for **Today**, **New note** (the
  composer, with the keyboard up), **Settings**, and **Switch to this phone**
  or **Switch to *server*** — whichever mode you are not in.
- **App settings** is the ⚙ in the page's header, inside the app only. A
  server older than that ⚙ has none in its page, so there
  the app puts a small, faint ⚙ of its own in the header instead. The
  **Settings** shortcut on the app icon works whatever the server, and so
  does the button on the screen shown when a server cannot be reached.
- Links to other sites open in your browser — Dropbox's sign-in included.

## Several servers

If you run more than one Thought Mesh and keep them in sync (Sync page, *With
another Thought Mesh*), the app can use whichever one is up. In
**Settings → Servers**:

- **Add a server** (an address and, if you like, a name), or **Find on this
  network**. The same server twice is refused, however its address is typed.
- Tap a server to **Use now**, **Edit**, **Move up** / **Move down** or
  **Remove** it. The one marked *in use* is the one the app opens.
- The order is the order the app falls back in. While the app is connected to
  a server, the last one can't be removed — switch to keeping the notes on
  this phone instead, if that's what you want.

**Failover.** While the app is open it checks the server in use every 15
seconds. If it fails twice in a row (or a page won't load and the next check
fails too), the app opens the first server further down the list that
answers, at its home page, and tells you: a notice at the bottom of the screen
("Couldn't reach *A* — switched to *B*") and a notification. If none answers,
you get the usual *Cannot reach* screen with **Retry**, and the app keeps
trying all of them every 15 seconds and opens the first that comes back. It
never moves you back by itself when an earlier server returns — pick it in
the list when you want it. Nothing is checked while the app is in the
background, or when the notes are on this phone.

On Android 13 and newer the app asks to show notifications when you add a
second server. If you say no, the notice inside the app still shows.

**Failover history** (in the server list, in Settings and on the notice)
lists the last 20 times the app moved by itself: when, from where, to where,
and why ("timed out", "connection refused", "name not found", "HTTP 503",
"not a Thought Mesh server" …). **Clear** empties it. Servers you pick
yourself are not in it.

**Sharing to Thought Mesh** uses the same list: if the server in use doesn't
answer, the note goes to the next one that does (which then becomes the one in
use, with the same notice), and if none answers you are told it was **not
saved** — it is never lost quietly.

After updating from a version with a single server address, that address is
the list's only entry; nothing else changes.

## On the phone: what is different

- **No version history.** History is the vault kept as a git repository, and
  a phone has no `git`. The server notices and turns it off by itself, exactly
  as it does on any machine without git: a note's history and the Sync page
  say this server keeps none, and nothing else changes.
- **Dropbox sync is how a phone vault is backed up and shared.** Set it up on
  the Sync page as on a server (your own Dropbox app key; see the README). Use
  **paste a code** to connect: the redirect flow needs an https address the
  phone doesn't have. Before a sync replaces or deletes anything on the phone,
  the server zips the vault first — that is the undo, in place of history.
- **Syncing the phone with a server.** On the Sync page, under *With another
  Thought Mesh*, type your server's address — an IP address is the safest on a
  phone (`192.168.1.5:8881`), since names like `pi.local` are often not
  resolvable there. The phone then keeps its vault and the server's the same
  whenever it can reach it, and carries on alone when it cannot; a note
  changed on both is asked about on both. The phone does the calling, so it
  does **not** need *Serve other devices on this network* for this. It only
  syncs while its server is running — turn on *Keep running when the app is
  closed* if it should happen in the background. Pairing the other way round
  (typing the phone's address into a server) needs the phone shared on the
  network and reachable at a stable address, which is rarely what you want.
- **Where things are.** The vault is a plain folder of markdown files in the
  app's private storage; the Dropbox settings, tokens and sync state — and what it
  keeps for syncing with another Thought Mesh — sit
  *beside* it, never inside it, as on a server. Uninstalling the app deletes
  both — sync to Dropbox first if the notes matter.
- **Settings → Serve other devices on this network** binds the server to every
  interface, so a laptop on the same Wi-Fi can open the phone's notes at the
  address the notification shows, and other Thought Mesh apps can find it.
  Thought Mesh has no password: only do this on a network you trust.
- **Keep running when the app is closed** keeps the server (and a scheduled
  Dropbox sync) going in the background, with its notification.
- **Server log** in Settings shows what the server said, if it would not
  start.

## Settings

| Setting | What it does |
| --- | --- |
| Where your notes are | This phone or the server in use, and one tap to switch to the other; each keeps its own settings |
| Servers | The thin client's servers, in failover order, and the one in use |
| Failover history | The last 20 automatic switches between servers |
| Serve other devices on this network | Full stack: listen on every interface and answer the network search |
| Keep running when the app is closed | Full stack: leave the server up after the app closes |
| Name on the network | What other apps list this phone as |
| Port | Full stack: the port, 8881 by default |
| Server log, Restart, Stop | Full stack: the server's own controls |

How the app is built is in [`apps/android/README.md`](../apps/android/README.md).
