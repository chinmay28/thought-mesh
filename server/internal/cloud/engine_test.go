package cloud

import (
	"context"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/chinmay28/thought-mesh/server/internal/vault"
)

// The engine is what Dropbox sync and peer sync share; these cases are about
// the parts added for the second of them, run against the first one's fake.

// conflicted sets up one note both sides rewrote and returns the parts.
func conflicted(t *testing.T) (*Service, *fakeProvider, *vault.Vault) {
	t.Helper()
	f := stdFake()
	svc, _, v := newTestServiceVault(t, f)
	connect(t, svc)
	svc.Update(nil, ptr("/Notes"), ptr("/Notes"))
	writeNote(t, v, "Idea.md", "shared start\n")
	runSyncNow(t, svc)
	writeNote(t, v, "Idea.md", "my version\n")
	f.put("Idea.md", []byte("their version\n"))
	if result := runSyncNow(t, svc); len(result.Conflicts) != 1 {
		t.Fatalf("expected a conflict, got %+v", result)
	}
	return svc, f, v
}

// The version to record as last agreed is the loser's: against it the winner
// is the one side that changed.
func TestSettledBase(t *testing.T) {
	cases := []struct {
		name, resolution, seenLocal, seenRemote, want string
	}{
		{"mine wins: theirs is the base", ResolveKeepLocal, "L", "R", "R"},
		{"a merge wins as mine does", ResolveMerge, "L", "R", "R"},
		{"theirs wins: mine is the base", ResolveKeepRemote, "L", "R", "L"},
		{"mine wins over their deletion: no base, so mine is an addition", ResolveKeepLocal, "L", "", ""},
		{"my deletion wins: theirs is the base, so it reads as deleted here", ResolveKeepLocal, "", "R", "R"},
		{"their deletion wins: mine is the base, so it reads as deleted there", ResolveKeepRemote, "L", "", "L"},
		{"theirs wins over my deletion: no base, so theirs is an addition", ResolveKeepRemote, "", "R", ""},
	}
	for _, c := range cases {
		got, err := settledBase(c.resolution, c.seenLocal, c.seenRemote)
		if err != nil || got != c.want {
			t.Errorf("%s: settledBase = %q, %v; want %q", c.name, got, err, c.want)
		}
	}
	if _, err := settledBase("coin-toss", "L", "R"); err == nil {
		t.Error("an unknown resolution must be refused")
	}
}

// A settled decision moves nothing by itself; the next run carries it out, and
// ends with both sides holding the same bytes.
func TestSettleIsCarriedOutByTheNextRun(t *testing.T) {
	for _, c := range []struct {
		resolution, merged, want string
	}{
		{ResolveKeepLocal, "", "my version\n"},
		{ResolveKeepRemote, "", "their version\n"},
		{ResolveMerge, "both versions\n", "both versions\n"},
	} {
		t.Run(c.resolution, func(t *testing.T) {
			svc, f, v := conflicted(t)
			parked, _, _ := svc.engine().Conflict("Idea.md")
			uploads := len(f.uploads)
			if _, err := svc.engine().Settle("Idea.md", c.resolution,
				parked.LocalHash, parked.RemoteHash, c.merged); err != nil {
				t.Fatalf("Settle: %v", err)
			}
			if len(f.uploads) != uploads {
				t.Error("settling must not reach the other side by itself")
			}
			if left, _ := svc.Conflicts(); len(left) != 0 {
				t.Fatalf("conflict still listed after settling: %+v", left)
			}
			result := runSyncNow(t, svc)
			if len(result.Conflicts) != 0 {
				t.Fatalf("run after settling = %+v", result)
			}
			if got := readNote(t, v, "Idea.md"); got != c.want {
				t.Errorf("vault = %q; want %q", got, c.want)
			}
			if got := f.remote("Idea.md"); got != c.want {
				t.Errorf("remote = %q; want %q", got, c.want)
			}
			if again := runSyncNow(t, svc); again.Moved() {
				t.Errorf("a settled conflict must leave nothing to do: %+v", again)
			}
		})
	}
}

