package api

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/chinmay28/thought-mesh/server/internal/cloud"
	"github.com/chinmay28/thought-mesh/server/internal/history"
	"github.com/chinmay28/thought-mesh/server/internal/mesh"
	"github.com/chinmay28/thought-mesh/server/internal/peer"
	"github.com/chinmay28/thought-mesh/server/internal/vault"
)

// Two real servers, each with a vault of its own, talking over HTTP — the
// whole of peer sync from pairing to convergence. Everything goes through the
// routes the Sync page and the other server use, so these also pin them.

// node is one Thought Mesh: a vault, its API, and a network cable that can be
// pulled.
type node struct {
	t    *testing.T
	name string
	dir  string
	v    *vault.Vault
	m    *mesh.Mesh
	svc  *peer.Service
	hist *history.Repo
	api  http.Handler
	srv  *httptest.Server
	link *link
}

// link is the wire out of a node: every call it makes to its peer goes through
// here, where it can be cut, or tampered with on the way.
type link struct {
	mu     sync.Mutex
	down   bool
	before func(*http.Request) // runs just before a request is sent
	budget int                 // when > 0, the number of requests left before the wire goes dead
}

func (l *link) RoundTrip(req *http.Request) (*http.Response, error) {
	l.mu.Lock()
	down, before := l.down, l.before
	if l.budget > 0 {
		if l.budget--; l.budget == 0 {
			l.down = true
		}
	}
	l.mu.Unlock()
	if down {
		return nil, &netDown{}
	}
	if before != nil {
		before(req)
	}
	return http.DefaultTransport.RoundTrip(req)
}

func (l *link) set(down bool) {
	l.mu.Lock()
	l.down, l.budget = down, 0
	l.mu.Unlock()
}

type netDown struct{}

func (*netDown) Error() string { return "connection refused" }

func newNode(t *testing.T, name string, withHistory bool) *node {
	t.Helper()
	dir := t.TempDir()
	v, err := vault.Open(filepath.Join(dir, "vault"))
	if err != nil {
		t.Fatal(err)
	}
	n := &node{t: t, name: name, dir: dir, v: v, m: mesh.New(v), link: &link{}}
	if withHistory {
		if _, err := exec.LookPath("git"); err != nil {
			t.Skip("git is not installed; history is off on such a machine by design")
		}
		if n.hist, err = history.Open(v.Root, nil); err != nil {
			t.Fatal(err)
		}
	}
	n.svc = peer.New(filepath.Join(dir, "thoughtmesh-peer.json"), v, n.hist, name)
	n.svc.HTTP = &http.Client{Transport: n.link, Timeout: 10 * time.Second}
	n.api = New(v, n.m, nil, n.hist, n.svc)
	n.srv = httptest.NewServer(n.api)
	t.Cleanup(n.srv.Close)
	return n
}

func (n *node) write(rel, content string) {
	n.t.Helper()
	if _, err := n.v.WriteFile(rel, []byte(content)); err != nil {
		n.t.Fatalf("%s: write %s: %v", n.name, rel, err)
	}
}

func (n *node) read(rel string) string {
	data, err := n.v.ReadFile(rel)
	if err != nil {
		return "<absent>"
	}
	return string(data)
}

// tree is the whole vault as path → content, for comparing two of them.
func (n *node) tree() map[string]string {
	n.t.Helper()
	files, err := n.v.Files()
	if err != nil {
		n.t.Fatal(err)
	}
	out := map[string]string{}
	for _, f := range files {
		out[f.Path] = n.read(f.Path)
	}
	return out
}

// call makes an API request to this node, as the Sync page would.
func (n *node) call(method, path, body string) (int, map[string]any) {
	n.t.Helper()
	rec := do(n.t, n.api, method, path, body)
	out := map[string]any{}
	if rec.Body.Len() > 0 {
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			n.t.Fatalf("%s %s: bad JSON %q", method, path, rec.Body.String())
		}
	}
	return rec.Code, out
}

func (n *node) status() map[string]any {
	n.t.Helper()
	code, body := n.call("GET", "/api/peer/sync", "")
	if code != 200 {
		n.t.Fatalf("%s: status = %d %v", n.name, code, body)
	}
	return body
}

func (n *node) conflicts() []map[string]any {
	out := []map[string]any{}
	for _, c := range n.status()["conflicts"].([]any) {
		out = append(out, c.(map[string]any))
	}
	return out
}

// sync presses "Sync now" and insists that it worked.
func (n *node) sync() map[string]any {
	n.t.Helper()
	code, body := n.call("POST", "/api/peer/sync/run", "")
	if code != 200 {
		n.t.Fatalf("%s: sync = %d %v", n.name, code, body)
	}
	return body
}

func (n *node) pair(other *node) {
	n.t.Helper()
	code, body := n.call("PUT", "/api/peer/sync/peer", `{"address":"`+other.srv.URL+`"}`)
	if code != 200 || body["paired"] != float64(1) {
		n.t.Fatalf("%s: pair = %d %v", n.name, code, body)
	}
}

func (n *node) resolve(path, resolution, content string) {
	n.t.Helper()
	body, _ := json.Marshal(map[string]string{"path": path, "resolution": resolution, "content": content})
	code, out := n.call("POST", "/api/peer/sync/resolve", string(body))
	if code != 200 {
		n.t.Fatalf("%s: resolve %s %s = %d %v", n.name, path, resolution, code, out)
	}
}

// same fails the test unless the two vaults hold exactly the same files.
func same(t *testing.T, a, b *node) {
	t.Helper()
	left, right := a.tree(), b.tree()
	paths := map[string]bool{}
	for p := range left {
		paths[p] = true
	}
	for p := range right {
		paths[p] = true
	}
	ordered := []string{}
	for p := range paths {
		ordered = append(ordered, p)
	}
	sort.Strings(ordered)
	for _, p := range ordered {
		l, lok := left[p]
		r, rok := right[p]
		if !lok || !rok || l != r {
			t.Errorf("%s differs: %s has %q (there: %v), %s has %q (there: %v)",
				p, a.name, l, lok, b.name, r, rok)
		}
	}
}

