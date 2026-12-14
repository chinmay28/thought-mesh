package peer

import (
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/chinmay28/thought-mesh/server/internal/cloud"
	"github.com/chinmay28/thought-mesh/server/internal/vault"
)

// The decisions in this package, case by case and with no I/O; the two-server
// story is told in internal/api/peer_test.go.

func TestNormalizeURL(t *testing.T) {
	good := map[string]string{
		"pi.local":                 "http://pi.local:8881",
		"  192.168.1.5  ":          "http://192.168.1.5:8881",
		"192.168.1.5:9000":         "http://192.168.1.5:9000",
		"http://pi.local":          "http://pi.local:8881",
		"http://pi.local:8881/":    "http://pi.local:8881",
		"http://pi.local/sync?x=1": "http://pi.local:8881",
		"https://notes.example":    "https://notes.example",
		"[fd00::1]:8881":           "http://[fd00::1]:8881",
	}
	for in, want := range good {
		if got, err := NormalizeURL(in); err != nil || got != want {
			t.Errorf("NormalizeURL(%q) = %q, %v; want %q", in, got, err, want)
		}
	}
	for _, bad := range []string{"", "   ", "ftp://pi.local", "http://", "http://user:pw@pi.local", "file:///etc/passwd"} {
		if got, err := NormalizeURL(bad); err == nil || !cloud.IsConfigError(err) {
			t.Errorf("NormalizeURL(%q) = %q, %v; want a ConfigError", bad, got, err)
		}
	}
}

// The condition a write carries.
func TestRevHolds(t *testing.T) {
	cases := []struct {
		name, rev, current string
		exists, want       bool
	}{
		{"no condition, file there", "", "h1", true, true},
		{"no condition, no file", "", "", false, true},
		{"must be absent, and is", cloud.RevAbsent, "", false, true},
		{"must be absent, but something was written", cloud.RevAbsent, "h1", true, false},
		{"replaces the version it saw", "h1", "h1", true, true},
		{"the file moved on", "h1", "h2", true, false},
		{"the file it saw is gone", "h1", "", false, false},
	}
	for _, c := range cases {
		if got := revHolds(c.rev, c.current, c.exists); got != c.want {
			t.Errorf("%s: revHolds = %v; want %v", c.name, got, c.want)
		}
	}
}

// A conflict turned round reads from the other server's chair.
func TestFlip(t *testing.T) {
	c := cloud.Conflict{
		Path: "Idea.md", LocalHash: "L", RemoteHash: "R", RemoteRev: "R", BaseHash: "B",
		LocalSize: 1, RemoteSize: 2, LocalMissing: 0, RemoteMissing: 1,
		Mergeable: 0, HasBase: 1, DetectedAt: "t",
	}
	want := cloud.Conflict{
		Path: "Idea.md", LocalHash: "R", RemoteHash: "L", RemoteRev: "", BaseHash: "B",
		LocalSize: 2, RemoteSize: 1, LocalMissing: 1, RemoteMissing: 0,
		Mergeable: 0, HasBase: 1, DetectedAt: "t",
	}
	if got := Flip(c); got != want {
		t.Errorf("Flip = %+v; want %+v", got, want)
	}
	back := Flip(Flip(c))
	back.RemoteRev = c.RemoteRev
	if back != c {
		t.Errorf("Flip twice = %+v; want the original", back)
	}
}

// A decision taken over there, in this side's terms: whose copy wins becomes
// which resolution, and the two versions keep their owners.
func TestDecisionSettlement(t *testing.T) {
	d := Decision{Path: "Idea.md", DeciderHash: "theirs", CallerHash: "mine"}

	d.Winner = WinnerDecider
	if res, local, remote := d.Settlement(); res != cloud.ResolveKeepRemote || local != "mine" || remote != "theirs" {
		t.Errorf("decider wins → %s, %s, %s", res, local, remote)
	}
	d.Winner = WinnerCaller
	if res, local, remote := d.Settlement(); res != cloud.ResolveKeepLocal || local != "mine" || remote != "theirs" {
		t.Errorf("caller wins → %s, %s, %s", res, local, remote)
	}
}

func TestKeptDecisions(t *testing.T) {
	decisions := map[string]Decision{
		"waiting.md": {Path: "waiting.md"},
		"used.md":    {Path: "used.md"},
		"gone.md":    {Path: "gone.md"},
		"retried.md": {Path: "retried.md"},
	}
	reported := map[string]cloud.Conflict{
		"waiting.md": {Path: "waiting.md"}, // still parked, decision not collected yet
		"retried.md": {Path: "retried.md"}, // collected, but the versions had moved: parked again
		"new.md":     {Path: "new.md"},
	}
	got := keptDecisions(decisions, reported, []string{"used.md", "retried.md"})
	want := map[string]Decision{"waiting.md": {Path: "waiting.md"}}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("keptDecisions = %v; want %v", got, want)
	}
}