// The decision was about two particular versions. If the loser has been edited
// again before the run that would overwrite it, that edit is not lost: the
// conflict comes back.
func TestSettleDoesNotOverwriteAVersionNobodyLookedAt(t *testing.T) {
	svc, f, v := conflicted(t)
	parked, _, _ := svc.engine().Conflict("Idea.md")
	if _, err := svc.engine().Settle("Idea.md", ResolveKeepLocal,
		parked.LocalHash, parked.RemoteHash, ""); err != nil {
		t.Fatalf("Settle: %v", err)
	}
	f.put("Idea.md", []byte("their later version\n"))

	result := runSyncNow(t, svc)
	if len(result.Conflicts) != 1 {
		t.Fatalf("expected the conflict back, got %+v", result)
	}
	if f.remote("Idea.md") != "their later version\n" || readNote(t, v, "Idea.md") != "my version\n" {
		t.Error("a version edited after the decision was overwritten")
	}

	// And the other way round: theirs was to win, but mine moved on.
	svc, f, v = conflicted(t)
	parked, _, _ = svc.engine().Conflict("Idea.md")
	svc.engine().Settle("Idea.md", ResolveKeepRemote, parked.LocalHash, parked.RemoteHash, "")
	writeNote(t, v, "Idea.md", "my later version\n")
	if result := runSyncNow(t, svc); len(result.Conflicts) != 1 {
		t.Fatalf("expected the conflict back, got %+v", result)
	}
	if readNote(t, v, "Idea.md") != "my later version\n" || f.remote("Idea.md") != "their version\n" {
		t.Error("a version edited after the decision was overwritten")
	}
}

// Deletions settle too — in both directions, on both sides.
func TestSettleEditVersusDelete(t *testing.T) {
	setup := func(t *testing.T, deleteLocal bool) (*Service, *fakeProvider, *vault.Vault, Conflict) {
		f := stdFake()
		svc, _, v := newTestServiceVault(t, f)
		connect(t, svc)
		svc.Update(nil, ptr("/Notes"), ptr("/Notes"))
		writeNote(t, v, "Idea.md", "shared start\n")
		runSyncNow(t, svc)
		if deleteLocal {
			v.RemoveFile("Idea.md")
			f.put("Idea.md", []byte("their edit\n"))
		} else {
			writeNote(t, v, "Idea.md", "my edit\n")
			f.drop("Idea.md")
		}
		runSyncNow(t, svc)
		c, ok, _ := svc.engine().Conflict("Idea.md")
		if !ok || c.Mergeable != 0 {
			t.Fatalf("conflict = %+v, %v", c, ok)
		}
		return svc, f, v, c
	}
	exists := func(v *vault.Vault) bool { _, err := v.ReadFile("Idea.md"); return err == nil }

	t.Run("my deletion wins", func(t *testing.T) {
		svc, f, v, c := setup(t, true)
		svc.engine().Settle("Idea.md", ResolveKeepLocal, c.LocalHash, c.RemoteHash, "")
		runSyncNow(t, svc)
		if exists(v) || f.tree()["Idea.md"] != nil {
			t.Error("the note should be gone from both sides")
		}
	})
	t.Run("their edit wins over my deletion", func(t *testing.T) {
		svc, f, v, c := setup(t, true)
		svc.engine().Settle("Idea.md", ResolveKeepRemote, c.LocalHash, c.RemoteHash, "")
		runSyncNow(t, svc)
		if readNote(t, v, "Idea.md") != "their edit\n" || f.remote("Idea.md") != "their edit\n" {
			t.Error("the note should be back on both sides")
		}
	})
	t.Run("my edit wins over their deletion", func(t *testing.T) {
		svc, f, v, c := setup(t, false)
		svc.engine().Settle("Idea.md", ResolveKeepLocal, c.LocalHash, c.RemoteHash, "")
		runSyncNow(t, svc)
		if readNote(t, v, "Idea.md") != "my edit\n" || f.remote("Idea.md") != "my edit\n" {
			t.Error("the note should be back on both sides")
		}
	})
	t.Run("their deletion wins", func(t *testing.T) {
		svc, f, v, c := setup(t, false)
		svc.engine().Settle("Idea.md", ResolveKeepRemote, c.LocalHash, c.RemoteHash, "")
		runSyncNow(t, svc)
		if exists(v) || f.tree()["Idea.md"] != nil {
			t.Error("the note should be gone from both sides")
		}
	})
	t.Run("a deletion cannot be merged", func(t *testing.T) {
		svc, _, _, c := setup(t, true)
		if _, err := svc.engine().Settle("Idea.md", ResolveMerge, c.LocalHash, c.RemoteHash, "x"); !IsConfigError(err) {
			t.Errorf("Settle(merge) = %v; want a ConfigError", err)
		}
	})
}

