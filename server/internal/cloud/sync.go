package cloud

import (
	"context"
	"log"
	"path/filepath"
	"strings"

	"github.com/chinmay28/thought-mesh/server/internal/history"
)

// This file is the Dropbox side's use of the sync engine (engine.go): which
// Remote a run goes against, what is recorded in the settings and the history
// around it, and the pre-sync backups.

// Sync brings the vault and the connected folder into step, and records the
// outcome in the settings the way every run does — success or failure, plus
// the next deadline.
//
// `note` is what the user typed when they pressed Sync now, if anything. It
// becomes the body of the commit the run produces, which is the whole point of
// having somewhere to type it: six months later "before the trip" is the only
// thing that will tell one of these apart from the next.
func (s *Service) Sync(ctx context.Context, note string) (*SyncResult, error) {
	set, err := s.Settings()
	if err != nil {
		return nil, err
	}
	if !set.Connected() {
		return nil, &ConfigError{Message: "No cloud account is connected."}
	}
	if set.FolderID == nil {
		return nil, &ConfigError{Message: "Choose a folder in the connected account first."}
	}

	// Whatever is in the vault right now goes into the history before the run
	// touches anything, so the pre-sync state stays reachable no matter what
	// the sync pulls down next. This is the git-backed half of the pre-sync
	// backup; see writePreSyncBackup for the half that runs without git.
	if _, err := s.History.Commit(
		"Local edits before sync at "+s.History.Stamp(), "", history.KindLocal,
	); err != nil {
		// A history that can't be written is not a reason to refuse to sync;
		// the run is the thing the user asked for.
		log.Printf("[thoughtmesh] vault history: %v", err)
	}

	result, runErr := s.runSync(ctx, *set.FolderID)
	if err := s.recordRun(result, runErr); err != nil {
		return nil, err
	}
	s.commitSync(result, note)
	if runErr != nil {
		return nil, runErr
	}
	return result, nil
}

// commitSync records the run: when it happened, what it moved, and whatever the
// user typed when they pressed the button.
//
// An *idle* run writes nothing. On an hourly schedule most runs move nothing at
// all, and an entry every hour saying so would bury the ones that matter. Any
// run that actually did something gets an entry even when the vault itself is
// unchanged — an upload-only sync leaves the vault exactly as it was, and it is
// still the moment the notes went to Dropbox, which is the thing worth being
// able to find later. So is a run the user annotated.
func (s *Service) commitSync(result *SyncResult, note string) {
	if result == nil {
		return
	}
	worthRecording := result.Moved() || strings.TrimSpace(note) != ""
	subject := "Sync " + s.History.Stamp() + " — " + DescribeRun(result)
	var err error
	if worthRecording {
		_, err = s.History.CommitAlways(subject, note, history.KindSync)
	} else {
		// Nothing happened, but commit anyway *if* the vault somehow changed
		// underneath the run — that content still belongs in the history.
		_, err = s.History.Commit(subject, note, history.KindSync)
	}
	if err != nil {
		log.Printf("[thoughtmesh] vault history: %v", err)
	}
}

// engine is the comparison this service runs, bound to its vault and state.
// Built on demand: it holds nothing of its own.
func (s *Service) engine() *Engine {
	return &Engine{
		Vault: s.Vault, State: s.State, History: s.History, Clock: s.Clock,
		Backups: s.backups(),
	}
}

// providerRemote is the connected folder as the engine sees it: a provider,
// the token to use it with, and the folder everything is relative to.
type providerRemote struct {
	provider Provider
	token    string
	folderID string
}

func (r providerRemote) Name() string { return r.provider.Name() }

func (r providerRemote) ListTree(ctx context.Context) ([]RemoteFile, error) {
	return r.provider.ListTree(ctx, r.token, r.folderID)
}

func (r providerRemote) UploadFile(ctx context.Context, rel string, data []byte, rev string) (RemoteFile, error) {
	// A provider's upload knows two modes, "replace this revision" and
	// "overwrite"; a file the listing did not have is written the second way.
	if rev == RevAbsent {
		rev = ""
	}
	return r.provider.UploadFile(ctx, r.token, r.folderID, rel, data, rev)
}

func (r providerRemote) DownloadFile(ctx context.Context, rel string) ([]byte, error) {
	return r.provider.DownloadFile(ctx, r.token, r.folderID, rel)
}

func (r providerRemote) DeleteFile(ctx context.Context, rel, _ string) error {
	return r.provider.DeleteFile(ctx, r.token, r.folderID, rel)
}

