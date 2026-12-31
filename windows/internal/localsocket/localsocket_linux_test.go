package localsocket

import (
	"errors"
	"net"
	"os"
	"path/filepath"
	"testing"
)

func TestPathNeedsAPrivateRuntimeFolder(t *testing.T) {
	t.Setenv("XDG_RUNTIME_DIR", "/run/user/1000")
	if got := Path(); got != "/run/user/1000/satellite/agent.sock" {
		t.Errorf("Path() = %q", got)
	}
	for _, dir := range []string{"", "relative/dir"} {
		t.Setenv("XDG_RUNTIME_DIR", dir)
		if got := Path(); got != "" {
			t.Errorf("with XDG_RUNTIME_DIR=%q Path() = %q, want none", dir, got)
		}
	}
}

func TestSocketIsPrivateAndRemovedOnClose(t *testing.T) {
	path := filepath.Join(t.TempDir(), "satellite", "agent.sock")
	ln, err := Listen(path)
	if err != nil {
		t.Fatal(err)
	}
	for file, want := range map[string]os.FileMode{path: 0600, filepath.Dir(path): 0700} {
		info, err := os.Stat(file)
		if err != nil {
			t.Fatal(err)
		}
		if got := info.Mode().Perm(); got != want {
			t.Errorf("%s has mode %o, want %o", file, got, want)
		}
	}
	ln.Close()
	if _, err := os.Lstat(path); !os.IsNotExist(err) {
		t.Errorf("socket left behind after close: %v", err)
	}
}

func TestSecondAgentDoesNotTakeOverARunningOne(t *testing.T) {
	path := filepath.Join(t.TempDir(), "satellite", "agent.sock")
	first, err := Listen(path)
	if err != nil {
		t.Fatal(err)
	}
	defer first.Close()
	if ln, err := Listen(path); !errors.Is(err, ErrInUse) {
		if ln != nil {
			ln.Close()
		}
		t.Fatalf("second Listen: %v, want ErrInUse", err)
	}
	conn, err := net.Dial("unix", path)
	if err != nil {
		t.Fatalf("the first agent lost its socket: %v", err)
	}
	conn.Close()
}

func TestSocketLeftByACrashIsReplaced(t *testing.T) {
	path := filepath.Join(t.TempDir(), "satellite", "agent.sock")
	crashed, err := Listen(path)
	if err != nil {
		t.Fatal(err)
	}
	crashed.(*net.UnixListener).SetUnlinkOnClose(false)
	crashed.Close()
	if _, err := os.Lstat(path); err != nil {
		t.Fatalf("test setup: %v", err)
	}

	ln, err := Listen(path)
	if err != nil {
		t.Fatalf("Listen over a stale socket: %v", err)
	}
	ln.Close()
}

func TestListenRefusesUnsafeLocations(t *testing.T) {
	shared := filepath.Join(t.TempDir(), "satellite")
	if err := os.Mkdir(shared, 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.Chmod(shared, 0755); err != nil {
		t.Fatal(err)
	}
	if ln, err := Listen(filepath.Join(shared, "agent.sock")); err == nil {
		ln.Close()
		t.Error("listened in a folder that other users can open")
	}

	private := filepath.Join(t.TempDir(), "satellite")
	if err := os.Mkdir(private, 0700); err != nil {
		t.Fatal(err)
	}
	file := filepath.Join(private, "agent.sock")
	if err := os.WriteFile(file, []byte("keep me"), 0600); err != nil {
		t.Fatal(err)
	}
	if ln, err := Listen(file); err == nil {
		ln.Close()
		t.Error("replaced a regular file")
	}
	if data, _ := os.ReadFile(file); string(data) != "keep me" {
		t.Error("the regular file was changed")
	}
}
