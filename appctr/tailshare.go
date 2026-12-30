package appctr

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"maps"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/bropines/tailshare"
	"tailscale.com/atomicfile"
)

// ShareDelegate queues events to Kotlin. It must not synchronously re-enter
// the bridge, perform disk IO, or block on UI.
type ShareDelegate interface {
	OnShareEvent(json string)
}

type shareSession struct {
	cacheDir            string
	lanMu               sync.RWMutex
	config              tailshare.Config
	route               string
	lan                 *shareLAN
	lanIP               string
	self, store         string
	sendMu              sync.Mutex
	changing            bool
	receiving           map[string]bool
	samples             map[string]time.Time
	streams             int
	sends               map[string]context.CancelFunc
	discards            map[string]context.CancelFunc
	limits              shareLimits
	engine              *tailshare.Engine
	cancel              context.CancelFunc
	ctx                 context.Context
	prefix, fingerprint string
	pins                map[string]string // immutable for the lifetime of the engine
	listener            net.Listener
}

type shareBridge struct {
	cacheDir string
	guard    bool
	route    string
	conserve bool
	lanIP    string
	sync.Mutex
	dir, statePath string
	enabled        bool
	ctx            context.Context
	session        *shareSession
	problem        string
}

var shares shareBridge
var shareEvents struct {
	sync.Mutex
	delegate ShareDelegate
}

func SetShareDelegate(d ShareDelegate) {
	shareEvents.Lock()
	shareEvents.delegate = d
	shareEvents.Unlock()
}

func notifyShare(dir, self, prefix, uuid string, e tailshare.Event) {
	shareEvents.Lock()
	defer shareEvents.Unlock()
	if d := shareEvents.delegate; d != nil {
		size := e.Total
		if size == 0 {
			size = int64(e.Size)
		}
		data, _ := json.Marshal(map[string]any{
			"dir": dir, "self": self, "kind": e.Type, "type": e.Kind, "id": prefix + e.ID, "peerId": e.PeerID,
			"url": e.URL, "text": e.Text, "name": e.Name, "mime": e.MIME, "path": e.Path,
			"size": size, "done": e.Done, "outbound": e.Outgoing, "uuid": uuid,
			"count": e.Count, "rate": e.BytesPerSecond, "eta": e.ETASeconds,
		})
		d.OnShareEvent(string(data))
	}
}

// The private directory is bound once per embedded daemon run. Applying
// settings for a different profile may close the port but cannot open it.
func shareStart(ctx context.Context, opt *StartOptions) {
	shares.Lock()
	defer shares.Unlock()
	shares.ctx, shares.dir, shares.statePath = ctx, opt.ShareDir, opt.StatePath
	shares.cacheDir = opt.ShareCacheDir
	shares.guard = opt.ExitGuard
	shares.route, shares.lanIP = shareRoute(opt)
	shares.conserve = opt.ShareConserve
	shares.enabled = shareOptedIn(opt)
	shares.reconcile()
}

// An old StartOptions may be applied after the UI has removed its opt-in.
func shareOptedIn(opt *StartOptions) bool {
	if !opt.ShareEnabled || !filepath.IsAbs(opt.ShareDir) {
		return false
	}
	info, err := os.Stat(filepath.Join(opt.ShareDir, "enabled"))
	return err == nil && info.Mode().IsRegular()
}

// ShareDisable closes this profile immediately even if an unrelated setting
// prevents the service from applying a new configuration.
func ShareDisable(dir string) {
	shares.Lock()
	defer shares.Unlock()
	if shares.dir == dir {
		shares.enabled = false
		shares.stop()
		shares.problem = "inactive"
	}
}

func shareSwitch(opt *StartOptions) {
	shares.Lock()
	defer shares.Unlock()
	shares.guard = opt.ExitGuard
	shares.route, shares.lanIP = shareRoute(opt)
	shares.conserve = opt.ShareConserve
	shares.enabled = shareOptedIn(opt) && shares.dir == opt.ShareDir && shares.statePath == opt.StatePath
	shares.reconcile()
}

func shareBackendChanged() {
	shares.Lock()
	defer shares.Unlock()
	shares.reconcile()
}

func shareRelease() {
	shares.Lock()
	defer shares.Unlock()
	shares.stop()
	shares.enabled = false
	shares.ctx, shares.dir, shares.statePath = nil, "", ""
	shares.cacheDir = ""
	shares.problem = ""
}

func (b *shareBridge) stop() {
	if s := b.session; s != nil {
		b.session = nil
		s.cancel()
		if l := s.lan; l != nil {
			_ = l.engine.Close()
			_ = l.listener.Close()
			<-l.stopped
		}
		_ = s.engine.Close()
		// Serve may not yet have acquired the listener.
		if s.listener != nil {
			if b == &shares {
				setShareListening(false)
			}
			_ = s.listener.Close()
		}
		notifyShare(b.dir, s.self, "", "", tailshare.Event{Type: "closed"})
	}
}