func TestNeededBlobs(t *testing.T) {
	reported := map[string]cloud.Conflict{
		"text.md":   {Path: "text.md", Mergeable: 1, LocalHash: "aa11", RemoteHash: "bb22", BaseHash: "cc33"},
		"held.md":   {Path: "held.md", Mergeable: 1, LocalHash: "dd44", BaseHash: ""},
		"binary":    {Path: "binary", Mergeable: 0, LocalHash: "ee55", BaseHash: "ff66"},
		"again.md":  {Path: "again.md", Mergeable: 1, LocalHash: "aa11"},
		"deleted":   {Path: "deleted", Mergeable: 0, LocalMissing: 1, RemoteHash: "0000"},
		"nobase.md": {Path: "nobase.md", Mergeable: 1, LocalHash: "9999"},
	}
	has := func(hash string) bool { return hash == "dd44" }
	got := neededBlobs(reported, has)
	// The caller's text and the base, once each; never this side's own version
	// (it is in the vault), nothing for what cannot be merged, nothing held.
	want := []string{"9999", "aa11", "cc33"}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("neededBlobs = %v; want %v", got, want)
	}
}

// A report is something a stranger on the network can send, and its paths are
// used to read files here.
func TestCleanReportDropsPathsAVaultCouldNotHold(t *testing.T) {
	got := cleanReport([]cloud.Conflict{
		{Path: "ok/Idea.md"},
		{Path: "../outside.md"},
		{Path: "/etc/passwd"},
		{Path: ".git/config"},
		{Path: "notes/.hidden/x.md"},
		{Path: `back\slash.md`},
		{Path: ""},
		{Path: "./plain.md"},
	})
	paths := []string{}
	for rel := range got {
		paths = append(paths, rel)
	}
	if len(paths) != 2 || got["ok/Idea.md"].Path != "ok/Idea.md" || got["plain.md"].Path != "plain.md" {
		t.Errorf("cleanReport kept %v", paths)
	}
}

func TestStoreGivesTheServerOneIdentityAndKeepsItOutOfTheWay(t *testing.T) {
	dir := t.TempDir()
	st := NewStore(filepath.Join(dir, "thoughtmesh-peer.json"))
	first, err := st.Settings()
	if err != nil || len(first.InstanceID) != 32 || first.Paired() {
		t.Fatalf("Settings = %+v, %v", first, err)
	}
	second, _ := NewStore(st.Path).Settings()
	if second.InstanceID != first.InstanceID {
		t.Error("the instance id changed between reads")
	}
	info, _ := os.Stat(st.Path)
	if info.Mode().Perm() != 0o600 {
		t.Errorf("settings file mode = %v; want 0600", info.Mode().Perm())
	}

	// An update that changes nothing is not a write.
	old := time.Date(2020, 1, 1, 0, 0, 0, 0, time.UTC)
	os.Chtimes(st.Path, old, old)
	st.Update("now", func(*Settings) {})
	if info, _ = os.Stat(st.Path); !info.ModTime().Equal(old) {
		t.Error("an update that changed nothing rewrote the file")
	}
	st.Update("now", func(s *Settings) { s.PeerURL = "http://pi.local:8881" })
	if got, _ := st.Settings(); !got.Paired() || got.InstanceID != first.InstanceID {
		t.Errorf("after pairing: %+v", got)
	}
}

func TestPathBeside(t *testing.T) {
	got := PathBeside("/srv/tm/thoughtmesh-peer.json", "inbox.json")
	if got != filepath.FromSlash("/srv/tm/thoughtmesh-peer-inbox.json") {
		t.Errorf("PathBeside = %q", got)
	}
}

// --- the called side, on a real vault ----------------------------------------

func newReceiver(t *testing.T) (*Receiver, *vault.Vault, string) {
	t.Helper()
	dir := t.TempDir()
	v, err := vault.Open(filepath.Join(dir, "vault"))
	if err != nil {
		t.Fatal(err)
	}
	settings := filepath.Join(dir, "thoughtmesh-peer.json")
	return &Receiver{
		Vault: v, Inbox: NewInbox(settings),
		Backups: &cloud.Backups{Dir: dir, Prefix: backupPrefix, Vault: v, Every: backupEvery},
		Self:    func() (string, string, error) { return "self-id", "self", nil },
	}, v, dir
}

