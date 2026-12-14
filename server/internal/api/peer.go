package api

import (
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"strings"

	"github.com/chinmay28/thought-mesh/server/internal/cloud"
	"github.com/chinmay28/thought-mesh/server/internal/peer"
	"github.com/chinmay28/thought-mesh/server/internal/vault"
)

// Syncing with another Thought Mesh. Two groups of routes:
//
//   - /api/peer/sync… is for the Sync page: pair, status, sync now, the
//     conflicts and their resolution. Same conventions as the rest of the API.
//   - /api/peer/tree, /files, /conflicts and /blobs are what the *other
//     server* calls (peer.Client). They are a contract between two servers
//     that may be different builds, versioned by peer.Format.
//
// Neither group is authenticated, like every other route: the server is meant
// for a trusted network, and anyone who can reach it can already write notes
// through /api/notes. What the file routes add is reach beyond `.md` — the
// whole folder, as cloud sync mirrors it — and so they hold the same line
// cloud sync does: vault.CleanFilePath on every path, nothing hidden, nothing
// outside the root.

func (s *server) registerPeer(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/peer/sync", s.peerStatus)
	mux.HandleFunc("PUT /api/peer/sync/peer", s.peerPair)
	mux.HandleFunc("DELETE /api/peer/sync/peer", s.peerUnpair)
	mux.HandleFunc("POST /api/peer/sync/run", s.peerRun)
	mux.HandleFunc("GET /api/peer/sync/conflicts/{path...}", s.peerConflictDetail)
	mux.HandleFunc("POST /api/peer/sync/resolve", s.peerResolve)
	mux.HandleFunc("DELETE /api/peer/sync/callers/{id}", s.peerForgetCaller)

	mux.HandleFunc("GET "+peer.TreePath, s.peerTree)
	mux.HandleFunc("GET "+peer.FilesPath+"{path...}", s.peerFileGet)
	mux.HandleFunc("PUT "+peer.FilesPath+"{path...}", s.peerFilePut)
	mux.HandleFunc("DELETE "+peer.FilesPath+"{path...}", s.peerFileDelete)
	mux.HandleFunc("PUT "+peer.ConflictsPath, s.peerReport)
	mux.HandleFunc("PUT "+peer.BlobsPath+"{hash}", s.peerBlobPut)
}

// --- for the Sync page --------------------------------------------------------

func (s *server) writePeerStatus(w http.ResponseWriter) {
	status, err := s.peer.Status()
	if err != nil {
		handleErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, status)
}

func (s *server) peerStatus(w http.ResponseWriter, _ *http.Request) { s.writePeerStatus(w) }

// peerPair points this server at another, by address. It answers once the
// other has been reached and a first sync attempted; an address nothing
// answers at is a 502 and no pairing.
func (s *server) peerPair(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Address string `json:"address"`
	}
	if err := decodeBody(r, &body); err != nil {
		handleErr(w, err)
		return
	}
	if err := s.peer.Pair(r.Context(), body.Address); err != nil {
		handleErr(w, err)
		return
	}
	s.writePeerStatus(w)
}

// peerUnpair stops calling the other server. Both keep everything they hold.
func (s *server) peerUnpair(w http.ResponseWriter, r *http.Request) {
	if err := s.peer.Unpair(r.Context()); err != nil {
		handleErr(w, err)
		return
	}
	s.writePeerStatus(w)
}

// peerRun syncs now instead of at the next interval. A failure is recorded in
// the status *and* returned, so the button reports it.
func (s *server) peerRun(w http.ResponseWriter, r *http.Request) {
	if _, err := s.peer.Sync(r.Context()); err != nil {
		handleErr(w, err)
		return
	}
	s.writePeerStatus(w)
}

// peerConflictDetail returns both versions of one contested path and a merge
// of them. `?peer_id=` says whose conflict; absent finds it wherever it is.
func (s *server) peerConflictDetail(w http.ResponseWriter, r *http.Request) {
	detail, err := s.peer.ConflictDetail(r.Context(), r.URL.Query().Get("peer_id"), r.PathValue("path"))
	if err != nil {
		handleErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, detail)
}