// remote resolves the connected folder, refreshing the token if it is due.
func (s *Service) remote(ctx context.Context) (Remote, string, error) {
	set, err := s.Settings()
	if err != nil {
		return nil, "", err
	}
	if !set.Connected() || set.FolderID == nil {
		return nil, "", &ConfigError{Message: "No cloud folder is connected."}
	}
	provider, token, err := s.authorize(ctx)
	if err != nil {
		return nil, "", err
	}
	return providerRemote{provider: provider, token: token, folderID: *set.FolderID}, *set.FolderID, nil
}

// runSync is one pass: read both sides, plan, apply.
func (s *Service) runSync(ctx context.Context, folderID string) (*SyncResult, error) {
	provider, token, err := s.authorize(ctx)
	if err != nil {
		return nil, err
	}
	return s.engine().Run(ctx, providerRemote{provider: provider, token: token, folderID: folderID}, folderID)
}

// --- conflicts ----------------------------------------------------------------

// Conflicts lists the paths currently waiting on a decision, oldest first.
func (s *Service) Conflicts() ([]Conflict, error) { return s.engine().Conflicts() }

// ConflictDetail fetches both versions of a contested path and merges them.
func (s *Service) ConflictDetail(ctx context.Context, rel string) (*ConflictDetail, error) {
	// Asked for before the folder: "no such conflict" is the truer answer for
	// a path that isn't contested, connected or not.
	if _, ok, err := s.engine().Conflict(rel); err != nil {
		return nil, err
	} else if !ok {
		return s.engine().ConflictDetail(ctx, nil, rel)
	}
	remote, _, err := s.remote(ctx)
	if err != nil {
		return nil, err
	}
	return s.engine().ConflictDetail(ctx, remote, rel)
}

// ResolveConflict applies the user's decision and clears the conflict; see
// Engine.Resolve for what every resolution guarantees.
func (s *Service) ResolveConflict(ctx context.Context, rel, resolution, mergedContent string) (*Conflict, error) {
	if _, ok, err := s.engine().Conflict(rel); err != nil {
		return nil, err
	} else if !ok {
		return s.engine().Resolve(ctx, nil, rel, resolution, mergedContent)
	}
	remote, _, err := s.remote(ctx)
	if err != nil {
		return nil, err
	}
	c, err := s.engine().Resolve(ctx, remote, rel, resolution, mergedContent)
	if err != nil {
		return nil, err
	}
	// Settling a conflict is exactly the moment someone might later wish they
	// had chosen the other way, so it gets an entry of its own rather than
	// being folded into the next sync's.
	if _, err := s.History.Commit(
		"Resolve "+rel+" — "+resolutionPhrase(resolution)+", at "+s.History.Stamp(),
		"", history.KindConflict,
	); err != nil {
		log.Printf("[thoughtmesh] vault history: %v", err)
	}
	return c, nil
}

// resolutionPhrase says which way a conflict went, in a commit subject.
func resolutionPhrase(resolution string) string {
	switch resolution {
	case ResolveKeepLocal:
		return "kept this server's version"
	case ResolveKeepRemote:
		return "took the cloud's version"
	case ResolveMerge:
		return "merged both versions"
	}
	return resolution
}

// ForgetSyncState clears everything recorded about the two sides agreeing; see
// Engine.Forget for when and why.
func (s *Service) ForgetSyncState() error {
	set, err := s.Settings()
	if err != nil {
		return err
	}
	folderID := ""
	if set.FolderID != nil {
		folderID = *set.FolderID
	}
	return s.engine().Forget(folderID)
}

// --- local pre-sync backups ---------------------------------------------------

func (s *Service) backupDir() string { return filepath.Dir(s.Store.Path) }

// backups is where this service's pre-sync zips go: the settings file's
// directory — outside the vault, so one can never be swept into a later sync.
func (s *Service) backups() *Backups {
	return &Backups{Dir: s.backupDir(), Prefix: cloudBackupPrefix, Vault: s.Vault, Now: s.Now}
}

// Backups lists the local pre-sync backups, newest first — every one in the
// directory, whichever sync wrote it.
func (s *Service) Backups() ([]Backup, error) { return ListBackups(s.backupDir()) }

// RestoreBackup puts a local pre-sync backup back, replacing the vault's
// contents with it.
//
// It is the undo button for a sync, and it deliberately clears the sync state:
// the vault now holds something the cloud has never seen, and the next run
// should work that out from scratch rather than believing a base that describes
// the version just discarded.
func (s *Service) RestoreBackup(name string) (int, error) {
	files, err := s.backups().Restore(name)
	if err != nil {
		return 0, err
	}
	if _, err := s.History.Commit(
		"Restore the vault from "+name+", at "+s.History.Stamp(), "", history.KindRestore,
	); err != nil {
		log.Printf("[thoughtmesh] vault history: %v", err)
	}
	if err := s.ForgetSyncState(); err != nil {
		return files, err
	}
	return files, nil
}
