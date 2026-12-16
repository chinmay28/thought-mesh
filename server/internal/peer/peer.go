// Package peer keeps two Thought Mesh servers holding the same vault.
//
// Each server is whole by itself: it has its own folder of notes and goes on
// working when the other is switched off. One of the two is given the other's
// address (Service.Pair); from then on it calls every Interval, and each call
// is an ordinary two-way sync of its vault against the other's — the same
// comparison against the last-agreed state that keeps a vault and a Dropbox
// folder in step (cloud.Engine), with the other server standing where the
// Dropbox folder does. A server that was off simply finds more to do at the
// first call that gets through.
//
// So there are two roles, and a server can play both at once:
//
//   - the caller (Service) holds the address, the sync state and the engine. It
//     lists the other side's files, sends what changed here, fetches what
//     changed there, and parks what changed on both.
//   - the called (Receiver) answers: a listing of its vault with a content hash
//     per file, and reads, writes and deletes of single files, each write
//     conditional on the version the caller last saw. It needs nothing set.
//
// A conflict is the caller's to detect, but it is asked about on both. After
// each run the caller tells the other side what is parked (and, for text, hands
// over its version so the two can be read side by side there); a decision
// taken on the called side waits in its inbox until the caller next asks, and
// is then carried out through the same comparison as any other change. Only
// the caller ever opens a connection — the called side may be somewhere the
// caller's address means nothing.
//
// There is no authentication, as with the rest of the API: the servers are on
// a network that is trusted. What the called side does insist on is that a
// path stays inside the vault and out of anything hidden (vault.CleanFilePath),
// since these routes take file writes from the network.
//
// Everything this package remembers — who the peer is, the sync state, the
// inbox — lives in files beside the cloud-sync settings, outside the vault.
package peer

import (
	"errors"
	"net"
	"net/url"
	"strings"
	"time"

	"github.com/chinmay28/thought-mesh/server/internal/cloud"
)

// Format is the version of what the two servers say to each other. Two that
// disagree about it do not sync until they run the same Thought Mesh.
const Format = 1

// The routes the called side answers. They are a contract between two servers
// that may not be the same build, so they change only with Format.
const (
	TreePath      = "/api/peer/tree"
	FilesPath     = "/api/peer/files/"
	ConflictsPath = "/api/peer/conflicts"
	BlobsPath     = "/api/peer/blobs/"
)

// The headers a caller names itself with.
const (
	HeaderInstance = "X-Thoughtmesh-Instance"
	HeaderName     = "X-Thoughtmesh-Name"
)

// DefaultInterval is how often a paired server calls the other.
const DefaultInterval = 30 * time.Second

// DefaultPort is assumed for an address that names none.
const DefaultPort = "8881"

// MaxFileBytes is the largest file the called side accepts in one write.
const MaxFileBytes = 256 << 20

// ErrSelf means a server was pointed at itself.
var ErrSelf = errors.New("that address is this Thought Mesh itself")

// ErrFormat means the two servers run versions that cannot sync.
var ErrFormat = errors.New("the two Thought Meshes are different versions and cannot sync; update both")

// ErrNoPeer is returned by Sync where no server has been paired.
var ErrNoPeer = &cloud.ConfigError{Message: "This Thought Mesh is not set to sync with another."}

// Caller is how the calling side names itself in a request.
type Caller struct {
	ID   string
	Name string
}

// Tree is the called side's answer to "what do you hold?".
type Tree struct {
	Format     int    `json:"format"`
	InstanceID string `json:"instance_id"`
	Name       string `json:"name"`
	// Files is the whole vault: path, content hash, size. Rev is the hash
	// again — the version a conditional write names is its content.
	Files []cloud.RemoteFile `json:"files"`
	// Decisions are conflicts settled on the called side that this caller has
	// not yet carried out.
	Decisions []Decision `json:"decisions"`
	// Inbox is how many of this caller's conflicts the called side is
	// showing, so a caller that has none knows to say so.
	Inbox int `json:"inbox"`
}

// Winners of a decision, from the point of view of the server it was taken on.
const (
	// WinnerDecider — the copy on the server where the decision was taken.
	WinnerDecider = "decider"
	// WinnerCaller — the copy on the server that calls.
	WinnerCaller = "caller"
)

// Decision is a conflict settled on the called side, waiting for the caller.
//
// It names the two versions the person was looking at, by hash ("" where that
// side had deleted the file), because that is what they decided about: a
// version that has moved on since is a different question.
type Decision struct {
	Path        string `json:"path"`
	Winner      string `json:"winner"`
	DeciderHash string `json:"decider_hash"`
	CallerHash  string `json:"caller_hash"`
	DecidedAt   string `json:"decided_at"`
}

// Report is what the caller tells the called side after a run: every conflict
// it is holding, described from the caller's side (its "local" is the caller).
type Report struct {
	Conflicts []cloud.Conflict `json:"conflicts"`
	// Consumed are the paths whose decisions the caller has just used, so the
	// called side stops holding them — whether the decision settled the
	// conflict or found that the versions had moved on.
	Consumed []string `json:"consumed"`
}

// ReportReply asks for the versions the called side needs in order to show
// those conflicts: content hashes it has no copy of.
type ReportReply struct {
	Need []string `json:"need"`
}

// NormalizeURL turns what a person types for another Thought Mesh — a name,
// an address, with or without a port or a scheme — into the base URL to call.
func NormalizeURL(address string) (string, error) {
	address = strings.TrimSpace(address)
	if address == "" {
		return "", &cloud.ConfigError{Message: "The other Thought Mesh's address is needed."}
	}
	if !strings.Contains(address, "://") {
		address = "http://" + address
	}
	u, err := url.Parse(address)
	if err != nil || u.Hostname() == "" || (u.Scheme != "http" && u.Scheme != "https") ||
		u.User != nil || strings.ContainsAny(u.Host, " \t") {
		return "", &cloud.ConfigError{
			Message: "That is not an address Thought Mesh can call: try pi.local or 192.168.1.5:8881."}
	}
	host := u.Host
	if u.Port() == "" && u.Scheme == "http" {
		host = net.JoinHostPort(u.Hostname(), DefaultPort)
	}
	return u.Scheme + "://" + host, nil
}