// SelfChange uses tailcfg.Node.StableID, while InitialStatus uses the
// string ID of an ipnstate.PeerStatus. A numeric NodeID is not a stable ID.
func shareNodeID(peer *BusPeer) string {
	if peer == nil {
		return ""
	}
	if peer.StableID != "" {
		return peer.StableID
	}
	var id string
	if json.Unmarshal(peer.ID, &id) != nil {
		return ""
	}
	return id
}

func (b *shareBridge) reconcile() {
	state := GetBusState()
	self := shareNodeID(state.Self)
	if b.session != nil && (b.session.self != self || b.session.route != b.route || b.session.lanIP != b.lanIP) {
		b.stop()
	}
	if !b.enabled || !filepath.IsAbs(b.dir) || b.ctx == nil || b.ctx.Err() != nil || state.BackendState != "Running" || !remoteIsNodeID(self) {
		b.stop()
		b.problem = "inactive"
		return
	}
	if b.session == nil {
		b.problem = b.start(self)
	}
}

func (b *shareBridge) start(self string) string {
	dir := b.dir
	store := filepath.Join(dir, "nodes", self)
	if err := os.MkdirAll(store, 0700); err != nil {
		return "storage"
	}
	cert, err := tailshare.LoadIdentity(filepath.Join(store, "identity.pem"))
	if err != nil {
		return "storage"
	}
	pins, err := readSharePins(store)
	if err != nil {
		return "storage"
	}
	socks, user, pass, _ := GConfig.get()
	transport := shareTransport{api: remoteDaemonAPI{}, self: self, socks: socks, user: user, pass: pass}
	prefix := rand.Text() + "."
	limits, err := readShareLimits(store)
	if err != nil {
		return "storage"
	}
	s := &shareSession{limits: limits, self: self, store: store, prefix: prefix, fingerprint: tailshare.Fingerprint(cert), pins: pins}
	s.cacheDir = b.cacheDir
	s.streams = limits.effectiveStreams(b.conserve)
	config := tailshare.Config{
		MaxStreams:    s.streams,
		Certificate:   cert,
		MaxInboxBytes: limits.Quota, BytesPerSecond: limits.Rate,
		ReceiveDir:    filepath.Join(s.payloadRoot(dir), "nodes", self, "incoming"),
		Identify:      transport.identify,
		Dial:          sharePhaseDial(transport.dial),
		ValidateReuse: transport.validateReuse,
		Pin: func(id string) string {
			if !remoteIsNodeID(id) {
				return ""
			}
			return pins[id]
		},
		Event: func(e tailshare.Event) {
			if s.forward(e, time.Now()) {
				notifyShare(dir, self, prefix, e.Tag, e)
			}
		},
	}
	engine, err := tailshare.New(config)
	if err != nil {
		return "failed"
	}
	var listener net.Listener
	if b.route != "lan" {
		listener, err = net.Listen("tcp4", net.JoinHostPort("127.0.0.1", strconv.Itoa(tailshare.Port)))
		if err != nil {
			_ = engine.Close()
			return "port_in_use"
		}
	}
	s.route, s.config = b.route, config
	ctx, cancel := context.WithCancel(b.ctx)
	s.engine, s.listener, s.ctx, s.cancel = engine, listener, ctx, cancel
	s.lanIP = b.lanIP
	if b.lanIP != "" {
		s.startLAN(b.lanIP, config)
	}
	b.session = s
	if listener == nil {
		return ""
	}
	if b == &shares {
		setShareListening(true)
	}
	go func() {
		_ = engine.Serve(listener)
		b.Lock()
		defer b.Unlock()
		if b.session == s {
			b.stop()
			b.problem = "failed"
		}
	}()
	return ""
}

func readSharePins(dir string) (map[string]string, error) {
	pins := map[string]string{}
	raw, err := os.ReadFile(filepath.Join(dir, "pins.json"))
	if errors.Is(err, os.ErrNotExist) {
		return pins, nil
	}
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal(raw, &pins); err != nil {
		return nil, err
	}
	if pins == nil {
		return nil, errors.New("invalid trust store")
	}
	return pins, nil
}

