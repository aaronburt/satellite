package main

import (
	"context"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"runtime/debug"
	"strings"
	"syscall"
	"time"

	"satellite/internal/capabilities"
	"satellite/internal/collectloop"
	"satellite/internal/config"
	"satellite/internal/homeassistant"
	"satellite/internal/logger"
	"satellite/internal/mqtt"
	"satellite/internal/output"
	"satellite/internal/screenthumb"
	"satellite/internal/telemetry"
	"satellite/internal/toast"
	"satellite/internal/updater"
	"satellite/internal/webui"
)

func runCLI(collector *telemetry.Collector, cfg config.Config, updaterInstance *updater.Checker) {
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()

	if cfg.CheckUpdates && updaterInstance != nil {
		updaterInstance.StartBackground(ctx, updater.DefaultCheckInterval)
	}

	ticker := time.NewTicker(1 * time.Second)
	defer ticker.Stop()

	for {
		select {
		case <-ctx.Done():
			fmt.Println("\nShutting down satellite agent.")
			return
		case <-ticker.C:
			snap := collector.Collect(cfg.Expose)

			var update *updater.CheckStatus
			if updaterInstance != nil {
				st := updaterInstance.Status()
				update = &st
			}
			fmt.Print("\033[H\033[2J")
			renderCLI(os.Stdout, snap, update)
		}
	}
}

