package appctr

import (
	"os"
	"path/filepath"
	"sync"
	"testing"
)

// The daemon reads the gateway from the file next to the route file (patch 06,
// loadDefaultGateway); the port mapper finds the router through it (issue #31).
func TestDefaultGatewayFile(t *testing.T) {
	routeMu.Lock()
	savedPath, savedGW, savedRoute := defaultRoutePath, defaultGateway, defaultRouteInterface
	defaultRoutePath, defaultGateway, defaultRouteInterface = "", "", ""
	routeMu.Unlock()
	t.Cleanup(func() {
		routeMu.Lock()
		defaultRoutePath, defaultGateway, defaultRouteInterface = savedPath, savedGW, savedRoute
		routeMu.Unlock()
	})

	read := func(path string) string {
		t.Helper()
		b, err := os.ReadFile(path)
		if err != nil {
			t.Fatalf("read %s: %v", path, err)
		}
		return string(b)
	}

	// Reported before any daemon: kept, and written when the daemon's file is set up.
	SetDefaultGateway("192.168.1.1")
	route := filepath.Join(t.TempDir(), "netroute")
	gwFile := route + gatewayFileSuffix
	seedDefaultRoute(route)
	if got := read(gwFile); got != "192.168.1.1" {
		t.Fatalf("seeded gateway = %q, want 192.168.1.1", got)
	}

	// A new network replaces it in place.
	SetDefaultGateway("10.229.7.149")
	if got := read(gwFile); got != "10.229.7.149" {
		t.Fatalf("gateway after a change = %q, want 10.229.7.149", got)
	}

	// No network: the file is emptied, not left with the old router.
	SetDefaultGateway("")
	if got := read(gwFile); got != "" {
		t.Fatalf("gateway with no network = %q, want empty", got)
	}

	// A daemon started while there is no gateway never sees an old one.
	if err := os.WriteFile(gwFile, []byte("192.168.0.1"), 0o600); err != nil {
		t.Fatal(err)
	}
	seedDefaultRoute(route)
	if got := read(gwFile); got != "" {
		t.Fatalf("seeded gateway with none known = %q, want empty", got)
	}
	if _, err := os.Stat(gwFile + ".tmp"); !os.IsNotExist(err) {
		t.Fatalf("temporary file left behind: %v", err)
	}

	if err := os.WriteFile(route, []byte("wlan0"), 0600); err != nil {
		t.Fatal(err)
	}
	SeedRootNetworkRoute(filepath.Dir(route))
	if got := read(route); got != "" {
		t.Fatalf("stale route = %q", got)
	}

	var wg sync.WaitGroup
	for range 8 {
		wg.Go(func() { SeedRootNetworkRoute(filepath.Dir(route)) })
	}
	SetDefaultRouteInterface("rmnet0")
	wg.Wait()
	if got := read(route); got != "rmnet0" {
		t.Fatalf("published route = %q", got)
	}
}