// pairOf is two nodes in step over one shared note: `a` calls `b`.
func pairOf(t *testing.T) (a, b *node) {
	t.Helper()
	a, b = newNode(t, "laptop", false), newNode(t, "pi", false)
	a.write("Idea.md", "line one\nline two\nline three\n")
	a.pair(b)
	same(t, a, b)
	return a, b
}

// --- pairing ------------------------------------------------------------------

// Pairing is giving one server the other's address. Both end up holding
// everything either had; the one that was called needed nothing set.
func TestPeerPairingMirrorsBothVaults(t *testing.T) {
	a, b := newNode(t, "laptop", false), newNode(t, "pi", false)
	a.write("only-a.md", "from a\n")
	a.write("journal/2026-08-23.md", "today\n")
	a.write("img/Screenshot 2026-08-25 at 14.02.31.png", "\x89PNG\x00\x01")
	a.write("odd/what #1?.txt", "names are not ours to choose\n")
	b.write("only-b.md", "from b\n")
	a.write("shared.md", "identical\n")
	b.write("shared.md", "identical\n")

	if s := a.status(); s["paired"] != float64(0) || s["peer_url"] != "" || s["last_sync_at"] != "" ||
		s["last_result"] != nil || len(s["conflicts"].([]any)) != 0 || len(s["callers"].([]any)) != 0 {
		t.Fatalf("status before pairing = %v", s)
	}
	a.pair(b)
	same(t, a, b)
	if len(a.tree()) != 6 {
		t.Errorf("tree = %v", a.tree())
	}

	s := a.status()
	if s["peer_url"] != b.srv.URL || s["peer_name"] != "pi" || s["last_status"] != "ok" ||
		s["last_error"] != "" || s["last_sync_at"] == "" || s["name"] != "laptop" ||
		s["interval_seconds"] != float64(30) || s["syncing"] != float64(0) ||
		s["pending_decisions"] != float64(0) {
		t.Errorf("caller's status = %v", s)
	}
	result := s["last_result"].(map[string]any)
	if result["uploaded"] != float64(4) || result["downloaded"] != float64(1) || result["unchanged"] != float64(1) {
		t.Errorf("first run = %v", result)
	}
	// The called side shows who calls it, and is not itself paired.
	s = b.status()
	callers := s["callers"].([]any)
	if s["paired"] != float64(0) || len(callers) != 1 {
		t.Fatalf("called side's status = %v", s)
	}
	if c := callers[0].(map[string]any); c["name"] != "laptop" || c["id"] != a.status()["instance_id"] ||
		c["last_seen_at"] == "" || c["conflicts"] != float64(0) {
		t.Errorf("caller as the called side sees it = %v", c)
	}

	// A second run finds nothing to do.
	if again := a.sync()["last_result"].(map[string]any); again["uploaded"] != float64(0) ||
		again["downloaded"] != float64(0) || again["unchanged"] != float64(6) {
		t.Errorf("second run = %v", again)
	}
}

func TestPeerPairingRefusesWhatIsNotAnotherThoughtMesh(t *testing.T) {
	a := newNode(t, "laptop", false)

	code, body := a.call("PUT", "/api/peer/sync/peer", `{"address":"`+a.srv.URL+`"}`)
	if code != 400 || !strings.Contains(body["error"].(string), "itself") {
		t.Errorf("pairing with itself = %d %v", code, body)
	}
	// Asking itself is not being called by another.
	if _, st := a.call("GET", "/api/peer/sync", ""); len(st["callers"].([]any)) != 0 {
		t.Errorf("a refused self-pairing left a caller behind: %v", st["callers"])
	}
	notTM := httptest.NewServer(http.NotFoundHandler())
	defer notTM.Close()
	if code, body = a.call("PUT", "/api/peer/sync/peer", `{"address":"`+notTM.URL+`"}`); code != 502 {
		t.Errorf("pairing with something else = %d %v", code, body)
	}
	if code, body = a.call("PUT", "/api/peer/sync/peer", `{"address":"  "}`); code != 400 {
		t.Errorf("pairing with no address = %d %v", code, body)
	}
	if code, body = a.call("PUT", "/api/peer/sync/peer", `{"address":"ftp://x"}`); code != 400 {
		t.Errorf("pairing with a bad address = %d %v", code, body)
	}
	a.link.set(true)
	if code, body = a.call("PUT", "/api/peer/sync/peer", `{"address":"192.0.2.1"}`); code != 502 {
		t.Errorf("pairing with nobody there = %d %v", code, body)
	}
	if a.status()["paired"] != float64(0) {
		t.Error("a pairing that never reached anyone was kept")
	}
	if code, body = a.call("POST", "/api/peer/sync/run", ""); code != 400 {
		t.Errorf("sync with no peer = %d %v", code, body)
	}
}

// --- one down, the other carrying on ------------------------------------------

// Each works by itself while the other is out of reach, and the first run that
// gets through afterwards carries everything: edits, new notes, deletions,
// whichever side made them.
func TestPeerCatchesUpAfterBeingApart(t *testing.T) {
	a, b := newNode(t, "laptop", false), newNode(t, "pi", false)
	for _, rel := range []string{"keep.md", "a-edits.md", "b-edits.md", "a-deletes.md", "b-deletes.md"} {
		a.write(rel, "start of "+rel+"\n")
	}
	a.pair(b)

	a.link.set(true) // the cable is pulled
	a.write("a-edits.md", "edited on the laptop\n")
	a.write("a-new/note.md", "written on the laptop\n")
	a.v.RemoveFile("a-deletes.md")
	b.write("b-edits.md", "edited on the pi\n")
	b.write("b-new.md", "written on the pi\n")
	b.v.RemoveFile("b-deletes.md")

	code, body := a.call("POST", "/api/peer/sync/run", "")
	if code != 502 || !strings.Contains(body["error"].(string), "could not reach") {
		t.Fatalf("sync while apart = %d %v", code, body)
	}
	s := a.status()
	if s["last_status"] != "error" || s["last_error"] == "" || s["paired"] != float64(1) {
		t.Errorf("status while apart = %v", s)
	}
	// Both are still whole: notes can be read and written on each.
	if code, _ := a.call("GET", "/api/notes/a-edits.md", ""); code != 200 {
		t.Error("the caller stopped serving its notes")
	}
	if code, _ := b.call("POST", "/api/notes", `{"name":"While apart","content":"still works"}`); code != 201 {
		t.Error("the called side stopped taking notes")
	}

	a.link.set(false) // and plugged back in
	result := a.sync()["last_result"].(map[string]any)
	if result["uploaded"] != float64(2) || result["downloaded"] != float64(3) ||
		result["deleted_local"] != float64(1) || result["deleted_remote"] != float64(1) ||
		result["conflicts"] != float64(0) || result["failed"] != float64(0) {
		t.Errorf("catch-up run = %v", result)
	}
	same(t, a, b)
	want := map[string]string{
		"keep.md": "start of keep.md\n", "a-edits.md": "edited on the laptop\n",
		"b-edits.md": "edited on the pi\n", "a-new/note.md": "written on the laptop\n",
		"b-new.md": "written on the pi\n", "While apart.md": "still works",
	}
	for rel, content := range want {
		if a.read(rel) != content {
			t.Errorf("%s = %q; want %q", rel, a.read(rel), content)
		}
	}
	if len(a.tree()) != len(want) {
		t.Errorf("tree = %v", a.tree())
	}
	if s = a.status(); s["last_status"] != "ok" || s["last_error"] != "" {
		t.Errorf("status once back = %v", s)
	}
}

