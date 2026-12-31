# Satellite for Windows

A native window and tray panel for the Satellite agent, written with WinUI 3.

The agent in `windows/` still does all the work. It starts this app, writes the
address of its local API to the app's standard input, and the app shows what the
API returns. The window with the web page stays as the fallback.

**It is not in the installer yet.** The agent uses it only when it finds
`app\SatelliteWindow.exe` in the folder that holds `satellite.exe`.

| Folder | What it holds |
| --- | --- |
| `Satellite.Core` | What the pages say and do. No Windows code, so it is tested anywhere. |
| `Satellite.Core.Tests` | Tests for it. Set `SATELLITE_AGENT_PATH` to a built agent to also test against the real API. |
| `Satellite.Desktop` | The windows and pages. Builds only on Windows. |
| `Satellite.Desktop.Tests` | Opens the built app and uses it. Needs Windows and `SATELLITE_WINDOW_PATH`. |

## Try it

Open a run of [Windows app CI](https://github.com/aaronburt/satellite/actions/workflows/winui-ci.yml),
download `windows-app`, unzip it and start `satellite.exe`. Or build it on
Windows, with the .NET 10 SDK and Go:

```powershell
cd winui
dotnet publish Satellite.Desktop -c Release -p:Platform=x64 -o ..\..\satellite-try\app
cd ..\windows
go build -ldflags "-H=windowsgui" -o ..\..\satellite-try\satellite.exe .
..\..\satellite-try\satellite.exe
```

Click the tray icon for the panel and double-click it for the window.
Quit an installed Satellite first, because both use the same settings.
