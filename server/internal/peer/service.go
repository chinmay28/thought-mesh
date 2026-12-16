package peer

import (
	"context"
	"errors"
	"log"
	"net"
	"net/http"
	"path/filepath"
	"sync"
	"time"

	"github.com/chinmay28/thought-mesh/server/internal/cloud"
	"github.com/chinmay28/thought-mesh/server/internal/history"
	"github.com/chinmay28/thought-mesh/server/internal/vault"
)

// backupPrefix names the pre-sync zips a peer sync writes, on a machine with
// no git history. They sit beside cloud sync's and are restored the same way.
const backupPrefix = "thoughtmesh-pre-peer-sync-"

// backupEvery is the least time between two of those zips; see
// cloud.Backups.Every for why a sync that runs all day needs one.
const backupEvery = time.Hour

// Outcomes of the last call, as the settings file and the wire carry them.
const (
	StatusOK    = "ok"
	StatusError = "error"
)

// Service is the calling side, and the front door for everything the Sync
// page asks about syncing with another Thought Mesh — including the conflicts
// a server that calls *this* one has reported (see Receiver).
type Service struct {
	Store *Store
	// Engine is the comparison, with a sync state of its own: what this vault
	// and the peer's last agreed on. Cloud sync has a different one.
	Engine   *cloud.Engine
	Receiver *Receiver
	History  *history.Repo
	// Name is what this server calls itself to the other.
	Name string
	// HTTP makes the calls; nil is a client with sensible timeouts.
	HTTP *http.Client
	// Interval is how often Run calls the peer; zero is DefaultInterval.
	Interval time.Duration
	// Log receives a line when the peer goes out of reach and when it is back.
	// Nil silences it (tests).
	Log   *log.Logger
	Clock func() time.Time

	// runMu makes runs take turns: the loop, the button and a pairing.
	runMu sync.Mutex

	mu         sync.Mutex
	syncing    bool
	lastSyncAt string
	lastResult *cloud.RunSummary
	kick       chan struct{}
	kickOnce   sync.Once
	httpOnce   sync.Once
	httpClient *http.Client
}

// New wires the calling and the called side over one vault. settingsPath is
// the peer settings file; the sync state, the inbox and any zip backups are
// kept beside it — all of it outside the vault.
func New(settingsPath string, v *vault.Vault, hist *history.Repo, name string) *Service {
	backups := &cloud.Backups{
		Dir: filepath.Dir(settingsPath), Prefix: backupPrefix, Vault: v, Every: backupEvery,
	}
	s := &Service{
		Store:   NewStore(settingsPath),
		History: hist,
		Name:    name,
	}
	s.Engine = &cloud.Engine{
		Vault: v, State: cloud.NewStateStore(settingsPath), History: hist, Backups: backups,
	}
	s.Receiver = &Receiver{
		Vault: v, History: hist, Backups: backups, Inbox: NewInbox(settingsPath),
		Self: func() (string, string, error) {
			set, err := s.Store.Settings()
			if err != nil {
				return "", "", err
			}
			return set.InstanceID, s.Name, nil
		},
	}
	return s
}

func (s *Service) now() time.Time {
	if s.Clock != nil {
		return s.Clock()
	}
	return time.Now()
}

func (s *Service) client(set *Settings, baseURL string) *Client {
	return &Client{BaseURL: baseURL, Self: Caller{ID: set.InstanceID, Name: s.Name}, HTTP: s.http()}
}

// http is the client calls are made with. The short dial timeout is what
// makes "the other one is switched off" a quick answer rather than a hang; the
// long overall one leaves room for a large attachment on a slow link.
func (s *Service) http() *http.Client {
	if s.HTTP != nil {
		return s.HTTP
	}
	s.httpOnce.Do(func() {
		s.httpClient = &http.Client{
			Timeout: 10 * time.Minute,
			Transport: &http.Transport{
				Proxy:                 http.ProxyFromEnvironment,
				DialContext:           (&net.Dialer{Timeout: 5 * time.Second}).DialContext,
				ResponseHeaderTimeout: time.Minute,
				MaxIdleConns:          4,
				IdleConnTimeout:       90 * time.Second,
			},
		}
	})
	return s.httpClient
}

// --- pairing ------------------------------------------------------------------

