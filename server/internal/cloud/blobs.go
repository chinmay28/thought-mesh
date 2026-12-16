package cloud

import (
	"os"
	"path/filepath"
)

// MaxMergeBytes is the largest version of a file a merge is offered for, and
// so the largest worth keeping a copy of to merge against.
const MaxMergeBytes = 1 << 20 // 1 MiB

// BlobCache keeps versions of files by their content hash, in a directory
// outside the vault. It is a cache in the strict sense: an entry can be
// evicted or lost and whatever used it still works, only with less to offer —
// a merge without a base, say.
type BlobCache struct {
	Dir string
}

// path is where the blob with this content hash lives. Only lowercase hex is a
// name here, so nothing that arrives as a "hash" can point anywhere else, and
// the two-character shard keeps the directory listable on a large vault.
func (c *BlobCache) path(hash string) string {
	if len(hash) < 4 || len(hash) > 128 {
		return ""
	}
	for _, r := range hash {
		if (r < '0' || r > '9') && (r < 'a' || r > 'f') {
			return ""
		}
	}
	return filepath.Join(c.Dir, hash[:2], hash)
}

// Put stores data under its hash. Failures are silent, and anything too large
// to merge is not kept at all.
func (c *BlobCache) Put(hash string, data []byte) {
	if len(data) > MaxMergeBytes {
		return
	}
	p := c.path(hash)
	if p == "" {
		return
	}
	if _, err := os.Stat(p); err == nil {
		return // content-addressed: identical bytes are already there
	}
	if err := os.MkdirAll(filepath.Dir(p), 0o700); err != nil {
		return
	}
	tmp := p + ".tmp~"
	if os.WriteFile(tmp, data, 0o600) != nil {
		return
	}
	if os.Rename(tmp, p) != nil {
		os.Remove(tmp)
	}
}

// Has reports whether a version is cached.
func (c *BlobCache) Has(hash string) bool {
	p := c.path(hash)
	if p == "" {
		return false
	}
	_, err := os.Stat(p)
	return err == nil
}

// Get reads back a cached version by its hash.
func (c *BlobCache) Get(hash string) ([]byte, bool) {
	p := c.path(hash)
	if p == "" {
		return nil, false
	}
	data, err := os.ReadFile(p)
	if err != nil {
		return nil, false
	}
	return data, true
}

// Prune drops every cached version not named in keep.
func (c *BlobCache) Prune(keep map[string]bool) {
	shards, err := os.ReadDir(c.Dir)
	if err != nil {
		return
	}
	for _, shard := range shards {
		if !shard.IsDir() {
			continue
		}
		dir := filepath.Join(c.Dir, shard.Name())
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		remaining := 0
		for _, e := range entries {
			if keep[e.Name()] {
				remaining++
				continue
			}
			os.Remove(filepath.Join(dir, e.Name()))
		}
		if remaining == 0 {
			os.Remove(dir)
		}
	}
}
