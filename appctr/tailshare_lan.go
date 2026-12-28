package appctr

import (
	"context"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync/atomic"

	"github.com/bropines/tailshare"
	"github.com/bropines/tailshare/lan"
)

// LAN is a separate, optional engine. Its credentials never authenticate a
// tailnet connection, and failed LAN sends cannot fall back to another path.
type shareLAN struct {
	adapter         *lan.Adapter
	engine          *tailshare.Engine
	listener        net.Listener
	fingerprint     string
	stopped         chan struct{}
	unavailable     atomic.Bool
	discoveryFailed atomic.Bool
}

func shareLANAddresses() map[string]*lan.Adapter {
	if exitGuardOn.Load() {
		return nil
	}
	stateMu.Lock()
	snapshot := latestInterfaceState
	stateMu.Unlock()
	return shareLANFromSnapshot(snapshot)
}

// A published empty snapshot means the old address has disappeared. Only
// use the system fallback before the first Kotlin publication.
func shareLANFromSnapshot(snapshot string) map[string]*lan.Adapter {
	return shareLANInterfaces(snapshot, false)
}

func shareLANInterfaces(snapshot string, physical bool) map[string]*lan.Adapter {
	var locals []setupLocal
	if snapshot == "" {
		locals, _ = systemLocals()
	} else {
		for _, iface := range snapshotInterfaces(snapshot) {
			if !setupIfaceUsable(iface.Name, iface.Flags, true) {
				continue
			}
			for _, addr := range iface.AltAddrs {
				if ip, ok := addr.(*net.IPNet); ok {
					if local, ok := setupLocalOf(iface.Name, ip); ok {
						locals = append(locals, local)
					}
				}
			}
		}
	}
	out := map[string]*lan.Adapter{}
	for _, local := range locals {
		if physical && !(strings.HasPrefix(local.name, "wlan") || strings.HasPrefix(local.name, "eth")) {
			continue
		}
		if a, err := lan.FromPrefix(local.prefix); err == nil {
			out[local.prefix.Addr().String()] = a
		}
	}
	return out
}

// Managed routes are scoped to this profile. A stale service apply cannot
// silently override a route selected while the service was restarting.
func shareRoute(opt *StartOptions) (string, string) {
	if opt.ShareLanIP != "managed" || !filepath.IsAbs(opt.ShareDir) {
		return "legacy", configuredLAN(opt)
	}
	data, err := os.ReadFile(filepath.Join(opt.ShareDir, "route"))
	mode := string(data)
	if os.IsNotExist(err) {
		mode = "auto"
	}
	if mode != "lan" && mode != "auto" {
		return "tailscale", ""
	}
	if opt.ExitGuard {
		return mode, ""
	}
	return mode, sharePhysicalIP(opt.ShareDir)
}

func sharePhysicalIP(dir string) string {
	if exitGuardOn.Load() {
		return ""
	}
	stateMu.Lock()
	snapshot := latestInterfaceState
	stateMu.Unlock()
	ips := shareLANInterfaces(snapshot, true)
	if len(ips) > 1 {
		preferred, _ := os.ReadFile(filepath.Join(dir, "lan-ip"))
		if ips[string(preferred)] != nil {
			return string(preferred)
		}
	}
	return singleShareIP(ips)
}

// Do not guess which network is trusted when two interfaces are present.
func singleShareIP(ips map[string]*lan.Adapter) string {
	if len(ips) == 1 {
		for ip := range ips {
			return ip
		}
	}
	return ""
}

func SharePhysicalAddressesJSON() string {
	if exitGuardOn.Load() {
		return "[]"
	}
	stateMu.Lock()
	snapshot := latestInterfaceState
	stateMu.Unlock()
	ips := []string{}
	for ip := range shareLANInterfaces(snapshot, true) {
		ips = append(ips, ip)
	}
	slices.Sort(ips)
	return remoteReply(ips)
}

func ShareLanAddressesJSON() string {
	ips := []string{}
	for ip := range shareLANAddresses() {
		ips = append(ips, ip)
	}
	slices.Sort(ips)
	return remoteReply(ips)
}

func configuredLAN(opt *StartOptions) string {
	if opt.ShareLanIP == "" || opt.ExitGuard || exitGuardOn.Load() || !filepath.IsAbs(opt.ShareDir) {
		return ""
	}
	ip, err := os.ReadFile(filepath.Join(opt.ShareDir, "lan-ip"))
	if err != nil || string(ip) != opt.ShareLanIP {
		return ""
	}
	return opt.ShareLanIP
}