func ShareStateJSON() string {
	shares.Lock()
	defer shares.Unlock()
	s := shares.session
	result := map[string]any{"dir": shares.dir, "ok": s != nil, "listening": s != nil}
	if s != nil {
		result["self"] = s.self
		result["route"] = s.route
		result["streams"], result["effectiveStreams"] = s.limits.Streams, s.streams
		result["quota"], result["rate"] = s.limits.Quota, s.limits.Rate
		if s.lan != nil && !s.lan.unavailable.Load() {
			result["lanIP"], result["lanFingerprint"] = s.lanIP, s.lan.fingerprint
			if s.lan.discoveryFailed.Load() {
				result["lanError"] = "lan_discovery_unavailable"
			}
		} else if s.lanIP != "" {
			result["lanError"] = "lan_unavailable"
		}
		result["fingerprint"], result["pins"] = s.fingerprint, s.pins
	} else {
		result["error"] = shares.problem
	}
	return remoteReply(result)
}

func shareResult(problem string) string {
	if problem == "" {
		return `{"ok":true}`
	}
	return remoteReply(map[string]any{"ok": false, "error": problem})
}

// SharePin stores a full SHA-256 leaf digest checked by the user. An empty
// value revokes it. Replacing the engine invalidates outstanding approvals
// and connections even when an authenticated request is already in flight.
func SharePin(dir, peerID, fingerprint string) string {
	shares.Lock()
	defer shares.Unlock()
	s := shares.session
	if s == nil || dir != shares.dir || s.ctx.Err() != nil {
		return shareResult("inactive")
	}
	if strings.HasPrefix(peerID, "lan:") {
		if !(fingerprint == "" && s.pins[peerID] != "") && s.engineForPeer(peerID) == nil {
			return shareResult("invalid_peer")
		}
	} else if !remoteIsNodeID(peerID) || peerID == s.self {
		return shareResult("invalid_peer")
	}
	pins := maps.Clone(s.pins)
	if fingerprint == "" {
		delete(pins, peerID)
	} else {
		fp := strings.ToLower(strings.TrimSpace(fingerprint))
		if data, err := hex.DecodeString(fp); err != nil || len(data) != 32 || fp == s.fingerprint || s.lan != nil && fp == s.lan.fingerprint {
			return shareResult("invalid_pin")
		}
		if old := pins[peerID]; old != "" && old != fp {
			return shareResult("pin_exists")
		}
		for node, pin := range pins {
			if node != peerID && pin == fp {
				return shareResult("invalid_pin")
			}
		}
		pins[peerID] = fp
	}
	if maps.Equal(s.pins, pins) {
		return shareResult("")
	}
	data, err := json.Marshal(pins)
	if err != nil || atomicfile.WriteFile(filepath.Join(s.store, "pins.json"), data, 0600) != nil {
		return shareResult("storage")
	}
	shares.stop()
	shares.reconcile()
	return shareResult(shares.problem)
}

func currentShare(dir string) *shareSession {
	shares.Lock()
	defer shares.Unlock()
	if s := shares.session; s != nil && dir == shares.dir && s.ctx.Err() == nil {
		return s
	}
	return nil
}

var (
	errShareFile = errors.New("invalid staged file")
)

func shareError(err error) string {
	switch {
	case err == nil:
		return shareResult("")
	case errors.Is(err, errShareFile), errors.Is(err, tailshare.ErrFile):
		return shareResult("invalid_file")
	case errors.Is(err, tailshare.ErrUntrusted):
		return shareResult("unpaired")
	case errors.Is(err, tailshare.ErrRejected):
		return shareResult("rejected")
	case errors.Is(err, tailshare.ErrLink):
		return shareResult("invalid_link")
	case errors.Is(err, tailshare.ErrExpired), errors.Is(err, tailshare.ErrOffer), errors.Is(err, context.DeadlineExceeded):
		return shareResult("expired")
	case errors.Is(err, tailshare.ErrBusy):
		return shareResult("busy")
	default:
		return shareResult("failed")
	}
}

func ShareSendLink(dir, peerID, link, self, pin string) string {
	return shareSend(dir, peerID, self, pin, "", 90*time.Second, func(ctx context.Context, s *shareSession, engine *tailshare.Engine) error {
		return engine.SendLink(ctx, peerID, link)
	})
}

// ShareSendText receives only a caller-supplied snapshot. The bridge never
// reads the clipboard or puts the received text on it.
func ShareSendText(dir, peerID, text, self, pin string) string {
	if len(text) == 0 || len(text) > 64<<10 || strings.ContainsRune(text, 0) {
		return shareResult("invalid_text")
	}
	return shareSend(dir, peerID, self, pin, "", 90*time.Second, func(ctx context.Context, s *shareSession, engine *tailshare.Engine) error {
		return engine.SendText(ctx, peerID, text)
	})
}

