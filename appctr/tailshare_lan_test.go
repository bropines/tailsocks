package appctr

import (
	"context"
	"encoding/json"
	"errors"
	"net"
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

// Exercise the actual Android callback and limits gate. Substitute loopback
// for the physical LAN socket so no Wi-Fi or public listener is required.
func TestTailShareLANLossClearsReception(t *testing.T) {
	dir := t.TempDir()
	busStateMu.Lock()
	old, oldSelf := busState.BackendState, busState.Self
	busState.Self = &BusPeer{ID: []byte(`"nSELFtv"`)}
	busState.BackendState = "Running"
	busStateMu.Unlock()
	stateMu.Lock()
	previous := latestInterfaceState
	latestInterfaceState = "[]"
	stateMu.Unlock()
	events := make(testShareEvents, 32)
	SetShareDelegate(events)
	defer func() {
		shareRelease()
		SetShareDelegate(nil)
		stateMu.Lock()
		latestInterfaceState = previous
		stateMu.Unlock()
		busStateMu.Lock()
		busState.BackendState, busState.Self = old, oldSelf
		busStateMu.Unlock()
	}()
	if err := os.WriteFile(filepath.Join(dir, "enabled"), nil, 0600); err != nil {
		t.Fatal(err)
	}
	shareStart(t.Context(), &StartOptions{StatePath: dir, ShareDir: dir, ShareLanIP: "managed", ShareEnabled: true})
	s := currentShare(dir)
	if s == nil {
		t.Fatal(ShareStateJSON())
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	cert, err := tailshare.LoadIdentity(filepath.Join(dir, "sender.pem"))
	if err != nil {
		t.Fatal(err)
	}
	cfg := s.config
	cfg.Pin = func(string) string { return tailshare.Fingerprint(cert) }
	cfg.Identify = func(context.Context, net.Conn) (string, error) { return "sender", nil }
	cfg.Event = func(e tailshare.Event) { e.ID = "lan." + e.ID; s.config.Event(e) }
	receiver, err := tailshare.New(cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer receiver.Close()
	stopped := make(chan struct{})
	close(stopped)
	s.lanIP = "192.168.8.2"
	s.lan = &shareLAN{engine: receiver, listener: ln, stopped: stopped}
	go receiver.Serve(ln)
	sender, err := tailshare.New(tailshare.Config{
		Certificate: cert, BytesPerSecond: 64 << 10,
		Pin:      func(string) string { return tailshare.Fingerprint(cfg.Certificate) },
		Identify: cfg.Identify, Event: func(tailshare.Event) {},
		Dial: func(ctx context.Context, _ string) (net.Conn, error) {
			return new(net.Dialer).DialContext(ctx, "tcp4", ln.Addr().String())
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer sender.Close()
	src := filepath.Join(dir, "f")
	if err := os.WriteFile(src, make([]byte, 4<<20), 0600); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	done := make(chan error, 1)
	go func() { done <- sender.SendFile(ctx, "receiver", src, "f", "application/octet-stream") }()
	defer func() { cancel(); <-done }()
	var offer struct{ Kind, ID string }
	select {
	case raw := <-events:
		if err := json.Unmarshal([]byte(raw), &offer); err != nil || offer.Kind != "offer" {
			t.Fatal(raw)
		}
	case <-ctx.Done():
		t.Fatal("no offer")
	}
	if got := ShareAccept(dir, offer.ID); got != shareResult("") {
		t.Fatal(got)
	}
	if got := ShareSetLimits(dir, s.self, 8<<30, 0, 2); got != shareResult("busy") {
		t.Fatal(got)
	}
	shareNetworkChanged()
	if currentShare(dir) != s || s.lan != nil {
		t.Fatal("expected only LAN to stop")
	}
	s.sendMu.Lock()
	n := len(s.receiving)
	s.sendMu.Unlock()
	if n != 0 {
		t.Errorf("still receiving: %d", n)
	}
	select {
	case raw := <-events:
		var end struct{ Kind, ID string }
		if err := json.Unmarshal([]byte(raw), &end); err != nil || end.Kind != "cancelled" || end.ID != offer.ID {
			t.Error(raw)
		}
	default:
		t.Error("missing LAN cancellation")
	}
	if got := ShareSetLimits(dir, s.self, 8<<30, 0, 2); got != shareResult("") {
		t.Error("limits after network loss", got)
	}
}
