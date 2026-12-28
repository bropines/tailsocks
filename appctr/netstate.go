package appctr

import (
	"log/slog"
	"net"
	"os"
	"path/filepath"
	"sync"
	"syscall"
)

var latestInterfaceState string

// defaultRouteInterface is the name last reported by SetDefaultRouteInterface,
// and defaultRoutePath is the file the daemon reads it from.
// routeMu serializes an update and its publication with startup seeding.
// Never hold stateMu during filesystem IO.
var routeMu sync.Mutex
var defaultRouteInterface string
var defaultRoutePath string

// defaultGateway is the IPv4 gateway last reported by SetDefaultGateway. The
// daemon reads it from defaultRoutePath + gatewayFileSuffix.
var defaultGateway string

const gatewayFileSuffix = "-gateway"

var stateMu sync.Mutex

type GlobalConfig struct {
	mu         sync.RWMutex
	Socks5Addr string
	Socks5User string
	Socks5Pass string
	DNSAddr    string
}

func (c *GlobalConfig) get() (socks, user, pass, dns string) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return dialableAddr(c.Socks5Addr), c.Socks5User, c.Socks5Pass, c.DNSAddr
}

// dialableAddr rewrites a listen address into one that can be dialed locally.
// A proxy bound to a wildcard address (0.0.0.0 / ::) so that the LAN can reach
// it is still reachable over loopback, which is what in-process consumers use.
func dialableAddr(addr string) string {
	if addr == "" {
		return ""
	}
	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return addr
	}
	switch host {
	case "", "0.0.0.0":
		return net.JoinHostPort("127.0.0.1", port)
	case "::":
		return net.JoinHostPort("::1", port)
	}
	return addr
}

func (c *GlobalConfig) update(socks, user, pass, dns string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.Socks5Addr = socks
	c.Socks5User = user
	c.Socks5Pass = pass
	c.DNSAddr = dns
}

var GConfig GlobalConfig

// SetDefaultRouteInterface records which interface currently carries the
// default route, as ConnectivityManager sees it.
//
// The daemon cannot work this out for itself: netmon's Android backend reads
// the name from a value the app is expected to set, and without it every
// change is classified as minor — NewChangeDelta gates a rebind on the default
// interface being viable, and an empty name is never viable. So the tunnel
// would notice a network change and still not rebind its sockets or re-run a
// netcheck. The name reaches the daemon through a file next to its state,
// because it is another process and its environment is fixed at launch.
func SetDefaultRouteInterface(name string) {
	// The network monitors in this process — tailcat's — read the default
	// route from here, as the official app's do.
	routeMu.Lock()
	defer routeMu.Unlock()
	setInProcessDefaultRoute(name)
	if name == defaultRouteInterface {
		return
	}
	defaultRouteInterface = name
	path := defaultRoutePath

	if path == "" {
		return
	}
	writeNetworkFile(path, name)
}

// SeedRootNetworkRoute publishes the app's latest network before a root
// daemon starts. AttachExternal runs after that daemon's initial read.
func SeedRootNetworkRoute(filesDir string) {
	if filesDir != "" {
		seedDefaultRoute(filepath.Join(filesDir, "netroute"))
	}
}

// SetDefaultGateway records the IPv4 gateway of the network that carries the
// default route ("" while there is none or it has no IPv4 gateway).
//
// netmon's port mapper needs it to find the router (UPnP, NAT-PMP, PCP). On
// Android it cannot read it from the kernel: netd keeps each network's default
// route in a table of its own, and the main table, which netmon falls back to
// through /proc/net/route, has none. The official client passes the gateway
// in-process; without it no port mapping is ever tried, and on a network that
// blocks STUN magicsock is left without a public endpoint, so peers on other
// networks stay on DERP (issue #31). The daemon reads it from a file next to
// the route file whenever it reloads that one (patch 06), so the gateway is
// reported before the interface.
func SetDefaultGateway(gw string) {
	routeMu.Lock()
	defer routeMu.Unlock()
	setInProcessDefaultGateway(gw)
	if gw == defaultGateway {
		return
	}
	defaultGateway = gw
	path := defaultRoutePath
	if path != "" {
		writeNetworkFile(path+gatewayFileSuffix, gw)
	}
}

// writeNetworkFile replaces a network file in one step, so the daemon never
// reads half of an address.
func writeNetworkFile(path, value string) {
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, []byte(value), 0o600); err != nil {
		slog.Debug("Could not write network state", "err", err)
		return
	}
	if err := os.Rename(tmp, path); err != nil {
		slog.Debug("Could not publish network state", "err", err)
		return
	}
	slog.Info("Published network state", "file", filepath.Base(path), "value", value)
}

// seedDefaultRoute makes path the file SetDefaultRouteInterface keeps current
// and writes the interface known so far into it, for a daemon that reads it on
// start (TS_NETROUTE_FILE, patch 06). The gateway file next to it is written
// even when empty, so a daemon never starts with a gateway from an old network.
func seedDefaultRoute(path string) {
	routeMu.Lock()
	defer routeMu.Unlock()
	defaultRoutePath = path
	publishSharePathLocked()
	route := defaultRouteInterface
	gw := defaultGateway
	writeNetworkFile(path+gatewayFileSuffix, gw)
	// An empty route is a real update. A missing file also prevents the
	// daemon from reading the gateway alongside it.
	writeNetworkFile(path, route)
}

// InjectNetworkState takes Kotlin's view of the interfaces and, just as
// importantly, tells the daemon that something moved.
//
// The daemon cannot see that for itself: netlink is closed to an app's
// processes ("monitor_linux: AF_NETLINK RTMGRP failed, falling back to
// polling"), and upstream's polling fallback runs every ten minutes on Android
// precisely because it expects the app to wake it — which is what the official
// client does through Monitor.InjectEvent. Ours is a separate process, so the
// nudge is a signal; the daemon answers it in fix_android_netmon.go. Without
// it a network change was noticed at the next ten-minute poll, if at all: a
// Wi-Fi drop that healed before the poll was never noticed, and the tunnel sat
// on the path it had until DERP's own reconnect happened to fix it.
func InjectNetworkState(jsonState string) {
	routeMu.Lock()
	shareInterfaces = jsonState
	if shareListening {
		publishSharePathLocked()
	}
	routeMu.Unlock()
	stateMu.Lock()
	latestInterfaceState = jsonState
	proc := cmd
	stateMu.Unlock()
	slog.Info("Network state injected from Kotlin")

	if proc != nil && proc.Process != nil {
		if err := proc.Process.Signal(syscall.SIGUSR1); err != nil {
			slog.Debug("Could not wake the daemon's network monitor", "err", err)
		}
	}
	// And the monitors in this process: tailcat's clients run here.
	tailcatNetworkChanged()
	// A setup session listens on addresses that may just have gone (setup.go).
	setupNetworkChanged()
	shareNetworkChanged()
}