// The other server going away halfway through a run loses nothing: what was
// carried stays carried, and the next run does the rest.
func TestPeerGoingDownMidRun(t *testing.T) {
	a, b := pairOf(t)
	for _, rel := range []string{"one.md", "two.md", "three.md", "four.md"} {
		a.write(rel, rel+"\n")
	}
	b.write("from-b.md", "b\n")
	a.link.mu.Lock()
	a.link.budget = 3 // the listing and two files get through; then the wire is dead
	a.link.mu.Unlock()

	code, body := a.call("POST", "/api/peer/sync/run", "")
	if code != 502 {
		t.Fatalf("interrupted run = %d %v", code, body)
	}
	s := a.status()
	result := s["last_result"].(map[string]any)
	if s["last_status"] != "error" || result["failed"] == float64(0) {
		t.Errorf("status after an interrupted run = %v", s)
	}
	if moved := result["uploaded"].(float64) + result["downloaded"].(float64); moved != 2 {
		t.Errorf("an interrupted run should have carried exactly two files: %v", result)
	}

	a.link.set(false)
	a.sync()
	same(t, a, b)
	if len(a.tree()) != 6 || len(a.conflicts()) != 0 {
		t.Errorf("after the retry: %v, conflicts %v", a.tree(), a.conflicts())
	}
}

// --- renames ------------------------------------------------------------------

// A rename is a deletion and an addition as far as files go, and the wikilinks
// Mesh.Rename rewrote are ordinary edits: all three arrive together.
func TestPeerCarriesARenameAndItsRewrittenLinks(t *testing.T) {
	a, b := newNode(t, "laptop", false), newNode(t, "pi", false)
	a.write("Old Name.md", "the note itself\n")
	a.write("Index.md", "see [[Old Name]] and [[Old Name|that one]]\n")
	a.pair(b)

	if _, _, err := a.m.Rename("Old Name.md", "projects/New Name.md"); err != nil {
		t.Fatal(err)
	}
	a.sync()
	same(t, a, b)
	if b.read("Old Name.md") != "<absent>" || b.read("projects/New Name.md") != "the note itself\n" {
		t.Errorf("the rename did not arrive: %v", b.tree())
	}
	if got := b.read("Index.md"); got != "see [[New Name]] and [[New Name|that one]]\n" {
		t.Errorf("links on the other side = %q", got)
	}
	// And a folder rename made on the called side comes back the same way.
	if _, _, err := b.m.RenameFolder("projects", "work"); err != nil {
		t.Fatal(err)
	}
	a.sync()
	same(t, a, b)
	if a.read("work/New Name.md") != "the note itself\n" || a.read("projects/New Name.md") != "<absent>" {
		t.Errorf("the folder rename did not come back: %v", a.tree())
	}
}

// Renamed on one side and edited on the other while apart: the edit is not
// lost under the old name. It is asked about, as any edit-versus-delete is.
func TestPeerRenameAgainstAnEditIsAConflict(t *testing.T) {
	a, b := pairOf(t)
	a.link.set(true)
	if _, _, err := a.m.Rename("Idea.md", "Thought.md"); err != nil {
		t.Fatal(err)
	}
	b.write("Idea.md", "line one\nline two, edited on the pi\nline three\n")
	a.link.set(false)
	a.sync()

	list := a.conflicts()
	if len(list) != 1 || list[0]["path"] != "Idea.md" || list[0]["local_missing"] != float64(1) ||
		list[0]["mergeable"] != float64(0) {
		t.Fatalf("conflicts = %v", list)
	}
	if b.read("Thought.md") == "<absent>" || b.read("Idea.md") == "<absent>" {
		t.Errorf("the pi should hold the renamed note and its own edit: %v", b.tree())
	}
	// Keeping the pi's edit brings it back under the old name, beside the new.
	a.resolve("Idea.md", "keep_remote", "")
	same(t, a, b)
	if !strings.Contains(a.read("Idea.md"), "edited on the pi") || a.read("Thought.md") == "<absent>" {
		t.Errorf("after keeping the edit: %v", a.tree())
	}
}

// --- conflicts ----------------------------------------------------------------

const (
	baseText   = "line one\nline two\nline three\n"
	laptopText = "line one, by the laptop\nline two\nline three\n"
	piText     = "line one\nline two\nline three, by the pi\n"
	bothText   = "line one, by the laptop\nline two\nline three, by the pi\n"
)

// diverge edits the shared note on both sides while they are apart, and runs
// the sync that finds it.
func diverge(t *testing.T, a, b *node) {
	t.Helper()
	a.link.set(true)
	a.write("Idea.md", laptopText)
	b.write("Idea.md", piText)
	a.link.set(false)
	a.sync()
}