func shareSend(dir, peerID, self, pin, tag string, timeout time.Duration, send func(context.Context, *shareSession, *tailshare.Engine) error) string {
	s := currentShare(dir)
	if s == nil {
		return shareResult("inactive")
	}
	if self == "" || self != s.self || pin == "" || pin != s.pins[peerID] {
		return shareResult("unpaired")
	}
	// Text and links have their own slot. A file never blocks this lane.
	s.sendMu.Lock()
	if s.sends == nil {
		s.sends = make(map[string]context.CancelFunc)
	}
	if s.changing || s.sends[tag] != nil || tag != "" && len(s.sends) >= 5 {
		s.sendMu.Unlock()
		return shareResult("busy")
	}
	var ctx context.Context
	var cancel context.CancelFunc
	if timeout > 0 {
		ctx, cancel = context.WithTimeout(s.ctx, timeout)
	} else {
		ctx, cancel = context.WithCancel(s.ctx)
	}
	var discarded atomic.Bool
	if tag != "" {
		if s.discards == nil {
			s.discards = make(map[string]context.CancelFunc)
		}
		var discard context.CancelFunc
		ctx, discard = tailshare.WithDiscardOnCancel(ctx)
		s.discards[tag] = func() { discarded.Store(true); discard() }
	}
	s.sends[tag] = cancel
	s.sendMu.Unlock()
	defer func() {
		cancel()
		s.sendMu.Lock()
		delete(s.sends, tag)
		delete(s.discards, tag)
		delete(s.samples, "out:"+tag)
		s.sendMu.Unlock()
	}()
	if tag != "" {
		ctx = tailshare.WithTag(ctx, tag)
		ctx = shareTrackSend(ctx, dir, self, peerID, tag, s.prefix)
	}
	engine := s.engineForPeer(peerID)
	if engine == nil {
		return shareResult("lan_unavailable")
	}
	err := send(ctx, s, engine)
	if err != nil && discarded.Load() {
		return shareResult("discarded")
	}
	if err != nil && ctx.Err() == context.Canceled {
		return shareResult("cancelled")
	}
	return shareError(err)
}

func ShareCancel(dir string) string { return shareCancel(dir, "") }
func ShareCancelFile(dir, uuid string) string {
	if uuid == "" {
		return shareResult("inactive")
	}
	return shareCancel(dir, uuid)
}
func shareCancel(dir, tag string) string {
	s := currentShare(dir)
	if s == nil {
		return shareResult("inactive")
	}
	s.sendMu.Lock()
	defer s.sendMu.Unlock()
	if s.sends[tag] == nil {
		return shareResult("inactive")
	}
	s.sends[tag]()
	return shareResult("")
}

func ShareProbe(dir, peerID string) string {
	s := currentShare(dir)
	if s == nil {
		return shareResult("inactive")
	}
	if s.pins[peerID] == "" {
		return shareResult("unpaired")
	}
	timeout := 10 * time.Second
	if strings.HasPrefix(peerID, "lan:") {
		timeout = 2 * time.Second
	}
	ctx, cancel := context.WithTimeout(s.ctx, timeout)
	defer cancel()
	engine := s.engineForPeer(peerID)
	if engine == nil {
		return shareResult("lan_unavailable")
	}
	return shareError(engine.Probe(ctx, peerID))
}

func shareDecide(dir, id string, accept bool) string {
	s := currentShare(dir)
	if s == nil {
		return shareResult("inactive")
	}
	key := strings.TrimPrefix(id, s.prefix)
	engine, id := s.engineForOffer(id)
	if engine == nil {
		return shareResult("expired")
	}
	if accept {
		// Reserve before Accept. SDK callbacks can run before Accept returns.
		s.sendMu.Lock()
		if s.changing || s.receiving[key] {
			s.sendMu.Unlock()
			return shareResult("busy")
		}
		if s.receiving == nil {
			s.receiving = make(map[string]bool)
		}
		s.receiving[key] = true
		s.sendMu.Unlock()
		err := engine.Accept(id)
		if err != nil {
			s.sendMu.Lock()
			delete(s.receiving, key)
			s.sendMu.Unlock()
		}
		return shareError(err)
	}
	return shareError(engine.Reject(id))
}
func ShareAccept(dir, id string) string { return shareDecide(dir, id, true) }
func ShareReject(dir, id string) string { return shareDecide(dir, id, false) }

// Limit progress before JSON, JNI and main-thread dispatch. Each direction
// retains its first sample and the final verification boundary. No idle timers.
func (s *shareSession) forward(e tailshare.Event, now time.Time) bool {
	s.sendMu.Lock()
	defer s.sendMu.Unlock()
	key := "in:" + e.ID
	if e.Outgoing {
		key = "out:" + e.Tag
	}
	if e.Type != "progress" {
		if !e.Outgoing && e.Type != "offer" {
			delete(s.receiving, e.ID)
			delete(s.samples, key)
		}
		return true
	}
	if e.Done != e.Total && now.Sub(s.samples[key]) < 500*time.Millisecond {
		return false
	}
	if s.samples == nil {
		s.samples = make(map[string]time.Time)
	}
	s.samples[key] = now
	return true
}
