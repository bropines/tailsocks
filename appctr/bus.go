package appctr

// bus.go — IPN Bus Listener: subscribes to the tailscaled LocalAPI event
// stream (Notify struct) and maintains an in-memory snapshot of daemon state.

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httptrace"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// ─── IPN Notify snapshot ───────────────────────────────────────────────────

// BusNotify mirrors the tailscaled Notify struct fields used by appctr.
type BusNotify struct {
	// Session / version
	Version    string  `json:"Version,omitempty"`
	SessionID  string  `json:"SessionID,omitempty"`
	ErrMessage *string `json:"ErrMessage,omitempty"`

	// Connectivity state (0=NoState, 1=InUseOtherUser, 2=NeedsLogin, 3=NeedsMachineAuth, 4=Stopped, 5=Starting, 6=Running)
	State *int `json:"State,omitempty"`

	// Preferences
	Prefs *BusPrefs `json:"Prefs,omitempty"`

	// The node's status on connect (NotifyInitialStatus), with every peer
	// because the mask also asks for peer changes: the baseline that
	// PeersChanged and SelfChange then update.
	InitialStatus *BusStatus `json:"InitialStatus,omitempty"`

	// Incremental peer updates
	PeersChanged     []*BusPeer        `json:"PeersChanged,omitempty"`
	PeersRemoved     []json.RawMessage `json:"PeersRemoved,omitempty"` // []NodeID
	PeerChangedPatch []*BusPeerPatch   `json:"PeerChangedPatch,omitempty"`

	// Health & suggestions
	Health            *BusHealth `json:"Health,omitempty"`
	SuggestedExitNode *string    `json:"SuggestedExitNode,omitempty"`

	// Self-node change
	SelfChange *BusPeer `json:"SelfChange,omitempty"`

	// Client update availability
	ClientVersion *BusClientVersion `json:"ClientVersion,omitempty"`

	// Engine stats
	Engine *BusEngineStatus `json:"Engine,omitempty"`

	// Auth
	BrowseToURL   *string   `json:"BrowseToURL,omitempty"`
	LoginFinished *struct{} `json:"LoginFinished,omitempty"`

	// Taildrop transfers being received (ipn.Notify.IncomingFiles). nil = this
	// Notify says nothing about transfers; non-nil but empty = none in flight
	// (ipn/backend.go:432-439; the daemon always sends a non-nil slice when it
	// reports, feature/taildrop/taildrop.go:181-184).
	IncomingFiles []BusPartialFile `json:"IncomingFiles,omitempty"`
}

// BusPartialFile mirrors ipn.PartialFile (ipn/backend.go:603-619): one
// incoming Taildrop transfer as the daemon reports it on the bus.
type BusPartialFile struct {
	Name         string `json:"Name"`                  // e.g. "foo.jpg"
	Started      string `json:"Started"`               // RFC 3339, time the transfer started
	DeclaredSize int64  `json:"DeclaredSize"`          // or -1 if unknown
	Received     int64  `json:"Received"`              // bytes copied so far
	PartialPath  string `json:"PartialPath,omitempty"` // direct mode: the in-progress "*.partial" path
	FinalPath    string `json:"FinalPath,omitempty"`   // direct mode, with Done: where the file ended up
	Done         bool   `json:"Done,omitempty"`        // direct mode: closed and renamed into place
}

// BusPrefs mirrors the subset of ipn.Prefs we care about.
type BusPrefs struct {
	ControlURL      string   `json:"ControlURL,omitempty"`
	RouteAll        bool     `json:"RouteAll,omitempty"`
	ExitNodeID      string   `json:"ExitNodeID,omitempty"`
	ExitNodeIP      string   `json:"ExitNodeIP,omitempty"`
	AutoExitNode    string   `json:"AutoExitNode,omitempty"`
	CorpDNS         bool     `json:"CorpDNS,omitempty"`
	WantRunning     bool     `json:"WantRunning,omitempty"`
	ShieldsUp       bool     `json:"ShieldsUp,omitempty"`
	AdvertiseRoutes []string `json:"AdvertiseRoutes,omitempty"`
	Hostname        string   `json:"Hostname,omitempty"`
}

