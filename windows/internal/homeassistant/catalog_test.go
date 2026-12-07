package homeassistant

import (
	"reflect"
	"sort"
	"strings"
	"testing"
	"time"

	"satellite/internal/capabilities"
	"satellite/internal/config"
	"satellite/internal/telemetry"
)

func allCaps() capabilities.PlatformCapabilities {
	var c capabilities.PlatformCapabilities
	v := reflect.ValueOf(&c).Elem()
	for i := 0; i < v.NumField(); i++ {
		if v.Field(i).Kind() == reflect.Bool {
			v.Field(i).SetBool(true)
		}
	}
	return c
}

func allExposed() config.ExposeConfig {
	var e config.ExposeConfig
	v := reflect.ValueOf(&e).Elem()
	for i := 0; i < v.NumField(); i++ {
		if v.Field(i).Kind() == reflect.Bool {
			v.Field(i).SetBool(true)
		}
	}
	return e
}

func f(v float64) *float64 { return &v }
func i(v int) *int         { return &v }
func u(v uint64) *uint64   { return &v }
func b(v bool) *bool       { return &v }

func fullSnapshot() telemetry.Snapshot {
	return telemetry.Snapshot{
		CPUPercent: f(12.345), MemoryPercent: f(55.55), MemoryUsedGB: f(8.126), MemoryTotalGB: f(16),
		NetworkRxKBs: f(100.04), NetworkTxKBs: f(5),
		UptimeSeconds: u(7200), LastBoot: "2026-12-07T08:00:00Z", UserIdleSeconds: u(30), UserActive: b(true), SessionLocked: b(false),
		MicrophoneInUse: b(true), FullscreenActive: b(false), SystemTheme: "dark", LocalIP: "192.168.1.5",
		HasBattery: true, BatteryPercent: i(80), PowerPlugged: b(true),
		ActiveProcess: "code.exe", ActiveWindowTitle: "main.go", UpdatePending: b(false),
		Media:       &telemetry.MediaInfo{Status: "Playing", Title: "Song", Artist: "Band", Album: "LP", AppID: "spotify"},
		WebcamInUse: b(false), AudioOutputName: "Speakers", WifiSSID: "Home", WifiSignalPercent: i(77), DisplayPowered: b(true),
		Drives: []telemetry.DiskInfo{{Mount: "C:", UsedPercent: 61.26, TotalGB: 500, FreeGB: 193.7}, {Mount: "/mnt/data", UsedPercent: 5, FreeGB: 95.123}},
		GPUs: []telemetry.GPUInfo{{Index: 0, Name: "RTX 4090", CoreUsagePercent: f(40.04), MemoryPercent: f(20), MemoryUsedMB: f(4096.4),
			TemperatureC: f(61.5), PowerWatts: f(180.26)}},
	}
}

func byKey(readings []Reading) map[string]Reading {
	m := map[string]Reading{}
	for _, r := range readings {
		m[r.Spec.Key] = r
	}
	return m
}

func keysOf(readings []Reading) []string {
	var k []string
	for _, r := range readings {
		k = append(k, r.Spec.Key)
	}
	sort.Strings(k)
	return k
}

func TestReadingsCoverEverySensorWhenEverythingIsOn(t *testing.T) {
	readings := Readings(fullSnapshot(), allExposed(), allCaps())
	want := []string{
		"active_window", "audio_output", "battery", "cpu", "display_state", "drive_c_free", "drive_c_pct", "drive_mnt_data_free", "drive_mnt_data_pct", "fullscreen",
		"gpu_0_mem_pct", "gpu_0_mem_used", "gpu_0_power", "gpu_0_temp", "gpu_0_usage", "last_boot", "local_ip", "media_status", "memory_percent",
		"memory_used", "microphone", "network_rx", "network_tx", "power_plugged", "session_locked", "system_theme", "update_pending",
		"user_active", "user_idle", "webcam", "wifi_signal", "wifi_ssid", "window_title",
	}
	if got := keysOf(readings); !reflect.DeepEqual(got, want) {
		t.Fatalf("entities changed. Unique ids are permanent in Home Assistant, so changing them is a breaking change.\ngot  %v\nwant %v", got, want)
	}
}

