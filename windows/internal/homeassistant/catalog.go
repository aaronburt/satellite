package homeassistant

import (
	"fmt"
	"math"
	"strings"

	"satellite/internal/capabilities"
	"satellite/internal/config"
	"satellite/internal/telemetry"
)

// Readings turns a snapshot into the entities to report: the sensors and binary
// sensors the user has switched on, that this computer supports and that have a
// value right now. Entities without a value are left out rather than reported
// as "unavailable" or "unknown", which Home Assistant reserves for itself.
//
// Controls (lock, media buttons), the media player, the device summary and the
// screen thumbnail are not entities the mobile app integration can create.
func Readings(snap telemetry.Snapshot, expose config.ExposeConfig, caps capabilities.PlatformCapabilities) []Reading {
	b := &builder{caps: caps}

	if expose.CPU && caps.CPU {
		b.sensor(Spec{Key: "cpu", Name: "CPU Usage", Unit: "%", StateClass: "measurement", Icon: "mdi:cpu-64-bit"}, round(snap.CPUPercent, 1))
	}
	if expose.Memory && caps.Memory {
		b.sensor(Spec{Key: "memory_percent", Name: "Memory Usage", Unit: "%", StateClass: "measurement", Icon: "mdi:memory"}, round(snap.MemoryPercent, 1))
		b.sensor(Spec{Key: "memory_used", Name: "Memory Used", Unit: "GB", DeviceClass: "data_size", StateClass: "measurement", Icon: "mdi:memory"}, round(snap.MemoryUsedGB, 2))
	}
	if expose.Network && caps.Network {
		b.sensor(Spec{Key: "network_rx", Name: "Network Download", Unit: "kB/s", DeviceClass: "data_rate", StateClass: "measurement", Icon: "mdi:download-network"}, round(snap.NetworkRxKBs, 1))
		b.sensor(Spec{Key: "network_tx", Name: "Network Upload", Unit: "kB/s", DeviceClass: "data_rate", StateClass: "measurement", Icon: "mdi:upload-network"}, round(snap.NetworkTxKBs, 1))
	}
	if expose.Uptime && caps.Uptime && snap.LastBoot != "" {
		// A timestamp that only changes after a reboot, so it does not write a new state on every report.
		b.text(Spec{Key: "last_boot", Name: "Last boot", DeviceClass: "timestamp", Icon: "mdi:restart"}, snap.LastBoot)
	}
	if expose.UserPresence && caps.UserPresence {
		if snap.UserIdleSeconds != nil {
			b.sensor(Spec{Key: "user_idle", Name: "User Idle Time", Unit: "s", DeviceClass: "duration", StateClass: "measurement", Icon: "mdi:account-clock"}, *snap.UserIdleSeconds)
		}
		b.binary(Spec{Key: "user_active", Name: "User Active", DeviceClass: "occupancy", Icon: "mdi:account-check"}, snap.UserActive)
	}
	if expose.SessionLock && caps.SessionLock && snap.SessionLocked != nil {
		// Home Assistant's "lock" device class reads ON as unlocked.
		unlocked := !*snap.SessionLocked
		b.binary(Spec{Key: "session_locked", Name: "Workstation Locked", DeviceClass: "lock", Icon: "mdi:lock"}, &unlocked)
	}
	if expose.Microphone && caps.Microphone {
		b.binary(Spec{Key: "microphone", Name: "Microphone Active", DeviceClass: "sound", Icon: "mdi:microphone"}, snap.MicrophoneInUse)
	}
	if expose.Fullscreen && caps.Fullscreen {
		b.binary(Spec{Key: "fullscreen", Name: "Fullscreen Active", DeviceClass: "running", Icon: "mdi:fullscreen"}, snap.FullscreenActive)
	}
	if expose.SystemTheme && caps.SystemTheme {
		b.text(Spec{Key: "system_theme", Name: "System Theme", Icon: "mdi:theme-light-dark"}, snap.SystemTheme)
	}
	if expose.LocalIP && caps.LocalIP {
		b.text(Spec{Key: "local_ip", Name: "Local IP", Icon: "mdi:ip-network"}, snap.LocalIP)
	}
	if expose.Battery && caps.Battery && snap.HasBattery {
		if snap.BatteryPercent != nil {
			b.sensor(Spec{Key: "battery", Name: "Battery Level", Unit: "%", DeviceClass: "battery", StateClass: "measurement"}, *snap.BatteryPercent)
		}
		b.binary(Spec{Key: "power_plugged", Name: "Power Connected", DeviceClass: "plug"}, snap.PowerPlugged)
	}
	if expose.ActiveWindow && caps.ActiveWindow {
		b.text(Spec{Key: "active_window", Name: "Active Window", Icon: "mdi:application"}, snap.ActiveProcess)
	}
	if expose.WindowTitle && caps.ActiveWindow {
		b.text(Spec{Key: "window_title", Name: "Window Title", Icon: "mdi:card-text-outline"}, snap.ActiveWindowTitle)
	}
	if expose.UpdatePending && caps.UpdatePending {
		b.binary(Spec{Key: "update_pending", Name: "Reboot Pending", DeviceClass: "problem", Icon: "mdi:restart-alert"}, snap.UpdatePending)
	}
	if expose.MediaControl && caps.MediaControl {
		b.media(snap.Media)
	}
	if expose.Webcam && caps.Webcam {
		b.binary(Spec{Key: "webcam", Name: "Webcam Active", DeviceClass: "running", Icon: "mdi:webcam"}, snap.WebcamInUse)
	}
	if expose.AudioOutput && caps.AudioOutput {
		b.text(Spec{Key: "audio_output", Name: "Audio Output Device", Icon: "mdi:speaker"}, snap.AudioOutputName)
	}
	if expose.Wifi && caps.Wifi {
		b.text(Spec{Key: "wifi_ssid", Name: "Network SSID", Icon: "mdi:wifi"}, snap.WifiSSID)
		if snap.WifiSignalPercent != nil {
			b.sensor(Spec{Key: "wifi_signal", Name: "Wi-Fi Signal Strength", Unit: "%", DeviceClass: "signal_strength", StateClass: "measurement", Icon: "mdi:wifi-strength-4"}, *snap.WifiSignalPercent)
		}
	}
	if expose.DisplayState && caps.DisplayState {
		b.binary(Spec{Key: "display_state", Name: "Display Power", DeviceClass: "power", Icon: "mdi:monitor"}, snap.DisplayPowered)
	}
	if expose.Storage && caps.Storage {
		for _, d := range snap.Drives {
			key := "drive_" + idPart(d.Mount) + "_pct"
			b.sensor(Spec{Key: key, Name: fmt.Sprintf("Disk %s Usage", d.Mount), Unit: "%", StateClass: "measurement", Icon: "mdi:harddisk"}, math.Round(d.UsedPercent*10)/10)
			b.sensor(Spec{Key: "drive_" + idPart(d.Mount) + "_free", Name: fmt.Sprintf("Disk %s Free", d.Mount), Unit: "GB", DeviceClass: "data_size", StateClass: "measurement", Icon: "mdi:harddisk"}, math.Round(d.FreeGB*100)/100)
		}
	}
	if expose.GPU && caps.GPU {
		b.gpus(snap.GPUs)
	}
	return b.out
}