// A note changed on both while apart is overwritten on neither, and is asked
// about on both — each seeing its own version as "mine".
func TestPeerConflictIsShownOnBothSides(t *testing.T) {
	a, b := pairOf(t)
	diverge(t, a, b)
	if a.read("Idea.md") != laptopText || b.read("Idea.md") != piText {
		t.Fatal("a conflicting sync overwrote a version")
	}

	mine := a.conflicts()
	if len(mine) != 1 {
		t.Fatalf("caller's conflicts = %v", mine)
	}
	c := mine[0]
	if c["path"] != "Idea.md" || c["origin"] != "outgoing" || c["peer_name"] != "pi" ||
		c["mergeable"] != float64(1) || c["has_base"] != float64(1) ||
		c["local_hash"] != cloud.ContentHash([]byte(laptopText)) ||
		c["remote_hash"] != cloud.ContentHash([]byte(piText)) {
		t.Errorf("caller's conflict = %v", c)
	}
	theirs := b.conflicts()
	if len(theirs) != 1 {
		t.Fatalf("called side's conflicts = %v", theirs)
	}
	c = theirs[0]
	if c["path"] != "Idea.md" || c["origin"] != "incoming" || c["peer_name"] != "laptop" ||
		c["peer_id"] != a.status()["instance_id"] || c["mergeable"] != float64(1) ||
		c["local_hash"] != cloud.ContentHash([]byte(piText)) ||
		c["remote_hash"] != cloud.ContentHash([]byte(laptopText)) {
		t.Errorf("called side's conflict = %v", c)
	}

	// Each can read both versions and a merge of them, from its own chair.
	code, detail := a.call("GET", "/api/peer/sync/conflicts/Idea.md", "")
	if code != 200 || detail["local"] != laptopText || detail["remote"] != piText ||
		detail["base"] != baseText || detail["merged"] != bothText ||
		detail["merge_conflicts"] != float64(0) || detail["origin"] != "outgoing" {
		t.Errorf("caller's detail = %d %v", code, detail)
	}
	code, detail = b.call("GET", "/api/peer/sync/conflicts/Idea.md?peer_id="+a.status()["instance_id"].(string), "")
	if code != 200 || detail["local"] != piText || detail["remote"] != laptopText ||
		detail["base"] != baseText || detail["merged"] != bothText ||
		detail["has_base"] != float64(1) || detail["origin"] != "incoming" || detail["peer_name"] != "laptop" {
		t.Errorf("called side's detail = %d %v", code, detail)
	}
	if code, _ = a.call("GET", "/api/peer/sync/conflicts/Nothing.md", ""); code != 404 {
		t.Errorf("detail of a path that is not contested = %d", code)
	}

	// It stays parked, run after run, and nothing else is held up by it.
	a.write("Other.md", "unrelated\n")
	a.sync()
	if len(a.conflicts()) != 1 || len(b.conflicts()) != 1 || b.read("Other.md") != "unrelated\n" {
		t.Error("a parked conflict should persist without blocking the rest")
	}
	if a.read("Idea.md") != laptopText || b.read("Idea.md") != piText {
		t.Error("a parked conflict was overwritten by a later run")
	}
}

// The three ways out, from either side. Every one ends with both servers
// holding the same bytes, neither still asking, and nothing left to do.
func TestPeerConflictResolvedThreeWaysFromEitherSide(t *testing.T) {
	for _, side := range []string{"caller", "called"} {
		for _, c := range []struct {
			resolution, content string
			want                map[string]string // by side
		}{
			{"keep_local", "", map[string]string{"caller": laptopText, "called": piText}},
			{"keep_remote", "", map[string]string{"caller": piText, "called": laptopText}},
			{"merge", "merged by hand\n", map[string]string{"caller": "merged by hand\n", "called": "merged by hand\n"}},
		} {
			t.Run(side+"/"+c.resolution, func(t *testing.T) {
				a, b := pairOf(t)
				diverge(t, a, b)

				if side == "caller" {
					a.resolve("Idea.md", c.resolution, c.content)
				} else {
					b.resolve("Idea.md", c.resolution, c.content)
					// Decided where nobody can call out from: it is no longer
					// asked about there, and waits for the caller.
					if s := b.status(); len(b.conflicts()) != 0 || s["pending_decisions"] != float64(1) {
						t.Errorf("called side after deciding = %v", s)
					}
					if len(a.conflicts()) != 1 {
						t.Error("the caller cannot know yet")
					}
					a.sync() // the caller's next call collects it
				}

				same(t, a, b)
				if got := a.read("Idea.md"); got != c.want[side] {
					t.Errorf("both hold %q; want %q", got, c.want[side])
				}
				if len(a.conflicts()) != 0 || len(b.conflicts()) != 0 {
					t.Errorf("still asking: %v / %v", a.conflicts(), b.conflicts())
				}
				// The agreement is recorded: the next runs move nothing and
				// bring nothing back.
				for i := 0; i < 2; i++ {
					result := a.sync()["last_result"].(map[string]any)
					if result["uploaded"] != float64(0) || result["downloaded"] != float64(0) ||
						result["conflicts"] != float64(0) {
						t.Errorf("run %d after resolving = %v", i, result)
					}
				}
				if s := b.status(); s["pending_decisions"] != float64(0) || len(b.conflicts()) != 0 {
					t.Errorf("called side is still holding something: %v", s)
				}
				same(t, a, b)
				// And an ordinary edit afterwards travels as an ordinary edit.
				b.write("Idea.md", "a later thought\n")
				a.sync()
				same(t, a, b)
				if len(a.conflicts()) != 0 {
					t.Error("a resolved conflict came back on the next edit")
				}
			})
		}
	}
}