func TestReadingsAreWellFormedForHomeAssistant(t *testing.T) {
	seen := map[string]bool{}
	for _, r := range Readings(fullSnapshot(), allExposed(), allCaps()) {
		s := r.Spec
		if seen[s.Key] {
			t.Errorf("duplicate unique id %s", s.Key)
		}
		seen[s.Key] = true
		if s.Name == "" {
			t.Errorf("%s has no name", s.Key)
		}
		if s.Platform != "sensor" && s.Platform != "binary_sensor" {
			t.Errorf("%s: platform %q cannot be created through the mobile app webhook", s.Key, s.Platform)
		}
		if _, isBool := r.State.(bool); isBool != (s.Platform == "binary_sensor") {
			t.Errorf("%s: state %v (%T) does not fit platform %s", s.Key, r.State, r.State, s.Platform)
		}
		if str, ok := r.State.(string); ok {
			lower := strings.ToLower(str)
			if lower == "unavailable" || lower == "unknown" || str == "" {
				t.Errorf("%s: %q is reserved or empty", s.Key, str)
			}
			if s.Unit != "" || s.StateClass != "" {
				t.Errorf("%s: a text state on a sensor with a unit or state class is rejected by Home Assistant", s.Key)
			}
		}
		if s.Unit == "" && s.StateClass != "" {
			t.Errorf("%s: a state class needs a unit", s.Key)
		}
		if strings.ContainsAny(s.Key, " :/\\.") || s.Key != strings.ToLower(s.Key) {
			t.Errorf("%s is not a clean unique id", s.Key)
		}
	}
}

func TestReadingValues(t *testing.T) {
	m := byKey(Readings(fullSnapshot(), allExposed(), allCaps()))
	checks := map[string]any{
		"cpu": 12.3, "memory_percent": 55.6, "memory_used": 8.13, "network_rx": 100.0, "network_tx": 5.0, "last_boot": "2026-12-07T08:00:00Z",
		"user_idle": uint64(30), "user_active": true, "microphone": true, "fullscreen": false, "system_theme": "dark",
		"local_ip": "192.168.1.5", "battery": 80, "power_plugged": true, "active_window": "code.exe", "window_title": "main.go",
		"update_pending": false, "webcam": false, "audio_output": "Speakers", "wifi_ssid": "Home", "wifi_signal": 77, "display_state": true,
		"drive_c_pct": 61.3, "drive_c_free": 193.7, "drive_mnt_data_pct": 5.0, "drive_mnt_data_free": 95.12, "gpu_0_usage": 40.0, "gpu_0_mem_pct": 20.0, "gpu_0_mem_used": 4096.0,
		"gpu_0_temp": 61.5, "gpu_0_power": 180.3, "media_status": "playing",
	}
	for key, want := range checks {
		if got := m[key].State; got != want {
			t.Errorf("%s = %v (%T), want %v (%T)", key, got, got, want, want)
		}
	}
	// Home Assistant's "lock" device class reads ON as unlocked.
	if m["session_locked"].State != true {
		t.Errorf("an unlocked session must read ON, got %v", m["session_locked"].State)
	}
	locked := fullSnapshot()
	locked.SessionLocked = b(true)
	if byKey(Readings(locked, allExposed(), allCaps()))["session_locked"].State != false {
		t.Error("a locked session must read OFF")
	}
	if got := m["media_status"].Attributes; got["title"] != "Song" || got["artist"] != "Band" || got["album"] != "LP" || got["app_id"] != "spotify" {
		t.Errorf("media attributes: %v", got)
	}
	if name := m["gpu_0_usage"].Spec.Name; name != "RTX 4090 Usage" {
		t.Errorf("a single GPU is named after the card, got %q", name)
	}
}

func TestMediaWithNothingPlayingIsIdle(t *testing.T) {
	snap := fullSnapshot()
	snap.Media = nil
	r := byKey(Readings(snap, allExposed(), allCaps()))["media_status"]
	if r.State != "idle" || len(r.Attributes) != 0 {
		t.Errorf("got %v %v", r.State, r.Attributes)
	}
}

func TestSeveralGPUsAreNumbered(t *testing.T) {
	snap := telemetry.Snapshot{GPUs: []telemetry.GPUInfo{
		{Index: 0, Name: "A", CoreUsagePercent: f(1)}, {Index: 1, Name: "B", CoreUsagePercent: f(2)}}}
	m := byKey(Readings(snap, config.ExposeConfig{GPU: true}, allCaps()))
	if m["gpu_0_usage"].Spec.Name != "GPU 0 Usage" || m["gpu_1_usage"].Spec.Name != "GPU 1 Usage" {
		t.Errorf("names: %q, %q", m["gpu_0_usage"].Spec.Name, m["gpu_1_usage"].Spec.Name)
	}
}

