package mqtt

import (
	"encoding/json"
	"fmt"
	"strings"

	"satellite/internal/capabilities"
	"satellite/internal/config"
	"satellite/internal/screenthumb"
	"satellite/internal/telemetry"
)

type DeviceInfo struct {
	Identifiers  []string `json:"identifiers"`
	Name         string   `json:"name"`
	Model        string   `json:"model"`
	Manufacturer string   `json:"manufacturer"`
	SWVersion    string   `json:"sw_version,omitempty"`
	ViaDevice    string   `json:"via_device,omitempty"`
}

type EntityAvailability struct {
	Topic         string `json:"topic"`
	ValueTemplate string `json:"value_template,omitempty"`
}

type EntityDiscoveryPayload struct {
	Component              string               `json:"-"`
	Name                   any                  `json:"name"`
	StateTopic             string               `json:"state_topic,omitempty"`
	ValueTemplate          string               `json:"value_template,omitempty"`
	UniqueID               string               `json:"unique_id"`
	Device                 DeviceInfo           `json:"device"`
	AvailabilityTopic      string               `json:"availability_topic,omitempty"`
	Availability           []EntityAvailability `json:"availability,omitempty"`
	AvailabilityMode       string               `json:"availability_mode,omitempty"`
	UnitOfMeasurement      string               `json:"unit_of_measurement,omitempty"`
	DeviceClass            string               `json:"device_class,omitempty"`
	StateClass             string               `json:"state_class,omitempty"`
	PayloadOn              string               `json:"payload_on,omitempty"`
	PayloadOff             string               `json:"payload_off,omitempty"`
	CommandTopic           string               `json:"command_topic,omitempty"`
	PayloadPress           string               `json:"payload_press,omitempty"`
	PayloadPlay            string               `json:"payload_play,omitempty"`
	PayloadPause           string               `json:"payload_pause,omitempty"`
	PayloadStop            string               `json:"payload_stop,omitempty"`
	PayloadNext            string               `json:"payload_next,omitempty"`
	PayloadPrevious        string               `json:"payload_previous,omitempty"`
	JSONAttributesTopic    string               `json:"json_attributes_topic,omitempty"`
	JSONAttributesTemplate string               `json:"json_attributes_template,omitempty"`
	Icon                   string               `json:"icon,omitempty"`
	ImageTopic             string               `json:"image_topic,omitempty"`
	ContentType            string               `json:"content_type,omitempty"`
}

// Seams so tests can control which drives and GPUs discovery sees.
var (
	listDrives = telemetry.GetAllDrives
	listGPUs   = telemetry.GetGPUInfo
)

// discoveryID makes s safe for a Home Assistant discovery topic segment,
// which only allows letters, digits, underscore and hyphen.
func discoveryID(s string) string {
	var b strings.Builder
	for _, r := range s {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '_' || r == '-' {
			b.WriteRune(r)
		} else {
			b.WriteByte('_')
		}
	}
	return b.String()
}

// driveKey turns a mount point into a stable entity key: "C:" -> "c",
// "/" -> "root", "/mnt/data" -> "mnt_data".
func driveKey(mount string) string {
	clean := strings.ToLower(strings.Trim(mount, ":/\\"))
	if clean == "" {
		return "root"
	}
	return discoveryID(clean)
}

func ScreenThumbnailTopic(topicPrefix, nodeID string) string {
	return DisplayThumbnailTopic(topicPrefix, nodeID, 0)
}

func DisplayThumbnailTopic(topicPrefix, nodeID string, display int) string {
	if topicPrefix == "" {
		topicPrefix = "satellite"
	}
	return fmt.Sprintf("%s/%s/%s", topicPrefix, nodeID, screenthumb.DisplayKey(display))
}

type DiscoveryItem struct {
	Key       string
	Topic     string
	Payload   []byte
	ShouldRun bool
}

