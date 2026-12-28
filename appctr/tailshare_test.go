package appctr

import (
	"context"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/bropines/tailshare"
	"tailscale.com/net/socks5"
)

// Real TLS, real SOCKS5 and three local TCP listeners. A fake daemon owns the
// forwarding map, as in userspace-networking mode without a kernel TUN.
func TestTailShareSOCKSAndWhoIs(t *testing.T) {
	ctx, cancel := context.WithTimeout(t.Context(), 15*time.Second)
	defer cancel()
	listen := func() net.Listener {
		l, err := net.Listen("tcp4", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { l.Close() })
		return l
	}
	server, proxy, phone := listen(), listen(), listen()
	dst := newRemoteFakeDaemon()
	src := newRemoteFakeDaemon()
	src.self = rtPhone
	from := shareTransport{self: rtPhone.id, api: src, socks: proxy.Addr().String(), user: "phone", pass: "only"}
	to := shareTransport{self: rtSelf.id, api: dst}
	socks := &socks5.Server{
		Username: from.user, Password: from.pass,
		Logf: func(string, ...any) {},
		Dialer: func(ctx context.Context, _, addr string) (net.Conn, error) {
			if addr != rtSelf.ip+":28116" {
				return nil, errRemoteNoPeer
			}
			c, err := (&net.Dialer{}).DialContext(ctx, "tcp4", server.Addr().String())
			if err == nil {
				dst.register(c.LocalAddr(), rtPhone.addr())
			}
			return c, err
		},
	}
	go socks.Serve(proxy)
	peerCert, err := tailshare.LoadIdentity(filepath.Join(t.TempDir(), "peer.pem"))
	if err != nil {
		t.Fatal(err)
	}
	localCert, err := tailshare.LoadIdentity(filepath.Join(t.TempDir(), "self.pem"))
	if err != nil {
		t.Fatal(err)
	}
	events := make(chan tailshare.Event, 64)
	androidDir, desktopDir := t.TempDir(), t.TempDir()
	pins := map[string]string{rtPhone.id: tailshare.Fingerprint(peerCert), rtSelf.id: tailshare.Fingerprint(localCert)}
	pin := func(id string) string { return pins[id] }
	sink := func(e tailshare.Event) { events <- e }
	android, err := tailshare.New(tailshare.Config{Certificate: peerCert, ReceiveDir: androidDir, Identify: from.identify, Dial: from.dial, ValidateReuse: from.validateReuse, Pin: pin, Event: sink})
	if err != nil {
		t.Fatal(err)
	}
	defer android.Close()
	// Desktop dials directly. Simulate the netstack forwarding the tailnet
	// connection to the phone's loopback listener with a WhoIs registration.
	direct := func(ctx context.Context, id string) (net.Conn, error) {
		if id != rtPhone.id {
			return nil, errRemoteNoPeer
		}
		c, err := (&net.Dialer{}).DialContext(ctx, "tcp4", phone.Addr().String())
		if err == nil {
			src.register(c.LocalAddr(), rtSelf.addr())
		}
		return c, err
	}
	desktop, err := tailshare.New(tailshare.Config{Certificate: localCert, ReceiveDir: desktopDir, Identify: to.identify, Dial: direct, Pin: pin, Event: sink})
	if err != nil {
		t.Fatal(err)
	}
	defer desktop.Close()
	go desktop.Serve(server)
	go android.Serve(phone)
	exchange := func(sender, receiver *tailshare.Engine, src, dest *rtNode) {
		t.Helper()
		if err := sender.Probe(ctx, dest.id); err != nil {
			t.Fatal(err)
		}
		const link = "https://example.test/abc"
		result := make(chan error, 1)
		go func() { result <- sender.SendLink(ctx, dest.id, link) }()
		next := func() tailshare.Event {
			select {
			case e := <-events:
				return e
			case <-ctx.Done():
				t.Fatal(ctx.Err())
				return tailshare.Event{}
			}
		}
		offer := next()
		if offer.Type != "offer" || offer.PeerID != src.id || offer.URL != "" || offer.Size != len(link) {
			t.Fatal(offer)
		}
		if err := receiver.Accept(offer.ID); err != nil {
			t.Fatal(err)
		}
		received := next()
		if received.Type != "received" || received.URL != link || received.ID != offer.ID {
			t.Fatal(received)
		}
		if err := <-result; err != nil {
			t.Fatal(err)
		}
	}
	exchange(android, desktop, rtPhone, rtSelf)
	exchange(desktop, android, rtSelf, rtPhone)
	testShareContent(t, ctx, android, desktop, events, pins, androidDir, desktopDir)
	dst.set(func(d *remoteFakeDaemon) { d.tun = true })
	if android.Probe(ctx, rtSelf.id) == nil {
		t.Fatal("accepted TUN")
	}
	for _, bad := range []string{"", "none", "192.0.2.1:1055", "0.0.0.0:1055"} {
		invalid := shareTransport{api: src, socks: bad}
		if _, err := invalid.dial(ctx, rtSelf.id); err != errRemoteNoTunnel {
			t.Fatalf("invalid SOCKS address %q accepted", bad)
		}
	}
}

