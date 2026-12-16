# Thought Mesh

Interconnected note taking — a self-hosted alternative to
[Obsidian](https://obsidian.md)-style linked notes, built as a **client-server**
app so every device shares one vault:

- **Your notes are plain markdown files.** The vault is an ordinary folder of
  `.md` files on your server — grep it, `git` it, sync it, open it in any other
  editor (Obsidian included). There is no database; the files *are* the data.
- **Wikilinks and backlinks.** Link notes with `[[double brackets]]`
  (`[[Note]]`, `[[Note|shown text]]`, `[[Note#heading]]`). Every note shows its
  *linked mentions* — who links here, with context. Renaming a note rewrites
  the links that point at it, everywhere.
- **A graph of your mesh.** Every note a dot, every link a thread — including
  “ghost” notes you've linked to but not written yet; tap one to create it.
- **Mobile-friendly PWA.** The web client is installable and behaves like an
  app on a phone — no app store, no native build. Editing, autocomplete for
  `[[links]]`, search, and the graph all work one-handed.
- **An Android app.** [`thought-mesh.apk`](https://github.com/chinmay28/thought-mesh/releases/latest/download/thought-mesh.apk)
  opens your server, or runs the whole of Thought Mesh on the phone with the
  vault in its private storage (synced with Dropbox; no version history there,
  since a phone has no git). Share text or a link from any app to make a note
  or add it to today's; long-press the icon for Today and New note. See
  [`docs/android.md`](./docs/android.md).
- **Daily notes.** The Today tab opens (or creates) `journal/YYYY-MM-DD.md`.
- **Folders are categories.** A note's folder is its category — one per note,
  and it's the real directory on disk, so `ls`, `grep` and Obsidian all agree
  with the app. Browse the whole tree, rename a folder (the notes move and the
  links pointing into it are rewritten) or remove one (its notes move up a
  level; nothing is deleted).
- **Two-way Dropbox sync.** Point the server at a folder in your Dropbox and
  the two are kept in step, hourly, daily, weekly, monthly or on demand. The
  folder holds your vault as an ordinary directory tree — same notes, same
  folders, plain markdown readable anywhere — so a note edited on another
  device comes back down, and one deleted anywhere goes away everywhere. The
  deployment registers its own OAuth app (no shipped credentials), and the
  stored grant lives *outside* the vault so it can never leak into a vault you
  sync by other means.
- **Sync one Thought Mesh with another.** Run one on a Pi and one on a phone,
  type either one's address into the other's Sync page, and their vaults are
  kept the same — checked every half minute, nothing to set up on the other
  side. Each works by itself while the other is off and they catch up when it
  is back. A note changed on both in the meantime is never overwritten: both
  ask which version to keep (or merge them), and an answer on either settles
  it on both. Like everything else here it assumes a network you trust.
- **Every version of every note, kept.** Your vault is an ordinary git
  repository, and the server commits it a couple of minutes after you stop
  writing and around every sync — so "what did this note say last week?" is a
  tap on the note, and putting that version back is another. The whole vault
  can be rolled back to any point, and rolling back is itself just another
  version, so it can be undone the same way. Nothing is ever rewritten, and
  `git log` in your vault reads it all without Thought Mesh in the loop.
  (Needs `git` installed; without it the server says so and carries on.)
- **Conflicts are yours to settle.** When the same note changed in two places,
  nothing is overwritten: both versions stay put and you choose — keep mine,
  take theirs, or merge them. The merge combines edits to different parts of
  the note by itself and asks only about the lines that genuinely collide. The
  same three choices show up in the editor when a save lands on a note that
  moved underneath it. Before a sync replaces anything locally, the server
  zips your vault as it was — undo is a tap away on the Sync tab.
- **One shared source of truth.** A small Go backend owns the vault; desktop
  and mobile clients all read and write the same notes.
- **No accounts, no auth.** Meant to run on a trusted network (your LAN, a
  Tailscale tailnet, a VPN). Anyone who can reach the server can use it.

**How does it compare to Obsidian?** See the honest, feature-by-feature
comparison in [`docs/FEATURES.md`](./docs/FEATURES.md) — including what
Obsidian does better today.

## Layout

```
thought-mesh/
├── docs/
│   ├── ARCHITECTURE.md       # design & architecture — the reasoning document
│   ├── FEATURES.md           # detailed comparison with Obsidian
│   └── android.md            # the Android app's user guide
├── server/                   # the Go backend — REST API over the vault, compiles to ONE static binary
│   ├── cmd/thoughtmesh/      #   entrypoint; embeds the built PWA at release time
│   └── internal/             #   vault (file store), mesh (link index), cloud (sync engine, Dropbox), peer (sync with another Thought Mesh), HTTP layer
├── apps/
│   ├── web/                  # @thoughtmesh/web — installable PWA client (Vite + React)
│   └── android/              # the Android app: thin client, or the server on the phone
├── scripts/                  # version.mjs (the one version assembler), quickstart.sh (install / uninstall)
└── deploy/                   # reference systemd unit
```

The deployable artifact is a **single static Go binary** (`server/bin/thoughtmesh`)
that serves the REST API and the PWA from one origin, with zero runtime
dependencies — Node is only needed at build time to compile the web client.

## Getting started

```bash
npm install                                   # Node >= 20.10 (build/dev tooling)

# Terminal 1 — the backend API (Go >= 1.23; newer toolchains fetch automatically):
cd server && go run ./cmd/thoughtmesh          # http://localhost:8881

# Terminal 2 — the web client with hot reload:
npm run dev --workspace @thoughtmesh/web       # http://localhost:5173, proxies /api
```

Notes land in `./data/vault` by default; point the server at an existing
folder of markdown (an Obsidian vault works) with
`go run ./cmd/thoughtmesh serve --vault ~/notes`.

### Install on a server (Raspberry Pi, home server, VPS)

One command installs Thought Mesh as a hardened systemd service — idempotent,
re-run it to upgrade in place with automatic vault backup and rollback:

```bash
curl -fsSL https://raw.githubusercontent.com/chinmay28/thought-mesh/main/scripts/quickstart.sh | sudo bash
```

Prefer the prebuilt static binary from a GitHub release (no toolchain at all):

```bash
curl -fsSL https://raw.githubusercontent.com/chinmay28/thought-mesh/main/scripts/quickstart.sh | sudo THOUGHTMESH_INSTALL=release bash
```

To uninstall, run the same line with `--uninstall`. It stops and removes the
service and the installed code, and keeps your data — the vault (with its
version history), cloud sync settings and backups under `/var/lib/thoughtmesh`
— printing the command to delete those too if you want them gone:

```bash
curl -fsSL https://raw.githubusercontent.com/chinmay28/thought-mesh/main/scripts/quickstart.sh | sudo bash -s -- --uninstall
```

See the header of [`scripts/quickstart.sh`](./scripts/quickstart.sh) for every
knob (port, vault location, service user, pinning a branch or release).

## Commands

```bash
npm test             # vitest (web) AND `go test ./...` (server)
npm run build        # web bundle + `go build` → server/bin/thoughtmesh
npm run typecheck    # tsc --noEmit + `go vet`
npm run icons        # regenerate the Android icons from apps/web/public/icon.svg
```

The Android app (JDK 17+, the Android SDK, Go and Node; `npm ci` first):

```bash
cd apps/android && ./gradlew --no-daemon :core:test :app:lintDebug :app:assembleRelease
```

## Documentation

| Document | What it covers |
| --- | --- |
| [`docs/ARCHITECTURE.md`](./docs/ARCHITECTURE.md) | The design: why the files are the data, how the link mesh is derived, the API contract, cloud sync, trust model |
| [`docs/FEATURES.md`](./docs/FEATURES.md) | Feature-by-feature comparison with Obsidian, and the gaps that matter |
| [`server/README.md`](./server/README.md) | Backend package map and Go workflows |
| [`apps/web/README.md`](./apps/web/README.md) | Web client structure and workflows |
| [`docs/android.md`](./docs/android.md) | The Android app: install, the two modes, sharing into it, what differs on a phone |
| [`apps/android/README.md`](./apps/android/README.md) | How the Android app is built, and why |
| [`CLAUDE.md`](./CLAUDE.md) | Working conventions for changing this codebase |

## Versioning

Calendar-based: `vYEAR.MONTH.<commit count>` — every commit is a patch
release, so `v2026.8.311` is the 311th commit on the 2026.8 line. Year and
month are the month of the commit being built (its committer date, in the
committer's own timezone), so there is nothing to bump and a rebuild of an old
commit still names what it shipped as; it is never the build clock. The patch
number is the git commit count. Both are stamped into the binary, the web
bundle and the Android app at build time by
[`scripts/version.mjs`](./scripts/version.mjs), so the app header,
`/api/health` and the APK always agree; a version ending in `.0` is an
unstamped development build.

## License

Thought Mesh is free software under the **GNU AGPL-3.0-only** — see
[`LICENSE`](./LICENSE). It's a network app, so AGPL §13 applies to operators:
if you run a modified Thought Mesh for others over a network, you must offer
them its source.
