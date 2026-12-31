// Package localsocket opens the Unix socket that lets a desktop app of the same
// user reach the agent without a TCP port or a token. Who may connect is decided
// by file permissions: the folder and the socket belong to the user alone.
package localsocket

import (
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"syscall"
	"time"
)

// ErrInUse means another running agent already answers on the socket.
var ErrInUse = errors.New("another Satellite agent is already using the local socket")

// Path is where the socket lives, or empty when the session has no private
// runtime folder. There is no fallback to a shared folder such as /tmp, where
// another user could get there first.
func Path() string {
	dir := os.Getenv("XDG_RUNTIME_DIR")
	if !filepath.IsAbs(dir) {
		return ""
	}
	return filepath.Join(dir, "satellite", "agent.sock")
}

// Listen opens the socket at path, readable and writable by this user only. A
// socket left behind by an agent that crashed is replaced; one that still
// answers is left alone and reported as ErrInUse. Closing the listener removes
// the socket.
func Listen(path string) (net.Listener, error) {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, err
	}
	if err := requirePrivate(dir); err != nil {
		return nil, err
	}

	ln, err := net.Listen("unix", path)
	if errors.Is(err, syscall.EADDRINUSE) {
		if err := removeStale(path); err != nil {
			return nil, err
		}
		ln, err = net.Listen("unix", path)
	}
	if err != nil {
		return nil, err
	}
	if err := os.Chmod(path, 0600); err != nil {
		ln.Close()
		return nil, err
	}
	return ln, nil
}

// requirePrivate refuses a folder that belongs to someone else or that others
// can enter, because then the socket would not be this user's alone.
func requirePrivate(dir string) error {
	info, err := os.Lstat(dir)
	if err != nil {
		return err
	}
	stat, ok := info.Sys().(*syscall.Stat_t)
	if !info.IsDir() || !ok || int(stat.Uid) != os.Getuid() || info.Mode().Perm()&0077 != 0 {
		return fmt.Errorf("%s must be a folder that only this user can open", dir)
	}
	return nil
}

func removeStale(path string) error {
	info, err := os.Lstat(path)
	if err != nil {
		return err
	}
	if info.Mode()&os.ModeSocket == 0 {
		return fmt.Errorf("%s exists and is not a socket", path)
	}
	conn, err := net.DialTimeout("unix", path, time.Second)
	if err == nil {
		conn.Close()
		return ErrInUse
	}
	if !errors.Is(err, syscall.ECONNREFUSED) {
		return fmt.Errorf("%w: %v", ErrInUse, err)
	}
	return os.Remove(path)
}