// BusPeer mirrors tailcfg.Node / ipnstate.PeerStatus fields we need.
type BusPeer struct {
	ID             json.RawMessage `json:"ID,omitempty"`     // tailcfg.NodeID in a Node, the StableID in a PeerStatus
	NodeID         int64           `json:"NodeID,omitempty"` // ipnstate.PeerStatus only
	StableID       string          `json:"StableID,omitempty"`
	Name           string          `json:"Name,omitempty"` // FQDN
	HostName       string          `json:"HostName,omitempty"`
	DNSName        string          `json:"DNSName,omitempty"`
	OS             string          `json:"OS,omitempty"`
	Addresses      []string        `json:"Addresses,omitempty"` // CIDR strings
	TailscaleIPs   []string        `json:"TailscaleIPs,omitempty"`
	Online         *bool           `json:"Online,omitempty"`
	Active         bool            `json:"Active,omitempty"`
	ExitNode       bool            `json:"ExitNode,omitempty"`
	ExitNodeOption bool            `json:"ExitNodeOption,omitempty"`
	AllowedIPs     []string        `json:"AllowedIPs,omitempty"` // exit-node offer and subnet routes, for the netmap and routes signatures (events.go)
	Tags           []string        `json:"Tags,omitempty"`
	Capabilities   []string        `json:"Capabilities,omitempty"`
	Relay          string          `json:"Relay,omitempty"` // preferred DERP region
	LastSeen       *string         `json:"LastSeen,omitempty"`
}

// BusPeerPatch mirrors tailcfg.PeerChange.
type BusPeerPatch struct {
	NodeID   json.RawMessage `json:"NodeID,omitempty"`
	Online   *bool           `json:"Online,omitempty"`
	LastSeen *string         `json:"LastSeen,omitempty"`
	DERPHome *int            `json:"DERPHome,omitempty"`
}

// BusStatus mirrors the parts of ipnstate.Status the bus seeds from.
type BusStatus struct {
	Self           *BusPeer            `json:"Self,omitempty"`
	TailscaleIPs   []string            `json:"TailscaleIPs,omitempty"`
	MagicDNSSuffix string              `json:"MagicDNSSuffix,omitempty"`
	CurrentTailnet *BusTailnet         `json:"CurrentTailnet,omitempty"`
	Peer           map[string]*BusPeer `json:"Peer,omitempty"`
}

// BusTailnet mirrors ipnstate.TailnetStatus.
type BusTailnet struct {
	MagicDNSSuffix string `json:"MagicDNSSuffix,omitempty"`
}

// BusHealth mirrors health.State.
type BusHealth struct {
	Warnings map[string]struct {
		WarnableCode        string     `json:"WarnableCode,omitempty"`
		Severity            string     `json:"Severity,omitempty"`
		Title               string     `json:"Title,omitempty"`
		Text                string     `json:"Text,omitempty"`
		BrokenSince         *time.Time `json:"BrokenSince,omitempty"`
		ImpactsConnectivity bool       `json:"ImpactsConnectivity,omitempty"`
	} `json:"Warnings,omitempty"`
}

// BusEngineStatus mirrors ipn.EngineStatus.
type BusEngineStatus struct {
	RBytes    int64 `json:"RBytes,omitempty"`
	WBytes    int64 `json:"WBytes,omitempty"`
	NumLive   int   `json:"NumLive,omitempty"`
	LiveDERPs int   `json:"LiveDERPs,omitempty"`
}

// BusClientVersion mirrors tailcfg.ClientVersion.
type BusClientVersion struct {
	RunningLatest bool   `json:"RunningLatest,omitempty"`
	LatestVersion string `json:"LatestVersion,omitempty"`
}

// ─── In-memory state snapshot ────────────────────────────────────────────────

