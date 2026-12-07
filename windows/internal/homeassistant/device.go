package homeassistant

import (
	"os"
	"runtime"

	"satellite/internal/config"
)

// DefaultDeviceInfo describes this computer. The node ID is the device's stable
// identity, so Home Assistant keeps one device if the agent registers again.
func DefaultDeviceInfo(cfg config.Config) DeviceInfo {
	name, err := os.Hostname()
	if err != nil || name == "" {
		name = cfg.NodeID
	}
	osName, model := "Linux", "Linux PC"
	switch runtime.GOOS {
	case "windows":
		osName, model = "Windows", "Windows PC"
	case "darwin":
		osName, model = "macOS", "Mac"
	}
	return DeviceInfo{
		DeviceID:     cfg.NodeID,
		DeviceName:   name,
		AppVersion:   config.Version,
		Manufacturer: "Satellite",
		Model:        model,
		OSName:       osName,
		OSVersion:    osVersion(),
	}
}
