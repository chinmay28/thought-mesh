package peer

import (
	"log"
	"sync"
	"time"

	"github.com/chinmay28/thought-mesh/server/internal/cloud"
	"github.com/chinmay28/thought-mesh/server/internal/history"
	"github.com/chinmay28/thought-mesh/server/internal/vault"
)

// Receiver is the called side: this server's vault as another Thought Mesh
// reads and writes it, and the conflicts that server has told it about.
//
// It holds no sync state — the caller keeps that — and so needs nothing set
// up. What it guards is the vault: every path goes through
// vault.CleanFilePath, and every write says which version it believes it is
// replacing.
type Receiver struct {
	Vault cloud.LocalStore
	// History is the vault's git history; a nil *Repo is a disabled one.
	History *history.Repo
	// Backups writes the zip that stands in for a history without git.
	Backups *cloud.Backups
	Inbox   *Inbox
	// Self reports this server's instance id and name.
	Self  func() (id, name string, err error)
	Clock func() time.Time

	mu sync.Mutex
	// hashes remembers each file's content hash against its size and mtime,
	// so a listing every half minute costs a stat-walk rather than a reread of
	// the vault — the same shortcut the link index takes.
	hashes map[string]hashed
	// guarded is whether the safety copy has been taken since the last
	// listing, i.e. for the run of writes now arriving.
	guarded bool
}

type hashed struct {
	size, mtimeMs int64
	hash          string
}

func (r *Receiver) now() time.Time {
	if r.Clock != nil {
		return r.Clock()
	}
	return time.Now()
}

