package appctr

import (
	"fmt"

	"github.com/bropines/tailshare"
)

// Protected by routeMu. Publish only for a running tailnet listener. In
// particular, switching to LAN-only must remove the previous path hint.
var shareListening bool
var shareInterfaces string

func sharePathHint(state, route string, enabled bool) string {
	if !enabled || route == "" {
		return ""
	}
	for _, ni := range snapshotInterfaces(state) {
		if ni.Name == route && ni.MTU >= 576 && ni.MTU < 1360 {
			return fmt.Sprintf("%d %d", tailshare.Port, ni.MTU)
		}
	}
	return ""
}

func publishSharePathLocked() {
	if defaultRoutePath != "" {
		writeNetworkFile(defaultRoutePath+"-share", sharePathHint(shareInterfaces, defaultRouteInterface, shareListening))
	}
}

func setShareListening(on bool) {
	routeMu.Lock()
	if shareListening == on {
		routeMu.Unlock()
		return
	}
	shareListening = on
	publishSharePathLocked()
	routeMu.Unlock()
}