// Edited on one, deleted on the other: a conflict with nothing to merge, and
// each side can say keep or drop.
func TestPeerEditVersusDelete(t *testing.T) {
	setup := func(t *testing.T) (a, b *node) {
		a, b = pairOf(t)
		a.link.set(true)
		a.v.RemoveFile("Idea.md")
		b.write("Idea.md", piText)
		a.link.set(false)
		a.sync()
		ca, cb := a.conflicts(), b.conflicts()
		if len(ca) != 1 || ca[0]["local_missing"] != float64(1) || ca[0]["mergeable"] != float64(0) ||
			len(cb) != 1 || cb[0]["remote_missing"] != float64(1) || cb[0]["mergeable"] != float64(0) {
			t.Fatalf("conflicts = %v / %v", ca, cb)
		}
		if b.read("Idea.md") != piText {
			t.Fatal("the edit was deleted without asking")
		}
		return a, b
	}
	t.Run("the deletion stands, decided where it was made", func(t *testing.T) {
		a, b := setup(t)
		a.resolve("Idea.md", "keep_local", "")
		if a.read("Idea.md") != "<absent>" || b.read("Idea.md") != "<absent>" {
			t.Error("the note should be gone from both")
		}
	})
	t.Run("the edit stands, decided where the deletion was made", func(t *testing.T) {
		a, b := setup(t)
		a.resolve("Idea.md", "keep_remote", "")
		if a.read("Idea.md") != piText || b.read("Idea.md") != piText {
			t.Error("the note should be back on both")
		}
	})
	t.Run("the edit stands, decided where the edit was made", func(t *testing.T) {
		a, b := setup(t)
		b.resolve("Idea.md", "keep_local", "")
		a.sync()
		if a.read("Idea.md") != piText || b.read("Idea.md") != piText {
			t.Error("the note should be back on both")
		}
	})
	t.Run("the deletion stands, decided where the edit was made", func(t *testing.T) {
		a, b := setup(t)
		b.resolve("Idea.md", "keep_remote", "")
		if b.read("Idea.md") != piText {
			t.Error("nothing should change on the called side until the caller acts")
		}
		a.sync()
		if a.read("Idea.md") != "<absent>" || b.read("Idea.md") != "<absent>" {
			t.Error("the note should be gone from both")
		}
	})
	t.Run("there is nothing to merge", func(t *testing.T) {
		a, b := setup(t)
		if code, _ := a.call("POST", "/api/peer/sync/resolve",
			`{"path":"Idea.md","resolution":"merge","content":"x"}`); code != 400 {
			t.Errorf("merging a deletion on the caller = %d", code)
		}
		if code, _ := b.call("POST", "/api/peer/sync/resolve",
			`{"path":"Idea.md","resolution":"merge","content":"x"}`); code != 400 {
			t.Errorf("merging a deletion on the called side = %d", code)
		}
		if code, _ := a.call("POST", "/api/peer/sync/resolve",
			`{"path":"Idea.md","resolution":"coin-toss"}`); code != 400 {
			t.Errorf("an unknown resolution = %d", code)
		}
		if code, _ := a.call("POST", "/api/peer/sync/resolve", `{"resolution":"keep_local"}`); code != 400 {
			t.Errorf("a resolution with no path = %d", code)
		}
		if code, _ := a.call("POST", "/api/peer/sync/resolve",
			`{"path":"Nothing.md","resolution":"keep_local"}`); code != 404 {
			t.Errorf("resolving what is not contested = %d", code)
		}
	})
}

// A decision can be taken while the other server is switched off — on either
// one — and is carried out when they are next in touch.
func TestPeerConflictDecidedWhileTheOtherIsDown(t *testing.T) {
	t.Run("on the caller", func(t *testing.T) {
		a, b := pairOf(t)
		diverge(t, a, b)
		a.link.set(true)
		a.resolve("Idea.md", "keep_local", "")
		if len(a.conflicts()) != 0 || a.status()["last_status"] != "error" {
			t.Errorf("decided while apart: %v", a.status())
		}
		if b.read("Idea.md") != piText {
			t.Fatal("nothing can have reached the other side yet")
		}
		a.link.set(false)
		a.sync()
		same(t, a, b)
		if a.read("Idea.md") != laptopText || len(b.conflicts()) != 0 {
			t.Errorf("once back: %q, %v", a.read("Idea.md"), b.conflicts())
		}
	})
	t.Run("on the called side", func(t *testing.T) {
		a, b := pairOf(t)
		diverge(t, a, b)
		a.link.set(true) // the caller is away; the called side decides alone
		b.resolve("Idea.md", "merge", bothText)
		if b.read("Idea.md") != bothText {
			t.Error("a merge is written where it was made, at once")
		}
		a.link.set(false)
		a.sync()
		same(t, a, b)
		if a.read("Idea.md") != bothText {
			t.Errorf("once back: %q", a.read("Idea.md"))
		}
	})
}

// A decision is about the two versions the person was looking at. If the one
// that was to be overwritten has been edited again before the decision is
// carried out, that edit is kept and the question is asked again — on both.
func TestPeerDecisionDoesNotOverwriteALaterEdit(t *testing.T) {
	t.Run("decided on the called side, then edited there", func(t *testing.T) {
		a, b := pairOf(t)
		diverge(t, a, b)
		b.resolve("Idea.md", "keep_remote", "") // the laptop's version is to win
		b.write("Idea.md", "the pi kept writing\n")
		a.sync()
		if a.read("Idea.md") != laptopText || b.read("Idea.md") != "the pi kept writing\n" {
			t.Fatalf("an edit nobody looked at was overwritten: %q / %q", a.read("Idea.md"), b.read("Idea.md"))
		}
		if len(a.conflicts()) != 1 || len(b.conflicts()) != 1 || b.status()["pending_decisions"] != float64(0) {
			t.Errorf("the question should be open again on both: %v / %v", a.conflicts(), b.status())
		}
		if got := b.conflicts()[0]["local_hash"]; got != cloud.ContentHash([]byte("the pi kept writing\n")) {
			t.Error("the question asked again should be about the newer version")
		}
	})
	t.Run("decided on the called side, then edited on the caller", func(t *testing.T) {
		a, b := pairOf(t)
		diverge(t, a, b)
		b.resolve("Idea.md", "keep_local", "") // the pi's version is to win
		a.write("Idea.md", "the laptop kept writing\n")
		a.sync()
		if a.read("Idea.md") != "the laptop kept writing\n" || b.read("Idea.md") != piText {
			t.Fatalf("an edit nobody looked at was overwritten: %q / %q", a.read("Idea.md"), b.read("Idea.md"))
		}
		if len(a.conflicts()) != 1 || len(b.conflicts()) != 1 {
			t.Errorf("the question should be open again on both")
		}
	})
	t.Run("decided on the caller while apart, then edited on the other", func(t *testing.T) {
		a, b := pairOf(t)
		diverge(t, a, b)
		a.link.set(true)
		a.resolve("Idea.md", "keep_local", "")
		b.write("Idea.md", "the pi kept writing\n")
		a.link.set(false)
		a.sync()
		if a.read("Idea.md") != laptopText || b.read("Idea.md") != "the pi kept writing\n" {
			t.Fatalf("an edit nobody looked at was overwritten")
		}
		if len(a.conflicts()) != 1 || len(b.conflicts()) != 1 {
			t.Errorf("the question should be open again on both")
		}
	})
}

