package desktopui

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"
)

func TestValidateURL(t *testing.T) {
	for _, target := range []string{
		"http://127.0.0.1:1234/?token=secret",
		"http://[::1]:1234/?token=secret",
		"http://192.168.1.2:1234/?token=secret",
	} {
		if err := validateURL(target); err != nil {
			t.Fatalf("rejected valid listener: %v", err)
		}
	}
	for _, target := range []string{
		"https://example.com/?token=secret",
		"file:///C:/Windows/system32/calc.exe",
		"http://127.0.0.1:1234/",
		"http://user@127.0.0.1:1234/?token=secret",
		"http://example.com:1234/?token=secret",
	} {
		if validateURL(target) == nil {
			t.Fatal("accepted invalid UI address")
		}
	}
}

func TestClientProcessLifecycle(t *testing.T) {
	client := &Client{command: func() (*exec.Cmd, error) {
		cmd := exec.Command(os.Args[0], "-test.run=^TestClientHelper$")
		cmd.Env = append(os.Environ(), "SATELLITE_UI_TEST_HELPER=1")
		return cmd, nil
	}}
	t.Cleanup(client.Close)
	url := "http://127.0.0.1:1234/?token=secret"
	if err := client.Open(url); err != nil {
		t.Fatal(err)
	}
	first := client.cmd.Process.Pid
	if err := client.Open("http://127.0.0.1:5678/?token=next"); err != nil {
		t.Fatal(err)
	}
	if client.cmd.Process.Pid != first {
		t.Fatal("reopening started another client process")
	}
	done := client.done
	client.Close()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("client survived agent shutdown")
	}
	if err := client.Open(url); err != nil {
		t.Fatal(err)
	}
	client.cmd.Process.Kill()
	<-client.done
	if err := client.Open(url); err != nil {
		t.Fatalf("could not reopen after client exit: %v", err)
	}
}

func TestClientStartupFailure(t *testing.T) {
	client := &Client{command: func() (*exec.Cmd, error) {
		cmd := exec.Command(os.Args[0], "-test.run=^TestClientHelper$")
		cmd.Env = append(os.Environ(), "SATELLITE_UI_TEST_HELPER=fail")
		return cmd, nil
	}}
	t.Cleanup(client.Close)
	if client.Open("http://127.0.0.1:1234/?token=secret") == nil {
		t.Fatal("client startup failure was ignored")
	}
	if client.cmd != nil {
		t.Fatal("failed client retained")
	}
}

func helper(mode string) *exec.Cmd {
	cmd := exec.Command(os.Args[0], "-test.run=^TestClientHelper$")
	cmd.Env = append(os.Environ(), "SATELLITE_UI_TEST_HELPER="+mode)
	return cmd
}

const testURL = "http://127.0.0.1:1234/?token=secret"

func TestNativeWindowIsPreferred(t *testing.T) {
	quit := make(chan struct{}, 1)
	client := &Client{
		command: func() (*exec.Cmd, error) { return nil, errors.New("the web page was opened") },
		native:  func() *exec.Cmd { return helper("native") },
		onQuit:  func() { quit <- struct{}{} },
	}
	t.Cleanup(client.Close)
	if !client.HasPanel() {
		t.Fatal("native window not noticed")
	}
	if err := client.Open(testURL); err != nil {
		t.Fatal(err)
	}
	select {
	case <-quit:
		t.Fatal("quit before the person asked")
	case <-time.After(100 * time.Millisecond):
	}
	first := client.cmd.Process.Pid
	// The helper only answers "quit" to a well-formed panel request.
	if err := client.OpenPanel(testURL); err != nil {
		t.Fatal(err)
	}
	if client.cmd.Process.Pid != first {
		t.Fatal("the panel started another process")
	}
	select {
	case <-quit:
	case <-time.After(3 * time.Second):
		t.Fatal("quit was not passed on")
	}
}

func TestQuitCanCloseTheClient(t *testing.T) {
	closed := make(chan struct{})
	var client *Client
	client = &Client{native: func() *exec.Cmd { return helper("native") }, onQuit: func() {
		client.Close()
		close(closed)
	}}
	t.Cleanup(client.Close)
	if err := client.OpenPanel(testURL); err != nil {
		t.Fatal(err)
	}
	select {
	case <-closed:
	case <-time.After(5 * time.Second):
		t.Fatal("quitting deadlocked")
	}
}

func TestWebPageOpensWhenNativeWindowFails(t *testing.T) {
	client := &Client{
		command: func() (*exec.Cmd, error) { return helper("1"), nil },
		native:  func() *exec.Cmd { return helper("fail") },
	}
	t.Cleanup(client.Close)
	if client.OpenPanel(testURL) == nil {
		t.Fatal("the web page has no panel to open")
	}
	if err := client.Open(testURL); err != nil {
		t.Fatal(err)
	}
	pid := client.cmd.Process.Pid
	if client.OpenPanel(testURL) == nil {
		t.Fatal("a panel request was sent to the web page")
	}
	if err := client.Open(testURL); err != nil || client.cmd.Process.Pid != pid {
		t.Fatalf("the web page window was lost: %v", err)
	}
}

func TestNativeCommand(t *testing.T) {
	folder := t.TempDir()
	if nativeCommand(folder) != nil {
		t.Fatal("found a native window that is not installed")
	}
	path := filepath.Join(folder, "app", "SatelliteWindow.exe")
	if err := os.MkdirAll(path, 0o755); err != nil {
		t.Fatal(err)
	}
	if nativeCommand(folder) != nil {
		t.Fatal("a folder is not a program")
	}
	if err := os.Remove(path); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, nil, 0o755); err != nil {
		t.Fatal(err)
	}
	cmd := nativeCommand(folder)
	if cmd == nil || cmd.Path != path || len(cmd.Args) != 1 {
		t.Fatalf("got %v; the token must not be on the command line", cmd)
	}
}

func TestClientHelper(t *testing.T) {
	mode := os.Getenv("SATELLITE_UI_TEST_HELPER")
	if mode == "" {
		return
	}
	if mode == "fail" {
		os.Exit(1)
	}
	decoder := json.NewDecoder(os.Stdin)
	if mode == "native" {
		for first := true; ; first = false {
			var request any
			if decoder.Decode(&request) != nil {
				os.Exit(0)
			}
			if first {
				fmt.Println("ready")
			}
			if panel, ok := request.(map[string]any); ok && panel["view"] == "flyout" && panel["url"] == testURL {
				fmt.Println("quit")
			}
		}
	}
	var target string
	if decoder.Decode(&target) != nil || validateURL(target) != nil {
		os.Exit(2)
	}
	fmt.Println("ready")
	for decoder.Decode(&target) == nil {
		if validateURL(target) != nil {
			os.Exit(2)
		}
	}
	os.Exit(0)
}
