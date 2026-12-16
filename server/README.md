# Thought Mesh server

The Go backend: a REST API over a **vault** — an ordinary folder of markdown
files — plus the built PWA, served from one origin as a single static binary.

```bash
go run ./cmd/thoughtmesh                 # serve on :8881, vault at ./data/vault
go run ./cmd/thoughtmesh serve --vault ~/notes --port 9000
go test ./...
```

Packages:

- `internal/vault` — the note store. Files are the data: path validation,
  list/read/write/create/delete/rename, atomic writes, hidden-entry skipping.
- `internal/mesh` — everything derived: wikilink parsing, resolution,
  backlinks, graph, search, and rename-with-link-rewrite. In-memory only,
  rebuilt from the files on demand (cached per file by mtime+size).
- `internal/cloud` — automatic Dropbox sync: OAuth (redirect + paste-a-code),
  folder browsing, scheduled upload of the vault zip. Settings and tokens in a
  0600 JSON file outside the vault (`cloud.Store`).
- `internal/peer` — two-way sync with another Thought Mesh over HTTP: the
  caller's loop (`Service`), what the called side serves (`Receiver`), and the
  conflicts and decisions it holds for its callers (`Inbox`). Uses
  `cloud.Engine` — the same three-way comparison as Dropbox sync — against
  its own state files, also outside the vault.
- `internal/api` — the HTTP layer; wire contract pinned by `api_test.go`,
  `cloud_test.go` and `peer_test.go` (which runs two servers against each
  other).
- `internal/version` — calendar version `vYEAR.MONTH.<commit count>`; the
  commit's month (`Date`) and count (`Patch`) are stamped at link time (see
  `scripts/version.mjs --ldflags` at the repo root).
- `internal/discovery` — the UDP responder behind the Android app's "Find on
  this network" (`THOUGHTMESH-DISCOVER/1` on 8882; `--discovery-port 0` turns
  it off, a loopback bind never answers).
- `internal/hostenv` — DNS and the time zone for a host without
  `/etc/resolv.conf` or a local zone (Android): `THOUGHTMESH_DNS_FILE`,
  `THOUGHTMESH_DNS`, `THOUGHTMESH_TZ`; a no-op when they are unset.
- `cmd/thoughtmesh` — CLI (`serve`, `version`, `help`), embeds `webdist/`.

Build the deployable binary from the repo root with `npm run build` (compiles
the PWA, then the server with the version stamped in). `CGO_ENABLED=0` always.
