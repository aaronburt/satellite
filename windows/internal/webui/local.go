package webui

import (
	"encoding/json"
	"net"
	"net/http"
	"time"

	"satellite/internal/config"
)

// ServeLocal answers the management API on ln until StopLocal. It is for a
// listener that only the signed-in user can reach (see internal/localsocket), so
// it asks for no token and works while the web UI is switched off. It is separate
// from the TCP server: neither one starts, moves or stops the other.
func (s *Server) ServeLocal(ln net.Listener) {
	srv := &http.Server{Handler: s.localRoutes(), ReadHeaderTimeout: 10 * time.Second}
	s.mu.Lock()
	previous := s.local
	s.local = srv
	s.mu.Unlock()
	if previous != nil {
		_ = previous.Close()
	}
	go func() { _ = srv.Serve(ln) }()
}

// StopLocal closes the local listener and every connection on it.
func (s *Server) StopLocal() {
	s.mu.Lock()
	srv := s.local
	s.local = nil
	s.mu.Unlock()
	if srv != nil {
		_ = srv.Close()
	}
}

func (s *Server) localRoutes() http.Handler {
	mux := http.NewServeMux()
	open := func(next http.HandlerFunc) http.HandlerFunc { return next }
	s.apiRoutes(mux, open)
	mux.HandleFunc("/api/web-ui", limitBody(s.handleWebUI))
	return securityHeaders(mux)
}

// handleWebUI switches the browser page on or off and returns its address, which
// contains the token. It exists only on the local listener: over TCP the caller
// would already need the token that this hands out.
func (s *Server) handleWebUI(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		w.Header().Set("Allow", http.MethodPost)
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var req struct {
		Enabled *bool `json:"enabled"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.Enabled == nil {
		writeError(w, http.StatusBadRequest, "enabled must be true or false")
		return
	}
	if !*req.Enabled {
		s.SetWebUIEnabled(false)
		if !s.IsJSONEnabled() {
			s.Stop()
		}
		writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "enabled": false})
		return
	}
	if _, err := s.Start(config.Get().GetPort()); err != nil {
		writeError(w, http.StatusInternalServerError, "The web page could not be started: "+err.Error())
		return
	}
	s.SetWebUIEnabled(true)
	writeJSON(w, http.StatusOK, map[string]interface{}{"success": true, "enabled": true, "url": s.URL()})
}
