package peer

import (
	"encoding/json"
	"os"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/chinmay28/thought-mesh/server/internal/cloud"
	"github.com/chinmay28/thought-mesh/server/internal/vault"
)

// The inbox is the called side's record of conflicts: what each caller says it
// has parked, and what has been decided here about them and not yet collected.
//
// The caller detects a conflict and is the only one who can carry a decision
// out — it holds the state the comparison runs against. What the called side
// can do is show the question to whoever opens it, and keep their answer until
// the caller next asks. That is all this file holds.

// Origins of a conflict in a status listing.
const (
	// OriginOutgoing — found by this server's own calls to its peer.
	OriginOutgoing = "outgoing"
	// OriginIncoming — reported by a server that calls this one.
	OriginIncoming = "incoming"
)

// Conflict is one contested path as a server shows it: always described from
// its own side ("local" is here), with the other server named.
type Conflict struct {
	cloud.Conflict
	PeerID   string `json:"peer_id"`
	PeerName string `json:"peer_name"`
	Origin   string `json:"origin"`
}

// CallerInfo is one server that calls this one.
type CallerInfo struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	// LastSeenAt is its last call since this server started; "" if none yet.
	LastSeenAt string `json:"last_seen_at"`
	// Conflicts is how many of its conflicts are waiting here.
	Conflicts int `json:"conflicts"`
}

// maxReported bounds one caller's report. A pair with more conflicts than
// this has a different problem than the list being short.
const maxReported = 5000

// Flip re-describes a conflict from the other side: what was local is remote
// and the reverse. The caller reports its conflicts as it sees them; the
// called side shows them as *it* does, so "mine" always means the server the
// person is looking at.
func Flip(c cloud.Conflict) cloud.Conflict {
	c.LocalHash, c.RemoteHash = c.RemoteHash, c.LocalHash
	c.LocalSize, c.RemoteSize = c.RemoteSize, c.LocalSize
	c.LocalMissing, c.RemoteMissing = c.RemoteMissing, c.LocalMissing
	// A revision handle is the caller's note about this side; it means
	// nothing turned round.
	c.RemoteRev = ""
	return c
}

// Settlement is a decision in the caller's terms: which resolution to record,
// and the two versions it was made about, as the caller names them (its own is
// "local"). It is what cloud.Engine.Settle takes.
func (d Decision) Settlement() (resolution, seenLocal, seenRemote string) {
	resolution = cloud.ResolveKeepRemote
	if d.Winner == WinnerCaller {
		resolution = cloud.ResolveKeepLocal
	}
	return resolution, d.CallerHash, d.DeciderHash
}

// cleanReport keeps the conflicts of a report that name a path a vault could
// hold, keyed by that path. Anything else is dropped: the paths are used to
// read files here, and a report is something a stranger on the network can
// send.
func cleanReport(conflicts []cloud.Conflict) map[string]cloud.Conflict {
	out := map[string]cloud.Conflict{}
	for _, c := range conflicts {
		rel, err := vault.CleanFilePath(c.Path)
		if err != nil || len(out) >= maxReported {
			continue
		}
		c.Path = rel
		out[rel] = c
	}
	return out
}

// keptDecisions is which decisions outlive a report: those the caller has not
// said it used, about a conflict it still holds. A decision the caller used
// has done its work whether or not the conflict went away — if the versions
// had moved on, the conflict is back in the report and is asked about afresh.
func keptDecisions(decisions map[string]Decision, reported map[string]cloud.Conflict,
	consumed []string) map[string]Decision {

	used := map[string]bool{}
	for _, rel := range consumed {
		used[rel] = true
	}
	out := map[string]Decision{}
	for rel, d := range decisions {
		if _, still := reported[rel]; still && !used[rel] {
			out[rel] = d
		}
	}
	return out
}

// neededBlobs is which versions the called side wants a copy of in order to
// show a caller's conflicts: the caller's text and the base, for the conflicts
// a merge can be offered for, less what `has` says is already here.
func neededBlobs(reported map[string]cloud.Conflict, has func(hash string) bool) []string {
	want := map[string]bool{}
	for _, c := range reported {
		if c.Mergeable != 1 {
			continue
		}
		for _, hash := range []string{c.LocalHash, c.BaseHash} {
			if hash != "" && !has(hash) {
				want[hash] = true
			}
		}
	}
	out := make([]string, 0, len(want))
	for hash := range want {
		out = append(out, hash)
	}
	sort.Strings(out)
	return out
}

// callerRecord is what is kept about one server that calls this one.
type callerRecord struct {
	Name string `json:"name"`
	// Conflicts are as the caller reported them — its side is "local".
	Conflicts map[string]cloud.Conflict `json:"conflicts"`
	Decisions map[string]Decision       `json:"decisions"`
}