// A write that lands on the other server between this run's listing and its
// upload is not overwritten: the upload is refused, and it becomes a conflict.
func TestPeerWriteLandingMidRunBecomesAConflict(t *testing.T) {
	a, b := pairOf(t)
	a.write("Idea.md", laptopText)
	a.link.mu.Lock()
	a.link.before = func(req *http.Request) {
		if req.Method == http.MethodPut && strings.HasPrefix(req.URL.Path, peer.FilesPath) {
			b.write("Idea.md", piText) // somebody saves on the pi at just the wrong moment
		}
	}
	a.link.mu.Unlock()

	body := a.sync()
	a.link.mu.Lock()
	a.link.before = nil
	a.link.mu.Unlock()
	if b.read("Idea.md") != piText {
		t.Fatalf("the edit made mid-run was lost: %q", b.read("Idea.md"))
	}
	if result := body["last_result"].(map[string]any); result["conflicts"] != float64(1) ||
		result["uploaded"] != float64(0) || result["failed"] != float64(0) {
		t.Errorf("run = %v", result)
	}
	if len(a.conflicts()) != 1 {
		t.Fatalf("conflicts = %v", a.conflicts())
	}
	// The same for a new note that appears on the other side under the same
	// name before ours gets there, and for a deletion.
	a.write("Fresh.md", "mine\n")
	a.link.mu.Lock()
	a.link.before = func(req *http.Request) {
		if req.Method == http.MethodPut && strings.HasSuffix(req.URL.Path, "/Fresh.md") {
			b.write("Fresh.md", "theirs\n")
		}
	}
	a.link.mu.Unlock()
	a.sync()
	if b.read("Fresh.md") != "theirs\n" || a.read("Fresh.md") != "mine\n" || len(a.conflicts()) != 2 {
		t.Errorf("a note created on both mid-run: %q / %q, %d conflicts",
			a.read("Fresh.md"), b.read("Fresh.md"), len(a.conflicts()))
	}
}

// --- the routes the other server calls ----------------------------------------