var somebody = Caller{ID: "caller-1", Name: "laptop"}

// Every path a write names goes through vault.CleanFilePath: nothing outside
// the vault, nothing hidden inside it.
func TestReceiverRefusesPathsOutsideTheVault(t *testing.T) {
	r, v, dir := newReceiver(t)
	outside := filepath.Join(dir, "outside.md")
	os.WriteFile(outside, []byte("not yours\n"), 0o644)

	bad := []string{
		"../outside.md", "notes/../../outside.md", "/etc/passwd", outside,
		".git/config", ".git/hooks/pre-commit", "notes/.obsidian/app.json", ".hidden.md",
		`..\outside.md`, "notes//x.md", "notes/./x.md", "", "   ", "a\x00b.md", "a\nb.md",
		strings.Repeat("a", 5000) + ".md",
	}
	for _, path := range bad {
		if _, err := r.Write(somebody, path, []byte("x"), ""); err == nil {
			t.Errorf("Write(%q) was accepted", path)
		}
		if err := r.Delete(somebody, path, ""); err == nil {
			t.Errorf("Delete(%q) was accepted", path)
		}
		if _, err := r.Read(path); err == nil {
			t.Errorf("Read(%q) was accepted", path)
		}
	}
	if data, _ := os.ReadFile(outside); string(data) != "not yours\n" {
		t.Error("a file outside the vault was touched")
	}
	files, _ := v.Files()
	if len(files) != 0 {
		t.Errorf("something was written: %v", files)
	}
	if entries, _ := os.ReadDir(v.Root); len(entries) != 0 {
		t.Errorf("something hidden was written: %v", entries)
	}
}

// A write says which version it replaces, and is refused — touching nothing —
// when that is no longer the version here.
func TestReceiverWritesAreConditional(t *testing.T) {
	r, v, _ := newReceiver(t)
	read := func() string { data, _ := v.ReadFile("Idea.md"); return string(data) }

	created, err := r.Write(somebody, "Idea.md", []byte("one\n"), cloud.RevAbsent)
	if err != nil || created.Hash != cloud.ContentHash([]byte("one\n")) || created.Rev != created.Hash {
		t.Fatalf("create = %+v, %v", created, err)
	}
	if _, err := r.Write(somebody, "Idea.md", []byte("clobber\n"), cloud.RevAbsent); err != cloud.ErrRevisionConflict {
		t.Errorf("creating over an existing file = %v; want a revision conflict", err)
	}
	second, err := r.Write(somebody, "Idea.md", []byte("two\n"), created.Rev)
	if err != nil {
		t.Fatalf("replacing the version seen: %v", err)
	}
	// Somebody edits the note here, behind the caller's back.
	v.WriteFile("Idea.md", []byte("edited here\n"))
	if _, err := r.Write(somebody, "Idea.md", []byte("three\n"), second.Rev); err != cloud.ErrRevisionConflict {
		t.Errorf("replacing a version that moved on = %v; want a revision conflict", err)
	}
	if err := r.Delete(somebody, "Idea.md", second.Rev); err != cloud.ErrRevisionConflict {
		t.Errorf("deleting a version that moved on = %v; want a revision conflict", err)
	}
	if read() != "edited here\n" {
		t.Errorf("a refused write changed the file: %q", read())
	}
	// With no condition the caller has decided, and it wins.
	if _, err := r.Write(somebody, "Idea.md", []byte("decided\n"), ""); err != nil || read() != "decided\n" {
		t.Errorf("unconditional write: %v, %q", err, read())
	}
	if err := r.Delete(somebody, "Idea.md", cloud.ContentHash([]byte("decided\n"))); err != nil {
		t.Errorf("deleting the version seen: %v", err)
	}
	if err := r.Delete(somebody, "Idea.md", "whatever"); err != nil {
		t.Errorf("deleting what is already gone = %v; want nil", err)
	}
}