// Pair sets the server to sync with, by address ("pi.local",
// "192.168.1.5:8881", a full URL), and syncs with it once.
//
// The pairing is kept only if the other server answers as a Thought Mesh, so
// a wrong address is heard about now rather than found in a log. Whatever the
// first sync then does or fails to do is in the status, like any later one.
func (s *Service) Pair(ctx context.Context, address string) error {
	base, err := NormalizeURL(address)
	if err != nil {
		return err
	}
	set, err := s.Store.Settings()
	if err != nil {
		return err
	}
	tree, err := s.client(set, base).Tree(ctx)
	if err != nil {
		return &cloud.ProviderError{Provider: "Pairing", Err: err}
	}
	if tree.InstanceID == set.InstanceID {
		return &cloud.ConfigError{Message: ErrSelf.Error() + "."}
	}
	if _, err := s.Store.Update(cloud.ISO(s.now()), func(set *Settings) {
		set.PeerURL, set.PeerID, set.PeerName = base, tree.InstanceID, tree.Name
		set.LastSyncAt, set.LastStatus, set.LastError, set.LastResult = "", "", "", nil
	}); err != nil {
		return err
	}
	s.mu.Lock()
	s.lastSyncAt, s.lastResult = "", nil
	s.mu.Unlock()
	// The outcome is recorded where the Sync page reads it; a first sync that
	// failed halfway is not a pairing that failed.
	s.Sync(ctx)
	return nil
}

// Unpair stops this server calling the other. Nothing either holds is
// removed; what was recorded about the two agreeing is, because it describes
// a pair that no longer exists (and a later pairing starts from a comparison,
// not from stale hashes that would read as deletions).
func (s *Service) Unpair(ctx context.Context) error {
	set, err := s.Store.Settings()
	if err != nil {
		return err
	}
	if set.Paired() {
		// Tell the other side there is nothing parked any more, so it stops
		// asking about conflicts nobody will collect the answers to. Best
		// effort: it may well be switched off.
		farewell, cancel := context.WithTimeout(ctx, 5*time.Second)
		s.client(set, set.PeerURL).Report(farewell, Report{})
		cancel()
	}
	s.runMu.Lock()
	defer s.runMu.Unlock()
	if _, err := s.Store.Update(cloud.ISO(s.now()), func(set *Settings) {
		set.PeerURL, set.PeerID, set.PeerName = "", "", ""
		set.LastSyncAt, set.LastStatus, set.LastError, set.LastResult = "", "", "", nil
	}); err != nil {
		return err
	}
	s.mu.Lock()
	s.lastSyncAt, s.lastResult = "", nil
	s.mu.Unlock()
	return s.Engine.Forget("")
}

// ForgetSyncState clears what was recorded about this vault and the peer's
// agreeing — for when the vault is rewritten wholesale (a rollback, a restored
// backup) and those hashes describe files that are no longer there.
func (s *Service) ForgetSyncState() error {
	set, err := s.Store.Settings()
	if err != nil {
		return err
	}
	s.runMu.Lock()
	defer s.runMu.Unlock()
	return s.Engine.Forget(set.PeerID)
}

// --- a run --------------------------------------------------------------------

// Sync calls the paired server once and brings the two vaults into step.
// ErrNoPeer where there is none. The outcome is recorded either way.
func (s *Service) Sync(ctx context.Context) (*cloud.SyncResult, error) {
	s.runMu.Lock()
	defer s.runMu.Unlock()
	set, err := s.Store.Settings()
	if err != nil {
		return nil, err
	}
	if !set.Paired() {
		return nil, ErrNoPeer
	}
	s.setSyncing(true)
	defer s.setSyncing(false)

	result, tree, runErr := s.exchange(ctx, set)
	if err := s.record(set.PeerURL, tree, result, runErr); err != nil {
		return nil, err
	}
	return result, runErr
}