// peerResolve takes the user's decision about one conflict: keep this
// server's version, take the other's, or a merged text for both.
func (s *server) peerResolve(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Path       string `json:"path"`
		PeerID     string `json:"peer_id"`
		Resolution string `json:"resolution"`
		Content    string `json:"content"`
	}
	if err := decodeBody(r, &body); err != nil {
		handleErr(w, err)
		return
	}
	if strings.TrimSpace(body.Path) == "" {
		writeErr(w, http.StatusBadRequest, "Which conflict? A path is required.")
		return
	}
	if err := s.peer.Resolve(r.Context(), body.PeerID, body.Path, body.Resolution, body.Content); err != nil {
		handleErr(w, err)
		return
	}
	s.writePeerStatus(w)
}

// peerForgetCaller drops what is held for a server that used to call this one.
func (s *server) peerForgetCaller(w http.ResponseWriter, r *http.Request) {
	if err := s.peer.ForgetCaller(r.PathValue("id")); err != nil {
		handleErr(w, err)
		return
	}
	s.writePeerStatus(w)
}

// --- for the other server -----------------------------------------------------

// peerCaller reads who is calling from the request's headers. Both are
// optional and neither is trusted for anything but keeping one caller's
// conflicts apart from another's and having a name to show.
func peerCaller(r *http.Request) peer.Caller {
	id := r.Header.Get(peer.HeaderInstance)
	if len(id) > 64 {
		id = ""
	}
	for _, c := range id {
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '-') {
			id = ""
			break
		}
	}
	name, err := url.QueryUnescape(r.Header.Get(peer.HeaderName))
	if err != nil {
		name = ""
	}
	name = strings.Map(func(c rune) rune {
		if c < 0x20 || c == 0x7f {
			return -1
		}
		return c
	}, strings.TrimSpace(name))
	if runes := []rune(name); len(runes) > 80 {
		name = string(runes[:80])
	}
	return peer.Caller{ID: id, Name: name}
}

func (s *server) peerTree(w http.ResponseWriter, r *http.Request) {
	tree, err := s.peer.Receiver.Tree(peerCaller(r))
	if err != nil {
		handleErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, tree)
}

func (s *server) peerFileGet(w http.ResponseWriter, r *http.Request) {
	data, err := s.peer.Receiver.Read(r.PathValue("path"))
	if err != nil {
		handleErr(w, err)
		return
	}
	// Whatever the file is, it is handed over as bytes and never as a page:
	// this is the app's own origin, and a note's attachment is not ours to
	// vouch for.
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Content-Disposition", "attachment")
	w.WriteHeader(http.StatusOK)
	w.Write(data)
}

// peerFilePut writes one file, if `?rev=` still describes what is here: a
// content hash from a listing, "absent" for a file that should not exist yet,
// or empty to overwrite. A condition that no longer holds is a 409 and nothing
// is written — the caller turns that into a conflict, not a lost edit.
func (s *server) peerFilePut(w http.ResponseWriter, r *http.Request) {
	data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, peer.MaxFileBytes))
	if err != nil {
		handleErr(w, &vault.ValidationError{Msg: "that file could not be read, or is too large to sync"})
		return
	}
	file, err := s.peer.Receiver.Write(peerCaller(r), r.PathValue("path"), data, r.URL.Query().Get("rev"))
	if err != nil {
		handleErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, file)
}

func (s *server) peerFileDelete(w http.ResponseWriter, r *http.Request) {
	if err := s.peer.Receiver.Delete(peerCaller(r), r.PathValue("path"), r.URL.Query().Get("rev")); err != nil {
		handleErr(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// peerReport takes the calling server's account of what it has parked, and
// answers with the versions wanted in order to show it here too.
func (s *server) peerReport(w http.ResponseWriter, r *http.Request) {
	// Not decodeBody: a newer Thought Mesh may send fields this one has not
	// heard of, and the format number is what says whether that matters.
	var report peer.Report
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 16<<20)).Decode(&report); err != nil {
		handleErr(w, &vault.ValidationError{Msg: "invalid JSON body: " + err.Error()})
		return
	}
	reply, err := s.peer.Receiver.Report(peerCaller(r), report)
	if err != nil {
		handleErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, reply)
}

func (s *server) peerBlobPut(w http.ResponseWriter, r *http.Request) {
	data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, cloud.MaxMergeBytes))
	if err != nil {
		handleErr(w, &vault.ValidationError{Msg: "that content could not be read, or is too large"})
		return
	}
	if err := s.peer.Receiver.PutBlob(r.PathValue("hash"), data); err != nil {
		handleErr(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
