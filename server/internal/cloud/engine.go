package cloud

import (
	"context"
	"errors"
	"fmt"
	"sort"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/chinmay28/thought-mesh/server/internal/history"
	"github.com/chinmay28/thought-mesh/server/internal/merge"
	"github.com/chinmay28/thought-mesh/server/internal/vault"
)

// The sync engine.
//
// One run compares three descriptions of the same tree — the vault on disk, the
// other side, and the state both were in when they last agreed (see state.go)
// — and derives, per path, which side moved:
//
//	local == base, remote != base   →  pull (the change happened over there)
//	local != base, remote == base   →  push (the change happened here)
//	local == remote                 →  nothing; just record that they agree
//	both differ, differently        →  conflict; touch neither side
//
// Absence is a value in that comparison, which is what makes deletions work.
// A file that is gone locally but still matches the base remotely was deleted
// here, and the deletion is pushed; a file that has never been seen before on
// either side has no base, so whichever side has it is the one that added it.
//
// Nothing is ever resolved by picking a winner behind the user's back. Where
// both sides genuinely moved, the run parks a conflict, leaves both versions
// exactly where they are, and carries on with the rest of the tree — one
// contested note never blocks the other nine hundred.
//
// The engine does not know what the other side *is*. A folder in Dropbox and
// another Thought Mesh on the network (internal/peer) are both a Remote, and
// each has an Engine of its own with its own state — so the two syncs are the
// same comparison run against different things, and neither can disturb the
// other's bookkeeping.

// Remote is the other side of a sync: a tree of files that can be listed,
// read, and written one file at a time. Paths are vault-relative.
type Remote interface {
	// Name is what the other side is called in an error message.
	Name() string
	// ListTree describes every file over there, with a content hash (see
	// ContentHash) and a revision handle for each.
	ListTree(ctx context.Context) ([]RemoteFile, error)
	// UploadFile writes one file. `rev` makes the write conditional: a
	// revision handle from a listing means "replace exactly that version",
	// RevAbsent means "only if there is no such file", and "" means the
	// decision has been made and this version wins. A condition that no
	// longer holds is ErrRevisionConflict.
	UploadFile(ctx context.Context, rel string, data []byte, rev string) (RemoteFile, error)
	// DownloadFile reads one file back.
	DownloadFile(ctx context.Context, rel string) ([]byte, error)
	// DeleteFile removes one file, conditionally on `rev` exactly as
	// UploadFile is ("" deletes whatever is there). A file that is already
	// gone is not an error.
	DeleteFile(ctx context.Context, rel, rev string) error
}

// RevAbsent is the revision of a file that is not there: an upload carrying it
// must create the file, never replace one. It cannot collide with a real
// handle — those are hex.
const RevAbsent = "absent"

// Engine is one two-way sync between the vault and one Remote. It owns the
// comparison, its application, the parked conflicts and their resolution;
// which Remote it runs against, and when, is its caller's business.
type Engine struct {
	// Vault is the local half — the folder being synced.
	Vault LocalStore
	// State is what both sides looked like when they last agreed. Each engine
	// needs its own: the record is about one pair of trees.
	State *StateStore
	// History is the vault's git history; a nil *Repo is a working, disabled
	// one. The engine only asks it whether it exists — where it does, the
	// caller's commit is the safety copy and no zip is written.
	History *history.Repo
	// Clock is the time source; nil means time.Now.
	Clock func() time.Time
	// Backups writes the zip that stands in for a history on a machine
	// without git. Nil writes none.
	Backups *Backups
	// BeforeVaultChange, when set, is called once in a run, just before the
	// first file in the vault is replaced, added or deleted — and not at all
	// in a run that only sends. It is where a caller that runs often takes its
	// safety commit, so that an idle run costs no git at all.
	BeforeVaultChange func()
}

func (e *Engine) now() time.Time {
	if e.Clock != nil {
		return e.Clock()
	}
	return time.Now()
}

// LocalStore is the vault as sync needs it: the whole folder, not just
// the notes. *vault.Vault implements it; a test can substitute its own.
type LocalStore interface {
	Files() ([]vault.FileInfo, error)
	ReadFile(rel string) ([]byte, error)
	WriteFile(rel string, data []byte) (*vault.FileInfo, error)
	RemoveFile(rel string) error
	Zip() ([]byte, error)
	RestoreZip(data []byte) (int, error)
}

