package homeassistant

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"

	"satellite/internal/config"
	"satellite/internal/output"
	"satellite/internal/tlsconf"
)

const (
	requestTimeout   = 15 * time.Second
	maxResponseBytes = 1 << 20
)

// PermanentError marks a failure that sending the same thing again cannot fix,
// such as Home Assistant refusing the token or an entity it will not accept.
type PermanentError struct{ Err error }

func (e *PermanentError) Error() string { return e.Err.Error() }
func (e *PermanentError) Unwrap() error { return e.Err }

// Retryable reports whether a failed delivery is worth trying again.
func Retryable(err error) bool {
	var permanent *PermanentError
	if errors.As(err, &permanent) {
		return false
	}
	return output.IsRetryable(err)
}

// Client makes the calls of the mobile app protocol. It holds no state: the
// caller keeps the registration and decides what to do when a call fails. Every
// call applies the mutual TLS settings, registration included.
type Client struct {
	// TLS returns the current mutual TLS settings. Nil means none.
	TLS func() config.TLSConfig
}

func (c *Client) post(ctx context.Context, url string, body []byte, bearer string) ([]byte, error) {
	return c.do(ctx, http.MethodPost, url, body, bearer)
}

func (c *Client) do(ctx context.Context, method, url string, body []byte, bearer string) ([]byte, error) {
	var tlsCfg config.TLSConfig
	if c.TLS != nil {
		tlsCfg = c.TLS()
	}
	client, err := tlsconf.HTTPClient(requestTimeout, tlsCfg)
	if err != nil {
		return nil, fmt.Errorf("TLS settings: %w", err)
	}
	req, err := http.NewRequestWithContext(ctx, method, url, bytes.NewReader(body))
	if err != nil {
		return nil, &PermanentError{err}
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	req.Header.Set("User-Agent", "Satellite/"+config.Version)
	if bearer != "" {
		req.Header.Set("Authorization", "Bearer "+bearer)
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(resp.Body, maxResponseBytes))
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return data, output.StatusErrorFor(resp)
	}
	return data, nil
}

// isGone reports whether err says the registration no longer exists.
func isGone(err error) bool {
	var status *output.StatusError
	return errors.As(err, &status) && (status.Code == http.StatusNotFound || status.Code == http.StatusGone)
}

// Register creates this computer's registration. It needs the long-lived access
// token, which nothing else does.
func (c *Client) Register(ctx context.Context, baseURL, token string, info DeviceInfo) (Registration, error) {
	if strings.TrimSpace(baseURL) == "" {
		return Registration{}, &PermanentError{errors.New("Home Assistant URL is empty")}
	}
	body, err := c.post(ctx, RegistrationsURL(baseURL), RegistrationBody(info), token)
	if err != nil {
		return Registration{}, err
	}
	reg, ok := ParseRegistration(body)
	if !ok {
		return Registration{}, &PermanentError{errors.New("the server's reply is not a Home Assistant registration; check the URL")}
	}
	return reg, nil
}

// hook makes one webhook call, falling back to the cloudhook when the instance
// itself cannot be reached.
func (c *Client) hook(ctx context.Context, baseURL string, reg Registration, body []byte) ([]byte, error) {
	data, err := c.post(ctx, WebhookURL(baseURL, reg.WebhookID), body, "")
	var status *output.StatusError
	if err != nil && !errors.As(err, &status) && reg.CloudhookURL != "" && ctx.Err() == nil {
		return c.post(ctx, reg.CloudhookURL, body, "")
	}
	return data, err
}

// ErrRegistrationGone is returned when Home Assistant no longer knows the
// registration: the caller registers again.
var ErrRegistrationGone = errors.New("Home Assistant no longer has this registration")

// Sync sends every reading, creating the entities Home Assistant does not know
// yet. With refreshSensors every sensor is also registered again afterwards:
// Home Assistant updates the unit, device class, name and icon of one it already
// has, which is how a changed unit reaches an install that registered the old one.
func (c *Client) Sync(ctx context.Context, baseURL string, reg Registration, readings []Reading, refreshSensors bool) error {
	body, err := c.hook(ctx, baseURL, reg, UpdateStatesBody(readings))
	if isGone(err) {
		return ErrRegistrationGone
	}
	if err != nil {
		return err
	}
	outcome := ParseUpdate(body)
	if outcome.Gone {
		return ErrRegistrationGone
	}
	if len(outcome.NotRegistered) > 0 {
		missing := map[string]bool{}
		for _, id := range outcome.NotRegistered {
			missing[id] = true
		}
		for _, r := range readings {
			if !missing[r.Spec.Key] {
				continue
			}
			if _, err := c.hook(ctx, baseURL, reg, RegisterSensorBody(r)); err != nil {
				if isGone(err) {
					return ErrRegistrationGone
				}
				return err
			}
		}
	}
	if len(outcome.Rejected) > 0 {
		// Refused for a reason registering cannot fix: report it, but do not retry what will fail again.
		return &PermanentError{fmt.Errorf("Home Assistant refused these entities: %s", strings.Join(outcome.Rejected, ", "))}
	}
	if refreshSensors {
		for _, r := range readings {
			if _, err := c.hook(ctx, baseURL, reg, RegisterSensorBody(r)); err != nil {
				break // best effort: the states are delivered, so a failure here is tried again next run
			}
		}
	}
	return nil
}

// UpdateRegistration tells Home Assistant the device's current name and versions.
// Best effort.
func (c *Client) UpdateRegistration(ctx context.Context, baseURL string, reg Registration, info DeviceInfo) error {
	_, err := c.hook(ctx, baseURL, reg, UpdateRegistrationBody(info))
	return err
}

// Check verifies the URL and token without registering anything: it asks Home
// Assistant for its configuration, which proves the address is Home Assistant,
// the token is accepted, and the Mobile App integration is loaded.
func (c *Client) Check(ctx context.Context, baseURL, token string) error {
	if strings.TrimSpace(baseURL) == "" {
		return &PermanentError{errors.New("Home Assistant URL is empty")}
	}
	if strings.TrimSpace(token) == "" {
		return &PermanentError{errors.New("enter a long-lived access token to test the connection")}
	}
	body, err := c.do(ctx, http.MethodGet, ConfigURL(baseURL), nil, token)
	if err != nil {
		return err
	}
	loaded, ok := HasMobileApp(body)
	if !ok {
		return &PermanentError{errors.New("the server's reply is not Home Assistant's configuration; check the URL")}
	}
	if !loaded {
		return &PermanentError{errors.New("Home Assistant is reachable but the Mobile App integration is not loaded; it is part of default_config")}
	}
	return nil
}