func (s *shareSession) startLAN(ip string, config tailshare.Config) {
	a := shareLANAddresses()[ip]
	if a == nil {
		return
	}
	cert, err := tailshare.LoadIdentity(filepath.Join(s.store, "lan-identity.pem"))
	if err != nil {
		return
	}
	config.Certificate = cert
	config.Pin = func(peer string) string {
		if !a.ValidPeer(peer) {
			return ""
		}
		return s.pins[peer]
	}
	config.Identify = a.Identify
	config.Dial = sharePhaseDial(a.Dial)
	config.ValidateReuse = a.ValidateReuse
	event := config.Event
	config.Event = func(e tailshare.Event) {
		e.ID = "lan." + e.ID
		event(e)
	}
	engine, err := tailshare.New(config)
	if err != nil {
		return
	}
	listener, err := a.Listen()
	if err != nil {
		engine.Close()
		return
	}
	l := &shareLAN{adapter: a, engine: engine, listener: listener, fingerprint: tailshare.Fingerprint(cert), stopped: make(chan struct{})}
	s.lan = l
	l.run(s.ctx, func() error { return engine.Serve(listener) }, func(ctx context.Context) error { return a.Respond(ctx, "TailSocks", l.fingerprint) })
}

// The responder is optional and its failure never disables direct transfers.
// It may advertise only while the corresponding TCP listener exists.
func (l *shareLAN) run(parent context.Context, serve func() error, respond func(context.Context) error) {
	ctx, stop := context.WithCancel(parent)
	go func() {
		defer close(l.stopped)
		if err := respond(ctx); err != nil && ctx.Err() == nil {
			l.discoveryFailed.Store(true)
		}
	}()
	go func() {
		_ = serve()
		l.unavailable.Store(true)
		stop()
	}()
}

func ShareLanDiscover(dir string) string {
	s := currentShare(dir)
	if s == nil {
		return shareResult("inactive")
	}
	s.lanMu.RLock()
	l := s.lan
	s.lanMu.RUnlock()
	if l == nil || l.unavailable.Load() || exitGuardOn.Load() {
		return shareResult("inactive")
	}
	peers, err := l.adapter.Discover(s.ctx)
	if err != nil || s.ctx.Err() != nil || l.unavailable.Load() {
		return shareResult("lan_unavailable")
	}
	return remoteReply(map[string]any{"ok": true, "peers": peers})
}

func (s *shareSession) engineForPeer(peer string) *tailshare.Engine {
	s.lanMu.RLock()
	defer s.lanMu.RUnlock()
	if !strings.HasPrefix(peer, "lan:") {
		if s.route == "lan" {
			return nil
		}
		return s.engine
	}
	if s.lan == nil || s.lan.unavailable.Load() || !s.lan.adapter.ValidPeer(peer) || exitGuardOn.Load() {
		return nil
	}
	return s.lan.engine
}

func (s *shareSession) engineForOffer(id string) (*tailshare.Engine, string) {
	s.lanMu.RLock()
	defer s.lanMu.RUnlock()
	id, ok := strings.CutPrefix(id, s.prefix)
	if !ok {
		return nil, ""
	}
	if lanID, ok := strings.CutPrefix(id, "lan."); ok {
		if s.lan == nil || s.lan.unavailable.Load() || exitGuardOn.Load() {
			return nil, ""
		}
		return s.lan.engine, lanID
	}
	if s.route == "lan" {
		return nil, ""
	}
	return s.engine, id
}

// Reconfigure on a published network change, including Wi-Fi appearing after
// startup. A changed mask on the same address invalidates the old peer scope.
func shareNetworkChanged() {
	shares.Lock()
	defer shares.Unlock()
	s := shares.session
	if s == nil || !shares.enabled || shares.route == "tailscale" {
		return
	}
	if shares.guard {
		shares.lanIP = ""
	} else if shares.route == "auto" || shares.route == "lan" {
		shares.lanIP = sharePhysicalIP(shares.dir)
	}
	next := shareLANAddresses()[shares.lanIP]
	if !s.lan.needsRebind(next) && s.lanIP == shares.lanIP {
		return
	}
	// Rotate only the physical listener. A Wi-Fi change must not interrupt
	// an unrelated transfer already running on the tailnet.
	s.lanMu.Lock()
	defer s.lanMu.Unlock()
	if l := s.lan; l != nil {
		l.unavailable.Store(true)
		_ = l.engine.Close()
		_ = l.listener.Close()
		<-l.stopped
		s.lan = nil
	}
	s.lanIP = shares.lanIP
	if next != nil {
		s.startLAN(s.lanIP, s.config)
	}
}

func (l *shareLAN) needsRebind(next *lan.Adapter) bool {
	if l == nil {
		return next != nil
	}
	return next == nil || *l.adapter != *next || l.unavailable.Load() || l.discoveryFailed.Load()
}
