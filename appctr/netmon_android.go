//go:build android
// +build android

package appctr

import (
	"github.com/wlynxg/anet"
	"tailscale.com/net/netmon"
)

func init() {
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		// 1. Try to use latest injected state from Kotlin
		stateMu.Lock()
		state := latestInterfaceState
		stateMu.Unlock()

		if ifaces := snapshotInterfaces(state); len(ifaces) != 0 {
			return ifaces, nil
		}

		// 2. Fallback to anet
		ifs, err := anet.Interfaces()
		if err != nil {
			return []netmon.Interface{}, nil // Graceful fallback
		}

		ret := make([]netmon.Interface, len(ifs))
		for i := range ifs {
			addrs, err := anet.InterfaceAddrsByInterface(&ifs[i])
			if err != nil {
				ret[i] = netmon.Interface{Interface: &ifs[i]}
				continue
			}
			ret[i] = netmon.Interface{
				Interface: &ifs[i],
				AltAddrs:  addrs,
			}
		}

		return ret, nil
	})
}

// setInProcessDefaultRoute tells the network monitors of this process which
// interface carries the default route; on Android netmon has no other source.
func setInProcessDefaultRoute(name string) {
	netmon.UpdateLastKnownDefaultRouteInterface(name)
}

// setInProcessDefaultGateway tells them the default network's gateway, which
// their port mapper looks for the router at; netmon cannot read it from the
// kernel here (see SetDefaultGateway).
func setInProcessDefaultGateway(gw string) {
	netmon.UpdateLastKnownDefaultGateway(gw)
}