func TestMissingValuesAreLeftOutNotReportedAsZeroOrUnknown(t *testing.T) {
	snap := telemetry.Snapshot{CPUPercent: f(1)} // everything else absent
	readings := Readings(snap, allExposed(), allCaps())
	got := keysOf(readings)
	// Present with a value of their own, whatever else is missing.
	if !reflect.DeepEqual(got, []string{"cpu", "media_status"}) {
		t.Fatalf("only readings with a value should be sent, got %v", got)
	}
}

func TestEmptyAndNaNValuesAreSkipped(t *testing.T) {
	nan := func() *float64 { v := 0.0; v = v / v; return &v }()
	snap := telemetry.Snapshot{CPUPercent: nan, SystemTheme: "  ", LocalIP: "", ActiveProcess: "\n"}
	if got := Readings(snap, allExposed(), allCaps()); len(got) != 1 || got[0].Spec.Key != "media_status" {
		t.Fatalf("got %v", keysOf(got))
	}
}

func TestOnlyExposedAndSupportedSensorsAreReported(t *testing.T) {
	snap := fullSnapshot()

	if got := Readings(snap, config.ExposeConfig{}, allCaps()); len(got) != 0 {
		t.Errorf("nothing is exposed, got %v", keysOf(got))
	}
	only := Readings(snap, config.ExposeConfig{CPU: true, Wifi: true}, allCaps())
	if got := keysOf(only); !reflect.DeepEqual(got, []string{"cpu", "wifi_signal", "wifi_ssid"}) {
		t.Errorf("got %v", got)
	}
	noWifi := allCaps()
	noWifi.Wifi = false
	if got := keysOf(Readings(snap, config.ExposeConfig{CPU: true, Wifi: true}, noWifi)); !reflect.DeepEqual(got, []string{"cpu"}) {
		t.Errorf("an unsupported feature must not be reported even if switched on, got %v", got)
	}
	if got := Readings(snap, config.ExposeConfig{Battery: true}, allCaps()); len(got) != 2 {
		t.Errorf("battery should give level and plugged, got %v", keysOf(got))
	}
	noBattery := snap
	noBattery.HasBattery = false
	if got := Readings(noBattery, config.ExposeConfig{Battery: true}, allCaps()); len(got) != 0 {
		t.Errorf("a desktop with no battery must not get battery sensors, got %v", keysOf(got))
	}
}

func TestLongTextIsCutToWhatHomeAssistantAccepts(t *testing.T) {
	snap := telemetry.Snapshot{ActiveWindowTitle: strings.Repeat("é", 400)}
	r := byKey(Readings(snap, config.ExposeConfig{WindowTitle: true}, allCaps()))["window_title"]
	if got := []rune(r.State.(string)); len(got) != 255 {
		t.Fatalf("state is %d characters, want 255", len(got))
	}
}

func TestDriveUniqueIDsAreStableAndClean(t *testing.T) {
	for mount, want := range map[string]string{"C:": "drive_c_pct", `D:\`: "drive_d_pct", "/": "drive_root_pct", "/mnt/My Data": "drive_mnt_my_data_pct", "/home": "drive_home_pct"} {
		snap := telemetry.Snapshot{Drives: []telemetry.DiskInfo{{Mount: mount, UsedPercent: 1}}}
		got := keysOf(Readings(snap, config.ExposeConfig{Storage: true}, allCaps()))
		wantFree := strings.TrimSuffix(want, "_pct") + "_free"
		if len(got) != 2 || got[0] != wantFree || got[1] != want {
			t.Errorf("mount %q gave %v, want [%s %s]", mount, got, wantFree, want)
		}
	}
}

func TestLastBootIsATimestampAndFreeSpaceIsInGigabytes(t *testing.T) {
	m := byKey(Readings(fullSnapshot(), allExposed(), allCaps()))
	boot := m["last_boot"].Spec
	if boot.DeviceClass != "timestamp" || boot.Unit != "" || boot.StateClass != "" {
		t.Errorf("last_boot must be a plain timestamp sensor: %+v", boot)
	}
	if _, err := time.Parse(time.RFC3339, m["last_boot"].State.(string)); err != nil {
		t.Errorf("last_boot state is not RFC 3339: %v", err)
	}
	free := m["drive_c_free"].Spec
	if free.Unit != "GB" || free.DeviceClass != "data_size" || free.StateClass != "measurement" {
		t.Errorf("free space metadata: %+v", free)
	}
	if _, retired := m["uptime"]; retired {
		t.Error("uptime was replaced by last_boot")
	}
	noBoot := fullSnapshot()
	noBoot.LastBoot = ""
	if _, ok := byKey(Readings(noBoot, allExposed(), allCaps()))["last_boot"]; ok {
		t.Error("no boot time yet means no entity update, not an empty state")
	}
}