// Tree lists the vault for a caller, with what is waiting here for it.
func (r *Receiver) Tree(caller Caller) (*Tree, error) {
	id, name, err := r.Self()
	if err != nil {
		return nil, err
	}
	files, err := r.Vault.Files()
	if err != nil {
		return nil, err
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	// A listing is the start of a caller's run: the writes that follow it get
	// a fresh safety copy before the first of them lands.
	r.guarded = false
	out := make([]cloud.RemoteFile, 0, len(files))
	next := make(map[string]hashed, len(files))
	for _, f := range files {
		rel, err := vault.CleanFilePath(f.Path)
		if err != nil {
			continue // not something the other side could hold either
		}
		known, ok := r.hashes[rel]
		if !ok || known.size != f.Size || known.mtimeMs != f.MtimeMs {
			data, err := r.Vault.ReadFile(rel)
			if err != nil {
				continue // vanished between the walk and the read
			}
			known = hashed{size: f.Size, mtimeMs: f.MtimeMs, hash: cloud.ContentHash(data)}
		}
		next[rel] = known
		out = append(out, cloud.RemoteFile{
			Rel: rel, Hash: known.hash, Rev: known.hash, Size: f.Size, ModifiedMs: f.MtimeMs,
		})
	}
	r.hashes = next

	// A server asked to pair with its own address lists itself on the way to
	// being refused; that is not a caller.
	if caller.ID != id {
		r.Inbox.Touch(caller, r.now())
	}
	decisions, held, err := r.Inbox.Waiting(caller.ID)
	if err != nil {
		return nil, err
	}
	return &Tree{
		Format: Format, InstanceID: id, Name: name,
		Files: out, Decisions: decisions, Inbox: held,
	}, nil
}

// Read returns one file's bytes.
func (r *Receiver) Read(rel string) ([]byte, error) { return r.Vault.ReadFile(rel) }

// current is the file's content hash as it stands, and whether it exists.
// Callers hold r.mu.
func (r *Receiver) current(rel string) (string, bool) {
	data, err := r.Vault.ReadFile(rel)
	if err != nil {
		return "", false
	}
	return cloud.ContentHash(data), true
}

// revHolds is the condition a write carries, decided: "" asks nothing,
// cloud.RevAbsent asks that there be no such file, and anything else asks that
// the file be exactly that version.
func revHolds(rev, currentHash string, exists bool) bool {
	switch rev {
	case "":
		return true
	case cloud.RevAbsent:
		return !exists
	}
	return exists && currentHash == rev
}

// Write saves one file for a caller, if the version it expects to replace is
// the one that is here; otherwise cloud.ErrRevisionConflict, and nothing is
// touched. The check and the write are one step as far as other callers are
// concerned.
func (r *Receiver) Write(caller Caller, path string, data []byte, rev string) (cloud.RemoteFile, error) {
	rel, err := vault.CleanFilePath(path)
	if err != nil {
		return cloud.RemoteFile{}, err
	}
	if len(data) > MaxFileBytes {
		return cloud.RemoteFile{}, &vault.ValidationError{Msg: "that file is too large to sync"}
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	hash, exists := r.current(rel)
	if !revHolds(rev, hash, exists) {
		return cloud.RemoteFile{}, cloud.ErrRevisionConflict
	}
	if exists {
		r.guard(caller)
	}
	info, err := r.Vault.WriteFile(rel, data)
	if err != nil {
		return cloud.RemoteFile{}, err
	}
	written := cloud.ContentHash(data)
	if r.hashes == nil {
		r.hashes = map[string]hashed{}
	}
	r.hashes[rel] = hashed{size: info.Size, mtimeMs: info.MtimeMs, hash: written}
	return cloud.RemoteFile{
		Rel: rel, Hash: written, Rev: written, Size: info.Size, ModifiedMs: info.MtimeMs,
	}, nil
}

// Delete removes one file for a caller, under the same condition as Write. A
// file that is already gone is what was wanted.
func (r *Receiver) Delete(caller Caller, path, rev string) error {
	rel, err := vault.CleanFilePath(path)
	if err != nil {
		return err
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	hash, exists := r.current(rel)
	if !exists {
		return nil
	}
	if rev == cloud.RevAbsent || !revHolds(rev, hash, exists) {
		return cloud.ErrRevisionConflict
	}
	r.guard(caller)
	delete(r.hashes, rel)
	return r.Vault.RemoveFile(rel)
}

// guard takes the safety copy before a caller's run replaces or deletes
// anything here: a commit where the vault has a history, a zip where it does
// not. Once per run — the commit taken before the first write already holds
// everything the later ones replace. Callers hold r.mu.
func (r *Receiver) guard(caller Caller) {
	if r.guarded {
		return
	}
	r.guarded = true
	if r.History.Available() {
		if _, err := r.History.Commit(
			"Local edits before sync with "+displayName(caller.Name)+" at "+r.History.Stamp(),
			"", history.KindLocal); err != nil {
			log.Printf("[thoughtmesh] vault history: %v", err)
		}
		return
	}
	if r.Backups != nil {
		if _, err := r.Backups.Write(); err != nil {
			log.Printf("[thoughtmesh] pre-sync backup: %v", err)
		}
	}
}

// Report takes a caller's account of what it has parked.
func (r *Receiver) Report(caller Caller, rep Report) (*ReportReply, error) {
	if caller.ID == "" {
		return nil, &vault.ValidationError{Msg: "a report needs to say which Thought Mesh it is from"}
	}
	need, err := r.Inbox.Report(caller, rep.Conflicts, rep.Consumed, cloud.ISO(r.now()))
	if err != nil {
		return nil, err
	}
	return &ReportReply{Need: need}, nil
}

// PutBlob takes a caller's version of a contested file, to show beside ours.
func (r *Receiver) PutBlob(hash string, data []byte) error {
	return r.Inbox.AcceptBlob(hash, data)
}

// ConflictDetail is one of a caller's conflicts laid out to be read here:
// this server's text, the caller's, the base, and a merge of them.
func (r *Receiver) ConflictDetail(callerID, path string) (*cloud.ConflictDetail, Caller, error) {
	rel, err := vault.CleanFilePath(path)
	if err != nil {
		return nil, Caller{}, err
	}
	reported, caller, ok, err := r.Inbox.Find(callerID, rel)
	if err != nil {
		return nil, Caller{}, err
	}
	if !ok {
		return nil, Caller{}, &vault.NotFoundError{Path: rel}
	}
	c := Flip(reported)
	if c.Mergeable != 1 {
		return &cloud.ConflictDetail{Conflict: c}, caller, nil
	}
	mine, err := r.Vault.ReadFile(rel)
	theirs, haveTheirs := r.Inbox.Blobs.Get(reported.LocalHash)
	if err != nil || !haveTheirs {
		// One of the two texts is not here to be read — ours changed out from
		// under the report, or theirs has not arrived yet. Keeping one or the
		// other is still on offer; weaving them is not.
		c.Mergeable = 0
		return &cloud.ConflictDetail{Conflict: c}, caller, nil
	}
	base, hasBase := r.Inbox.Blobs.Get(reported.BaseHash)
	return cloud.MergeDetail(c, mine, theirs, base, hasBase), caller, nil
}

// Resolve records what was decided here about one of a caller's conflicts.
//
// Nothing is sent: the called side cannot reach the caller. The decision
// waits in the inbox, naming the two versions it was made about, and the
// caller carries it out the next time it asks. A merge is the one case that
// changes anything at once — the merged text is written here, and from then on
// it is simply this side's version, and the one that wins.
func (r *Receiver) Resolve(callerID, path, resolution, merged string) (Caller, error) {
	rel, err := vault.CleanFilePath(path)
	if err != nil {
		return Caller{}, err
	}
	reported, caller, ok, err := r.Inbox.Find(callerID, rel)
	if err != nil {
		return Caller{}, err
	}
	if !ok {
		return Caller{}, &vault.NotFoundError{Path: rel}
	}
	d := Decision{Path: rel, CallerHash: reported.LocalHash, DecidedAt: cloud.ISO(r.now())}

	r.mu.Lock()
	defer r.mu.Unlock()
	switch resolution {
	case cloud.ResolveKeepLocal:
		d.Winner = WinnerDecider
	case cloud.ResolveKeepRemote:
		d.Winner = WinnerCaller
	case cloud.ResolveMerge:
		if reported.Mergeable != 1 {
			return Caller{}, &cloud.ConfigError{
				Message: "That conflict can't be merged — one side is missing or isn't text. Keep one version instead."}
		}
		d.Winner = WinnerDecider
		if _, err := r.Vault.WriteFile(rel, []byte(merged)); err != nil {
			return Caller{}, err
		}
		delete(r.hashes, rel)
	default:
		return Caller{}, &vault.ValidationError{
			Msg: `resolution must be "` + cloud.ResolveKeepLocal + `", "` + cloud.ResolveKeepRemote +
				`" or "` + cloud.ResolveMerge + `"`}
	}
	// The version this side holds as the decision is made — after the merge
	// was written, where there was one.
	d.DeciderHash, _ = r.current(rel)
	if err := r.Inbox.Decide(caller.ID, d, d.DecidedAt); err != nil {
		return Caller{}, err
	}
	if resolution == cloud.ResolveMerge {
		// The one decision that changed the vault here; the others change it
		// only when the caller carries them out.
		if _, err := r.History.Commit(
			"Resolve "+rel+" — "+ResolutionPhrase(resolution, caller.Name)+", at "+r.History.Stamp(),
			"", history.KindConflict); err != nil {
			log.Printf("[thoughtmesh] vault history: %v", err)
		}
	}
	return caller, nil
}

// ResolutionPhrase says which way a conflict went, in a commit subject.
func ResolutionPhrase(resolution, peerName string) string {
	switch resolution {
	case cloud.ResolveKeepLocal:
		return "kept this server's version"
	case cloud.ResolveKeepRemote:
		return "took " + displayName(peerName) + "'s version"
	case cloud.ResolveMerge:
		return "merged both versions"
	}
	return resolution
}

// displayName is what another server is called where it gave no name.
func displayName(name string) string {
	if name == "" {
		return "the other Thought Mesh"
	}
	return name
}
