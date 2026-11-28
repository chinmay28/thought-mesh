package main

import (
	"os"
	"path/filepath"
	"testing"
)

// The phone has no git. History must then be off — reported, and a no-op —
// rather than a reason the server will not start: that is what keeps the
// Android app's full-stack mode working with the same binary.
func TestHistoryWithoutGitIsOffNotAnError(t *testing.T) {
	t.Setenv("PATH", t.TempDir()) // a PATH with nothing on it
	root := filepath.Join(t.TempDir(), "vault")
	if err := os.MkdirAll(root, 0o755); err != nil {
		t.Fatal(err)
	}
	hist, err := openHistory("auto", root)
	if err != nil {
		t.Fatalf("openHistory without git: %v", err)
	}
	if hist.Available() {
		t.Fatal("history reports available with no git on PATH")
	}
	if _, err := os.Stat(filepath.Join(root, ".git")); !os.IsNotExist(err) {
		t.Errorf("a vault opened without git grew a .git (stat err %v)", err)
	}
}

func TestDiscoveryNeverAnswersForALoopbackBind(t *testing.T) {
	for host, want := range map[string]bool{
		"127.0.0.1": true, "::1": true, "localhost": true,
		"0.0.0.0": false, "192.168.1.20": false, "": false,
	} {
		if got := isLoopback(host); got != want {
			t.Errorf("isLoopback(%q) = %v, want %v", host, got, want)
		}
	}
}

func TestServerNamePrefersTheGivenName(t *testing.T) {
	if got := serverName("  Pixel 9 "); got != "Pixel 9" {
		t.Errorf("serverName = %q, want the given name trimmed", got)
	}
	if got := serverName(""); got == "" {
		t.Error("serverName with no name is empty, want the hostname")
	}
}
