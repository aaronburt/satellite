package main

import (
	"satellite/internal/localsocket"
	"satellite/internal/logger"
	"satellite/internal/webui"
)

// serveLocalAPI lets a desktop app of the same user manage the agent. The agent
// keeps reporting if this fails; only the desktop app cannot connect.
func serveLocalAPI(server *webui.Server) {
	path := localsocket.Path()
	if path == "" {
		return
	}
	ln, err := localsocket.Listen(path)
	if err != nil {
		logger.Warn("api", "The Satellite desktop app cannot connect: "+err.Error())
		return
	}
	server.ServeLocal(ln)
}
