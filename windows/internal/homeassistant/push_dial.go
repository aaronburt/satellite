package homeassistant

import (
	"context"
	"fmt"
	"net/http"
	"sync"
	"time"

	"github.com/gorilla/websocket"

	"satellite/internal/config"
	"satellite/internal/tlsconf"
)

const (
	dialTimeout   = 15 * time.Second
	pingInterval  = 30 * time.Second
	readTimeout   = 90 * time.Second // a connection that says nothing for this long is dead
	maxFrameBytes = 1 << 20
)

// Dialer opens a websocket to Home Assistant. Tests replace it.
type Dialer func(ctx context.Context, url string, tlsCfg config.TLSConfig) (Conn, error)

type wsConn struct {
	ws       *websocket.Conn
	stop     chan struct{}
	stopOnce sync.Once
}

// DialWebsocket opens Home Assistant's websocket with the mutual TLS settings.
func DialWebsocket(ctx context.Context, url string, tlsCfg config.TLSConfig) (Conn, error) {
	tc, err := tlsconf.ClientConfig(tlsCfg, false)
	if err != nil {
		return nil, fmt.Errorf("TLS settings: %w", err)
	}
	d := websocket.Dialer{TLSClientConfig: tc, HandshakeTimeout: dialTimeout, Proxy: http.ProxyFromEnvironment}
	ws, resp, err := d.DialContext(ctx, url, http.Header{"User-Agent": {"Satellite/" + config.Version}})
	if err != nil {
		if resp != nil {
			_ = resp.Body.Close()
			return nil, fmt.Errorf("Home Assistant refused the websocket (HTTP %d): %w", resp.StatusCode, err)
		}
		return nil, err
	}
	ws.SetReadLimit(maxFrameBytes)
	_ = ws.SetReadDeadline(time.Now().Add(readTimeout))
	ws.SetPongHandler(func(string) error { return ws.SetReadDeadline(time.Now().Add(readTimeout)) })
	c := &wsConn{ws: ws, stop: make(chan struct{})}
	go c.keepAlive()
	return c, nil
}

// keepAlive pings so a connection that silently died is noticed, and so a
// proxy in front of Home Assistant does not close an idle one.
func (c *wsConn) keepAlive() {
	t := time.NewTicker(pingInterval)
	defer t.Stop()
	for {
		select {
		case <-c.stop:
			return
		case <-t.C:
			if err := c.ws.WriteControl(websocket.PingMessage, nil, time.Now().Add(10*time.Second)); err != nil {
				return
			}
		}
	}
}

func (c *wsConn) Read() ([]byte, error) {
	for {
		kind, data, err := c.ws.ReadMessage()
		if err != nil {
			return nil, err
		}
		_ = c.ws.SetReadDeadline(time.Now().Add(readTimeout))
		if kind == websocket.TextMessage {
			return data, nil
		}
	}
}

func (c *wsConn) Write(frame []byte) error {
	_ = c.ws.SetWriteDeadline(time.Now().Add(10 * time.Second))
	return c.ws.WriteMessage(websocket.TextMessage, frame)
}

func (c *wsConn) Close() error {
	c.stopOnce.Do(func() { close(c.stop) })
	return c.ws.Close()
}