// exchange is one run: list the other side, take in what was decided there,
// compare and carry, then say what is still parked.
func (s *Service) exchange(ctx context.Context, set *Settings) (*cloud.SyncResult, *Tree, error) {
	client := s.client(set, set.PeerURL)
	tree, err := client.Tree(ctx)
	if err != nil {
		return nil, nil, &cloud.ProviderError{Provider: displayName(set.PeerName), Err: err}
	}
	if tree.InstanceID == set.InstanceID {
		return nil, nil, &cloud.ConfigError{Message: ErrSelf.Error() + "."}
	}

	// Decisions taken on the other side first, so the comparison below is the
	// thing that carries them out — and is what notices if either version has
	// moved on since the person looked at it.
	consumed := []string{}
	for _, d := range tree.Decisions {
		resolution, seenLocal, seenRemote := d.Settlement()
		_, err := s.Engine.Settle(d.Path, resolution, seenLocal, seenRemote, "")
		var gone *vault.NotFoundError
		if err == nil || errors.As(err, &gone) {
			// Used, or about a conflict that is no longer one: either way the
			// other side can stop holding it.
			consumed = append(consumed, d.Path)
		}
	}

	engine := *s.Engine
	engine.BeforeVaultChange = func() {
		// What is in the vault now goes into the history before the run
		// replaces any of it. Only on a run that will: one every half minute
		// that committed regardless would cut a commit mid-sentence.
		if _, err := s.History.Commit(
			"Local edits before sync with "+displayName(tree.Name)+" at "+s.History.Stamp(),
			"", history.KindLocal); err != nil {
			log.Printf("[thoughtmesh] vault history: %v", err)
		}
	}
	there := &remote{client: client, name: tree.Name, files: tree.Files}
	result, runErr := engine.Run(ctx, there, tree.InstanceID)
	if result != nil && result.ChangedVault() {
		if _, err := s.History.Commit(
			"Sync with "+displayName(tree.Name)+" at "+s.History.Stamp()+" — "+cloud.DescribeRun(result),
			"", history.KindSync); err != nil {
			log.Printf("[thoughtmesh] vault history: %v", err)
		}
	}

	if err := s.report(ctx, client, tree, consumed); err != nil && runErr == nil {
		runErr = &cloud.ProviderError{Provider: displayName(tree.Name), Err: err}
	}
	return result, tree, runErr
}

// report tells the other side what is parked here, so it can ask about it
// too, and hands over the versions it needs to show the two side by side.
//
// Said only when there is something to say or something to take back: a pair
// with no conflicts exchanges a listing and nothing else.
func (s *Service) report(ctx context.Context, client *Client, tree *Tree, consumed []string) error {
	conflicts, err := s.Engine.Conflicts()
	if err != nil {
		return err
	}
	if len(conflicts) == 0 && len(tree.Decisions) == 0 && tree.Inbox == 0 {
		return nil
	}
	reply, err := client.Report(ctx, Report{Conflicts: conflicts, Consumed: consumed})
	if err != nil {
		return err
	}
	for _, hash := range reply.Need {
		data, ok := s.version(conflicts, hash)
		if !ok {
			continue // edited again since the run; the next report names the new one
		}
		if err := client.PutBlob(ctx, hash, data); err != nil {
			return err
		}
	}
	return nil
}

// version finds the content a hash names among the versions the conflicts
// refer to: this side's file as it stands, or a cached base.
func (s *Service) version(conflicts []cloud.Conflict, hash string) ([]byte, bool) {
	for _, c := range conflicts {
		if c.LocalHash == hash {
			if data, err := s.Engine.Vault.ReadFile(c.Path); err == nil && cloud.ContentHash(data) == hash {
				return data, true
			}
		}
	}
	return s.Engine.State.Base(hash)
}

// record stamps the outcome of a run.
func (s *Service) record(peerURL string, tree *Tree, result *cloud.SyncResult, runErr error) error {
	nowISO := cloud.ISO(s.now())
	summary := result.Summary()
	s.mu.Lock()
	if runErr == nil {
		s.lastSyncAt = nowISO
	}
	if summary != nil {
		s.lastResult = summary
	}
	s.mu.Unlock()

	_, err := s.Store.Update(nowISO, func(set *Settings) {
		if set.PeerURL != peerURL {
			return // unpaired, or paired elsewhere, while this ran
		}
		if tree != nil {
			set.PeerID, set.PeerName = tree.InstanceID, tree.Name
		}
		status, message := StatusOK, ""
		if runErr != nil {
			status, message = StatusError, runErr.Error()
		}
		// The time of an uneventful run is kept in memory only, so that a
		// pair with nothing to say to each other is not a write to disk every
		// half minute. What is persisted is the last run worth remembering:
		// one that moved something, or changed how things stand.
		eventful := set.LastStatus != status || set.LastError != message ||
			set.LastSyncAt == "" || (result != nil && result.Moved())
		set.LastStatus, set.LastError = status, message
		if eventful && runErr == nil {
			set.LastSyncAt = nowISO
		}
		if eventful && summary != nil {
			set.LastResult = summary
		}
	})
	return err
}

func (s *Service) setSyncing(on bool) {
	s.mu.Lock()
	s.syncing = on
	s.mu.Unlock()
}

// --- the loop -----------------------------------------------------------------