// SyncResult reports what one run did.
type SyncResult struct {
	Uploaded      int `json:"uploaded"`
	Downloaded    int `json:"downloaded"`
	DeletedLocal  int `json:"deleted_local"`
	DeletedRemote int `json:"deleted_remote"`
	// Unchanged is how many files were already in step — the number that
	// should dominate on a healthy schedule.
	Unchanged int `json:"unchanged"`
	// Conflicts are the paths left for the user to settle, including any
	// carried over from an earlier run.
	Conflicts []Conflict `json:"conflicts"`
	// BackupFile is the local pre-sync backup, written only when the run was
	// about to overwrite or delete something in the vault. Empty otherwise.
	BackupFile string `json:"backup_file"`
	// Failed is how many individual files errored; the run still applied
	// everything it could, and Error names the first thing that went wrong.
	Failed int    `json:"failed"`
	Error  string `json:"error"`
}

// Moved reports whether the run did anything at all.
func (r *SyncResult) Moved() bool {
	return r.Uploaded+r.Downloaded+r.DeletedLocal+r.DeletedRemote+r.Failed+len(r.Conflicts) > 0
}

// ChangedVault reports whether the run altered the local folder.
func (r *SyncResult) ChangedVault() bool { return r.Downloaded+r.DeletedLocal > 0 }

// Summary projects a run onto the small record a settings file keeps.
func (r *SyncResult) Summary() *RunSummary {
	if r == nil {
		return nil
	}
	return &RunSummary{
		Uploaded:      r.Uploaded,
		Downloaded:    r.Downloaded,
		DeletedLocal:  r.DeletedLocal,
		DeletedRemote: r.DeletedRemote,
		Unchanged:     r.Unchanged,
		Conflicts:     len(r.Conflicts),
		Failed:        r.Failed,
	}
}

// localFile is one vault file with its content hash resolved.
type localFile struct {
	rel     string
	size    int64
	mtimeMs int64
	hash    string
}

// planKind is what a run decided to do with one path.
type planKind int

const (
	planNothing planKind = iota
	planPush
	planPull
	planDeleteRemote
	planDeleteLocal
	planConflict
)

// planItem is one path's decision, with the three versions it was made from.
type planItem struct {
	rel    string
	kind   planKind
	local  *localFile
	remote *RemoteFile
	base   *FileState
}

// Run is one pass against `remote`: read both sides, plan, apply.
//
// `scope` names what the state describes — a Dropbox folder, a particular
// other Thought Mesh. A state recorded for a different scope is discarded
// first: the same path somewhere else is a different file, and treating the old
// hashes as a base there would read as "everything was deleted remotely".
func (e *Engine) Run(ctx context.Context, remote Remote, scope string) (*SyncResult, error) {
	state, err := e.State.State()
	if err != nil {
		return nil, err
	}
	if state.FolderID != scope {
		if err := e.State.Reset(scope, toISO(e.now())); err != nil {
			return nil, err
		}
		if state, err = e.State.State(); err != nil {
			return nil, err
		}
	}

	remoteFiles, err := remote.ListTree(ctx)
	if err != nil {
		return nil, &ProviderError{Provider: remote.Name(), Err: err}
	}
	there := map[string]*RemoteFile{}
	for i := range remoteFiles {
		rel, err := vault.CleanFilePath(remoteFiles[i].Rel)
		if err != nil {
			// Something over there can't live in a vault (an absolute or
			// traversing path). Skipping is the only safe answer, and it is not
			// a reason to fail the run.
			continue
		}
		remoteFiles[i].Rel = rel
		there[rel] = &remoteFiles[i]
	}

	here, err := e.localFiles(state)
	if err != nil {
		return nil, err
	}

	plan := buildPlan(here, there, state)
	return e.applyPlan(ctx, remote, scope, plan, state)
}

// localFiles reads the vault side, hashing what changed. A file whose size and
// mtime still match the recorded state is taken at its word rather than reread:
// on a healthy schedule that is every file, and the run costs one stat-walk.
func (e *Engine) localFiles(state *syncState) (map[string]*localFile, error) {
	files, err := e.Vault.Files()
	if err != nil {
		return nil, err
	}
	out := make(map[string]*localFile, len(files))
	for _, f := range files {
		rel, err := vault.CleanFilePath(f.Path)
		if err != nil {
			continue // not something that can be named remotely either
		}
		lf := &localFile{rel: rel, size: f.Size, mtimeMs: f.MtimeMs}
		if known, ok := state.Files[rel]; ok && known.Size == f.Size && known.MtimeMs == f.MtimeMs {
			lf.hash = known.Hash
		} else {
			data, err := e.Vault.ReadFile(rel)
			if err != nil {
				continue // vanished between the walk and the read
			}
			lf.hash = contentHash(data)
		}
		out[rel] = lf
	}
	return out, nil
}