type builder struct {
	caps capabilities.PlatformCapabilities
	out  []Reading
}

func (b *builder) add(spec Spec, platform string, state any) {
	spec.Platform = platform
	b.out = append(b.out, Reading{Spec: spec, State: state})
}

func (b *builder) sensor(spec Spec, state any) {
	if state == nil {
		return
	}
	b.add(spec, "sensor", state)
}

func (b *builder) binary(spec Spec, state *bool) {
	if state == nil {
		return
	}
	b.add(spec, "binary_sensor", *state)
}

// text adds a text sensor unless the value is empty. Text longer than Home
// Assistant allows as a state is cut.
func (b *builder) text(spec Spec, value string) {
	value = strings.TrimSpace(value)
	if value == "" {
		return
	}
	if r := []rune(value); len(r) > maxStateLength {
		value = string(r[:maxStateLength])
	}
	b.add(spec, "sensor", value)
}

func (b *builder) media(m *telemetry.MediaInfo) {
	state := "idle"
	var attrs map[string]any
	if m != nil {
		if s := strings.TrimSpace(m.Status); s != "" {
			state = strings.ToLower(s)
		}
		attrs = map[string]any{"title": m.Title, "artist": m.Artist, "album": m.Album, "app_id": m.AppID}
	}
	b.out = append(b.out, Reading{
		Spec:       Spec{Key: "media_status", Name: "Media Status", Platform: "sensor", Icon: "mdi:music"},
		State:      state,
		Attributes: attrs,
	})
}

func (b *builder) gpus(gpus []telemetry.GPUInfo) {
	for _, g := range gpus {
		key := fmt.Sprintf("gpu_%d", g.Index)
		prefix := fmt.Sprintf("GPU %d", g.Index)
		if len(gpus) == 1 && g.Name != "" {
			prefix = g.Name
		}
		b.sensor(Spec{Key: key + "_usage", Name: prefix + " Usage", Unit: "%", StateClass: "measurement", Icon: "mdi:expansion-card"}, round(g.CoreUsagePercent, 1))
		b.sensor(Spec{Key: key + "_mem_pct", Name: prefix + " Memory Usage", Unit: "%", StateClass: "measurement", Icon: "mdi:memory"}, round(g.MemoryPercent, 1))
		b.sensor(Spec{Key: key + "_mem_used", Name: prefix + " Memory Used", Unit: "MB", DeviceClass: "data_size", StateClass: "measurement", Icon: "mdi:memory"}, round(g.MemoryUsedMB, 0))
		b.sensor(Spec{Key: key + "_temp", Name: prefix + " Temperature", Unit: "°C", DeviceClass: "temperature", StateClass: "measurement", Icon: "mdi:thermometer"}, round(g.TemperatureC, 1))
		b.sensor(Spec{Key: key + "_power", Name: prefix + " Power", Unit: "W", DeviceClass: "power", StateClass: "measurement", Icon: "mdi:flash"}, round(g.PowerWatts, 1))
	}
}

// round returns v rounded to the given decimals, or nil when there is no value,
// so a missing reading is skipped instead of reported as zero.
func round(v *float64, decimals int) any {
	if v == nil || math.IsNaN(*v) || math.IsInf(*v, 0) {
		return nil
	}
	scale := math.Pow(10, float64(decimals))
	return math.Round(*v*scale) / scale
}

// idPart makes a drive mount point usable inside a unique id.
func idPart(s string) string {
	s = strings.ToLower(strings.Trim(s, ":/\\"))
	if s == "" {
		return "root"
	}
	var sb strings.Builder
	for _, r := range s {
		switch {
		case r >= 'a' && r <= 'z', r >= '0' && r <= '9':
			sb.WriteRune(r)
		default:
			sb.WriteByte('_')
		}
	}
	return sb.String()
}