func GetAllDiscoveryItems(cfg config.Config, hasBattery bool, platformCaps ...capabilities.PlatformCapabilities) []DiscoveryItem {
	var caps capabilities.PlatformCapabilities
	if len(platformCaps) > 0 {
		caps = platformCaps[0]
	} else {
		caps = capabilities.Detect()
	}
	isCap := func(f string) bool {
		return caps.IsSupported(f)
	}
	nodeID := cfg.NodeID
	topicPrefix := cfg.MQTT.TopicPrefix
	if topicPrefix == "" {
		topicPrefix = "satellite"
	}

	device := DeviceInfo{
		Identifiers:  []string{"satellite_" + nodeID},
		Name:         "Satellite " + nodeID,
		Model:        "Satellite Agent",
		Manufacturer: "Antigravity",
		SWVersion:    config.Version,
	}

	stateTopic := fmt.Sprintf("%s/%s/state", topicPrefix, nodeID)
	availTopic := fmt.Sprintf("%s/%s/status", topicPrefix, nodeID)
	commandTopic := fmt.Sprintf("%s/%s/command", topicPrefix, nodeID)
	thumbTopic := ScreenThumbnailTopic(topicPrefix, nodeID)

	definitions := []struct {
		Key       string
		ShouldRun bool
		Payload   EntityDiscoveryPayload
	}{
		{
			Key:       "device_summary",
			ShouldRun: cfg.Expose.DeviceSummary,
			Payload: EntityDiscoveryPayload{
				Component:              "sensor",
				Name:                   nil,
				StateTopic:             stateTopic,
				ValueTemplate:          "{{ 'Locked' if value_json.session_locked | default(false) else ('Active' if value_json.user_active else 'Idle') if value_json.user_active is defined else 'Online' }}",
				JSONAttributesTopic:    stateTopic,
				JSONAttributesTemplate: summaryAttributesTemplate,
				UniqueID:               nodeID + "_device_summary",
				Device:                 device,
				AvailabilityTopic:      availTopic,
				Icon:                   "mdi:desktop-tower-monitor",
			},
		},
		{
			Key:       "icue_rgb",
			ShouldRun: cfg.Expose.ICUERGB && isCap("icue_rgb"),
			Payload: EntityDiscoveryPayload{
				Component:              "sensor",
				Name:                   "iCUE RGB Devices",
				StateTopic:             stateTopic,
				ValueTemplate:          "{{ value_json.rgb.devices | count if value_json.rgb is defined else 0 }}",
				JSONAttributesTopic:    stateTopic,
				JSONAttributesTemplate: "{{ value_json.rgb | default({'status': 'unavailable', 'devices': []}) | tojson }}",
				UniqueID:               nodeID + "_icue_rgb",
				Device:                 device,
				AvailabilityTopic:      availTopic,
				Icon:                   "mdi:led-strip-variant",
			},
		},
		{
			Key:       "cpu",
			ShouldRun: cfg.Expose.CPU && isCap("cpu"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "CPU Usage",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.cpu_percent }}",
				UniqueID:          nodeID + "_cpu",
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "%",
				StateClass:        "measurement",
				Icon:              "mdi:cpu-64-bit",
			},
		},
		{
			Key:       "memory_percent",
			ShouldRun: cfg.Expose.Memory && isCap("memory"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Memory Usage",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.memory_percent }}",
				UniqueID:          nodeID + "_memory_percent",
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "%",
				StateClass:        "measurement",
				Icon:              "mdi:memory",
			},
		},
		{
			Key:       "memory_used",
			ShouldRun: cfg.Expose.Memory && isCap("memory"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Memory Used",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.memory_used_gb }}",
				UniqueID:          nodeID + "_memory_used",
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "GB",
				DeviceClass:       "data_size",
				StateClass:        "measurement",
				Icon:              "mdi:memory",
			},
		},
		{
			Key:       "network_rx",
			ShouldRun: cfg.Expose.Network && isCap("network"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Network Download",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.network_rx_kbs }}",
				UniqueID:          nodeID + "_network_rx",
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "kB/s",
				DeviceClass:       "data_rate",
				StateClass:        "measurement",
				Icon:              "mdi:download-network",
			},
		},
		{
			Key:       "network_tx",
			ShouldRun: cfg.Expose.Network && isCap("network"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Network Upload",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.network_tx_kbs }}",
				UniqueID:          nodeID + "_network_tx",
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "kB/s",
				DeviceClass:       "data_rate",
				StateClass:        "measurement",
				Icon:              "mdi:upload-network",
			},
		},
		{
			Key:       "last_boot",
			ShouldRun: cfg.Expose.Uptime && isCap("uptime"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Last boot",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.last_boot if value_json.last_boot is defined else None }}",
				UniqueID:          nodeID + "_last_boot",
				Device:            device,
				AvailabilityTopic: availTopic,
				DeviceClass:       "timestamp",
				Icon:              "mdi:restart",
			},
		},
		{
			// Retired: replaced by "last_boot", which does not change on every report.
			// Listed so the retained discovery message of older versions is cleared.
			Key:       "uptime",
			ShouldRun: false,
			Payload: EntityDiscoveryPayload{
				Component: "sensor",
				UniqueID:  nodeID + "_uptime",
			},
		},
		{
			Key:       "user_idle",
			ShouldRun: cfg.Expose.UserPresence && isCap("user_presence"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "User Idle Time",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.user_idle_seconds }}",
				UniqueID:          nodeID + "_user_idle",
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "s",
				DeviceClass:       "duration",
				StateClass:        "measurement",
				Icon:              "mdi:account-clock",
			},
		},
		{
			Key:       "user_active",
			ShouldRun: cfg.Expose.UserPresence && isCap("user_presence"),
			Payload: EntityDiscoveryPayload{
				Component:         "binary_sensor",
				Name:              "User Active",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ 'ON' if value_json.user_active else 'OFF' }}",
				UniqueID:          nodeID + "_user_active",
				Device:            device,
				AvailabilityTopic: availTopic,
				DeviceClass:       "occupancy",
				PayloadOn:         "ON",
				PayloadOff:        "OFF",
				Icon:              "mdi:account-check",
			},
		},
		{
			Key:       "session_locked",
			ShouldRun: cfg.Expose.SessionLock && isCap("session_lock"),
			Payload: EntityDiscoveryPayload{
				Component:         "binary_sensor",
				Name:              "Workstation Locked",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ 'ON' if not value_json.session_locked else 'OFF' }}",
				UniqueID:          nodeID + "_session_locked",
				Device:            device,
				AvailabilityTopic: availTopic,
				DeviceClass:       "lock",
				PayloadOn:         "ON",
				PayloadOff:        "OFF",
				Icon:              "mdi:lock",
			},
		},
		{
			Key:       "microphone",
			ShouldRun: cfg.Expose.Microphone && isCap("microphone"),
			Payload: EntityDiscoveryPayload{
				Component:         "binary_sensor",
				Name:              "Microphone Active",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ 'ON' if value_json.microphone_in_use else 'OFF' }}",
				UniqueID:          nodeID + "_mic_active",
				Device:            device,
				AvailabilityTopic: availTopic,
				DeviceClass:       "sound",
				PayloadOn:         "ON",
				PayloadOff:        "OFF",
				Icon:              "mdi:microphone",
			},
		},
		{
			Key:       "fullscreen",
			ShouldRun: cfg.Expose.Fullscreen && isCap("fullscreen"),
			Payload: EntityDiscoveryPayload{
				Component:         "binary_sensor",
				Name:              "Fullscreen Active",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ 'ON' if value_json.fullscreen_active else 'OFF' }}",
				UniqueID:          nodeID + "_fullscreen",
				Device:            device,
				AvailabilityTopic: availTopic,
				DeviceClass:       "running",
				PayloadOn:         "ON",
				PayloadOff:        "OFF",
				Icon:              "mdi:fullscreen",
			},
		},
		{
			Key:       "system_theme",
			ShouldRun: cfg.Expose.SystemTheme && isCap("system_theme"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "System Theme",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.system_theme }}",
				UniqueID:          nodeID + "_theme",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:theme-light-dark",
			},
		},
		{
			Key:       "local_ip",
			ShouldRun: cfg.Expose.LocalIP && isCap("local_ip"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Local IP",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.local_ip }}",
				UniqueID:          nodeID + "_local_ip",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:ip-network",
			},
		},
		{
			Key:       "battery",
			ShouldRun: cfg.Expose.Battery && hasBattery && isCap("battery"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Battery Level",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.battery_percent }}",
				UniqueID:          nodeID + "_battery",
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "%",
				DeviceClass:       "battery",
				StateClass:        "measurement",
			},
		},
		{
			Key:       "power_plugged",
			ShouldRun: cfg.Expose.Battery && hasBattery && isCap("battery"),
			Payload: EntityDiscoveryPayload{
				Component:         "binary_sensor",
				Name:              "Power Connected",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ 'ON' if value_json.power_plugged else 'OFF' }}",
				UniqueID:          nodeID + "_power_plugged",
				Device:            device,
				AvailabilityTopic: availTopic,
				DeviceClass:       "plug",
				PayloadOn:         "ON",
				PayloadOff:        "OFF",
			},
		},
		{
			Key:       "active_window",
			ShouldRun: cfg.Expose.ActiveWindow && isCap("active_window"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Active Window",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.active_process }}",
				UniqueID:          nodeID + "_active_window",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:application",
			},
		},
		{
			Key:       "window_title",
			ShouldRun: cfg.Expose.WindowTitle && isCap("active_window"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Window Title",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.active_window_title }}",
				UniqueID:          nodeID + "_window_title",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:card-text-outline",
			},
		},
		{
			Key:       "update_pending",
			ShouldRun: cfg.Expose.UpdatePending && isCap("update_pending"),
			Payload: EntityDiscoveryPayload{
				Component:         "binary_sensor",
				Name:              "Reboot Pending",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ 'ON' if value_json.update_pending else 'OFF' }}",
				UniqueID:          nodeID + "_update_pending",
				Device:            device,
				AvailabilityTopic: availTopic,
				DeviceClass:       "problem",
				PayloadOn:         "ON",
				PayloadOff:        "OFF",
				Icon:              "mdi:restart-alert",
			},
		},
		{
			Key:       "media_player",
			ShouldRun: cfg.Expose.MediaControl && isCap("media_control"),
			Payload: EntityDiscoveryPayload{
				Component:              "media_player",
				Name:                   "Media Player",
				StateTopic:             stateTopic,
				ValueTemplate:          "{{ value_json.media.status if value_json.media is defined else 'idle' }}",
				CommandTopic:           commandTopic,
				PayloadPlay:            "media_play",
				PayloadPause:           "media_pause",
				PayloadStop:            "media_stop",
				PayloadNext:            "media_next",
				PayloadPrevious:        "media_prev",
				JSONAttributesTopic:    stateTopic,
				JSONAttributesTemplate: "{{ value_json.media | default({}) | to_json }}",
				UniqueID:               nodeID + "_media_player",
				Device:                 device,
				AvailabilityTopic:      availTopic,
				Icon:                   "mdi:music",
			},
		},
		{
			Key:       "media_play_pause",
			ShouldRun: cfg.Expose.MediaCommandsEnabled() && isCap("media_control"),
			Payload: EntityDiscoveryPayload{
				Component:         "button",
				Name:              "Media Play / Pause",
				CommandTopic:      commandTopic,
				PayloadPress:      "media_play_pause",
				UniqueID:          nodeID + "_media_play_pause",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:play-pause",
			},
		},
		{
			Key:       "media_next",
			ShouldRun: cfg.Expose.MediaCommandsEnabled() && isCap("media_control"),
			Payload: EntityDiscoveryPayload{
				Component:         "button",
				Name:              "Media Next Track",
				CommandTopic:      commandTopic,
				PayloadPress:      "media_next",
				UniqueID:          nodeID + "_media_next",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:skip-next",
			},
		},
		{
			Key:       "media_prev",
			ShouldRun: cfg.Expose.MediaCommandsEnabled() && isCap("media_control"),
			Payload: EntityDiscoveryPayload{
				Component:         "button",
				Name:              "Media Previous Track",
				CommandTopic:      commandTopic,
				PayloadPress:      "media_prev",
				UniqueID:          nodeID + "_media_previous",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:skip-previous",
			},
		},
		{
			Key:       "volume_mute",
			ShouldRun: cfg.Expose.MediaCommandsEnabled() && isCap("audio_output"),
			Payload: EntityDiscoveryPayload{
				Component:         "button",
				Name:              "Media Mute / Unmute",
				CommandTopic:      commandTopic,
				PayloadPress:      "volume_mute",
				UniqueID:          nodeID + "_volume_mute",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:volume-mute",
			},
		},
		{
			Key:       "volume_up",
			ShouldRun: cfg.Expose.MediaCommandsEnabled() && isCap("audio_output"),
			Payload: EntityDiscoveryPayload{
				Component:         "button",
				Name:              "Volume Up",
				CommandTopic:      commandTopic,
				PayloadPress:      "volume_up",
				UniqueID:          nodeID + "_volume_up",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:volume-high",
			},
		},
		{
			Key:       "volume_down",
			ShouldRun: cfg.Expose.MediaCommandsEnabled() && isCap("audio_output"),
			Payload: EntityDiscoveryPayload{
				Component:         "button",
				Name:              "Volume Down",
				CommandTopic:      commandTopic,
				PayloadPress:      "volume_down",
				UniqueID:          nodeID + "_volume_down",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:volume-low",
			},
		},
		{
			Key:       "remote_lock",
			ShouldRun: cfg.Expose.RemoteLock && isCap("remote_lock"),
			Payload: EntityDiscoveryPayload{
				Component:         "button",
				Name:              "Lock Workstation",
				CommandTopic:      commandTopic,
				PayloadPress:      "LOCK",
				UniqueID:          nodeID + "_lock",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:lock",
			},
		},
		{
			Key:       "webcam",
			ShouldRun: cfg.Expose.Webcam && isCap("webcam"),
			Payload: EntityDiscoveryPayload{
				Component:              "binary_sensor",
				Name:                   "Webcam Active",
				StateTopic:             stateTopic,
				ValueTemplate:          "{{ 'ON' if value_json.webcam_in_use else 'OFF' }}",
				UniqueID:               nodeID + "_webcam_active",
				Device:                 device,
				AvailabilityTopic:      availTopic,
				DeviceClass:            "running",
				PayloadOn:              "ON",
				PayloadOff:             "OFF",
				JSONAttributesTopic:    stateTopic,
				JSONAttributesTemplate: "{{ {'active_app': value_json.webcam_active_app} | to_json if value_json.webcam_active_app is defined else '{}' }}",
				Icon:                   "mdi:webcam",
			},
		},
		{
			Key:       "audio_output",
			ShouldRun: cfg.Expose.AudioOutput && isCap("audio_output"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Audio Output Device",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.audio_output_name }}",
				UniqueID:          nodeID + "_audio_output",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:speaker",
			},
		},
		{
			Key:       "wifi_ssid",
			ShouldRun: cfg.Expose.Wifi && isCap("wifi"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Network SSID",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.wifi_ssid }}",
				UniqueID:          nodeID + "_wifi_ssid",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:wifi",
			},
		},
		{
			Key:       "wifi_signal",
			ShouldRun: cfg.Expose.Wifi && isCap("wifi"),
			Payload: EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              "Wi-Fi Signal Strength",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ value_json.wifi_signal_percent }}",
				UniqueID:          nodeID + "_wifi_signal",
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "%",
				DeviceClass:       "signal_strength",
				StateClass:        "measurement",
				Icon:              "mdi:wifi-strength-4",
			},
		},
		{
			Key:       "display_state",
			ShouldRun: cfg.Expose.DisplayState && isCap("display_state"),
			Payload: EntityDiscoveryPayload{
				Component:         "binary_sensor",
				Name:              "Display Power",
				StateTopic:        stateTopic,
				ValueTemplate:     "{{ 'ON' if value_json.display_powered else 'OFF' }}",
				UniqueID:          nodeID + "_display_power",
				Device:            device,
				AvailabilityTopic: availTopic,
				DeviceClass:       "power",
				PayloadOn:         "ON",
				PayloadOff:        "OFF",
				Icon:              "mdi:monitor",
			},
		},
		{
			Key:       "display_sleep",
			ShouldRun: cfg.Expose.DisplayState && isCap("display_state"),
			Payload: EntityDiscoveryPayload{
				Component:         "button",
				Name:              "Sleep Displays",
				CommandTopic:      commandTopic,
				PayloadPress:      "display_sleep",
				UniqueID:          nodeID + "_sleep_displays",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:monitor-off",
			},
		},
		{
			Key:       "screen_thumbnail",
			ShouldRun: cfg.Expose.ScreenThumbnail && isCap("screen_thumbnail") && screenthumb.DisplaySelected(cfg.ScreenThumbnailDisplays, 0),
			Payload: EntityDiscoveryPayload{
				Component:         "image",
				Name:              "Screen Thumbnail",
				ImageTopic:        thumbTopic,
				ContentType:       screenthumb.ContentType,
				UniqueID:          nodeID + "_screen_thumbnail",
				Device:            device,
				AvailabilityTopic: availTopic,
				Icon:              "mdi:monitor-screenshot",
			},
		},
	}

	var items []DiscoveryItem
	for id := 1; id <= screenthumb.MaxDisplays; id++ {
		key := screenthumb.DisplayKey(id)
		topic := fmt.Sprintf("homeassistant/image/%s/%s/config", discoveryID(nodeID), discoveryID(nodeID+"_"+key))
		enabled := cfg.Expose.ScreenThumbnail && isCap("screen_thumbnail") && screenthumb.DisplaySelected(cfg.ScreenThumbnailDisplays, id)
		var payload []byte
		if enabled {
			payload, _ = json.Marshal(EntityDiscoveryPayload{
				Component: "image", Name: fmt.Sprintf("Screen Thumbnail Display %d", id),
				ImageTopic: DisplayThumbnailTopic(topicPrefix, nodeID, id), ContentType: screenthumb.ContentType,
				UniqueID: nodeID + "_" + key, Device: device, AvailabilityTopic: availTopic,
				Icon: "mdi:monitor-screenshot",
			})
		}
		items = append(items, DiscoveryItem{Key: key, Topic: topic, Payload: payload, ShouldRun: enabled})
	}
	for _, def := range definitions {
		if def.Payload.PayloadPress != "" && (strings.HasPrefix(def.Payload.PayloadPress, "media_") || strings.HasPrefix(def.Payload.PayloadPress, "volume_")) {
			def.ShouldRun = def.ShouldRun && cfg.Expose.MediaActionAllowed(def.Payload.PayloadPress)
		}
		if def.Key == "media_player" {
			if !cfg.Expose.MediaActionAllowed("media_play") {
				def.Payload.PayloadPlay = ""
				def.Payload.PayloadPause = ""
			}
			if !cfg.Expose.MediaActionAllowed("media_stop") {
				def.Payload.PayloadStop = ""
			}
			if !cfg.Expose.MediaActionAllowed("media_next") {
				def.Payload.PayloadNext = ""
			}
			if !cfg.Expose.MediaActionAllowed("media_prev") {
				def.Payload.PayloadPrevious = ""
			}
		}
		topic := fmt.Sprintf("homeassistant/%s/%s/%s/config", def.Payload.Component, discoveryID(nodeID), discoveryID(def.Payload.UniqueID))
		var b []byte
		if def.ShouldRun {
			b, _ = json.Marshal(def.Payload)
		}
		items = append(items, DiscoveryItem{
			Key:       def.Key,
			Topic:     topic,
			Payload:   b,
			ShouldRun: def.ShouldRun,
		})
	}

	if cfg.Expose.Storage && isCap("storage") {
		drives := listDrives()
		for _, d := range drives {
			cleanMount := driveKey(d.Mount)
			dTopic := fmt.Sprintf("homeassistant/sensor/%s/%s_drive_%s_pct/config", discoveryID(nodeID), discoveryID(nodeID), cleanMount)
			payload := EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              fmt.Sprintf("Disk %s Usage", d.Mount),
				StateTopic:        stateTopic,
				ValueTemplate:     fmt.Sprintf("{{ (value_json.drives | selectattr('mount', 'equalto', '%s') | map(attribute='used_percent') | first) if value_json.drives is defined else None }}", strings.ReplaceAll(d.Mount, "'", "\\'")),
				UniqueID:          fmt.Sprintf("%s_drive_%s_pct", nodeID, cleanMount),
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "%",
				StateClass:        "measurement",
				Icon:              "mdi:harddisk",
			}
			b, _ := json.Marshal(payload)
			items = append(items, DiscoveryItem{
				Key:       "drive_" + cleanMount,
				Topic:     dTopic,
				Payload:   b,
				ShouldRun: true,
			})
			freeTopic := fmt.Sprintf("homeassistant/sensor/%s/%s_drive_%s_free/config", discoveryID(nodeID), discoveryID(nodeID), cleanMount)
			freePayload := EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              fmt.Sprintf("Disk %s Free", d.Mount),
				StateTopic:        stateTopic,
				ValueTemplate:     fmt.Sprintf("{{ (value_json.drives | selectattr('mount', 'equalto', '%s') | map(attribute='free_gb') | first) if value_json.drives is defined else None }}", strings.ReplaceAll(d.Mount, "'", "\\'")),
				UniqueID:          fmt.Sprintf("%s_drive_%s_free", nodeID, cleanMount),
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "GB",
				DeviceClass:       "data_size",
				StateClass:        "measurement",
				Icon:              "mdi:harddisk",
			}
			bFree, _ := json.Marshal(freePayload)
			items = append(items, DiscoveryItem{
				Key:       "drive_" + cleanMount + "_free",
				Topic:     freeTopic,
				Payload:   bFree,
				ShouldRun: true,
			})
		}
	}

	if cfg.Expose.GPU && isCap("gpu") {
		gpus := listGPUs(cfg.Expose.NvidiaNVML)
		for _, g := range gpus {
			gpuKey := fmt.Sprintf("gpu_%d", g.Index)
			namePrefix := fmt.Sprintf("GPU %d", g.Index)
			if len(gpus) == 1 && g.Name != "" {
				namePrefix = g.Name
			}

			usageTopic := fmt.Sprintf("homeassistant/sensor/%s/%s_%s_usage/config", discoveryID(nodeID), discoveryID(nodeID), gpuKey)
			usagePayload := EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              fmt.Sprintf("%s Usage", namePrefix),
				StateTopic:        stateTopic,
				ValueTemplate:     fmt.Sprintf("{{ (value_json.gpus | selectattr('index', 'equalto', %d) | map(attribute='core_usage_percent') | first) if value_json.gpus is defined else None }}", g.Index),
				UniqueID:          fmt.Sprintf("%s_%s_usage", nodeID, gpuKey),
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "%",
				StateClass:        "measurement",
				Icon:              "mdi:expansion-card",
			}
			bUsage, _ := json.Marshal(usagePayload)
			items = append(items, DiscoveryItem{
				Key:       gpuKey + "_usage",
				Topic:     usageTopic,
				Payload:   bUsage,
				ShouldRun: true,
			})

			memPctTopic := fmt.Sprintf("homeassistant/sensor/%s/%s_%s_mem_pct/config", discoveryID(nodeID), discoveryID(nodeID), gpuKey)
			memPctPayload := EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              fmt.Sprintf("%s Memory Usage", namePrefix),
				StateTopic:        stateTopic,
				ValueTemplate:     fmt.Sprintf("{{ (value_json.gpus | selectattr('index', 'equalto', %d) | map(attribute='memory_percent') | first) if value_json.gpus is defined else None }}", g.Index),
				UniqueID:          fmt.Sprintf("%s_%s_mem_pct", nodeID, gpuKey),
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "%",
				StateClass:        "measurement",
				Icon:              "mdi:memory",
			}
			bMemPct, _ := json.Marshal(memPctPayload)
			items = append(items, DiscoveryItem{
				Key:       gpuKey + "_mem_pct",
				Topic:     memPctTopic,
				Payload:   bMemPct,
				ShouldRun: true,
			})

			memUsedTopic := fmt.Sprintf("homeassistant/sensor/%s/%s_%s_mem_used/config", discoveryID(nodeID), discoveryID(nodeID), gpuKey)
			memUsedPayload := EntityDiscoveryPayload{
				Component:         "sensor",
				Name:              fmt.Sprintf("%s Memory Used", namePrefix),
				StateTopic:        stateTopic,
				ValueTemplate:     fmt.Sprintf("{{ (value_json.gpus | selectattr('index', 'equalto', %d) | map(attribute='memory_used_mb') | first) if value_json.gpus is defined else None }}", g.Index),
				UniqueID:          fmt.Sprintf("%s_%s_mem_used", nodeID, gpuKey),
				Device:            device,
				AvailabilityTopic: availTopic,
				UnitOfMeasurement: "MB",
				DeviceClass:       "data_size",
				StateClass:        "measurement",
				Icon:              "mdi:memory",
			}
			bMemUsed, _ := json.Marshal(memUsedPayload)
			items = append(items, DiscoveryItem{
				Key:       gpuKey + "_mem_used",
				Topic:     memUsedTopic,
				Payload:   bMemUsed,
				ShouldRun: true,
			})

			if g.TemperatureC != nil {
				tempTopic := fmt.Sprintf("homeassistant/sensor/%s/%s_%s_temp/config", discoveryID(nodeID), discoveryID(nodeID), gpuKey)
				tempPayload := EntityDiscoveryPayload{
					Component:         "sensor",
					Name:              fmt.Sprintf("%s Temperature", namePrefix),
					StateTopic:        stateTopic,
					ValueTemplate:     fmt.Sprintf("{{ (value_json.gpus | selectattr('index', 'equalto', %d) | map(attribute='temperature_c') | first) if value_json.gpus is defined else None }}", g.Index),
					UniqueID:          fmt.Sprintf("%s_%s_temp", nodeID, gpuKey),
					Device:            device,
					AvailabilityTopic: availTopic,
					UnitOfMeasurement: "°C",
					DeviceClass:       "temperature",
					StateClass:        "measurement",
					Icon:              "mdi:thermometer",
				}
				bTemp, _ := json.Marshal(tempPayload)
				items = append(items, DiscoveryItem{
					Key:       gpuKey + "_temp",
					Topic:     tempTopic,
					Payload:   bTemp,
					ShouldRun: true,
				})
			}

			if g.PowerWatts != nil {
				powerTopic := fmt.Sprintf("homeassistant/sensor/%s/%s_%s_power/config", discoveryID(nodeID), discoveryID(nodeID), gpuKey)
				powerPayload := EntityDiscoveryPayload{
					Component:         "sensor",
					Name:              fmt.Sprintf("%s Power", namePrefix),
					StateTopic:        stateTopic,
					ValueTemplate:     fmt.Sprintf("{{ (value_json.gpus | selectattr('index', 'equalto', %d) | map(attribute='power_watts') | first) if value_json.gpus is defined else None }}", g.Index),
					UniqueID:          fmt.Sprintf("%s_%s_power", nodeID, gpuKey),
					Device:            device,
					AvailabilityTopic: availTopic,
					UnitOfMeasurement: "W",
					DeviceClass:       "power",
					StateClass:        "measurement",
					Icon:              "mdi:flash",
				}
				bPower, _ := json.Marshal(powerPayload)
				items = append(items, DiscoveryItem{
					Key:       gpuKey + "_power",
					Topic:     powerTopic,
					Payload:   bPower,
					ShouldRun: true,
				})
			}
		}
	}

	return items
}

const summaryAttributesTemplate = `{% set d = device_id(this.entity_id) if this is defined else none %}{% set images = device_entities(d) | select('match', '^image[.]') | sort | list if d else [] %}{% set picture = state_attr(images[0], 'entity_picture') if value_json.summary_thumbnail_available | default(false) and images | count > 0 else none %}{{ dict(value_json, entity_picture=picture) | to_json }}`