// buildPlan is the three-way comparison, one entry per path either side knows
// about. It reads and writes nothing — every decision is derivable from the
// hashes, which is what makes it testable on its own.
func buildPlan(local map[string]*localFile, remote map[string]*RemoteFile, state *syncState) []planItem {
	paths := map[string]bool{}
	for rel := range local {
		paths[rel] = true
	}
	for rel := range remote {
		paths[rel] = true
	}
	for rel := range state.Files {
		paths[rel] = true
	}
	// Contested paths too. A conflict clears the path's file state, so without
	// this a note deleted on *both* sides while contested would drop out of the
	// comparison entirely and its conflict would sit there for ever, with
	// nothing left on either side to settle.
	for rel := range state.Conflicts {
		paths[rel] = true
	}
	ordered := make([]string, 0, len(paths))
	for rel := range paths {
		ordered = append(ordered, rel)
	}
	sort.Strings(ordered)

	plan := make([]planItem, 0, len(ordered))
	for _, rel := range ordered {
		item := planItem{rel: rel, local: local[rel], remote: remote[rel]}
		if base, ok := state.Files[rel]; ok {
			item.base = &base
		}
		item.kind = decide(item)
		plan = append(plan, item)
	}
	return plan
}

// decide is the table at the top of this file, written out.
func decide(item planItem) planKind {
	localHash, remoteHash := "", ""
	if item.local != nil {
		localHash = item.local.hash
	}
	if item.remote != nil {
		remoteHash = item.remote.Hash
	}
	// Identical on both sides — including "absent on both" — needs nothing
	// done, only recording.
	if localHash == remoteHash {
		return planNothing
	}

	baseHash := ""
	hasBase := item.base != nil
	if hasBase {
		baseHash = item.base.Hash
	}
	if !hasBase {
		// Neither side has seen this before. One side having it is an
		// addition; both having it, differently, is a conflict — there is no
		// base that could say which is the newer thought.
		if localHash == "" {
			return planPull
		}
		if remoteHash == "" {
			return planPush
		}
		return planConflict
	}

	localChanged := localHash != baseHash
	remoteChanged := remoteHash != baseHash
	switch {
	case localChanged && remoteChanged:
		return planConflict
	case localChanged:
		if localHash == "" {
			return planDeleteRemote
		}
		return planPush
	case remoteChanged:
		if remoteHash == "" {
			return planDeleteLocal
		}
		return planPull
	}
	// Neither side changed but the hashes differ, which can't happen — take
	// the safe reading rather than guessing.
	return planConflict
}