// A parked conflict keeps describing what is actually on the two sides, so
// whoever settles it is shown — and decides about — the current versions.
func TestParkedConflictFollowsLaterEdits(t *testing.T) {
	svc, f, v := conflicted(t)
	before, _, _ := svc.engine().Conflict("Idea.md")

	writeNote(t, v, "Idea.md", "my second version, longer\n")
	f.put("Idea.md", []byte("theirs again\n"))
	runSyncNow(t, svc)

	after, ok, _ := svc.engine().Conflict("Idea.md")
	if !ok {
		t.Fatal("the conflict should still be parked")
	}
	if after.LocalHash != ContentHash([]byte("my second version, longer\n")) ||
		after.RemoteHash != ContentHash([]byte("theirs again\n")) {
		t.Errorf("conflict did not follow the edits: %+v", after)
	}
	if after.DetectedAt != before.DetectedAt || after.BaseHash != before.BaseHash || after.HasBase != 1 {
		t.Errorf("when it was detected and what it diverged from must not change: %+v → %+v", before, after)
	}
}

// "Only if it is not there yet" is a condition the engine states for a new
// file; a provider that cannot express it is given a plain overwrite.
func TestNewFileIsUploadedAsAbsent(t *testing.T) {
	seen := ""
	r := recordingRemote{upload: func(rev string) { seen = rev }}
	dir := t.TempDir()
	v, _ := vault.Open(filepath.Join(dir, "vault"))
	v.WriteFile("New.md", []byte("hello\n"))
	e := &Engine{Vault: v, State: NewStateStore(filepath.Join(dir, "state.json"))}
	if _, err := e.Run(context.Background(), r, "scope"); err != nil {
		t.Fatalf("Run: %v", err)
	}
	if seen != RevAbsent {
		t.Errorf("a new file was uploaded with rev %q; want %q", seen, RevAbsent)
	}
}

type recordingRemote struct{ upload func(rev string) }

func (recordingRemote) Name() string                                   { return "Recorder" }
func (recordingRemote) ListTree(context.Context) ([]RemoteFile, error) { return nil, nil }
func (recordingRemote) DownloadFile(context.Context, string) ([]byte, error) {
	return nil, nil
}
func (recordingRemote) DeleteFile(context.Context, string, string) error { return nil }
func (r recordingRemote) UploadFile(_ context.Context, rel string, data []byte, rev string) (RemoteFile, error) {
	r.upload(rev)
	return RemoteFile{Rel: rel, Hash: ContentHash(data), Rev: "r"}, nil
}

// A deletion refused because the other side moved on is a conflict, exactly
// as a refused upload is.
func TestDeleteRefusedByStaleRevisionBecomesAConflict(t *testing.T) {
	dir := t.TempDir()
	v, _ := vault.Open(filepath.Join(dir, "vault"))
	e := &Engine{Vault: v, State: NewStateStore(filepath.Join(dir, "state.json"))}
	there := &stubbornRemote{files: map[string][]byte{"Idea.md": []byte("start\n")}}
	if _, err := e.Run(context.Background(), there, "scope"); err != nil {
		t.Fatalf("first run: %v", err)
	}
	v.RemoveFile("Idea.md")
	there.refuseDelete = true
	result, err := e.Run(context.Background(), there, "scope")
	if err != nil || len(result.Conflicts) != 1 || result.DeletedRemote != 0 {
		t.Fatalf("run = %+v, %v; want one conflict", result, err)
	}
	if _, ok := there.files["Idea.md"]; !ok {
		t.Error("the file was deleted over there despite the refusal")
	}
}

type stubbornRemote struct {
	files        map[string][]byte
	refuseDelete bool
}