type busStateSnapshot struct {
	BackendState   string
	AuthURL        string
	TailscaleIPs   []string
	Self           *BusPeer
	Health         []BusHealthWarning
	Prefs          *BusPrefs
	ClientVersion  *BusClientVersion
	MagicDNSSuffix string
	// IncomingFiles is the last non-nil Notify.IncomingFiles seen. It is NOT
	// cleared when transfers finish: with NotifyRateLimit in the watch mask
	// (busWatchMask) an empty slice is not "notable" (ipn/ipnlocal/bus.go:244
	// needs len > 0) and mergeBoringNotifies never carries IncomingFiles, so an
	// empty Notify never reaches us — and the daemon sends none after the final
	// Done entry anyway (send.go: SendFileNotify, then the deferred Delete).
	// The last Done entry therefore stays here until resetBusState().
	IncomingFiles []BusPartialFile
	// Engine is the last engine status the daemon sent: live relays and live
	// peers. Nil until the first one arrives.
	Engine *BusEngineStatus
}

// BusHealthWarning is one of the daemon's health warnings, as the app shows
// it. Text keeps its old meaning — the body, or the title when there is no
// body — so existing readers are unchanged; the rest is what the app needs to
// decide how loudly to say it: how serious, whether traffic is affected, and
// how long it has been broken (a warning that has only just appeared is often
// gone a second later, and is not worth a banner).
type BusHealthWarning struct {
	Code                string
	Title               string `json:",omitempty"`
	Text                string
	Severity            string `json:",omitempty"` // "high", "medium" or "low"
	ImpactsConnectivity bool   `json:",omitempty"`
	BrokenSinceMs       int64  `json:",omitempty"` // Unix milliseconds; 0 when unknown
}

var (
	busState   busStateSnapshot
	busStateMu sync.RWMutex
)

// GetBusState returns a read-only copy of the current daemon state snapshot.
func GetBusState() busStateSnapshot {
	busStateMu.RLock()
	defer busStateMu.RUnlock()
	return busState
}

// GetHealthWarningsJSON returns the daemon's current health warnings, as the
// IPN bus last reported them, as a JSON array of {"Code","Text"} objects —
// "[]" when there are none or no daemon is attached. The coordination server
// speaks to the user only through these (for example when it refuses a node
// whose reported OS changed), so the service reads them on its tick.
func GetHealthWarningsJSON() string {
	busStateMu.RLock()
	warnings := busState.Health
	busStateMu.RUnlock()
	if len(warnings) == 0 {
		return "[]"
	}
	recheckDNSWarning(warnings)
	b, err := json.Marshal(warnings)
	if err != nil {
		return "[]"
	}
	return string(b)
}

// resetBusState forgets everything learned from the previous daemon (or
// profile). The snapshot short-circuits GetBackendState and GetLoginURL, so
// left in place it answered for a daemon that no longer existed: "Running" for
// a successor still in NoState, or a dead AuthURL that turned SetPrefs into a
// silent no-op. With an empty snapshot those fall through to one live status
// query and the bus listener repopulates it from there.
//
// The app is told what that changed (events.go): a snapshot gone empty is a
// state, health, prefs and netmap change like any other.
func resetBusState() {
	busStateMu.Lock()
	busState = busStateSnapshot{}
	busEngineAt = time.Time{}
	lastHealthFingerprint = ""
	resetPeerFacts()
	kinds := takeEventChangesLocked()
	busStateMu.Unlock()
	daemonEvents.publish(kinds...)
}

// ─── Shared DNS state (written here, read in dns.go) ────────────────────────

var splitDNSCache sync.Map // domain → []string resolverIPs, for the DNS screen only (status.go)
var nodesCache sync.Map    // hostname / FQDN → []string IPs

// nodeNames records which nodesCache keys each node put there, by its
// tailcfg.NodeID, so that a node that is removed or renamed takes its old
// names with it: without this the cache only ever grew, and a name kept
// resolving to the address of a device that had left the tailnet.
var (
	nodeNamesMu sync.Mutex
	nodeNames   = map[int64][]string{}
)

// resetNodeCache empties the MagicDNS name cache and its index.
func resetNodeCache() {
	nodeNamesMu.Lock()
	defer nodeNamesMu.Unlock()
	nodesCache.Range(func(key, _ interface{}) bool {
		nodesCache.Delete(key)
		return true
	})
	nodeNames = map[int64][]string{}
}