type inboxFile struct {
	Callers   map[string]*callerRecord `json:"callers"`
	UpdatedAt string                   `json:"updated_at"`
}

// Inbox persists the called side's record, in its own file outside the vault,
// with the callers' versions of contested text beside it.
type Inbox struct {
	Path  string
	Blobs *cloud.BlobCache

	mu   sync.Mutex
	seen map[string]time.Time
	// names are the callers seen since start that have nothing parked here,
	// and so no record on disk.
	names map[string]string
}

// NewInbox returns the inbox kept beside the peer settings file.
func NewInbox(settingsPath string) *Inbox {
	return &Inbox{
		Path:  PathBeside(settingsPath, "inbox.json"),
		Blobs: &cloud.BlobCache{Dir: PathBeside(settingsPath, "inbox-blobs")},
	}
}

func (in *Inbox) load() (*inboxFile, error) {
	f := &inboxFile{}
	data, err := os.ReadFile(in.Path)
	switch {
	case os.IsNotExist(err):
	case err != nil:
		return nil, err
	default:
		if json.Unmarshal(data, f) != nil {
			f = &inboxFile{}
		}
	}
	if f.Callers == nil {
		f.Callers = map[string]*callerRecord{}
	}
	for _, rec := range f.Callers {
		if rec.Conflicts == nil {
			rec.Conflicts = map[string]cloud.Conflict{}
		}
		if rec.Decisions == nil {
			rec.Decisions = map[string]Decision{}
		}
	}
	return f, nil
}

func (in *Inbox) save(f *inboxFile, nowISO string) error {
	// A caller with nothing waiting needs no record.
	for id, rec := range f.Callers {
		if len(rec.Conflicts) == 0 && len(rec.Decisions) == 0 {
			delete(f.Callers, id)
		}
	}
	f.UpdatedAt = nowISO
	if err := writeJSON(in.Path, f); err != nil {
		return err
	}
	keep := map[string]bool{}
	for _, rec := range f.Callers {
		for _, c := range rec.Conflicts {
			keep[c.LocalHash], keep[c.BaseHash] = true, true
		}
	}
	in.Blobs.Prune(keep)
	return nil
}

// Touch notes that a caller was just heard from.
func (in *Inbox) Touch(caller Caller, now time.Time) {
	if caller.ID == "" {
		return
	}
	in.mu.Lock()
	defer in.mu.Unlock()
	if in.seen == nil {
		in.seen, in.names = map[string]time.Time{}, map[string]string{}
	}
	in.seen[caller.ID], in.names[caller.ID] = now, caller.Name
}

// Waiting is what a caller is told when it lists this server: the decisions
// it has yet to collect, and how many of its conflicts are held here.
func (in *Inbox) Waiting(callerID string) ([]Decision, int, error) {
	in.mu.Lock()
	defer in.mu.Unlock()
	f, err := in.load()
	if err != nil {
		return nil, 0, err
	}
	rec := f.Callers[callerID]
	decisions := []Decision{}
	if rec == nil {
		return decisions, 0, nil
	}
	for _, d := range rec.Decisions {
		decisions = append(decisions, d)
	}
	sort.Slice(decisions, func(i, j int) bool { return decisions[i].Path < decisions[j].Path })
	return decisions, len(rec.Conflicts), nil
}

// Report replaces what is held for a caller with what it now says, and answers
// with the versions wanted in order to show it.
func (in *Inbox) Report(caller Caller, conflicts []cloud.Conflict, consumed []string, nowISO string) ([]string, error) {
	in.mu.Lock()
	defer in.mu.Unlock()
	f, err := in.load()
	if err != nil {
		return nil, err
	}
	reported := cleanReport(conflicts)
	rec := f.Callers[caller.ID]
	if rec == nil {
		if len(reported) == 0 {
			return []string{}, nil // nothing held, nothing to hold
		}
		rec = &callerRecord{Decisions: map[string]Decision{}}
		f.Callers[caller.ID] = rec
	}
	rec.Name = caller.Name
	rec.Decisions = keptDecisions(rec.Decisions, reported, consumed)
	rec.Conflicts = reported
	if err := in.save(f, nowISO); err != nil {
		return nil, err
	}
	return neededBlobs(reported, in.Blobs.Has), nil
}

// AcceptBlob keeps a version a caller sent, if it is one a reported conflict
// names and it is what its hash says.
func (in *Inbox) AcceptBlob(hash string, data []byte) error {
	if len(data) > cloud.MaxMergeBytes || cloud.ContentHash(data) != hash {
		return &vault.ValidationError{Msg: "that is not the content its hash names"}
	}
	in.mu.Lock()
	defer in.mu.Unlock()
	f, err := in.load()
	if err != nil {
		return err
	}
	for _, rec := range f.Callers {
		for _, c := range rec.Conflicts {
			if c.LocalHash == hash || c.BaseHash == hash {
				in.Blobs.Put(hash, data)
				return nil
			}
		}
	}
	return &vault.ValidationError{Msg: "no conflict here needs that content"}
}