// applyPlan carries out the decisions, one file at a time.
//
// A failure on one path is recorded and the run continues: a note that couldn't
// upload is no reason to leave the other nine hundred out of step, and the
// failed one is simply still out of step at the next run.
func (e *Engine) applyPlan(ctx context.Context, remote Remote, scope string,
	plan []planItem, state *syncState) (*SyncResult, error) {

	result := &SyncResult{Conflicts: []Conflict{}}
	nowISO := toISO(e.now())
	updates := map[string]FileState{}
	removals := map[string]bool{}
	conflicts := map[string]Conflict{}
	var firstErr error

	if e.BeforeVaultChange != nil && planChangesVault(plan, state) {
		e.BeforeVaultChange()
	}
	// Anything that would overwrite or delete a file in the vault gets a local
	// safety copy first — a sync is the one thing here that changes notes
	// the user didn't just edit, and it must always be undoable.
	//
	// Where there is a git history, the commit the caller took already is that
	// copy, and a better one: incremental, diffable, and per-note rather than
	// all-or-nothing. The zip is the fallback for a machine without git, not a
	// second belt.
	if e.Backups != nil && !e.History.Available() && planTouchesLocalContent(plan, state) {
		backup, err := e.Backups.Write()
		if err != nil {
			return nil, fmt.Errorf("pre-sync backup: %w", err)
		}
		result.BackupFile = backup
	}

	for _, item := range plan {
		// A path already contested stays untouched until the user settles it —
		// unless the two sides have since converged on their own, in which case
		// the argument is over.
		if existing, contested := state.Conflicts[item.rel]; contested {
			if item.kind == planNothing {
				removals[item.rel] = false
			} else {
				// Still contested, but not necessarily still the same two
				// versions: either side may have been edited again while it
				// waited. The record follows them, so whoever settles it is
				// shown — and decides about — what is actually there.
				c := refreshConflict(existing, item, e.State)
				conflicts[item.rel] = c
				result.Conflicts = append(result.Conflicts, c)
				continue
			}
		}

		switch item.kind {
		case planNothing:
			if item.local == nil && item.remote == nil {
				removals[item.rel] = true // gone from both sides; forget it
				continue
			}
			result.Unchanged++
			updates[item.rel] = fileStateFrom(item)

		case planPush:
			data, err := e.Vault.ReadFile(item.rel)
			if err != nil {
				result.Failed, firstErr = result.Failed+1, orFirst(firstErr, err)
				continue
			}
			// The write is conditional on the other side still being where the
			// listing found it — or still not being there at all.
			rev := RevAbsent
			if item.remote != nil {
				rev = item.remote.Rev
			}
			uploaded, err := remote.UploadFile(ctx, item.rel, data, rev)
			if errors.Is(err, ErrRevisionConflict) {
				// Somebody wrote over there between the listing and now. That
				// is exactly a conflict, not a failure.
				c := conflictFrom(item, nowISO, e.State)
				conflicts[item.rel], result.Conflicts = c, append(result.Conflicts, c)
				continue
			}
			if err != nil {
				result.Failed, firstErr = result.Failed+1, orFirst(firstErr,
					&ProviderError{Provider: remote.Name(), Err: err})
				continue
			}
			e.State.PutBase(uploaded.Hash, data)
			// The mtime recorded is the walk's, not a fresh stat: if the note
			// was edited between the walk and the read, a fresh stat would
			// describe content we did not upload, and the next run's
			// "unchanged since (mtime, size)" shortcut would skip the edit
			// entirely. A stale mtime only ever costs one redundant rehash.
			updates[item.rel] = FileState{
				Hash: uploaded.Hash, Rev: uploaded.Rev,
				Size: item.local.size, MtimeMs: item.local.mtimeMs,
			}
			result.Uploaded++

		case planPull:
			data, err := remote.DownloadFile(ctx, item.rel)
			if err != nil {
				result.Failed, firstErr = result.Failed+1, orFirst(firstErr,
					&ProviderError{Provider: remote.Name(), Err: err})
				continue
			}
			// Trust the bytes, not the listing: hashing what actually arrived
			// keeps a truncated download from being recorded as agreed.
			hash := contentHash(data)
			info, err := e.Vault.WriteFile(item.rel, data)
			if err != nil {
				result.Failed, firstErr = result.Failed+1, orFirst(firstErr, err)
				continue
			}
			e.State.PutBase(hash, data)
			updates[item.rel] = FileState{
				Hash: hash, Rev: item.remote.Rev,
				Size: info.Size, MtimeMs: info.MtimeMs,
			}
			result.Downloaded++

		case planDeleteRemote:
			rev := ""
			if item.remote != nil {
				rev = item.remote.Rev
			}
			err := remote.DeleteFile(ctx, item.rel, rev)
			if errors.Is(err, ErrRevisionConflict) {
				// Deleted here, and edited over there since the listing: the
				// edit-versus-delete conflict, caught at the last moment.
				c := conflictFrom(item, nowISO, e.State)
				conflicts[item.rel], result.Conflicts = c, append(result.Conflicts, c)
				continue
			}
			if err != nil {
				result.Failed, firstErr = result.Failed+1, orFirst(firstErr,
					&ProviderError{Provider: remote.Name(), Err: err})
				continue
			}
			removals[item.rel] = true
			result.DeletedRemote++

		case planDeleteLocal:
			if err := e.Vault.RemoveFile(item.rel); err != nil {
				result.Failed, firstErr = result.Failed+1, orFirst(firstErr, err)
				continue
			}
			removals[item.rel] = true
			result.DeletedLocal++

		case planConflict:
			c := conflictFrom(item, nowISO, e.State)
			conflicts[item.rel], result.Conflicts = c, append(result.Conflicts, c)
		}
	}

	if _, err := e.State.Update(nowISO, func(st *syncState) {
		st.FolderID = scope
		for rel, fs := range updates {
			st.Files[rel] = fs
		}
		for rel, drop := range removals {
			if drop {
				delete(st.Files, rel)
			}
			delete(st.Conflicts, rel)
		}
		for rel, c := range conflicts {
			st.Conflicts[rel] = c
			// A contested path has no agreed version, so it has no base state
			// either: whatever we last knew about it is now history.
			delete(st.Files, rel)
		}
		pruneBaseCache(e.State, st)
	}); err != nil {
		return nil, err
	}

	sort.Slice(result.Conflicts, func(i, j int) bool {
		return result.Conflicts[i].Path < result.Conflicts[j].Path
	})
	if firstErr != nil {
		result.Error = firstErr.Error()
	}
	return result, firstErr
}