// setNodeNames makes names the cache keys node id owns and drops the ones it
// owned before and no longer does, unless another node has the same name (the
// short name of a node shared in from another tailnet can match a local one).
// No names removes the node.
func setNodeNames(id int64, names []string) {
	nodeNamesMu.Lock()
	defer nodeNamesMu.Unlock()
	old := nodeNames[id]
	if len(names) == 0 {
		delete(nodeNames, id)
	} else {
		nodeNames[id] = names
	}
	for _, name := range old {
		kept := false
		for _, owned := range nodeNames {
			if slices.Contains(owned, name) {
				kept = true
				break
			}
		}
		if !kept {
			nodesCache.Delete(name)
		}
	}
}

// peerNodeID is p's tailcfg.NodeID, or 0 when the message does not carry it.
// A tailcfg.Node (PeersChanged, SelfChange) has it as ID; an
// ipnstate.PeerStatus (InitialStatus) as NodeID, its ID being the StableID.
func peerNodeID(p *BusPeer) int64 {
	if p.NodeID != 0 {
		return p.NodeID
	}
	id, err := strconv.ParseInt(string(p.ID), 10, 64)
	if err != nil {
		return 0
	}
	return id
}

var magicDNSSuffix string
var magicDNSSuffixMu sync.RWMutex

func getMagicDNSSuffix() string {
	magicDNSSuffixMu.RLock()
	defer magicDNSSuffixMu.RUnlock()
	return magicDNSSuffix
}

func setMagicDNSSuffix(s string) {
	magicDNSSuffixMu.Lock()
	magicDNSSuffix = s
	magicDNSSuffixMu.Unlock()
}

// ─── Bus lifecycle ───────────────────────────────────────────────────────────

// lastHealthFingerprint suppresses repeated identical health reports. Guarded
// by busStateMu like the snapshot it describes.
var lastHealthFingerprint string

var busCancel context.CancelFunc

// busConnected is true while the listener holds an open stream from the
// daemon: the snapshot is then current, not merely the last thing heard.
var busConnected atomic.Bool

// busGen is bumped every time a new listener's cancel is installed. A listener
// goroutine captures the generation it was born with and only clears busCancel
// if it still owns the current one — a Stop()->Start() may have already replaced
// the listener while a stale goroutine was winding down, and an unconditional
// nil would wipe the NEW listener's cancel and leak it.
var busGen uint64
var busMu sync.Mutex

// EnsureIPNBusListener starts the bus listener goroutine if not already running.
// The listener waits for the LocalAPI socket to accept connections before it
// issues its first request, so calling this during startup is safe.
func EnsureIPNBusListener() {
	busMu.Lock()
	defer busMu.Unlock()
	if busCancel != nil {
		return
	}

	stateMu.Lock()
	sock := PC.Socket()
	stateMu.Unlock()
	if sock == "" {
		return
	}

	slog.Info("Starting IPN Bus Listener...")
	busCtx, cancel := context.WithCancel(context.Background())
	busCancel = cancel
	busGen++
	gen := busGen
	go func() {
		if !waitForLocalAPI(busCtx, 30*time.Second) {
			if busCtx.Err() == nil {
				slog.Warn("IPN Bus: daemon socket never became ready, listener not started")
			}
			busMu.Lock()
			// Only clear if we still own the current listener; a Stop()->Start()
			// may have installed a newer cancel that must not be dropped.
			if busGen == gen {
				busCancel = nil
			}
			busMu.Unlock()
			cancel()
			return
		}
		startIPNBusListener(busCtx, gen)
	}()
}

// StopIPNBusListener cancels the running bus listener, and the engine watch
// with it.
func StopIPNBusListener() {
	stopEngineWatch()
	busMu.Lock()
	defer busMu.Unlock()
	if busCancel != nil {
		slog.Info("Stopping IPN Bus Listener...")
		busCancel()
		busCancel = nil
	}
}

// ─── Listener loop ───────────────────────────────────────────────────────────

