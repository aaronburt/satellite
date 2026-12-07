package tray

// StatusTitle is the tray's status line for the summary of the outputs in use,
// so a computer reporting only to Home Assistant or a webhook is not shown as
// disconnected from a broker it does not use.
func StatusTitle(reporting string) string {
	switch reporting {
	case "connected":
		return "Reporting: Connected"
	case "connecting":
		return "Reporting: Connecting"
	case "none":
		return "Reporting: No output set up"
	default:
		return "Reporting: Disconnected"
	}
}