// parked reports whether a path is contested and staying that way this run, in
// which case nothing the plan says about it will be carried out.
func parked(item planItem, state *syncState) bool {
	_, contested := state.Conflicts[item.rel]
	return contested && item.kind != planNothing
}

// planChangesVault reports whether the run is about to write to the vault at
// all — a new note arriving counts.
func planChangesVault(plan []planItem, state *syncState) bool {
	for _, item := range plan {
		if parked(item, state) {
			continue
		}
		if item.kind == planDeleteLocal || item.kind == planPull {
			return true
		}
	}
	return false
}

// planTouchesLocalContent reports whether the run is about to change something
// in the vault that the user didn't ask for directly.
func planTouchesLocalContent(plan []planItem, state *syncState) bool {
	for _, item := range plan {
		if parked(item, state) {
			continue
		}
		switch item.kind {
		case planDeleteLocal:
			return true
		case planPull:
			if item.local != nil {
				return true // an existing note is about to be replaced
			}
		}
	}
	return false
}

// fileStateFrom records two sides that already agree.
func fileStateFrom(item planItem) FileState {
	fs := FileState{}
	if item.local != nil {
		fs.Hash, fs.Size, fs.MtimeMs = item.local.hash, item.local.size, item.local.mtimeMs
	}
	if item.remote != nil {
		fs.Rev = item.remote.Rev
		if fs.Hash == "" {
			fs.Hash, fs.Size = item.remote.Hash, item.remote.Size
		}
	}
	return fs
}

// conflictFrom describes a contested path for the UI: which versions are in
// play, whether one side deleted it, and whether a merge can be offered at all.
func conflictFrom(item planItem, nowISO string, state *StateStore) Conflict {
	c := Conflict{Path: item.rel, DetectedAt: nowISO}
	if item.local != nil {
		c.LocalHash, c.LocalSize = item.local.hash, item.local.size
	} else {
		c.LocalMissing = 1
	}
	if item.remote != nil {
		c.RemoteHash, c.RemoteRev, c.RemoteSize = item.remote.Hash, item.remote.Rev, item.remote.Size
	} else {
		c.RemoteMissing = 1
	}
	// A deletion on one side can only be kept or undone; there is no third
	// version to weave together. Merging is offered only when both sides hold
	// text small enough to line up.
	if c.LocalMissing == 0 && c.RemoteMissing == 0 &&
		c.LocalSize <= maxBaseCacheBytes && c.RemoteSize <= maxBaseCacheBytes {
		c.Mergeable = 1
	}
	if item.base != nil {
		c.BaseHash = item.base.Hash
	}
	if c.BaseHash != "" {
		if _, ok := state.Base(c.BaseHash); ok {
			c.HasBase = 1
		}
	}
	return c
}

// refreshConflict re-describes a conflict that is still open from what the two
// sides hold now. When it was detected, and the version the two last agreed on,
// are facts about the past and are kept; everything else is read again.
func refreshConflict(existing Conflict, item planItem, state *StateStore) Conflict {
	item.base = nil
	if existing.BaseHash != "" {
		item.base = &FileState{Hash: existing.BaseHash}
	}
	return conflictFrom(item, existing.DetectedAt, state)
}

// pruneBaseCache drops cached base versions nothing refers to any more.
//
// "Nothing" includes the open conflicts, not just the agreed files: recording a
// conflict clears the path's file state, and pruning on that alone would throw
// away the very version the merge needs, moments after promising it.
func pruneBaseCache(store *StateStore, st *syncState) {
	keep := make(map[string]bool, len(st.Files)+len(st.Conflicts))
	for _, fs := range st.Files {
		keep[fs.Hash] = true
	}
	for _, c := range st.Conflicts {
		if c.BaseHash != "" {
			keep[c.BaseHash] = true
		}
	}
	store.PruneBase(keep)
}

func orFirst(first, next error) error {
	if first != nil {
		return first
	}
	return next
}

// --- conflicts ----------------------------------------------------------------

// Conflicts lists the paths currently waiting on a decision, oldest first —
// the order they happened in, which is the order they read best in.
func (e *Engine) Conflicts() ([]Conflict, error) {
	state, err := e.State.State()
	if err != nil {
		return nil, err
	}
	out := make([]Conflict, 0, len(state.Conflicts))
	for _, c := range state.Conflicts {
		out = append(out, c)
	}
	SortConflicts(out)
	return out, nil
}