func startIPNBusListener(ctx context.Context, gen uint64) {
	defer func() {
		busMu.Lock()
		// Only clear if this goroutine still owns the current listener; a
		// Stop()->Start() may have replaced it, and niling would leak the new one.
		if busGen == gen {
			busCancel = nil
		}
		busMu.Unlock()
	}()

	// One transport for the listener's lifetime, closed when it exits. A fresh
	// transport per reconnect attempt parked the finished stream's connection in
	// an idle pool nothing could reach any more — the same fd leak the cached
	// LocalAPI client fixed. The socket path is read at dial time under stateMu:
	// every socket change goes through StopIPNBusListener, and a release that
	// clears it turns the next dial into an error the loop already handles.
	tr := &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			var d net.Dialer
			return d.DialContext(ctx, "unix", getPC().Socket())
		},
		MaxIdleConns:        1,
		MaxIdleConnsPerHost: 1,
		IdleConnTimeout:     60 * time.Second,
	}
	defer tr.CloseIdleConnections()

	delay := busRetryBase
	var lastRefusal string

	for {
		select {
		case <-ctx.Done():
			return
		default:
			connected, err := listenToBus(ctx, tr)
			if ctx.Err() != nil {
				return
			}
			if err == nil {
				// listenToBus ends only with an error; a nil one would be a
				// stream that closed cleanly, which is a disconnect all the same.
				err = io.EOF
			}
			// The backoff is for a daemon that keeps refusing or dropping the
			// stream, not for one that served it: an attempt that got its 200
			// starts the schedule again. Only failures used to be counted and
			// the delay never came down, so after five disconnects in a
			// process's life every later reconnect waited 30 s, the snapshot
			// stale meanwhile, however long the stream had been healthy.
			if connected {
				delay = busRetryBase
			}

			errStr := err.Error()
			if strings.Contains(errStr, "permission denied") {
				slog.Error("Bus listener: permission denied — SELinux/chmod issue. Not retrying.", "err", err)
				return
			}

			// The daemon is gone (stopped, killed, or detached): stop reconnecting
			// instead of retrying a dead socket for the lifetime of the process.
			if !IsRunning() {
				slog.Info("Bus listener: daemon is no longer running, stopping listener")
				return
			}

			// A refusal (4xx) is the daemon saying the subscription itself is
			// wrong — a mask bit it no longer supports, a caller it does not
			// accept — and retrying will not change its mind: say so at Error,
			// once per distinct answer, instead of a Warn every 30 s.
			var refused *busRefusedError
			if errors.As(err, &refused) && refused.code >= 400 && refused.code < 500 {
				if errStr != lastRefusal {
					slog.Error("Bus listener: the daemon refuses the subscription", "err", err)
					lastRefusal = errStr
				}
			} else {
				slog.Warn("Bus listener disconnected, retrying", "err", err, "backoff", delay)
			}
			select {
			case <-ctx.Done():
				return
			case <-time.After(delay):
			}

			delay *= 2
			if delay > busRetryMax {
				delay = busRetryMax
			}
		}
	}
}

// busRetryBase and busRetryMax bound the listener's reconnect backoff;
// variables so a test can shorten them.
var (
	busRetryBase = 2 * time.Second
	busRetryMax  = 30 * time.Second
)

// busStreamSocket is the socket path of the stream the listener holds open,
// nil while it holds none: busConnected with its address. An open stream from
// the socket IsRunning asks about is proof that the daemon behind it is
// alive — its end closes, and the stream with it, the moment the daemon goes
// — so socketAlive need not dial the socket to find out (see there).
var busStreamSocket atomic.Pointer[string]

// busRefusedError is a watch-ipn-bus request the daemon answered with
// something other than 200: its status and what it said, which is the only
// place the reason for a refusal is written.
type busRefusedError struct {
	code int
	body string
}

func (e *busRefusedError) Error() string {
	return fmt.Sprintf("watch-ipn-bus: HTTP %d: %s", e.code, e.body)
}