func TestTailShareProfileAndLifecycle(t *testing.T) {
	busStateMu.Lock()
	old, oldSelf := busState.BackendState, busState.Self
	busState.Self = &BusPeer{ID: []byte(`"nSELFtv"`)}
	busState.BackendState = "Running"
	busStateMu.Unlock()
	defer func() {
		shareRelease()
		busStateMu.Lock()
		busState.BackendState, busState.Self = old, oldSelf
		busStateMu.Unlock()
	}()
	dir := t.TempDir()
	other := t.TempDir()
	opt := &StartOptions{StatePath: dir, ShareDir: dir}
	shareStart(t.Context(), opt)
	if currentShare(dir) != nil {
		t.Fatal("enabled by default")
	}
	opt.ShareEnabled = true
	for _, profile := range []string{dir, other} {
		if err := os.WriteFile(filepath.Join(profile, "enabled"), nil, 0600); err != nil {
			t.Fatal(err)
		}
	}
	shareSwitch(opt)
	first := currentShare(dir)
	if first == nil {
		t.Fatal(ShareStateJSON())
	}
	if first.streams != 4 {
		t.Fatal("unexpected Android stream default")
	}
	first.sendMu.Lock()
	first.receiving = map[string]bool{"lan.sample": true}
	first.sendMu.Unlock()
	if got := ShareSetLimits(dir, first.self, 8<<30, 0, 3); got != shareResult("busy") || currentShare(dir) != first {
		t.Fatal("limit change interrupted reception", got)
	}
	first.forward(tailshare.Event{ID: "lan.sample", Type: "received"}, time.Now())
	opt.ShareConserve = true
	shareSwitch(opt)
	if currentShare(dir) != first || first.streams != 4 {
		t.Fatal("power change restarted the listener")
	}
	if got := ShareSetLimits(dir, first.self, 8<<30, 0, 3); got != shareResult("") {
		t.Fatal(got)
	}
	first = currentShare(dir)
	if first == nil || first.limits.Streams != 3 || first.streams != 2 {
		t.Fatal("configured/effective budgets")
	}
	if first.listener.Addr().String() != "127.0.0.1:28116" {
		t.Fatal("unexpected bind address")
	}
	fp := strings.Repeat("ab", 32)
	for _, result := range []string{SharePin(other, rtPhone.id, fp), SharePin(dir, rtPhone.id, first.fingerprint), SharePin(dir, rtPhone.id, "invalid"), ShareSendLink(other, rtPhone.id, "https://example.test", rtSelf.id, fp), ShareAccept(other, "any")} {
		if !strings.Contains(result, `"ok":false`) {
			t.Fatal(result)
		}
	}
	if result := SharePin(dir, rtPhone.id, fp); result != shareResult("") {
		t.Fatal(result)
	}
	after := currentShare(dir)
	if after == nil || after.fingerprint != first.fingerprint || after.pins[rtPhone.id] != fp || after.prefix == first.prefix || first.ctx.Err() == nil {
		t.Fatal("pin replacement did not invalidate session")
	}
	if result := SharePin(dir, rtTablet.id, fp); result != shareResult("invalid_pin") {
		t.Fatal(result)
	}
	if result := SharePin(dir, rtPhone.id, strings.Repeat("cd", 32)); result != shareResult("pin_exists") {
		t.Fatal(result)
	}
	if result := SharePin(dir, rtPhone.id, ""); result != shareResult("") {
		t.Fatal(result)
	}
	if pins, err := readSharePins(first.store); err != nil || len(pins) != 0 {
		t.Fatal(pins, err)
	}
	busStateMu.Lock()
	busState.Self = &BusPeer{StableID: rtTablet.id}
	busStateMu.Unlock()
	shareBackendChanged()
	if relogin := currentShare(dir); relogin == nil || relogin.fingerprint == first.fingerprint || len(relogin.pins) != 0 {
		t.Fatal("identity reused across local node change")
	}
	shareSwitch(&StartOptions{StatePath: other, ShareDir: other, ShareEnabled: true})
	if currentShare(dir) != nil || currentShare(other) != nil {
		t.Fatal("live switch crossed profiles")
	}
	shareRelease()
	shareStart(t.Context(), &StartOptions{StatePath: other, ShareDir: other, ShareEnabled: true})
	if next := currentShare(other); next == nil || next.fingerprint == first.fingerprint {
		t.Fatal("identity reused")
	}
	ShareDisable(dir)
	if currentShare(other) == nil {
		t.Fatal("wrong profile disabled")
	}
	if err := os.Remove(filepath.Join(other, "enabled")); err != nil {
		t.Fatal(err)
	}
	ShareDisable(other)
	if currentShare(other) != nil {
		t.Fatal("listener survived direct disable")
	}
	shareSwitch(&StartOptions{StatePath: other, ShareDir: other, ShareEnabled: true})
	if currentShare(other) != nil {
		t.Fatal("stale settings reopened disabled listener")
	}
}

