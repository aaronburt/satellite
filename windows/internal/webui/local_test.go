package webui

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
	"time"

	"satellite/internal/config"
	"satellite/internal/logger"
)

// startLocalAPI serves the local API on a loopback listener, which stands in for
// the Unix socket, and returns a caller that sends no token.
func startLocalAPI(t *testing.T, srv *Server) (base string, call func(method, path, body string) (int, map[string]interface{})) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	srv.ServeLocal(ln)
	t.Cleanup(srv.StopLocal)
	base = "http://" + ln.Addr().String()
	return base, func(method, path, body string) (int, map[string]interface{}) {
		t.Helper()
		req, _ := http.NewRequest(method, base+path, strings.NewReader(body))
		resp, err := testClient.Do(req)
		if err != nil {
			t.Fatalf("%s %s: %v", method, path, err)
		}
		defer resp.Body.Close()
		data, _ := io.ReadAll(resp.Body)
		var out map[string]interface{}
		_ = json.Unmarshal(data, &out)
		return resp.StatusCode, out
	}
}

func TestLocalAPIWorksWithoutATokenWhileTheWebUIIsOff(t *testing.T) {
	srv, tcp, token := startTestServer(t, config.DefaultConfig())
	srv.SetWebUIEnabled(false)
	_, call := startLocalAPI(t, srv)

	if code, body := call("GET", "/api/status", ""); code != http.StatusOK || body["sensors"] == nil {
		t.Fatalf("local status: %d %v", code, body)
	}
	if resp, _ := apiRequest(t, http.MethodGet, tcp+"/api/status", token, nil); resp.StatusCode != http.StatusNotFound {
		t.Errorf("TCP API answered %d with the web UI off", resp.StatusCode)
	}
	if code, _ := call("POST", "/api/config", `{"interval_sec": 9}`); code != http.StatusOK {
		t.Fatalf("local save: %d", code)
	}
	if got := config.Get().IntervalSec; got != 9 {
		t.Errorf("interval after local save = %d", got)
	}
}

func TestLocalAPIDoesNotOpenTheTCPAPI(t *testing.T) {
	srv, tcp, _ := startTestServer(t, config.DefaultConfig())
	startLocalAPI(t, srv)
	for _, path := range []string{"/api/status", "/api/config", "/api/logs/stream"} {
		if resp, _ := apiRequest(t, http.MethodGet, tcp+path, "", nil); resp.StatusCode != http.StatusUnauthorized {
			t.Errorf("GET %s over TCP without a token: %d", path, resp.StatusCode)
		}
	}
	// The route that hands out the token must not exist over TCP, even with one.
	resp, _ := apiRequest(t, http.MethodPost, tcp+"/api/web-ui", srv.Token(), `{"enabled":true}`)
	if resp.StatusCode != http.StatusNotFound {
		t.Errorf("POST /api/web-ui over TCP: %d", resp.StatusCode)
	}
}

func TestLocalAPISurvivesTheTCPServerStopping(t *testing.T) {
	cfg := config.DefaultConfig()
	cfg.JSONEnabled = true
	srv, _, _ := startTestServer(t, cfg)
	srv.SetWebUIEnabled(false)
	_, call := startLocalAPI(t, srv)

	// Switching the JSON endpoint off stops the TCP server.
	if code, _ := call("POST", "/api/config", `{"json_enabled": false}`); code != http.StatusOK {
		t.Fatalf("save: %d", code)
	}
	if srv.IsRunning() {
		t.Error("TCP server still runs with nothing to serve")
	}
	if code, _ := call("GET", "/api/status", ""); code != http.StatusOK {
		t.Errorf("local API stopped with the TCP server: %d", code)
	}
}

func TestLocalAPIOpensAndClosesTheWebPage(t *testing.T) {
	srv, _, _ := startTestServer(t, config.DefaultConfig())
	srv.Stop()
	srv.SetWebUIEnabled(false)
	_, call := startLocalAPI(t, srv)

	code, body := call("POST", "/api/web-ui", `{"enabled": true}`)
	url, _ := body["url"].(string)
	if code != http.StatusOK || url == "" {
		t.Fatalf("enable: %d %v", code, body)
	}
	resp, err := testClient.Get(url)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Errorf("the returned address answered %d", resp.StatusCode)
	}

	if code, _ := call("POST", "/api/web-ui", `{"enabled": false}`); code != http.StatusOK {
		t.Fatalf("disable: %d", code)
	}
	if srv.IsRunning() || srv.IsWebUIEnabled() {
		t.Error("the web page is still served")
	}
	for _, bad := range []string{``, `{}`, `{"enabled":"yes"}`} {
		if code, _ := call("POST", "/api/web-ui", bad); code != http.StatusBadRequest {
			t.Errorf("body %q: %d", bad, code)
		}
	}
	if code, _ := call("GET", "/api/web-ui", ""); code != http.StatusMethodNotAllowed {
		t.Errorf("GET: %d", code)
	}
}

func TestLocalAPIKeepsRequestLimits(t *testing.T) {
	srv, _, _ := startTestServer(t, config.DefaultConfig())
	_, call := startLocalAPI(t, srv)
	huge := `{"node_id":"` + strings.Repeat("x", maxBodyBytes) + `"}`
	if code, _ := call("POST", "/api/config", huge); code != http.StatusBadRequest {
		t.Errorf("oversized save: %d", code)
	}
}

func TestStopLocalEndsOpenLogStreams(t *testing.T) {
	srv, _, _ := startTestServer(t, config.DefaultConfig())
	base, _ := startLocalAPI(t, srv)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, base+"/api/logs/stream", nil)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	lines := bufio.NewReader(resp.Body)
	if line, _ := lines.ReadString('\n'); !strings.HasPrefix(line, ": connected") {
		t.Fatalf("first line %q", line)
	}
	logger.Info("test", "hello from the agent")
	var seen bytes.Buffer
	for !strings.Contains(seen.String(), "hello from the agent") {
		line, err := lines.ReadString('\n')
		if err != nil {
			t.Fatalf("stream ended early: %v (%q)", err, seen.String())
		}
		seen.WriteString(line)
	}
	srv.StopLocal()
	if _, err := io.Copy(io.Discard, lines); ctx.Err() != nil {
		t.Fatalf("stream stayed open after StopLocal: %v", err)
	}
}