// Conflict returns one parked conflict, or false.
func (e *Engine) Conflict(rel string) (Conflict, bool, error) {
	state, err := e.State.State()
	if err != nil {
		return Conflict{}, false, err
	}
	c, ok := state.Conflicts[rel]
	return c, ok, nil
}

// SortConflicts puts conflicts in the order they are shown: oldest first, then
// by path.
func SortConflicts(out []Conflict) {
	sort.Slice(out, func(i, j int) bool {
		if out[i].DetectedAt != out[j].DetectedAt {
			return out[i].DetectedAt < out[j].DetectedAt
		}
		return out[i].Path < out[j].Path
	})
}

// ConflictDetail is everything the resolution screen needs in one request: the
// two versions in full, the one they diverged from if it is still cached, and a
// merge already computed so the common case is "read this and save it".
type ConflictDetail struct {
	Conflict
	// Local/Remote/Base are the texts, empty when that version is absent. Text
	// is only ever filled in for a mergeable conflict — showing a megabyte of
	// binary in a textarea helps nobody.
	Local  string `json:"local"`
	Remote string `json:"remote"`
	Base   string `json:"base"`
	// Merged is the proposed resolution, conflict markers and all.
	Merged string `json:"merged"`
	// MergeConflicts is how many regions the merge couldn't settle by itself.
	MergeConflicts int `json:"merge_conflicts"`
}

// MergeDetail fills in a conflict's detail from the versions in play: both
// texts, the base when there is one, and the merge of them. It is the one place
// a conflict becomes something a person can read, whichever side of a sync is
// showing it.
//
// A side that turns out not to be text can't be merged after all, and the
// detail says so rather than putting a megabyte of binary in a textarea.
func MergeDetail(c Conflict, local, remote, base []byte, hasBase bool) *ConflictDetail {
	detail := &ConflictDetail{Conflict: c}
	if c.Mergeable != 1 {
		return detail
	}
	if !isText(local) || !isText(remote) {
		detail.Mergeable = 0
		return detail
	}
	baseText := ""
	if hasBase && isText(base) {
		baseText = string(base)
	} else {
		hasBase = false
	}
	merged := merge.Merge(baseText, string(local), string(remote), hasBase)
	detail.Local, detail.Remote, detail.Base = string(local), string(remote), baseText
	detail.Merged, detail.MergeConflicts = merged.Text, merged.Conflicts
	// Report what the merge was actually taken against, not what was available
	// when the conflict was recorded: the cached base can have been evicted, or
	// turn out not to be text, since then.
	detail.HasBase = 0
	if hasBase {
		detail.HasBase = 1
	}
	return detail
}

// ConflictDetail fetches both versions of a contested path and merges them.
//
// The remote side is downloaded here rather than at detection time on purpose:
// a run that hits twenty conflicts shouldn't pull twenty files nobody has asked
// to look at yet.
func (e *Engine) ConflictDetail(ctx context.Context, remote Remote, rel string) (*ConflictDetail, error) {
	state, err := e.State.State()
	if err != nil {
		return nil, err
	}
	c, ok := state.Conflicts[rel]
	if !ok {
		return nil, &vault.NotFoundError{Path: rel}
	}
	if c.Mergeable != 1 {
		return &ConflictDetail{Conflict: c}, nil
	}

	var local, there []byte
	if c.LocalMissing == 0 {
		if local, err = e.Vault.ReadFile(rel); err != nil {
			return nil, err
		}
	}
	if c.RemoteMissing == 0 {
		if there, err = remote.DownloadFile(ctx, rel); err != nil {
			return nil, &ProviderError{Provider: remote.Name(), Err: err}
		}
	}
	base, hasBase := e.State.Base(baseHashFor(state, rel))
	return MergeDetail(c, local, there, base, hasBase), nil
}

// baseHashFor is the hash of the version the two sides last agreed on. A
// conflict clears the file's state, so the hash is remembered on the conflict
// record itself — but only the pre-conflict state knew it, so fall back to
// whatever is still recorded.
func baseHashFor(state *syncState, rel string) string {
	if fs, ok := state.Files[rel]; ok {
		return fs.Hash
	}
	return state.Conflicts[rel].BaseHash
}