func TestTailShareCancelIsScopedToCurrentProfile(t *testing.T) {
	dir := t.TempDir()
	cert, err := tailshare.LoadIdentity(filepath.Join(dir, "identity.pem"))
	if err != nil {
		t.Fatal(err)
	}
	started := make(chan struct{})
	engine, err := tailshare.New(tailshare.Config{
		Certificate: cert,
		Pin:         func(string) string { return strings.Repeat("cd", 32) },
		Event:       func(tailshare.Event) {},
		Identify:    func(context.Context, net.Conn) (string, error) { return "", errRemoteNoCaller },
		Dial: func(ctx context.Context, _ string) (net.Conn, error) {
			close(started)
			<-ctx.Done()
			return nil, ctx.Err()
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer engine.Close()
	ctx, cancel := context.WithTimeout(t.Context(), 3*time.Second)
	defer cancel()
	shares.Lock()
	shares.dir = dir
	shares.session = &shareSession{engine: engine, self: rtSelf.id, ctx: ctx, pins: map[string]string{rtPhone.id: strings.Repeat("cd", 32)}}
	shares.Unlock()
	defer func() {
		shares.Lock()
		shares.dir = ""
		shares.session = nil
		shares.Unlock()
	}()
	send := func() string {
		return ShareSendLink(dir, rtPhone.id, "https://example.test/", rtSelf.id, strings.Repeat("cd", 32))
	}
	result := make(chan string, 1)
	go func() { result <- send() }()
	select {
	case <-started:
	case <-ctx.Done():
		t.Fatal("send not started")
	}
	if send() != shareResult("busy") {
		t.Fatal("overlapping send accepted")
	}
	if ShareCancel(t.TempDir()) != shareResult("inactive") {
		t.Fatal("other profile cancelled send")
	}
	if ShareCancel(dir) != shareResult("") {
		t.Fatal("cancel failed")
	}
	if got := <-result; got != shareResult("cancelled") {
		t.Fatal(got)
	}
	if ShareCancel(dir) != shareResult("inactive") {
		t.Fatal("cancel still active")
	}
}

func TestTailShareSOCKSReuseTarget(t *testing.T) {
	src := newRemoteFakeDaemon()
	src.self = rtPhone
	from := shareTransport{self: rtPhone.id, api: src}
	dest, err := (&remoteClientEnv{api: src}).peerAddr(rtSelf.id)
	if err != nil {
		t.Fatal(err)
	}
	c := &shareSOCKSConn{dest: dest}
	if err := from.validateReuse(t.Context(), rtSelf.id, c); err != nil {
		t.Fatal(err)
	}
	c.dest = dest.Next()
	if from.validateReuse(t.Context(), rtSelf.id, c) == nil {
		t.Fatal("changed address accepted")
	}
	if from.validateReuse(t.Context(), rtSelf.id, nil) == nil {
		t.Fatal("unbound connection accepted")
	}
}

func TestShareDialStages(t *testing.T) {
	var stages []string
	ctx := context.WithValue(t.Context(), sharePhaseKey{}, &sharePhase{report: func(stage string) { stages = append(stages, stage) }})
	count := 0
	dial := sharePhaseDial(func(context.Context, string) (net.Conn, error) {
		count++
		if count == 3 {
			return nil, net.ErrClosed
		}
		return nil, nil
	})
	for range 5 {
		_, _ = dial(ctx, "peer")
	}
	_, _ = dial(t.Context(), "peer")
	if got := strings.Join(stages, ","); got != "offering,retrying" {
		t.Fatalf("stages: %s", got)
	}
}

func TestShareEnergyPolicy(t *testing.T) {
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "limits.json"), []byte(`{"Quota":1073741824,"Rate":65536}`), 0600); err != nil {
		t.Fatal(err)
	}
	l, err := readShareLimits(dir)
	if err != nil || l.Streams != 4 || l.Rate != 65536 || l.effectiveStreams(true) != 2 {
		t.Fatal(l, err)
	}
	for _, n := range []int{-1, 0, 1, 4, 32, 33} {
		l.Streams = n
		if l.valid() != (n >= 1 && n <= 32) || l.effectiveStreams(false) != n || l.effectiveStreams(true) != min(n, 2) {
			t.Fatal(n)
		}
	}
}

func TestShareProgressSampling(t *testing.T) {
	s := &shareSession{receiving: map[string]bool{"lan.id": true}}
	now := time.Now()
	e := tailshare.Event{ID: "lan.id", Type: "progress", Done: 1, Total: 5}
	if !s.forward(e, now) || s.forward(e, now.Add(time.Millisecond*200)) || !s.forward(e, now.Add(time.Millisecond*500)) {
		t.Fatal("cadence")
	}
	out := e
	out.Outgoing = true
	out.Tag = "job"
	if !s.forward(out, now) {
		t.Fatal("shared direction budget")
	}
	e.Done = 5
	if !s.forward(e, now.Add(time.Millisecond*501)) || !s.receiving[e.ID] {
		t.Fatal("verification")
	}
	e.Type = "received"
	if !s.forward(e, now.Add(time.Second)) || len(s.receiving) != 0 || len(s.samples) != 1 {
		t.Fatal("cleanup")
	}
}
