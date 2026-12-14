package cloud

import (
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"github.com/chinmay28/thought-mesh/server/internal/vault"
)

// Local pre-sync backups: a zip of the vault as it stood, taken before a sync
// overwrites or deletes anything in it, on a machine with no git history to do
// that job better. They are the undo button for a sync there.

// backupSuffix marks the local safety copies this package writes.
const backupSuffix = ".vault.zip"

// cloudBackupPrefix names the backups a Dropbox sync writes.
const cloudBackupPrefix = "thoughtmesh-pre-sync-"

// keepBackups is how many pre-sync backups are retained per kind of sync.
// Enough to walk back through a bad afternoon, few enough that a vault isn't
// stored a hundred times over on the server's disk.
const keepBackups = 5

// Backup is one local pre-sync copy of the vault.
type Backup struct {
	Name       string `json:"name"`
	Size       int64  `json:"size"`
	ModifiedMs int64  `json:"modified_ms"`
}

// Backups writes one kind of sync's pre-sync zips into Dir, which must be
// outside the vault: a backup inside it would be swept into the next sync and
// upload the vault into itself.
type Backups struct {
	Dir string
	// Prefix names this kind's files and keeps its retention separate, so a
	// sync that runs every half minute cannot push out the copies an hourly
	// one took.
	Prefix string
	Vault  interface {
		Zip() ([]byte, error)
		RestoreZip(data []byte) (int, error)
	}
	Now func() time.Time
	// Every, when set, is the least time between two backups: a call sooner
	// than that after the last one writes nothing. Zero writes every time.
	//
	// It exists for a sync that runs continuously. Zipping the whole vault
	// each time a note arrives would cost more than the notes do, and the copy
	// from earlier in the hour still holds everything this machine had before
	// the other side's changes started arriving.
	Every time.Duration
}

func (b *Backups) now() time.Time {
	if b.Now != nil {
		return b.Now()
	}
	return time.Now()
}

// Write zips the vault as it stands and returns the file's name — or "" when
// the last one is recent enough (see Every).
func (b *Backups) Write() (string, error) {
	if b.Every > 0 {
		if mine := b.mine(); len(mine) > 0 &&
			b.now().Sub(time.UnixMilli(mine[0].ModifiedMs)) < b.Every {
			return "", nil
		}
	}
	return b.write()
}

func (b *Backups) write() (string, error) {
	data, err := b.Vault.Zip()
	if err != nil {
		return "", err
	}
	if err := os.MkdirAll(b.Dir, 0o755); err != nil {
		return "", err
	}
	name := b.Prefix + b.now().Format("2006-01-02-150405") + backupSuffix
	if err := os.WriteFile(filepath.Join(b.Dir, name), data, 0o600); err != nil {
		return "", err
	}
	for i, old := range b.mine() {
		if i >= keepBackups {
			os.Remove(filepath.Join(b.Dir, old.Name))
		}
	}
	return name, nil
}

// mine lists this kind's backups, newest first.
func (b *Backups) mine() []Backup {
	all, err := ListBackups(b.Dir)
	if err != nil {
		return nil
	}
	out := all[:0]
	for _, bk := range all {
		if strings.HasPrefix(bk.Name, b.Prefix) {
			out = append(out, bk)
		}
	}
	return out
}

// Restore replaces the vault's contents with the named backup, of any kind. A
// backup of what is about to be replaced is taken first, so restoring the wrong
// one is itself undoable.
func (b *Backups) Restore(name string) (int, error) {
	if strings.ContainsAny(name, `/\`) || !strings.HasSuffix(name, backupSuffix) {
		return 0, &vault.ValidationError{Msg: "that is not a pre-sync backup"}
	}
	data, err := os.ReadFile(filepath.Join(b.Dir, name))
	if err != nil {
		return 0, &vault.NotFoundError{Path: name}
	}
	if _, err := b.write(); err != nil {
		return 0, fmt.Errorf("pre-restore backup: %w", err)
	}
	return b.Vault.RestoreZip(data)
}

// ListBackups lists the pre-sync backups in dir, newest first.
func ListBackups(dir string) ([]Backup, error) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		if os.IsNotExist(err) {
			return []Backup{}, nil
		}
		return nil, err
	}
	out := []Backup{}
	for _, e := range entries {
		if e.IsDir() || !strings.HasSuffix(e.Name(), backupSuffix) {
			continue
		}
		info, err := e.Info()
		if err != nil {
			continue
		}
		out = append(out, Backup{
			Name: e.Name(), Size: info.Size(), ModifiedMs: info.ModTime().UnixMilli(),
		})
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].ModifiedMs != out[j].ModifiedMs {
			return out[i].ModifiedMs > out[j].ModifiedMs
		}
		return out[i].Name > out[j].Name
	})
	return out, nil
}