// The listing is the vault and nothing else — no history, no editor state —
// with hashes that follow edits made behind the server's back.
func TestReceiverTreeListsTheVaultAndOnlyTheVault(t *testing.T) {
	r, v, _ := newReceiver(t)
	v.WriteFile("Idea.md", []byte("one\n"))
	v.WriteFile("img/shot 1.png", []byte{0, 1, 2})
	os.MkdirAll(filepath.Join(v.Root, ".git"), 0o755)
	os.WriteFile(filepath.Join(v.Root, ".git", "config"), []byte("[core]\n"), 0o644)
	os.MkdirAll(filepath.Join(v.Root, ".obsidian"), 0o755)
	os.WriteFile(filepath.Join(v.Root, ".obsidian", "app.json"), []byte("{}"), 0o644)

	tree, err := r.Tree(somebody)
	if err != nil || tree.Format != Format || tree.InstanceID != "self-id" || tree.Name != "self" {
		t.Fatalf("Tree = %+v, %v", tree, err)
	}
	got := map[string]string{}
	for _, f := range tree.Files {
		got[f.Rel] = f.Hash
		if f.Rev != f.Hash {
			t.Errorf("%s: rev %q is not its hash", f.Rel, f.Rev)
		}
	}
	want := map[string]string{
		"Idea.md":        cloud.ContentHash([]byte("one\n")),
		"img/shot 1.png": cloud.ContentHash([]byte{0, 1, 2}),
	}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("tree = %v; want %v", got, want)
	}

	// Edited by another program: same size, so only the mtime says so.
	os.WriteFile(filepath.Join(v.Root, "Idea.md"), []byte("two\n"), 0o644)
	later := time.Now().Add(2 * time.Second)
	os.Chtimes(filepath.Join(v.Root, "Idea.md"), later, later)
	tree, _ = r.Tree(somebody)
	for _, f := range tree.Files {
		if f.Rel == "Idea.md" && f.Hash != cloud.ContentHash([]byte("two\n")) {
			t.Error("the listing served a stale hash for an edited file")
		}
	}
	if tree.Decisions == nil || tree.Inbox != 0 {
		t.Errorf("decisions = %v, inbox = %d; want [] and 0", tree.Decisions, tree.Inbox)
	}
}

// Without a git history, the first write of a caller's run that replaces
// something is preceded by a zip of the vault — and a new note is not.
func TestReceiverTakesASafetyCopyBeforeReplacingAnything(t *testing.T) {
	r, v, dir := newReceiver(t)
	v.WriteFile("Idea.md", []byte("one\n"))
	zips := func() int { b, _ := cloud.ListBackups(dir); return len(b) }

	r.Tree(somebody)
	r.Write(somebody, "New.md", []byte("new\n"), cloud.RevAbsent)
	if zips() != 0 {
		t.Error("adding a note should not need a backup")
	}
	r.Write(somebody, "Idea.md", []byte("two\n"), "")
	if zips() != 1 {
		t.Fatalf("replacing a note took %d backups; want 1", zips())
	}
	r.Tree(somebody)
	r.Delete(somebody, "New.md", "")
	if zips() != 1 {
		t.Errorf("a second backup inside the hour: %d", zips())
	}
}