// Kick asks Run to call the peer now rather than at the next interval.
func (s *Service) Kick() {
	select {
	case s.kicks() <- struct{}{}:
	default:
	}
}

func (s *Service) kicks() chan struct{} {
	s.kickOnce.Do(func() { s.kick = make(chan struct{}, 1) })
	return s.kick
}

// Run calls the paired server every Interval until ctx ends. A server with no
// peer costs a settings read each time and nothing else.
//
// There is no catching up to schedule: a run compares what the two hold now,
// so the first one that gets through after either was away does all of it.
func (s *Service) Run(ctx context.Context) {
	interval := s.Interval
	if interval <= 0 {
		interval = DefaultInterval
	}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	var said string
	for {
		_, err := s.Sync(ctx)
		// The other server being off is the ordinary case this exists for:
		// say so once, not every half minute.
		switch {
		case err == nil || errors.Is(err, error(ErrNoPeer)):
			if said != "" {
				s.logf("[thoughtmesh] peer sync: back in step with the other Thought Mesh")
			}
			said = ""
		case err.Error() != said:
			said = err.Error()
			s.logf("[thoughtmesh] peer sync: %v", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		case <-s.kicks():
		}
	}
}

func (s *Service) logf(format string, args ...any) {
	if s.Log != nil {
		s.Log.Printf(format, args...)
	}
}

// --- status and conflicts -----------------------------------------------------

// Status is what the Sync page shows about syncing with another Thought Mesh.
// It follows the API's conventions: snake_case, 0|1 flags, "" and [] rather
// than nulls (last_result alone is null before the first run).
type Status struct {
	InstanceID string `json:"instance_id"`
	Name       string `json:"name"`
	// Paired is 1 when this server calls another; PeerURL is where.
	Paired   int    `json:"paired"`
	PeerURL  string `json:"peer_url"`
	PeerName string `json:"peer_name"`
	// Syncing is 1 while a run is under way.
	Syncing         int `json:"syncing"`
	IntervalSeconds int `json:"interval_seconds"`
	// LastSyncAt is the last call from here that got through.
	LastSyncAt string `json:"last_sync_at"`
	LastStatus string `json:"last_status"`
	// LastError is why the last call from here failed; "" once one has worked.
	LastError  string            `json:"last_error"`
	LastResult *cloud.RunSummary `json:"last_result"`
	// Callers are the servers that call this one.
	Callers []CallerInfo `json:"callers"`
	// Conflicts are the paths waiting on a decision, whichever side found them.
	Conflicts []Conflict `json:"conflicts"`
	// PendingDecisions is how many conflicts were decided here and are waiting
	// for the server that calls to collect the answer.
	PendingDecisions int `json:"pending_decisions"`
}

// Status reports where syncing stands.
func (s *Service) Status() (*Status, error) {
	set, err := s.Store.Settings()
	if err != nil {
		return nil, err
	}
	conflicts, err := s.Conflicts()
	if err != nil {
		return nil, err
	}
	callers, pending, err := s.Receiver.Inbox.Callers()
	if err != nil {
		return nil, err
	}
	interval := s.Interval
	if interval <= 0 {
		interval = DefaultInterval
	}
	st := &Status{
		InstanceID: set.InstanceID, Name: s.Name,
		PeerURL: set.PeerURL, PeerName: set.PeerName,
		IntervalSeconds: int(interval / time.Second),
		LastSyncAt:      set.LastSyncAt, LastStatus: set.LastStatus, LastError: set.LastError,
		LastResult: set.LastResult,
		Callers:    callers, Conflicts: conflicts, PendingDecisions: pending,
	}
	if set.Paired() {
		st.Paired = 1
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.syncing {
		st.Syncing = 1
	}
	if set.Paired() {
		if s.lastSyncAt != "" {
			st.LastSyncAt = s.lastSyncAt
		}
		if s.lastResult != nil {
			st.LastResult = s.lastResult
		}
	}
	return st, nil
}

// Conflicts lists every path waiting on a decision here: those this server's
// own calls found, and those a server calling this one reported. Where two
// servers each call the other, both would name the same path — it is listed
// once, as this server's own.
func (s *Service) Conflicts() ([]Conflict, error) {
	set, err := s.Store.Settings()
	if err != nil {
		return nil, err
	}
	out := []Conflict{}
	own := map[string]bool{}
	if set.Paired() {
		mine, err := s.Engine.Conflicts()
		if err != nil {
			return nil, err
		}
		for _, c := range mine {
			own[c.Path] = true
			out = append(out, Conflict{
				Conflict: c, PeerID: set.PeerID, PeerName: set.PeerName, Origin: OriginOutgoing,
			})
		}
	}
	reported, err := s.Receiver.Inbox.Conflicts()
	if err != nil {
		return nil, err
	}
	for _, c := range reported {
		if c.PeerID == set.PeerID && own[c.Path] {
			continue
		}
		out = append(out, c)
	}
	sortConflicts(out)
	return out, nil
}

// Detail is one conflict laid out to be read: both texts, the base, a merge.
type Detail struct {
	cloud.ConflictDetail
	PeerID   string `json:"peer_id"`
	PeerName string `json:"peer_name"`
	Origin   string `json:"origin"`
}

// outgoing reports whether rel is a conflict this server's own calls found,
// with the peer named by peerID ("" for whichever).
func (s *Service) outgoing(set *Settings, peerID, rel string) (bool, error) {
	if !set.Paired() || (peerID != "" && peerID != set.PeerID) {
		return false, nil
	}
	_, ok, err := s.Engine.Conflict(rel)
	return ok, err
}

// ConflictDetail fetches both versions of a contested path and merges them.
// peerID says whose conflict it is; "" finds it wherever it is.
func (s *Service) ConflictDetail(ctx context.Context, peerID, path string) (*Detail, error) {
	rel, err := vault.CleanFilePath(path)
	if err != nil {
		return nil, err
	}
	set, err := s.Store.Settings()
	if err != nil {
		return nil, err
	}
	if ok, err := s.outgoing(set, peerID, rel); err != nil {
		return nil, err
	} else if ok {
		// The other side's text is read from the other side, so this needs it
		// switched on; keeping one version or the other does not.
		there := &remote{client: s.client(set, set.PeerURL), name: set.PeerName}
		detail, err := s.Engine.ConflictDetail(ctx, there, rel)
		if err != nil {
			return nil, err
		}
		return &Detail{ConflictDetail: *detail, PeerID: set.PeerID, PeerName: set.PeerName,
			Origin: OriginOutgoing}, nil
	}
	detail, caller, err := s.Receiver.ConflictDetail(peerID, rel)
	if err != nil {
		return nil, err
	}
	return &Detail{ConflictDetail: *detail, PeerID: caller.ID, PeerName: caller.Name,
		Origin: OriginIncoming}, nil
}

// Resolve takes the user's decision about one conflict: keep this server's
// version, take the other's, or a merged text.
//
// On either side it is recorded here and carried out by the next run — at
// once, if the other server is there; when it is back, if not. Either way it
// goes through the comparison, so a version that has changed since the person
// looked at it is not overwritten: the conflict comes back instead.
func (s *Service) Resolve(ctx context.Context, peerID, path, resolution, merged string) error {
	rel, err := vault.CleanFilePath(path)
	if err != nil {
		return err
	}
	set, err := s.Store.Settings()
	if err != nil {
		return err
	}
	ok, err := s.outgoing(set, peerID, rel)
	if err != nil {
		return err
	}
	if !ok {
		_, err := s.Receiver.Resolve(peerID, rel, resolution, merged)
		return err
	}

	s.runMu.Lock()
	c, found, err := s.Engine.Conflict(rel)
	if err == nil && !found {
		err = &vault.NotFoundError{Path: rel}
	}
	if err == nil {
		_, err = s.Engine.Settle(rel, resolution, c.LocalHash, c.RemoteHash, merged)
	}
	s.runMu.Unlock()
	if err != nil {
		return err
	}
	// Settling a conflict is exactly the moment someone might later wish they
	// had chosen the other way. A merge has just written the vault, so it gets
	// an entry of its own; the other two change the vault only when the run
	// below carries them out, and that run records itself.
	if resolution == cloud.ResolveMerge {
		if _, err := s.History.Commit(
			"Resolve "+rel+" — "+ResolutionPhrase(resolution, set.PeerName)+", at "+s.History.Stamp(),
			"", history.KindConflict); err != nil {
			log.Printf("[thoughtmesh] vault history: %v", err)
		}
	}
	// Carry it out now if the other side is there. If it is not, the decision
	// is recorded and the status says why it has not travelled yet.
	s.Sync(ctx)
	return nil
}

// ForgetCaller drops what is held here for a server that called this one —
// its conflicts and any decisions it never collected.
func (s *Service) ForgetCaller(callerID string) error {
	return s.Receiver.Inbox.Forget(callerID, cloud.ISO(s.now()))
}