// listenToBus opens the streaming LocalAPI connection and processes all Notify
// messages until context cancellation or a fatal error.
// busWatchMask is what the listener subscribes to (ipn.NotifyWatchOpt bits):
// the initial state, prefs, engine updates, health, Taildrive shares,
// outgoing files, suggested exit node and client version (bits 0–2, 4–7,
// 9–11), then the initial status and peer changes with narrow patches (12,
// 14, 15). Bits 3 (initial netmap) and 8 (rate limit) were dropped from
// tailscaled 1.104, which refuses a subscription that asks for them —
// "the NotifyRateLimit IPN bus subscription bit is no longer supported" —
// and until this mask lost them the listener never connected at all: no
// state, no health, the card stuck on a connection problem.
const busWatchMask = 1<<0 | 1<<1 | 1<<2 | 1<<4 | 1<<5 | 1<<6 | 1<<7 | 1<<9 | 1<<10 | 1<<11 | 1<<12 | 1<<14 | 1<<15

func listenToBus(ctx context.Context, tr *http.Transport) (connected bool, err error) {
	client := http.Client{Transport: tr}

	// The address of the connection the stream arrives on: the dial reads the
	// socket path when it happens, and the path can change under it.
	var sock string
	trace := &httptrace.ClientTrace{GotConn: func(info httptrace.GotConnInfo) {
		if a := info.Conn.RemoteAddr(); a != nil {
			sock = a.String()
		}
	}}
	req, _ := http.NewRequestWithContext(httptrace.WithClientTrace(ctx, trace), "GET",
		"http://local-tailscaled.sock/localapi/v0/watch-ipn-bus?mask="+strconv.Itoa(busWatchMaskNow()), nil)
	resp, err := client.Do(req)
	if err != nil {
		return false, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		// The body is the daemon's reason in plain text. Handed to the JSON
		// decoder below it became a syntax error and the reason was lost —
		// which is how 1.104's refusal of the old mask stayed invisible.
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 1024))
		return false, &busRefusedError{code: resp.StatusCode, body: strings.TrimSpace(string(body))}
	}
	busConnected.Store(true)
	if sock != "" {
		busStreamSocket.Store(&sock)
	}
	// Attached and detached are state changes for the app (events.go): the
	// stream opening is a daemon coming up or the bridge coming back to one,
	// its end a daemon gone or restarting — in every mode, the root daemon's
	// socket included.
	publishBusChanges()
	defer func() {
		busStreamSocket.Store(nil)
		busConnected.Store(false)
		publishBusChanges()
	}()

	dec := json.NewDecoder(resp.Body)
	for {
		var msg BusNotify
		if err := dec.Decode(&msg); err != nil {
			return true, err
		}
		if err := applyBusNotify(ctx, &msg); err != nil {
			return true, err
		}
	}
}

// Cancellation and reset must not slip between accepting a message and
// writing the previous profile's addresses into the new run's snapshot.
func applyBusNotify(ctx context.Context, msg *BusNotify) error {
	busStateMu.Lock()
	if err := ctx.Err(); err != nil {
		busStateMu.Unlock()
		return err
	}
	previous, previousSelf := busState.BackendState, busState.Self
	kinds := mergeBusNotifyLocked(msg)
	changed := previous != busState.BackendState || previousSelf != busState.Self
	busStateMu.Unlock()
	if changed {
		shareBackendChanged()
	}
	// Outside the lock: the Kotlin listeners may call back into appctr. The
	// change events only queue here; their own goroutine delivers them.
	daemonEvents.publish(kinds...)
	if msg.IncomingFiles != nil {
		notifyTaildropListener(msg.IncomingFiles)
	}
	return nil
}