// What a caller parks is shown here turned round; what is decided here waits
// for that caller, and is dropped once it says it has used it.
func TestInboxHoldsConflictsAndDecisionsPerCaller(t *testing.T) {
	r, v, _ := newReceiver(t)
	v.WriteFile("Idea.md", []byte("ours\n"))
	theirs, base := []byte("theirs\n"), []byte("start\n")
	reported := cloud.Conflict{
		Path: "Idea.md", Mergeable: 1, HasBase: 1, DetectedAt: "2026-08-23T12:00:00.000+00:00",
		LocalHash: cloud.ContentHash(theirs), LocalSize: int64(len(theirs)),
		RemoteHash: cloud.ContentHash([]byte("ours\n")), RemoteSize: 5,
		BaseHash: cloud.ContentHash(base),
	}

	if _, err := r.Report(Caller{}, Report{Conflicts: []cloud.Conflict{reported}}); err == nil {
		t.Error("a report from nobody was accepted")
	}
	reply, err := r.Report(somebody, Report{Conflicts: []cloud.Conflict{reported}})
	if err != nil || len(reply.Need) != 2 {
		t.Fatalf("Report = %+v, %v; want both versions asked for", reply, err)
	}
	if err := r.PutBlob(cloud.ContentHash(theirs), []byte("not that\n")); err == nil {
		t.Error("content that does not match its hash was accepted")
	}
	if err := r.PutBlob(cloud.ContentHash([]byte("unasked\n")), []byte("unasked\n")); err == nil {
		t.Error("content no conflict refers to was accepted")
	}
	if err := r.PutBlob(cloud.ContentHash(theirs), theirs); err != nil {
		t.Fatalf("PutBlob: %v", err)
	}
	r.PutBlob(cloud.ContentHash(base), base)
	if reply, _ = r.Report(somebody, Report{Conflicts: []cloud.Conflict{reported}}); len(reply.Need) != 0 {
		t.Errorf("asked again for versions already here: %v", reply.Need)
	}

	list, _ := r.Inbox.Conflicts()
	if len(list) != 1 || list[0].PeerID != somebody.ID || list[0].PeerName != "laptop" ||
		list[0].Origin != OriginIncoming || list[0].LocalHash != reported.RemoteHash {
		t.Fatalf("Conflicts = %+v", list)
	}
	detail, caller, err := r.ConflictDetail("", "Idea.md")
	if err != nil || caller != somebody || detail.Local != "ours\n" || detail.Remote != "theirs\n" ||
		detail.Base != "start\n" || detail.HasBase != 1 || detail.MergeConflicts != 1 {
		t.Fatalf("detail = %+v, %v, %v", detail, caller, err)
	}

	// Decided here: the merge is written at once and the decision waits.
	if _, err := r.Resolve(somebody.ID, "Idea.md", cloud.ResolveMerge, "both\n"); err != nil {
		t.Fatalf("Resolve: %v", err)
	}
	if data, _ := v.ReadFile("Idea.md"); string(data) != "both\n" {
		t.Errorf("merged text was not written here: %q", data)
	}
	if list, _ = r.Inbox.Conflicts(); len(list) != 0 {
		t.Errorf("a decided conflict is still being asked about: %+v", list)
	}
	if _, err := r.Resolve(somebody.ID, "Idea.md", cloud.ResolveKeepLocal, ""); err == nil {
		t.Error("a conflict was decided twice")
	}
	tree, _ := r.Tree(somebody)
	want := Decision{Path: "Idea.md", Winner: WinnerDecider,
		DeciderHash: cloud.ContentHash([]byte("both\n")), CallerHash: reported.LocalHash}
	if len(tree.Decisions) != 1 || tree.Inbox != 1 {
		t.Fatalf("tree = %+v", tree)
	}
	got := tree.Decisions[0]
	got.DecidedAt = ""
	if got != want {
		t.Errorf("decision = %+v; want %+v", got, want)
	}
	// Another caller is told nothing of it.
	if other, _ := r.Tree(Caller{ID: "caller-2"}); len(other.Decisions) != 0 || other.Inbox != 0 {
		t.Errorf("another caller saw %+v", other)
	}
	callers, pending, _ := r.Inbox.Callers()
	if pending != 1 || len(callers) != 2 {
		t.Errorf("callers = %+v, pending = %d", callers, pending)
	}

	// The caller used it and has nothing parked: nothing is held any more.
	if _, err := r.Report(somebody, Report{Consumed: []string{"Idea.md"}}); err != nil {
		t.Fatal(err)
	}
	if tree, _ = r.Tree(somebody); len(tree.Decisions) != 0 || tree.Inbox != 0 {
		t.Errorf("after the caller collected: %+v", tree)
	}
	if r.Inbox.Blobs.Has(cloud.ContentHash(theirs)) {
		t.Error("a version nothing refers to was kept")
	}
}

// A conflict whose other text has not arrived can still be settled by keeping
// one side; it just cannot be merged yet.
func TestReceiverDetailWithoutTheCallersText(t *testing.T) {
	r, v, _ := newReceiver(t)
	v.WriteFile("Idea.md", []byte("ours\n"))
	r.Report(somebody, Report{Conflicts: []cloud.Conflict{{
		Path: "Idea.md", Mergeable: 1, LocalHash: cloud.ContentHash([]byte("theirs\n")),
		RemoteHash: cloud.ContentHash([]byte("ours\n")),
	}}})
	detail, _, err := r.ConflictDetail(somebody.ID, "Idea.md")
	if err != nil || detail.Mergeable != 0 || detail.Merged != "" {
		t.Errorf("detail = %+v, %v; want it not mergeable", detail, err)
	}
	if _, _, err := r.ConflictDetail(somebody.ID, "Other.md"); err == nil {
		t.Error("a path nobody reported has no detail")
	}
	if _, err := r.Resolve(somebody.ID, "Idea.md", "coin-toss", ""); err == nil {
		t.Error("an unknown resolution was accepted")
	}
	if _, err := r.Resolve(somebody.ID, "Idea.md", cloud.ResolveKeepRemote, ""); err != nil {
		t.Errorf("Resolve(keep_remote): %v", err)
	}
	tree, _ := r.Tree(somebody)
	if len(tree.Decisions) != 1 || tree.Decisions[0].Winner != WinnerCaller ||
		tree.Decisions[0].DeciderHash != cloud.ContentHash([]byte("ours\n")) {
		t.Errorf("decisions = %+v", tree.Decisions)
	}
}
