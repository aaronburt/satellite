//go:build !windows

package homeassistant

import (
	"bufio"
	"os"
	"runtime"
	"strings"
)

// osVersion reads the distribution's version, falling back to the platform name
// because Home Assistant requires a value.
func osVersion() string {
	f, err := os.Open("/etc/os-release")
	if err != nil {
		return runtime.GOOS
	}
	defer f.Close()
	var id, version string
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		k, v, ok := strings.Cut(sc.Text(), "=")
		if !ok {
			continue
		}
		v = strings.Trim(v, `"'`)
		switch k {
		case "VERSION_ID":
			version = v
		case "NAME":
			id = v
		}
	}
	switch {
	case id != "" && version != "":
		return id + " " + version
	case id != "":
		return id
	}
	return runtime.GOOS
}