// Conflicts lists what callers have parked and nobody here has decided yet,
// described from this side, oldest first.
func (in *Inbox) Conflicts() ([]Conflict, error) {
	in.mu.Lock()
	defer in.mu.Unlock()
	f, err := in.load()
	if err != nil {
		return nil, err
	}
	out := []Conflict{}
	for id, rec := range f.Callers {
		for rel, c := range rec.Conflicts {
			if _, decided := rec.Decisions[rel]; decided {
				continue
			}
			out = append(out, Conflict{
				Conflict: Flip(c), PeerID: id, PeerName: rec.Name, Origin: OriginIncoming,
			})
		}
	}
	sortConflicts(out)
	return out, nil
}

func sortConflicts(out []Conflict) {
	sort.Slice(out, func(i, j int) bool {
		if out[i].DetectedAt != out[j].DetectedAt {
			return out[i].DetectedAt < out[j].DetectedAt
		}
		if out[i].Path != out[j].Path {
			return out[i].Path < out[j].Path
		}
		return out[i].PeerID < out[j].PeerID
	})
}

// Find returns one undecided conflict as its caller reported it (the caller's
// side is "local"), and who that caller is. An empty callerID matches any.
func (in *Inbox) Find(callerID, rel string) (cloud.Conflict, Caller, bool, error) {
	in.mu.Lock()
	defer in.mu.Unlock()
	f, err := in.load()
	if err != nil {
		return cloud.Conflict{}, Caller{}, false, err
	}
	ids := make([]string, 0, len(f.Callers))
	for id := range f.Callers {
		if callerID == "" || id == callerID {
			ids = append(ids, id)
		}
	}
	sort.Strings(ids)
	for _, id := range ids {
		rec := f.Callers[id]
		if _, decided := rec.Decisions[rel]; decided {
			continue
		}
		if c, ok := rec.Conflicts[rel]; ok {
			return c, Caller{ID: id, Name: rec.Name}, true, nil
		}
	}
	return cloud.Conflict{}, Caller{}, false, nil
}

// Decide records a decision for its caller to collect.
func (in *Inbox) Decide(callerID string, d Decision, nowISO string) error {
	in.mu.Lock()
	defer in.mu.Unlock()
	f, err := in.load()
	if err != nil {
		return err
	}
	rec := f.Callers[callerID]
	if rec == nil {
		return &vault.NotFoundError{Path: d.Path}
	}
	if _, ok := rec.Conflicts[d.Path]; !ok {
		return &vault.NotFoundError{Path: d.Path}
	}
	rec.Decisions[d.Path] = d
	return in.save(f, nowISO)
}

// Forget drops everything held for one caller — for a server that used to
// call this one and never will again.
func (in *Inbox) Forget(callerID, nowISO string) error {
	in.mu.Lock()
	defer in.mu.Unlock()
	f, err := in.load()
	if err != nil {
		return err
	}
	delete(in.seen, callerID)
	delete(in.names, callerID)
	if _, ok := f.Callers[callerID]; !ok {
		return nil
	}
	delete(f.Callers, callerID)
	return in.save(f, nowISO)
}

// Callers lists the servers that call this one: those heard from since it
// started, and those with something still waiting here. pending is how many
// decisions in all are waiting to be collected.
func (in *Inbox) Callers() (callers []CallerInfo, pending int, err error) {
	in.mu.Lock()
	defer in.mu.Unlock()
	f, err := in.load()
	if err != nil {
		return nil, 0, err
	}
	byID := map[string]*CallerInfo{}
	for id, name := range in.names {
		byID[id] = &CallerInfo{ID: id, Name: name}
	}
	for id, rec := range f.Callers {
		info := byID[id]
		if info == nil {
			info = &CallerInfo{ID: id}
			byID[id] = info
		}
		if info.Name == "" {
			info.Name = rec.Name
		}
		info.Conflicts = len(rec.Conflicts) - len(rec.Decisions)
		pending += len(rec.Decisions)
	}
	callers = make([]CallerInfo, 0, len(byID))
	for id, info := range byID {
		if at, ok := in.seen[id]; ok {
			info.LastSeenAt = cloud.ISO(at)
		}
		callers = append(callers, *info)
	}
	sort.Slice(callers, func(i, j int) bool {
		if a, b := strings.ToLower(callers[i].Name), strings.ToLower(callers[j].Name); a != b {
			return a < b
		}
		return callers[i].ID < callers[j].ID
	})
	return callers, pending, nil
}