func main() {
	debug.SetGCPercent(25)
	debug.SetMemoryLimit(16 * 1024 * 1024)

	cliMode := flag.Bool("cli", false, "Run in terminal CLI/TUI mode")
	uiClient := flag.Bool("ui-client", false, "Run the Windows UI child process (managed by the tray)")
	debugMode := flag.Bool("debug", false, "Run in debug mode (enables WebUI automatically with hot reload from disk)")
	headlessMode := flag.Bool("headless", false, "Run in headless background mode without system tray")
	exportPath := flag.String("export", "", "Export configuration to specified file path and exit")
	importPath := flag.String("import", "", "Import configuration from specified file path and exit")
	passwordFlag := flag.String("password", "", "Passphrase for configuration export encryption or import decryption")
	resetNodeID := flag.Bool("reset-node-id", true, "Adapt Node ID and Client ID to current machine hostname on import")
	flag.Parse()
	if *uiClient {
		runUIClient()
		return
	}

	cfg, err := config.Load()
	if err != nil {
		fmt.Fprintf(os.Stderr, "Warning: failed to load config: %v\n", err)
		cfg = config.DefaultConfig()
	}

	if handled, code := runConfigCommand(cfg, *exportPath, *importPath, *passwordFlag, *resetNodeID, os.Stdout, os.Stderr); handled {
		if code != 0 {
			os.Exit(code)
		}
		return
	}

	logger.Init(cfg.Webhook, cfg.NodeID)
	logger.SetTLS(cfg.TLS)
	logger.Info("system", fmt.Sprintf("Satellite agent v%s started on %s", config.Version, cfg.NodeID))

	caps := capabilities.Detect()
	collector := telemetry.NewCollector()

	updaterInstance := updater.NewChecker(cfg.UpdateRepo, config.Version, func(status updater.CheckStatus) {
		_ = toast.Show(toast.Notification{
			Title:   "Satellite Update Available",
			Message: fmt.Sprintf("Version %s is available. Use Check for Updates to download and open the installer, or enable automatic updates in Settings.", status.LatestVersion),
		})
	})
	updaterInstance.SetEnabled(cfg.CheckUpdates)
	updaterInstance.SetAutoUpdate(cfg.AutoUpdate)

	if *cliMode {
		runCLI(collector, cfg, updaterInstance)
		return
	}

	initialSnap := collector.Collect(cfg.Expose)
	telemetry.TrimWorkingSet()

	mqttClient := mqtt.NewClient()
	mqttClient.SetCapabilities(caps)
	mqttClient.SetHasBattery(initialSnap.HasBattery)
	mqttClient.Start(cfg)

	server := webui.NewServer(collector, mqttClient)
	server.SetCapabilities(caps)
	server.SetUpdater(updaterInstance)
	server.SetWebUIEnabled(*debugMode)
	server.SetDevMode(*debugMode)
	if *debugMode {
		if _, err := server.Start(cfg.GetPort()); err == nil {
			fmt.Printf("\n[DEBUG] WebUI running with live disk reload at: %s\n\n", server.URL())
		}
	} else if cfg.JSONEnabled {
		if cfg.APIKey == "" {
			cfg.APIKey = config.GenerateAPIKey()
			_ = config.Save(cfg)
		}
		server.SetJSONEnabled(true)
		server.SetAPIKey(cfg.APIKey)
		_, _ = server.Start(cfg.GetPort())
	}

	updaterCtx, cancelUpdater := context.WithCancel(context.Background())
	updaterInstance.StartBackground(updaterCtx, updater.DefaultCheckInterval)

	// Every snapshot goes to each output: MQTT for Home Assistant, plus the
	// optional generic telemetry webhook.
	webhookSink := output.NewWebhook(config.Get)
	server.SetTelemetryWebhook(webhookSink)
	haSink := homeassistant.NewReporter(config.Get, caps,
		homeassistant.NewStore(filepath.Join(config.ConfigDir(), "home_assistant.json")))
	server.SetHomeAssistant(haSink)
	// Remote commands from Home Assistant run through the same registry as MQTT commands.
	haCommands := homeassistant.NewListener(config.Get, haSink.CurrentRegistration, mqttClient.Registry().Execute)
	server.SetHomeAssistantCommands(haCommands)
	sinks := []output.Sink{
		output.SinkFunc{SinkName: "mqtt", Fn: mqttClient.PublishTelemetry},
		webhookSink,
		haSink,
	}

	thumbStore := screenthumb.NewStore()
	server.SetThumbnailStore(thumbStore)
	// Every part the API reports on is set by now.
	serveLocalAPI(server)
	thumbs := &screenthumb.Manager{
		Enabled:  func() bool { return caps.ScreenThumbnail && config.Get().Expose.ScreenThumbnail },
		Selected: func() []int { return config.Get().ScreenThumbnailDisplays },
		Displays: screenthumb.Displays,
		Store:    thumbStore,
		NewRunner: func(display screenthumb.Display) (*screenthumb.Runner, func()) {
			source := screenthumb.NewDisplaySource(display, func() bool {
				e := config.Get().Expose
				return e.GPU && e.NvidiaNVML
			})
			source.OnBackend = func(b screenthumb.Backend) {
				logger.Info("screen_thumbnail", fmt.Sprintf("%s thumbnail capture is using %s", display.Name, strings.ToUpper(string(b))))
			}
			source.OnFallback = func(err error) {
				logger.Warn("screen_thumbnail", fmt.Sprintf("%s: %v; using the standard capture", display.Name, err))
			}
			return &screenthumb.Runner{
				Display: display.ID,
				Enabled: func() bool {
					cfg := config.Get()
					return caps.ScreenThumbnail && cfg.Expose.ScreenThumbnail && screenthumb.DisplaySelected(cfg.ScreenThumbnailDisplays, display.ID)
				},
				Ready: func() bool { return mqttClient.Status() == mqtt.StatusConnected || server.ThumbnailWanted() },
				Store: thumbStore, Locked: telemetry.IsSessionLocked, Capture: source.Capture,
				Side:    func() int { return config.Get().ScreenThumbnailSize },
				Hide:    screenthumb.NewDisplayHider(display, func() []string { return config.Get().ScreenThumbnailHiddenApps }, screenthumb.PlatformHiddenRects),
				Publish: func(jpeg []byte) error { return mqttClient.PublishDisplayThumbnail(display.ID, jpeg) },
			}, source.Close
		},
	}
	reportThumbErr := screenthumb.LogOnChange(func(err error) {
		logger.Warn("screen_thumbnail", fmt.Sprintf("Screen thumbnail failed: %v", err))
	})

	var tickCount uint64
	collectLoop := collectloop.New(cfg.IntervalSec, func() {
		tickCount++ // only touched on the loop goroutine
		snap := collector.Collect(config.Get().Expose)
		output.PublishAll(sinks, snap)
		thumbs.Trigger(reportThumbErr)
		if tickCount%12 == 0 {
			telemetry.TrimWorkingSet()
		}
	})
	// Saves from the WebUI/API apply a new interval_sec to the running loop.
	stopIntervalWatch := config.OnChange(func(c config.Config) { collectLoop.SetInterval(c.IntervalSec) })
	tickerCtx, cancelTicker := context.WithCancel(context.Background())
	go collectLoop.Run(tickerCtx)

	onExit := func() {
		logger.Info("system", "Satellite agent shutting down")
		cancelUpdater()
		stopIntervalWatch()
		cancelTicker()
		thumbs.Close()
		webhookSink.Close()
		haCommands.Close()
		haSink.Close()
		mqttClient.Stop()
		server.StopLocal()
		server.Stop()
	}

	if *debugMode || *headlessMode {
		sigCtx, sigCancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
		defer sigCancel()
		<-sigCtx.Done()
		onExit()
		return
	}

	runTray(server, mqttClient, updaterInstance, onExit)
}