// mergeBusNotifyLocked merges msg and returns events to publish after
// releasing busStateMu.
func mergeBusNotifyLocked(msg *BusNotify) []eventKind {
	if msg.ErrMessage != nil {
		slog.Error("Bus: daemon error message", "msg", *msg.ErrMessage)
	}

	// Backend state. The daemon repeats the current state on many notifications
	// and on every bus reconnect, so only actual transitions are worth a line —
	// logging each message buried the log while waiting for a login.
	if msg.State != nil {
		val := *msg.State
		stateNames := [...]string{"NoState", "InUseOtherUser", "NeedsLogin", "NeedsMachineAuth", "Stopped", "Starting", "Running"}
		name := fmt.Sprintf("State(%d)", val)
		if val >= 0 && val < len(stateNames) {
			name = stateNames[val]
		}
		if name != busState.BackendState {
			slog.Info("Bus: state changed", "from", busState.BackendState, "to", name)
			// A node that starts or runs has no login left to finish. On the
			// transition only: a login asked of a running node (a new key, a
			// switch of user) has a link too, and the state is repeated on
			// later messages.
			if name == "Running" || name == "Starting" {
				busState.AuthURL = ""
			}
			if name == "Running" {
				// Off this goroutine: it asks the daemon, and the lock is held.
				go adoptConfiguredServices()
			}
		}
		busState.BackendState = name
	}

	// The login is over, so its link is dead. Nothing else cleared it when
	// the login finished outside the app's own resume path, and while it stays
	// PatchPrefsJSON skips every change "to preserve the login flow" — an exit
	// node picked later was reported as applied and never was. Before
	// BrowseToURL below: a message that carries a new link keeps it.
	if msg.LoginFinished != nil {
		busState.AuthURL = ""
	}

	// Auth URL (login flow)
	if msg.BrowseToURL != nil {
		if *msg.BrowseToURL != busState.AuthURL {
			slog.Info("Bus: auth URL updated")
		}
		busState.AuthURL = *msg.BrowseToURL
	}

	// Preferences
	if msg.Prefs != nil {
		busState.Prefs = msg.Prefs
	}

	// Client version info
	if msg.ClientVersion != nil {
		busState.ClientVersion = msg.ClientVersion
	}

	// Health. Rebuilt whenever the daemon sends its health state, including an
	// empty one: a warning that cleared used to stay in the snapshot forever.
	if msg.Engine != nil {
		e := *msg.Engine
		busState.Engine = &e
		busEngineAt = time.Now()
	}
	if msg.Health != nil {
		busState.Health = make([]BusHealthWarning, 0, len(msg.Health.Warnings))
		for code, w := range msg.Health.Warnings {
			c := w.WarnableCode
			if c == "" {
				c = code
			}
			txt := w.Text
			if txt == "" {
				txt = w.Title
			}
			var since int64
			if w.BrokenSince != nil {
				since = w.BrokenSince.UnixMilli()
			}
			busState.Health = append(busState.Health, BusHealthWarning{
				Code:                c,
				Title:               w.Title,
				Text:                txt,
				Severity:            w.Severity,
				ImpactsConnectivity: w.ImpactsConnectivity,
				BrokenSinceMs:       since,
			})
		}
		// Health is republished constantly; report only when the set changes.
		codes := make([]string, 0, len(busState.Health))
		for _, w := range busState.Health {
			codes = append(codes, w.Code)
		}
		sort.Strings(codes)
		fingerprint := strings.Join(codes, ",")
		if fingerprint != lastHealthFingerprint {
			lastHealthFingerprint = fingerprint
			slog.Warn("Bus: health warnings", "count", len(busState.Health), "codes", fingerprint)
		}
	}

	// Self-node change
	if msg.SelfChange != nil {
		busState.Self = msg.SelfChange
		updateNodeCacheFromPeer(msg.SelfChange)
		setPeerFacts(msg.SelfChange)
	}

	// The baseline on connect: self, its addresses, the MagicDNS suffix and
	// every peer's name, for the MagicDNS cache.
	if st := msg.InitialStatus; st != nil {
		suffix := st.MagicDNSSuffix
		if suffix == "" && st.CurrentTailnet != nil {
			suffix = st.CurrentTailnet.MagicDNSSuffix
		}
		if suffix != "" {
			setMagicDNSSuffix(strings.ToLower(strings.Trim(suffix, ".")))
		}
		// The status names every node there is now, so whatever the cache
		// holds from before — peers removed while the listener was away — goes.
		resetNodeCache()
		resetPeerFacts()
		nodes := 0
		if st.Self != nil {
			busState.Self = st.Self
			busState.TailscaleIPs = st.TailscaleIPs
			if updateNodeCacheFromPeer(st.Self) {
				nodes++
			}
			setPeerFacts(st.Self)
		}
		for _, p := range st.Peer {
			if updateNodeCacheFromPeer(p) {
				nodes++
			}
			setPeerFacts(p)
		}
		slog.Info("Bus: initial status", "nodes", nodes, "suffix", getMagicDNSSuffix())
	}

	// Incremental peer upserts feed the MagicDNS cache only. The snapshot used
	// to keep its own StableID → peer map as well, but nothing read it and it
	// was never pruned, so it grew with every peer of every profile ever seen.
	if len(msg.PeersChanged) > 0 {
		for _, p := range msg.PeersChanged {
			updateNodeCacheFromPeer(p)
			setPeerFacts(p)
		}
		slog.Info("Bus: peers upserted", "count", len(msg.PeersChanged))
	}

	// A removed peer's names stop resolving here; the daemon's resolver, asked
	// next, says what they are now.
	for _, raw := range msg.PeersRemoved {
		if id, err := strconv.ParseInt(string(raw), 10, 64); err == nil && id != 0 {
			setNodeNames(id, nil)
			removePeerFacts(id)
		}
	}

	// Narrow patches: of what they carry, only a peer coming online or going
	// offline is a fact the app shows (the netmap signature).
	for _, pc := range msg.PeerChangedPatch {
		if pc != nil && pc.Online != nil {
			patchPeerOnline(pc.NodeID, *pc.Online)
		}
	}

	// Incoming Taildrop transfers (direct mode). A nil field is "no update".
	// An empty slice would mean "nothing in flight", but under busWatchMask it is
	// never delivered (see busStateSnapshot.IncomingFiles), so in practice the
	// snapshot only ever moves forward to the latest non-empty report.
	if msg.IncomingFiles != nil {
		busState.IncomingFiles = msg.IncomingFiles
		for _, f := range msg.IncomingFiles {
			if f.Done {
				slog.Info("Bus: Taildrop file received", "name", f.Name, "size", f.Received, "path", f.FinalPath)
			}
		}
	}

	return takeEventChangesLocked()
}