func rawRequest(t *testing.T, method, url string, body string) (int, string) {
	t.Helper()
	req, err := http.NewRequest(method, url, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	res, err := http.DefaultTransport.RoundTrip(req) // no redirects followed, no path cleaning
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	data, _ := io.ReadAll(res.Body)
	return res.StatusCode, string(data)
}

// The file routes take writes from the network, so a path is held to exactly
// what cloud sync holds one to: inside the vault, and not hidden.
func TestPeerFileRoutesRefuseEscapingAndHiddenPaths(t *testing.T) {
	b := newNode(t, "pi", false)
	outside := filepath.Join(b.dir, "outside.md")
	os.WriteFile(outside, []byte("not yours\n"), 0o644)
	os.MkdirAll(filepath.Join(b.v.Root, ".git"), 0o755)
	os.WriteFile(filepath.Join(b.v.Root, ".git", "config"), []byte("[core]\n"), 0o644)

	for _, path := range []string{
		"..%2Foutside.md", "%2e%2e/outside.md", "../outside.md", "notes/..%2F..%2Foutside.md",
		"notes/%2e%2e/%2e%2e/outside.md", "%2Fetc%2Fpasswd", "..%5Coutside.md",
		".git/config", "%2Egit/config", ".git%2Fconfig", "notes/.obsidian/app.json", ".hidden.md",
		"a%00b.md", "a%0Ab.md",
	} {
		url := b.srv.URL + peer.FilesPath + path
		for _, method := range []string{"PUT", "GET", "DELETE"} {
			code, body := rawRequest(t, method, url, "planted")
			// 400 is the refusal; 301/307 is the mux cleaning a dotted path
			// before any handler sees it; 404 is a clean path with no file.
			if code == 200 || code == 204 {
				t.Errorf("%s %s = %d %s", method, path, code, body)
			}
		}
	}
	if data, _ := os.ReadFile(outside); string(data) != "not yours\n" {
		t.Error("a file outside the vault was changed")
	}
	if data, _ := os.ReadFile(filepath.Join(b.v.Root, ".git", "config")); string(data) != "[core]\n" {
		t.Error("the vault's git directory was changed")
	}
	if len(b.tree()) != 0 {
		t.Errorf("something was written: %v", b.tree())
	}
	entries, _ := os.ReadDir(b.dir)
	for _, e := range entries {
		if e.Name() != "vault" && e.Name() != "outside.md" && !strings.HasPrefix(e.Name(), "thoughtmesh-peer") {
			t.Errorf("unexpected file beside the vault: %s", e.Name())
		}
	}

	// The wire shapes of the routes themselves.
	code, body := rawRequest(t, "PUT", b.srv.URL+peer.FilesPath+"notes/What%20%231%3F.md?rev=absent", "hello\n")
	var file map[string]any
	json.Unmarshal([]byte(body), &file)
	hash := cloud.ContentHash([]byte("hello\n"))
	if code != 200 || file["rel"] != "notes/What #1?.md" || file["hash"] != hash || file["rev"] != hash ||
		file["size"] != float64(6) {
		t.Fatalf("PUT = %d %s", code, body)
	}
	if code, body = rawRequest(t, "PUT", b.srv.URL+peer.FilesPath+"notes/What%20%231%3F.md?rev=absent", "again\n"); code != 409 ||
		!strings.Contains(body, `"error"`) {
		t.Errorf("PUT over an existing file with rev=absent = %d %s", code, body)
	}
	if code, body = rawRequest(t, "GET", b.srv.URL+peer.FilesPath+"notes/What%20%231%3F.md", ""); code != 200 || body != "hello\n" {
		t.Errorf("GET = %d %q", code, body)
	}
	if code, _ = rawRequest(t, "GET", b.srv.URL+peer.FilesPath+"nope.md", ""); code != 404 {
		t.Errorf("GET of a missing file = %d", code)
	}
	if code, _ = rawRequest(t, "DELETE", b.srv.URL+peer.FilesPath+"notes/What%20%231%3F.md?rev=0000", ""); code != 409 {
		t.Errorf("DELETE with a stale rev = %d", code)
	}
	if code, _ = rawRequest(t, "DELETE", b.srv.URL+peer.FilesPath+"notes/What%20%231%3F.md?rev="+hash, ""); code != 204 {
		t.Errorf("DELETE = %d", code)
	}
	code, body = rawRequest(t, "GET", b.srv.URL+peer.TreePath, "")
	var tree map[string]any
	json.Unmarshal([]byte(body), &tree)
	if code != 200 || tree["format"] != float64(peer.Format) || tree["instance_id"] == "" || tree["name"] != "pi" ||
		len(tree["files"].([]any)) != 0 || len(tree["decisions"].([]any)) != 0 || tree["inbox"] != float64(0) {
		t.Errorf("tree = %d %s", code, body)
	}
	if code, _ = rawRequest(t, "PUT", b.srv.URL+peer.ConflictsPath, `{"conflicts":[]}`); code != 400 {
		t.Errorf("a report from nobody = %d", code)
	}
	if code, _ = rawRequest(t, "PUT", b.srv.URL+peer.BlobsPath+"..%2F..%2Fx", "x"); code == 204 {
		t.Errorf("a blob with a path for a name was accepted")
	}
}

// A server built without peer sync answers 404 on its routes, which the web
// client reads as "this server doesn't do that".
func TestPeerRoutesAbsentWithoutTheService(t *testing.T) {
	h := newServer(t)
	for _, route := range []string{"GET /api/peer/sync", "GET /api/peer/tree", "POST /api/peer/sync/run"} {
		method, path, _ := strings.Cut(route, " ")
		if rec := do(t, h, method, path, ""); rec.Code != 404 {
			t.Errorf("%s = %d; want 404", route, rec.Code)
		}
	}
}

// --- stopping, and where things are kept --------------------------------------

// Stopping leaves both vaults as they are, forgets what the pair agreed on,
// and tells the other side to stop asking about conflicts nobody will collect.
func TestPeerUnpair(t *testing.T) {
	a, b := pairOf(t)
	diverge(t, a, b)
	if len(b.conflicts()) != 1 {
		t.Fatal("expected the called side to be asking")
	}
	code, s := a.call("DELETE", "/api/peer/sync/peer", "")
	if code != 200 || s["paired"] != float64(0) || s["peer_url"] != "" || len(s["conflicts"].([]any)) != 0 ||
		s["last_sync_at"] != "" {
		t.Errorf("after stopping = %d %v", code, s)
	}
	if a.read("Idea.md") != laptopText || b.read("Idea.md") != piText {
		t.Error("stopping changed a note")
	}
	if len(b.conflicts()) != 0 {
		t.Errorf("the called side is still asking: %v", b.conflicts())
	}
	// From here on each keeps its own changes.
	a.write("After.md", "laptop only\n")
	if code, _ = a.call("POST", "/api/peer/sync/run", ""); code != 400 {
		t.Errorf("sync after stopping = %d", code)
	}
	// Pairing again is a first meeting: nothing recorded, so what differs is
	// asked about rather than read as an edit or a deletion.
	a.v.RemoveFile("Idea.md")
	a.pair(b)
	if a.read("Idea.md") != piText || b.read("After.md") != "laptop only\n" || len(a.conflicts()) != 0 {
		t.Errorf("after pairing again: %v, %v", a.tree(), a.conflicts())
	}
}

// A server whose caller has gone for good can drop what it holds for it.
func TestPeerForgetCaller(t *testing.T) {
	a, b := pairOf(t)
	diverge(t, a, b)
	id := a.status()["instance_id"].(string)
	code, s := b.call("DELETE", "/api/peer/sync/callers/"+id, "")
	if code != 200 || len(s["conflicts"].([]any)) != 0 || len(s["callers"].([]any)) != 0 {
		t.Errorf("after forgetting = %d %v", code, s)
	}
}

// Nothing peer sync remembers is in the vault: it is the thing being synced,
// and a record of this server's pairing would arrive on the other one.
func TestPeerKeepsItsStateOutsideTheVault(t *testing.T) {
	a, b := pairOf(t)
	diverge(t, a, b)
	b.resolve("Idea.md", "keep_local", "")
	for _, n := range []*node{a, b} {
		err := filepath.WalkDir(n.v.Root, func(p string, d os.DirEntry, err error) error {
			if err != nil || d.IsDir() {
				return err
			}
			if rel, _ := filepath.Rel(n.v.Root, p); rel != "Idea.md" {
				t.Errorf("%s: %s is in the vault", n.name, rel)
			}
			return nil
		})
		if err != nil {
			t.Fatal(err)
		}
	}
	for _, name := range []string{"thoughtmesh-peer.json", "thoughtmesh-peer-sync-state.json", "thoughtmesh-peer-sync-base"} {
		if _, err := os.Stat(filepath.Join(a.dir, name)); err != nil {
			t.Errorf("caller: %s should be beside the vault: %v", name, err)
		}
	}
	for _, name := range []string{"thoughtmesh-peer.json", "thoughtmesh-peer-inbox.json", "thoughtmesh-peer-inbox-blobs"} {
		if _, err := os.Stat(filepath.Join(b.dir, name)); err != nil {
			t.Errorf("called side: %s should be beside the vault: %v", name, err)
		}
	}
}

// Two servers that each call the other still end up in step, and a conflict
// is asked about once on each, not twice.
func TestPeerPairedBothWays(t *testing.T) {
	a, b := pairOf(t)
	b.pair(a)
	a.link.set(true)
	b.link.set(true)
	a.write("Idea.md", laptopText)
	b.write("Idea.md", piText)
	a.write("from-a.md", "a\n")
	b.write("from-b.md", "b\n")
	a.link.set(false)
	b.link.set(false)
	a.sync()
	b.sync()
	a.sync()
	if len(a.conflicts()) != 1 || len(b.conflicts()) != 1 {
		t.Fatalf("conflicts = %v / %v", a.conflicts(), b.conflicts())
	}
	b.resolve("Idea.md", "merge", bothText)
	a.sync()
	b.sync()
	same(t, a, b)
	if a.read("Idea.md") != bothText || len(a.conflicts()) != 0 || len(b.conflicts()) != 0 {
		t.Errorf("after resolving: %q, %v / %v", a.read("Idea.md"), a.conflicts(), b.conflicts())
	}
}

// --- history ------------------------------------------------------------------

func subjects(t *testing.T, h *history.Repo) []string {
	t.Helper()
	commits, err := h.Log(50)
	if err != nil {
		t.Fatal(err)
	}
	out := []string{}
	for _, c := range commits {
		out = append(out, c.Kind+": "+c.Subject)
	}
	return out
}

func count(lines []string, prefix string) int {
	n := 0
	for _, l := range lines {
		if strings.HasPrefix(l, prefix) {
			n++
		}
	}
	return n
}

// Where the vault has a history, what a run is about to replace is committed
// first — on both sides — and a run that changed nothing leaves no trace.
// The repository itself never crosses.
func TestPeerSyncTakesASafetyCommitAndNeverCarriesGit(t *testing.T) {
	a, b := newNode(t, "laptop", true), newNode(t, "pi", true)
	a.write("Idea.md", baseText)
	a.pair(b)
	for i := 0; i < 3; i++ {
		a.sync() // idle runs
	}
	// (The one entry is the repository's own first commit.)
	if got := subjects(t, a.hist); len(got) != 1 {
		t.Errorf("idle runs, and a run that only sent, should write no history on the caller: %v", got)
	}

	a.write("Idea.md", laptopText) // an edit nobody has committed yet…
	a.sync()                       // …is sent, which replaces the pi's copy
	b.write("Idea.md", piText)     // and an uncommitted edit on the pi…
	a.sync()                       // …comes back, which replaces the laptop's

	onA, onB := subjects(t, a.hist), subjects(t, b.hist)
	if count(onA, "local: Local edits before sync with pi") != 1 || count(onA, "sync: Sync with pi") != 1 {
		t.Errorf("caller's history = %v", onA)
	}
	if count(onB, "local: Local edits before sync with laptop") != 1 {
		t.Errorf("called side's history = %v", onB)
	}
	// The safety commit holds the version that was replaced.
	commits, _ := a.hist.Log(50)
	for _, c := range commits {
		if strings.HasPrefix(c.Subject, "Local edits before sync") {
			if old, err := a.hist.Show(c.Ref, "Idea.md"); err != nil || string(old) != laptopText {
				t.Errorf("the safety commit holds %q, %v", old, err)
			}
		}
	}

	// Neither side's .git is listed, readable or writable from the other.
	code, body := rawRequest(t, "GET", b.srv.URL+peer.TreePath, "")
	if code != 200 || strings.Contains(body, ".git") {
		t.Errorf("the listing mentions git: %s", body)
	}
	if code, _ = rawRequest(t, "GET", b.srv.URL+peer.FilesPath+".git/HEAD", ""); code != 400 {
		t.Errorf("reading .git/HEAD = %d", code)
	}
	same(t, a, b)

	// Resolving by merge is recorded where it was done.
	a.link.set(true)
	a.write("Idea.md", "the laptop's\n")
	b.write("Idea.md", "the pi's\n")
	a.link.set(false)
	a.sync()
	a.resolve("Idea.md", "merge", bothText)
	same(t, a, b)
	if got := subjects(t, a.hist); count(got, "conflict: Resolve Idea.md — merged both versions") != 1 {
		t.Errorf("history after a merge = %v", got)
	}
}

// Without git, a run that is about to replace something zips the vault first,
// beside the settings — outside the vault, so the zip is never itself synced.
func TestPeerSyncZipsWhereThereIsNoHistory(t *testing.T) {
	a, b := pairOf(t)
	zips := func(n *node) []cloud.Backup { list, _ := cloud.ListBackups(n.dir); return list }
	if len(zips(a))+len(zips(b)) != 0 {
		t.Fatal("no backup is needed for a first meeting that replaces nothing")
	}
	b.write("Idea.md", piText)
	a.sync()
	if got := zips(a); len(got) != 1 || !strings.HasPrefix(got[0].Name, "thoughtmesh-pre-peer-sync-") {
		t.Errorf("caller's backups = %v", got)
	}
	a.write("Idea.md", laptopText)
	a.sync()
	if got := zips(b); len(got) != 1 {
		t.Errorf("called side's backups = %v", got)
	}
	same(t, a, b)
	for _, f := range []string{"thoughtmesh-pre-peer-sync"} {
		for rel := range a.tree() {
			if strings.Contains(rel, f) {
				t.Errorf("a backup was synced: %s", rel)
			}
		}
	}
}

// A rollback rewrites the vault wholesale; what the pair had agreed on is
// forgotten with it, so the next run compares afresh instead of pushing the
// rollback's absences as deletions.
func TestPeerStateIsForgottenAfterARollback(t *testing.T) {
	a, b := newNode(t, "laptop", true), newNode(t, "pi", true)
	a.write("Idea.md", baseText)
	a.pair(b)
	a.hist.CommitAlways("before", "", history.KindCheckpoint)
	commits, _ := a.hist.Log(1)
	a.write("Later.md", "written after the checkpoint\n")
	a.sync()
	a.hist.Commit("later", "", history.KindCheckpoint)

	code, body := a.call("POST", "/api/history/rollback", `{"ref":"`+commits[0].Ref+`"}`)
	if code != 200 {
		t.Fatalf("rollback = %d %v", code, body)
	}
	if a.read("Later.md") != "<absent>" {
		t.Fatal("the rollback did not happen")
	}
	a.sync()
	if b.read("Later.md") == "<absent>" {
		t.Error("a rollback on one server deleted a note from the other")
	}
}