func (*stubbornRemote) Name() string { return "Stubborn" }
func (s *stubbornRemote) ListTree(context.Context) ([]RemoteFile, error) {
	out := []RemoteFile{}
	for rel, data := range s.files {
		out = append(out, RemoteFile{Rel: rel, Hash: ContentHash(data), Rev: ContentHash(data)})
	}
	return out, nil
}
func (s *stubbornRemote) DownloadFile(_ context.Context, rel string) ([]byte, error) {
	return s.files[rel], nil
}
func (s *stubbornRemote) DeleteFile(_ context.Context, rel, _ string) error {
	if s.refuseDelete {
		return ErrRevisionConflict
	}
	delete(s.files, rel)
	return nil
}
func (s *stubbornRemote) UploadFile(_ context.Context, rel string, data []byte, _ string) (RemoteFile, error) {
	s.files[rel] = data
	return RemoteFile{Rel: rel, Hash: ContentHash(data), Rev: ContentHash(data)}, nil
}

// A run that found everything in step has nothing to write down.
func TestIdleRunDoesNotRewriteTheState(t *testing.T) {
	f := stdFake()
	svc, _, v := newTestServiceVault(t, f)
	connect(t, svc)
	svc.Update(nil, ptr("/Notes"), ptr("/Notes"))
	writeNote(t, v, "Idea.md", "hello\n")
	runSyncNow(t, svc)

	old := time.Date(2020, 1, 1, 0, 0, 0, 0, time.UTC)
	if err := os.Chtimes(svc.State.Path, old, old); err != nil {
		t.Fatal(err)
	}
	runSyncNow(t, svc)
	info, _ := os.Stat(svc.State.Path)
	if !info.ModTime().Equal(old) {
		t.Error("an idle run rewrote the sync state")
	}
	writeNote(t, v, "Idea.md", "hello again\n")
	runSyncNow(t, svc)
	if info, _ = os.Stat(svc.State.Path); info.ModTime().Equal(old) {
		t.Error("a run that moved something did not record it")
	}
}

// Each kind of sync keeps its own handful of zips, and one that runs all day
// can be told not to take them more often than it needs to.
func TestBackupsKeepTheirOwnKindAndCanBeSpaced(t *testing.T) {
	dir := t.TempDir()
	v, _ := vault.Open(filepath.Join(dir, "vault"))
	v.WriteFile("Idea.md", []byte("hello\n"))
	now := time.Now()
	clock := func() time.Time { return now }

	hourly := &Backups{Dir: dir, Prefix: "thoughtmesh-pre-sync-", Vault: v, Now: clock}
	steady := &Backups{Dir: dir, Prefix: "thoughtmesh-pre-peer-sync-", Vault: v, Now: clock, Every: time.Hour}

	first, err := steady.Write()
	if err != nil || first == "" {
		t.Fatalf("first backup = %q, %v", first, err)
	}
	if again, err := steady.Write(); err != nil || again != "" {
		t.Errorf("a second backup inside the hour = %q, %v; want none", again, err)
	}
	for i := 0; i < keepBackups+3; i++ {
		now = now.Add(time.Second)
		if name, err := hourly.Write(); err != nil || name == "" {
			t.Fatalf("backup %d = %q, %v", i, name, err)
		}
	}
	all, _ := ListBackups(dir)
	mine, theirs := 0, 0
	for _, b := range all {
		if b.Name == first {
			theirs++
		} else {
			mine++
		}
	}
	if mine != keepBackups || theirs != 1 {
		t.Errorf("kept %d of one kind and %d of the other; want %d and 1", mine, theirs, keepBackups)
	}
}

// Only a content hash names a cached version; nothing else can be turned into
// a path.
func TestBlobCacheTakesOnlyHashes(t *testing.T) {
	dir := t.TempDir()
	cache := &BlobCache{Dir: filepath.Join(dir, "blobs")}
	data := []byte("hello\n")
	cache.Put(ContentHash(data), data)
	if got, ok := cache.Get(ContentHash(data)); !ok || string(got) != "hello\n" {
		t.Fatalf("Get = %q, %v", got, ok)
	}
	for _, name := range []string{"", "ab", "../../../etc/passwd", "..%2f..%2fx", "ABCDEF12", "abcd/ef01", `ab\cd12`} {
		cache.Put(name, data)
		if cache.Has(name) {
			t.Errorf("%q was accepted as a hash", name)
		}
	}
	entries, _ := os.ReadDir(dir)
	if len(entries) != 1 {
		t.Errorf("something was written outside the cache: %v", entries)
	}
}
