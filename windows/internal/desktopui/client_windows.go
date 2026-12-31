package desktopui

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	"satellite/internal/logger"

	"golang.org/x/sys/windows"
)

// nativeWindow is where the WinUI app sits next to the agent. The installer does
// not ship it yet, so without it Satellite opens the web page in its own window.
var nativeWindow = filepath.Join("app", "SatelliteWindow.exe")

// Client is the program that shows Satellite's window: the native app when it is
// installed, or else this executable showing the web page.
type Client struct {
	mu      sync.Mutex
	command func() (*exec.Cmd, error)
	// native returns nil when the native app is not installed.
	native   func() *exec.Cmd
	onQuit   func()
	cmd      *exec.Cmd
	input    io.WriteCloser
	done     chan struct{}
	isNative bool // cmd is the native app
}

// New returns a client that has not started anything. onQuit runs when the
// person chooses Quit in the native app.
func New(onQuit func()) *Client {
	return &Client{
		onQuit: onQuit,
		command: func() (*exec.Cmd, error) {
			executable, err := os.Executable()
			if err != nil {
				return nil, err
			}
			cmd := exec.Command(executable, "--ui-client")
			cmd.SysProcAttr = &syscall.SysProcAttr{CreationFlags: windows.CREATE_NO_WINDOW}
			return cmd, nil
		},
		native: func() *exec.Cmd {
			executable, err := os.Executable()
			if err != nil {
				return nil
			}
			return nativeCommand(filepath.Dir(executable))
		},
	}
}

func nativeCommand(folder string) *exec.Cmd {
	path := filepath.Join(folder, nativeWindow)
	if info, err := os.Stat(path); err != nil || !info.Mode().IsRegular() {
		return nil
	}
	cmd := exec.Command(path)
	cmd.Dir = filepath.Dir(path)
	return cmd
}

func validateURL(raw string) error {
	u, err := url.Parse(raw)
	if err != nil || u.Scheme != "http" || u.User != nil || u.Path != "/" || u.Port() == "" || u.Query().Get("token") == "" {
		return fmt.Errorf("invalid Satellite UI address")
	}
	if u.Hostname() != "localhost" && net.ParseIP(u.Hostname()) == nil {
		return fmt.Errorf("Satellite UI requires a local listener address")
	}
	return nil
}

// HasPanel reports whether OpenPanel can work, which takes the native app.
func (c *Client) HasPanel() bool {
	return c != nil && c.native != nil && c.native() != nil
}

// Open shows the window. If the native app can't start, the web page opens instead.
func (c *Client) Open(rawURL string) error {
	return c.show(rawURL, rawURL, true)
}

// OpenPanel shows the small panel above the tray icon.
func (c *Client) OpenPanel(rawURL string) error {
	return c.show(rawURL, map[string]string{"url": rawURL, "view": "flyout"}, false)
}

func (c *Client) show(rawURL string, request any, webPageWorks bool) error {
	if err := validateURL(rawURL); err != nil {
		return err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.cmd != nil {
		select {
		case <-c.done:
			c.input.Close()
			c.cmd = nil
		default:
			if !c.isNative && !webPageWorks {
				// The web page is open because the native app would not start.
				return fmt.Errorf("the tray panel needs the native Satellite window")
			}
			allowForeground.Call(uintptr(c.cmd.Process.Pid))
			if err := json.NewEncoder(c.input).Encode(request); err == nil {
				return nil
			}
			c.stop()
		}
	}
	var nativeErr error
	if c.native != nil {
		if cmd := c.native(); cmd != nil {
			if nativeErr = c.start(cmd, request, true); nativeErr == nil {
				return nil
			}
			nativeErr = fmt.Errorf("could not start the native Satellite window: %w", nativeErr)
		}
	}
	if !webPageWorks {
		if nativeErr == nil {
			nativeErr = fmt.Errorf("the native Satellite window is not installed")
		}
		return nativeErr
	}
	if nativeErr != nil {
		logger.Warn("tray", nativeErr.Error()+"; showing the web page instead")
	}
	cmd, err := c.command()
	if err != nil {
		return err
	}
	if err := c.start(cmd, request, false); err != nil {
		return fmt.Errorf("could not start Satellite window; install Microsoft Edge WebView2 Runtime or use Open in Browser: %w", err)
	}
	return nil
}

func (c *Client) start(cmd *exec.Cmd, request any, native bool) error {
	input, err := cmd.StdinPipe()
	if err != nil {
		return err
	}
	output, err := cmd.StdoutPipe()
	if err != nil {
		input.Close()
		return err
	}
	if err := cmd.Start(); err != nil {
		input.Close()
		output.Close()
		return err
	}
	allowForeground.Call(uintptr(cmd.Process.Pid))
	ready := make(chan error, 1)
	replies := bufio.NewReader(output)
	go func() {
		line, err := replies.ReadString('\n')
		if err == nil && line != "ready\n" {
			err = fmt.Errorf("unexpected UI client response")
		}
		ready <- err
	}()
	err = json.NewEncoder(input).Encode(request)
	if err == nil {
		select {
		case err = <-ready:
		case <-time.After(20 * time.Second):
			err = fmt.Errorf("UI client startup timed out")
		}
	}
	if err != nil {
		input.Close()
		cmd.Process.Kill()
		cmd.Wait()
		return err
	}
	c.cmd, c.input, c.done, c.isNative = cmd, input, make(chan struct{}), native
	done := c.done
	go c.listen(replies)
	go func() {
		cmd.Wait()
		close(done)
	}()
	return nil
}

func (c *Client) listen(replies *bufio.Reader) {
	for {
		line, err := replies.ReadString('\n')
		if err != nil {
			return
		}
		if strings.TrimSpace(line) == "quit" && c.onQuit != nil {
			c.onQuit()
		}
	}
}

func (c *Client) stop() {
	if c.cmd == nil {
		return
	}
	c.input.Close()
	select {
	case <-c.done:
	case <-time.After(2 * time.Second):
		c.cmd.Process.Kill()
		<-c.done
	}
	c.cmd = nil
}

func (c *Client) Close() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.stop()
}