// ─── DNS cache helpers ───────────────────────────────────────────────────────

// updateNodeCacheFromPeer inserts a BusPeer's addresses into nodesCache.
func updateNodeCacheFromPeer(p *BusPeer) bool {
	if p == nil {
		return false
	}

	// Prefer DNSName > Name > HostName for FQDN
	name := p.DNSName
	if name == "" {
		name = p.Name
	}
	if name == "" {
		name = p.HostName
	}
	if name == "" {
		return false
	}

	fullName := strings.ToLower(strings.Trim(name, "."))

	// Collect IPs from Addresses (CIDR) or TailscaleIPs
	var ips []string
	addrs := p.Addresses
	if len(addrs) == 0 {
		addrs = p.TailscaleIPs
	}
	for _, addr := range addrs {
		ipStr := addr
		if idx := strings.Index(addr, "/"); idx != -1 {
			ipStr = addr[:idx]
		}
		if ip := net.ParseIP(ipStr); ip != nil {
			ips = append(ips, ip.String())
		}
	}

	if len(ips) > 0 {
		names := []string{fullName}
		nodesCache.Store(fullName, ips)
		if short, _, _ := strings.Cut(fullName, "."); short != fullName {
			nodesCache.Store(short, ips)
			names = append(names, short)
		}
		// After the stores: a renamed node's old names go, its new ones stay.
		if id := peerNodeID(p); id != 0 {
			setNodeNames(id, names)
		}
		return true
	}
	return false
}

// GetEngineStatusJSON returns the daemon's last engine status — bytes,
// live peers, live relay connections — as JSON, or "{}" before the first one.
// A tunnel that is up with no live relay is the state the relay recovery and
// the diagnostics card are about.
//
// With engine updates on demand (SetEngineUpdatesOnDemand) a call is also
// what keeps the daemon sending them: see engine_watch.go.
func GetEngineStatusJSON() string {
	if engineOnDemand.Load() && IsRunning() {
		awaitEngineStatus(wantEngineUpdates(), engineFirstWait)
	}
	busStateMu.RLock()
	e := busState.Engine
	busStateMu.RUnlock()
	if e == nil {
		return "{}"
	}
	b, err := json.Marshal(e)
	if err != nil {
		return "{}"
	}
	return string(b)
}
