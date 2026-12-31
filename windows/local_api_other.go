//go:build !linux

package main

import "satellite/internal/webui"

// serveLocalAPI does nothing here: on Windows the tray starts the API for its
// own window.
func serveLocalAPI(*webui.Server) {}