// Resolve applies the user's decision and clears the conflict.
//
// Every resolution ends with both sides holding the same bytes and that
// agreement recorded, so the next run sees nothing to do — including the merge
// case, where the merged text is written to the vault *and* uploaded. A
// resolution that only fixed one side would come straight back as a conflict.
func (e *Engine) Resolve(ctx context.Context, remote Remote, rel, resolution, mergedContent string) (*Conflict, error) {
	state, err := e.State.State()
	if err != nil {
		return nil, err
	}
	c, ok := state.Conflicts[rel]
	if !ok {
		return nil, &vault.NotFoundError{Path: rel}
	}

	var applied *FileState
	switch resolution {
	case ResolveKeepLocal:
		applied, err = e.resolveKeepLocal(ctx, remote, rel, c)
	case ResolveKeepRemote:
		applied, err = e.resolveKeepRemote(ctx, remote, rel, c)
	case ResolveMerge:
		if c.Mergeable != 1 {
			return nil, &ConfigError{
				Message: "That conflict can't be merged — one side is missing or isn't text. Keep one version instead."}
		}
		applied, err = e.resolveMerge(ctx, remote, rel, []byte(mergedContent))
	default:
		return nil, &vault.ValidationError{
			Msg: `resolution must be "` + ResolveKeepLocal + `", "` + ResolveKeepRemote +
				`" or "` + ResolveMerge + `"`}
	}
	if err != nil {
		return nil, err
	}

	if _, err := e.State.Update(toISO(e.now()), func(st *syncState) {
		delete(st.Conflicts, rel)
		if applied == nil {
			delete(st.Files, rel)
			return
		}
		st.Files[rel] = *applied
	}); err != nil {
		return nil, err
	}
	return &c, nil
}

// resolveKeepLocal pushes this server's version over the remote one — or
// re-applies the deletion, when this side is where the file was removed.
func (e *Engine) resolveKeepLocal(ctx context.Context, remote Remote, rel string, c Conflict) (*FileState, error) {
	if c.LocalMissing == 1 {
		if err := remote.DeleteFile(ctx, rel, ""); err != nil {
			return nil, &ProviderError{Provider: remote.Name(), Err: err}
		}
		return nil, nil
	}
	data, err := e.Vault.ReadFile(rel)
	if err != nil {
		return nil, err
	}
	return e.pushResolved(ctx, remote, rel, data)
}

// resolveKeepRemote replaces the local version with the other side's — or
// deletes the local file, when the other side is where it was removed.
func (e *Engine) resolveKeepRemote(ctx context.Context, remote Remote, rel string, c Conflict) (*FileState, error) {
	if c.RemoteMissing == 1 {
		if err := e.Vault.RemoveFile(rel); err != nil {
			return nil, err
		}
		return nil, nil
	}
	data, err := remote.DownloadFile(ctx, rel)
	if err != nil {
		return nil, &ProviderError{Provider: remote.Name(), Err: err}
	}
	hash := contentHash(data)
	info, err := e.Vault.WriteFile(rel, data)
	if err != nil {
		return nil, err
	}
	e.State.PutBase(hash, data)
	return &FileState{Hash: hash, Rev: c.RemoteRev, Size: info.Size, MtimeMs: info.MtimeMs}, nil
}

// resolveMerge writes the merged text to both sides.
func (e *Engine) resolveMerge(ctx context.Context, remote Remote, rel string, data []byte) (*FileState, error) {
	if _, err := e.Vault.WriteFile(rel, data); err != nil {
		return nil, err
	}
	return e.pushResolved(ctx, remote, rel, data)
}

// pushResolved uploads a decided version unconditionally — the user has just
// said this one wins, so a stale rev is not a reason to ask them again — and
// records the agreement it creates.
func (e *Engine) pushResolved(ctx context.Context, remote Remote, rel string, data []byte) (*FileState, error) {
	uploaded, err := remote.UploadFile(ctx, rel, data, "")
	if err != nil {
		return nil, &ProviderError{Provider: remote.Name(), Err: err}
	}
	info, err := e.Vault.WriteFile(rel, data)
	if err != nil {
		return nil, err
	}
	e.State.PutBase(uploaded.Hash, data)
	return &FileState{
		Hash: uploaded.Hash, Rev: uploaded.Rev,
		Size: info.Size, MtimeMs: info.MtimeMs,
	}, nil
}

