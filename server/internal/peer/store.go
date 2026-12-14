package peer

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"sync"

	"github.com/chinmay28/thought-mesh/server/internal/cloud"
)

// Settings is what a server remembers about syncing with another: who it is
// itself, whom it calls, and how the last call went.
type Settings struct {
	// InstanceID is this server's own name for itself — random, made once.
	// It is how a server recognizes its own address, and how the called side
	// keeps one caller's conflicts apart from another's.
	InstanceID string `json:"instance_id"`
	// PeerURL is the server this one calls; "" where it calls nobody, which is
	// also how the called side of a pair looks.
	PeerURL string `json:"peer_url"`
	// PeerID and PeerName are what that server last said it was.
	PeerID   string `json:"peer_id"`
	PeerName string `json:"peer_name"`

	LastSyncAt string            `json:"last_sync_at"`
	LastStatus string            `json:"last_status"`
	LastError  string            `json:"last_error"`
	LastResult *cloud.RunSummary `json:"last_result"`
	UpdatedAt  string            `json:"updated_at"`
}

// Paired reports whether this server calls another.
func (s *Settings) Paired() bool { return s != nil && s.PeerURL != "" }

// Store persists Settings in a JSON file of its own — beside the cloud-sync
// settings, and for the same reason outside the vault: the vault is what gets
// synced, and a record of *this* server's pairing would arrive on the other
// one describing a peer it does not have.
type Store struct {
	Path string
	mu   sync.Mutex
}

// NewStore returns the store at path.
func NewStore(path string) *Store { return &Store{Path: path} }

// PathBeside derives one of this package's files from the settings file's
// path: "thoughtmesh-peer.json" → "thoughtmesh-peer-<suffix>".
func PathBeside(settingsPath, suffix string) string {
	stem := strings.TrimSuffix(filepath.Base(settingsPath), filepath.Ext(settingsPath))
	return filepath.Join(filepath.Dir(settingsPath), stem+"-"+suffix)
}

func (st *Store) load() (*Settings, error) {
	var s Settings
	data, err := os.ReadFile(st.Path)
	switch {
	case os.IsNotExist(err):
	case err != nil:
		return nil, err
	default:
		// A file that cannot be read back as settings is treated as none: the
		// worst that follows is pairing again.
		if json.Unmarshal(data, &s) != nil {
			s = Settings{}
		}
	}
	return &s, nil
}

func (st *Store) save(s *Settings, nowISO string) error {
	s.UpdatedAt = nowISO
	return writeJSON(st.Path, s)
}

// Settings reads the current settings, giving the server an identity the
// first time anyone asks.
func (st *Store) Settings() (*Settings, error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	s, err := st.load()
	if err != nil {
		return nil, err
	}
	if s.InstanceID == "" {
		id, err := newInstanceID()
		if err != nil {
			return nil, err
		}
		s.InstanceID = id
		if err := st.save(s, ""); err != nil {
			return nil, err
		}
	}
	return s, nil
}

// Update applies fn under the store's lock and writes the result — unless fn
// changed nothing, so a call every half minute that found nothing new does not
// rewrite the file.
func (st *Store) Update(nowISO string, fn func(*Settings)) (*Settings, error) {
	st.mu.Lock()
	defer st.mu.Unlock()
	s, err := st.load()
	if err != nil {
		return nil, err
	}
	before, _ := json.Marshal(s)
	if s.InstanceID == "" {
		if s.InstanceID, err = newInstanceID(); err != nil {
			return nil, err
		}
	}
	fn(s)
	if after, _ := json.Marshal(s); string(after) == string(before) {
		return s, nil
	}
	if err := st.save(s, nowISO); err != nil {
		return nil, err
	}
	return s, nil
}

func newInstanceID() (string, error) {
	raw := make([]byte, 16)
	if _, err := rand.Read(raw); err != nil {
		return "", err
	}
	return hex.EncodeToString(raw), nil
}

// writeJSON writes v to path atomically, readable only by this user.
func writeJSON(path string, v any) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	data, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		return err
	}
	tmp := path + ".tmp~"
	if err := os.WriteFile(tmp, append(data, '\n'), 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, path); err != nil {
		os.Remove(tmp)
		return err
	}
	return nil
}
