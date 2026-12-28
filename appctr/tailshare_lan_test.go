package appctr

import (
	"context"
	"errors"
	"net/netip"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/bropines/tailshare"
	"github.com/bropines/tailshare/lan"
)

func TestTailShareLANExplicitAndIsolated(t *testing.T) {
	dir := t.TempDir()
	const ip = "192.168.8.21"
	opt := &StartOptions{ShareDir: dir, ShareLanIP: ip}
	if configuredLAN(opt) != "" {
		t.Fatal("missing explicit LAN consent")
	}
	if err := os.WriteFile(filepath.Join(dir, "lan-ip"), []byte(ip), 0600); err != nil {
		t.Fatal(err)
	}
	if configuredLAN(opt) != ip {
		t.Fatal("explicit address refused")
	}
	opt.ExitGuard = true
	if configuredLAN(opt) != "" {
		t.Fatal("LAN enabled with exit guard")
	}
	opt.ExitGuard = false
	opt.ShareLanIP = "192.168.8.11"
	if configuredLAN(opt) != "" {
		t.Fatal("stale address accepted")
	}
	s := &shareSession{engine: &tailshare.Engine{}, prefix: "run."}
	peer := "lan:192.168.8.22"
	if s.engineForPeer(peer) != nil {
		t.Fatal("LAN fell back to tailnet")
	}
	a, _ := lan.FromPrefix(netip.MustParsePrefix(ip + "/24"))
	s.lan = &shareLAN{adapter: a, engine: &tailshare.Engine{}}
	if s.engineForPeer(peer) != s.lan.engine || s.engineForPeer("nTablet") != s.engine || s.engineForPeer("lan:192.168.9.2") != nil {
		t.Fatal("routing crossed namespaces")
	}
	if e, id := s.engineForOffer("run.lan.item"); e != s.lan.engine || id != "item" {
		t.Fatal("LAN offer misrouted")
	}
	if e, id := s.engineForOffer("run.item"); e != s.engine || id != "item" {
		t.Fatal("tailnet offer misrouted")
	}
	if e, _ := s.engineForOffer("old.lan.item"); e != nil {
		t.Fatal("old offer accepted")
	}
}

func TestTailShareLANScopeRebind(t *testing.T) {
	const ip = "192.168.10.2"
	const prefix = `[{"up":true,"name":"wlan0","addresses":["192.168.10.2"],"prefixLengths":{"192.168.10.2":`
	a := shareLANFromSnapshot(prefix + "24}}]")[ip]
	b := shareLANFromSnapshot(prefix + "23}}]")[ip]
	if a == nil || b == nil {
		t.Fatal("valid Wi-Fi scope not recognized")
	}
	var l *shareLAN
	if !l.needsRebind(a) || l.needsRebind(nil) {
		t.Fatal("failed to notice Wi-Fi appearing")
	}
	l = &shareLAN{adapter: a}
	if l.needsRebind(a) || !l.needsRebind(b) || !l.needsRebind(nil) {
		t.Fatal("did not distinguish subnet change or loss")
	}
	if len(shareLANFromSnapshot("[]")) != 0 || len(shareLANFromSnapshot(prefix+"32}}]")) != 0 {
		t.Fatal("missing mask accepted")
	}
}

func TestTailShareLANDiscoveryShutdown(t *testing.T) {
	l := &shareLAN{stopped: make(chan struct{})}
	failed := make(chan struct{})
	ready := make(chan struct{})
	l.run(t.Context(), func() error { <-failed; return errors.New("TCP listener lost") }, func(ctx context.Context) error {
		close(ready)
		<-ctx.Done()
		return ctx.Err()
	})
	<-ready
	close(failed)
	select {
	case <-l.stopped:
		if !l.unavailable.Load() || l.discoveryFailed.Load() {
			t.Fatal("wrong error after TCP listener stopped")
		}
	case <-time.After(time.Second):
		t.Fatal("responder outlived TCP listener")
	}
}

func TestTailShareLANDiscoveryFailure(t *testing.T) {
	l := &shareLAN{stopped: make(chan struct{})}
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	l.run(ctx, func() error { <-ctx.Done(); return nil }, func(context.Context) error { return errors.New("UDP busy") })
	select {
	case <-l.stopped:
		if l.unavailable.Load() || !l.discoveryFailed.Load() {
			t.Fatal("UDP failure hid warning or stopped TCP")
		}
	case <-time.After(time.Second):
		t.Fatal("responder did not stop")
	}
}

func TestShareManagedRoutes(t *testing.T) {
	dir := t.TempDir()
	opt := &StartOptions{ShareDir: dir, ShareLanIP: "managed"}
	if mode, _ := shareRoute(opt); mode != "auto" {
		t.Fatal(mode)
	}
	for _, mode := range []string{"lan", "tailscale", "auto", "broken"} {
		if err := os.WriteFile(filepath.Join(dir, "route"), []byte(mode), 0600); err != nil {
			t.Fatal(err)
		}
		opt.ExitGuard = true
		got, ip := shareRoute(opt)
		if mode == "broken" {
			mode = "tailscale"
		}
		if got != mode || ip != "" {
			t.Fatal(got, ip)
		}
	}
	s := &shareSession{route: "lan", engine: &tailshare.Engine{}, prefix: "a."}
	if s.engineForPeer("peer") != nil {
		t.Fatal("LAN escaped to tailnet")
	}
	if e, _ := s.engineForOffer("a.offer"); e != nil {
		t.Fatal("accepted tailnet offer")
	}
	const snapshot = `[{"up":true,"name":"wlan0","addresses":["192.168.10.2"],"prefixLengths":{"192.168.10.2":24}},{"up":true,"name":"rmnet0","addresses":["10.1.1.1"],"prefixLengths":{"10.1.1.1":24}}]`
	ips := shareLANInterfaces(snapshot, true)
	if singleShareIP(ips) != "192.168.10.2" {
		t.Fatal(ips)
	}
	ips["192.168.2.3"] = ips["192.168.10.2"]
	if singleShareIP(ips) != "" {
		t.Fatal("ambiguous network")
	}
}
