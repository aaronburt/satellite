package homeassistant

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sync"
)

// Saved is a registration together with the instance it belongs to.
type Saved struct {
	URL string `json:"url"`
	Registration
}

// Store keeps the registration in its own file, away from the settings the web
// UI rewrites: the agent saves it from a background goroutine, and a settings
// save must never lose it (that would register a second device).
type Store struct {
	path string
	mu   sync.Mutex
}

// NewStore returns a store that keeps its file at path.
func NewStore(path string) *Store { return &Store{path: path} }

// Load returns the saved registration, or nil if there is none or the file is
// unreadable (the agent then registers again).
func (s *Store) Load() *Saved {
	s.mu.Lock()
	defer s.mu.Unlock()
	data, err := os.ReadFile(s.path)
	if err != nil {
		return nil
	}
	var saved Saved
	if json.Unmarshal(data, &saved) != nil || saved.WebhookID == "" {
		return nil
	}
	return &saved
}

// Save writes the registration, readable only by the current user.
func (s *Store) Save(saved Saved) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := os.MkdirAll(filepath.Dir(s.path), 0o700); err != nil {
		return err
	}
	data, err := json.MarshalIndent(saved, "", "  ")
	if err != nil {
		return err
	}
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	if err := os.Rename(tmp, s.path); err != nil {
		_ = os.Remove(tmp)
		return os.WriteFile(s.path, data, 0o600)
	}
	return nil
}

// Clear forgets the registration.
func (s *Store) Clear() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if err := os.Remove(s.path); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	return nil
}