// Settle records the user's decision about a conflict without carrying it out:
// it clears the conflict and rewrites what the two sides are held to have last
// agreed on, so that the next ordinary run does the work.
//
// That is the difference from Resolve, which needs the other side there and
// then. A decision settled this way can be taken while the other side is
// switched off — or taken *on* the other side and brought over later — and it
// is still safe when it finally runs, because it goes through the same
// comparison and the same conditional writes as any other change: if either
// version has moved on from the one the user was looking at, the run finds two
// changed sides and parks the conflict again instead of overwriting one.
//
// seenLocal and seenRemote are the hashes of the two versions the decision was
// made about ("" for a side that had deleted the file). A merge's text is
// written to the vault first and then wins as the local version.
func (e *Engine) Settle(rel, resolution, seenLocal, seenRemote, mergedContent string) (*Conflict, error) {
	state, err := e.State.State()
	if err != nil {
		return nil, err
	}
	c, ok := state.Conflicts[rel]
	if !ok {
		return nil, &vault.NotFoundError{Path: rel}
	}
	base, err := settledBase(resolution, seenLocal, seenRemote)
	if err != nil {
		return nil, err
	}
	if resolution == ResolveMerge {
		if c.Mergeable != 1 {
			return nil, &ConfigError{
				Message: "That conflict can't be merged — one side is missing or isn't text. Keep one version instead."}
		}
		if _, err := e.Vault.WriteFile(rel, []byte(mergedContent)); err != nil {
			return nil, err
		}
	}
	if _, err := e.State.Update(toISO(e.now()), func(st *syncState) {
		delete(st.Conflicts, rel)
		if base == "" {
			delete(st.Files, rel)
			return
		}
		// Size -1 matches no file, so the vault side is always rehashed rather
		// than taken to be this version on the strength of an mtime.
		st.Files[rel] = FileState{Hash: base, Size: -1}
	}); err != nil {
		return nil, err
	}
	return &c, nil
}

// settledBase is the version to record as last agreed so that a comparison
// carries out a decision: the loser's. Against it the winner reads as the one
// side that changed, and is sent across; and a loser that has changed again
// since reads as a second changed side, which is a conflict.
//
// "" means no base at all, which is right when the loser is an absence: with
// nothing recorded, a file on one side only is an addition there.
func settledBase(resolution, seenLocal, seenRemote string) (string, error) {
	switch resolution {
	case ResolveKeepLocal, ResolveMerge:
		return seenRemote, nil
	case ResolveKeepRemote:
		return seenLocal, nil
	}
	return "", &vault.ValidationError{
		Msg: `resolution must be "` + ResolveKeepLocal + `", "` + ResolveKeepRemote +
			`" or "` + ResolveMerge + `"`}
}

// Forget clears everything recorded about the two sides agreeing, leaving a
// blank state for `scope`.
//
// Called when the vault is rewritten wholesale from outside the sync — a
// rollback, say. The recorded hashes then describe files that are no longer
// there, and the next run would read that as a pile of remote deletions and
// push them. Forgetting instead makes it work the difference out from scratch,
// which is exactly what a first run does.
func (e *Engine) Forget(scope string) error {
	return e.State.Reset(scope, toISO(e.now()))
}

// DescribeRun is what a sync did, in the few words a commit subject has room
// for. "everything was already in step" is the healthy outcome on a schedule
// and deserves saying plainly — a bare "0 up, 0 down" reads like a failure,
// which is exactly what it is not.
func DescribeRun(result *SyncResult) string {
	var parts []string
	if result.Uploaded > 0 {
		parts = append(parts, plural(result.Uploaded, "up"))
	}
	if result.Downloaded > 0 {
		parts = append(parts, plural(result.Downloaded, "down"))
	}
	if deleted := result.DeletedLocal + result.DeletedRemote; deleted > 0 {
		parts = append(parts, plural(deleted, "deleted"))
	}
	if n := len(result.Conflicts); n > 0 {
		parts = append(parts, plural(n, "needing a decision"))
	}
	if result.Failed > 0 {
		parts = append(parts, plural(result.Failed, "failed"))
	}
	if len(parts) == 0 {
		return "everything was already in step"
	}
	return strings.Join(parts, ", ")
}

func plural(n int, what string) string { return fmt.Sprintf("%d %s", n, what) }

// --- helpers ------------------------------------------------------------------

// ContentHash is the hash a Remote reports for a file's bytes (see
// contentHash): what lets a listing answer "did this change?" by itself.
func ContentHash(data []byte) string { return contentHash(data) }

// ISO renders a time the way every settings file and wire body here does.
func ISO(t time.Time) string { return toISO(t) }

// isText reports whether data can be shown, diffed and merged as text. A NUL
// byte or invalid UTF-8 means it can't, and the UI offers only keep-or-keep.
func isText(data []byte) bool {
	if !utf8.Valid(data) {
		return false
	}
	return !strings.ContainsRune(string(data), 0)
}
