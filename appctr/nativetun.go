package appctr

// nativetun.go — the bridge half of the native TUN engine. Kotlin's VpnService
// establishes the device and hands over a duplicate of its fd; the daemon is
// relaunched with --tun=android-vpn and the fd inherited as fd 3 (TS_TUN_FD,
// see patch 18). The bridge keeps its copy so every later launch of the daemon
// — a crash restart included — gets the same device, until ClearNativeTun.
//
// A device established in place of the current one (other routes) goes to the
// running daemon instead, over its swap socket (SwapNativeTun, patch 24); only
// when that fails is the daemon relaunched on it.

import (
	"encoding/json"
	"log/slog"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"tailscale.com/net/androidvpn"
)

// swapTimeout bounds a device swap: the daemon builds a wireguard-go device
// on the descriptor and answers, which takes milliseconds.
const swapTimeout = 3 * time.Second

var nativeTun struct {
	sync.Mutex
	f *os.File
	// swapPending is set between ReleaseNativeTunForSwap and the SetNativeTun
	// that completes the restart, so the latter relaunches the daemon it stopped.
	swapPending bool
	// egress is the device's transparent mode (TS_ANDROID_VPN_EGRESS, see
	// android_vpn_egress.go in the daemon), handed over with it.
	egress bool
}

// HasNativeTun reports whether a VpnService fd is waiting for, or in use by,
// the daemon.
func HasNativeTun() bool {
	nativeTun.Lock()
	defer nativeTun.Unlock()
	return nativeTun.f != nil
}

// startWithNativeTun chooses the device at the last possible moment and
// holds its ownership lock through exec. The child inherits its own fd 3.
// Caller holds stateMu; device changes never acquire stateMu under nativeTun.
func startWithNativeTun(c *exec.Cmd) error {
	nativeTun.Lock()
	defer nativeTun.Unlock()
	if nativeTun.f == nil {
		c.Args = append(c.Args, "--tun=userspace-networking")
	} else {
		c.Args = append(c.Args, "--tun=android-vpn")
		c.ExtraFiles = []*os.File{nativeTun.f}
		c.Env = append(c.Env, "TS_TUN_FD=3")
		if nativeTun.egress {
			c.Env = append(c.Env, "TS_ANDROID_VPN_EGRESS=1")
		}
	}
	return c.Start()
}

// SetNativeTun takes ownership of fd, a dup of the VpnService fd, and relaunches
// the daemon on it, in transparent mode when egress. Returns "" or the reason
// it could not.
func SetNativeTun(fd int32, egress bool) string {
	f := os.NewFile(uintptr(fd), "vpn-tun")
	if f == nil {
		return "invalid fd"
	}
	intent := lifecycleIntent.Load()
	refreshOptionsFromDaemon()
	startMu.Lock()
	defer startMu.Unlock()
	// Pair replacement with the same lock order as child registration.
	// Either that launch inherits this device or we see its running child.
	stateMu.Lock()
	opt := lastOptions
	running := cmd != nil && cmd.Process != nil
	current := runIntent == intent && lifecycleIntent.Load() == intent && externalSocketPath == ""
	nativeTun.Lock()
	if nativeTun.f != nil {
		nativeTun.f.Close()
	}
	nativeTun.f = f
	nativeTun.egress = egress
	swap := nativeTun.swapPending
	nativeTun.swapPending = false
	nativeTun.Unlock()
	stateMu.Unlock()
	if !current || opt == nil || (!running && !swap) {
		// No daemon to replace: the app established the VPN before Start(), so
		// the daemon's first launch is already on the device — no relaunch.
		slog.Info("Native TUN: device stored, the daemon will start on it")
		return ""
	}
	slog.Info("Native TUN: relaunching the daemon on the VpnService device")
	startLocked(opt, intent)
	return ""
}

// SwapNativeTun hands fd — a dup of a VpnService device the app has just
// established in place of the current one — to the running daemon, which moves
// its engine onto it without a restart (net/androidvpn, patch 24), switching
// transparent mode to egress on the way (patch 25). The bridge
// keeps fd for later launches whatever happens: once the new device is
// established the old one is down, so there is nothing to go back to. Returns
// "" or why the daemon did not move; the caller then relaunches it on the new
// device with SetNativeTun.
func SwapNativeTun(fd int32, egress bool) string {
	f := os.NewFile(uintptr(fd), "vpn-tun")
	if f == nil {
		return "invalid fd"
	}
	stateMu.Lock()
	external := externalSocketPath != ""
	embedded := cmd != nil && cmd.Process != nil
	stateMu.Unlock()

	nativeTun.Lock()
	old := nativeTun.f
	nativeTun.f = f
	nativeTun.egress = egress
	nativeTun.swapPending = false
	nativeTun.Unlock()
	if old != nil {
		old.Close()
	}
	if external || !embedded || old == nil {
		return "no daemon of this app runs on a native device"
	}
	started := time.Now()
	name, err := androidvpn.Send(getPC().DataDir(androidvpn.SocketName), f, egress, swapTimeout)
	if err != nil {
		slog.Warn("Native TUN: the daemon did not move to the new device", "err", err)
		return err.Error()
	}
	slog.Info("Native TUN: the daemon moved to the new device without a restart", "interface", name, "transparent", egress, "took", time.Since(started).Round(time.Millisecond))
	return ""
}

// ReleaseNativeTunForSwap prepares a restart of the native engine on a new
// device when SwapNativeTun cannot be used — the daemon is not up, or the
// engine changes: the caller is about to establish a new VPN and hand over a
// new fd. The live prefs are captured so the relaunch cannot revert
// them, the bridge copy of the old fd is dropped, and the daemon is stopped —
// not relaunched — so the coming SetNativeTun starts it exactly once, on the
// new device, and its exit is never mistaken for a crash.
func ReleaseNativeTunForSwap() {
	intent := lifecycleIntent.Load()
	refreshOptionsFromDaemon()
	startMu.Lock()
	defer startMu.Unlock()
	stateMu.Lock()
	current := intent == lifecycleIntent.Load() && intent == runIntent && daemonCtx != nil && externalSocketPath == ""
	stateMu.Unlock()
	if !current {
		return
	}
	nativeTun.Lock()
	if nativeTun.f != nil {
		nativeTun.f.Close()
		nativeTun.f = nil
	}
	nativeTun.swapPending = true
	nativeTun.Unlock()
	slog.Info("Native TUN: stopping the daemon for a device swap")
	stopLocked()
}

// refreshOptionsFromDaemon copies the prefs a user can change outside
// ApplySettings — today the exit node, set straight through SetPrefs — from the
// running daemon into lastOptions, so a relaunch re-applies what is in effect.
func refreshOptionsFromDaemon() {
	stateMu.Lock()
	generation := daemonGeneration
	stateMu.Unlock()
	if !IsRunning() {
		return
	}
	data, err := doLocalRequest("GET", "/localapi/v0/prefs", nil)
	if err != nil {
		return
	}
	var prefs struct {
		ExitNodeID string `json:"ExitNodeID"`
	}
	if json.Unmarshal(data, &prefs) != nil {
		return
	}
	stateMu.Lock()
	if generation == daemonGeneration && lastOptions != nil && lastOptions.ExitNodeID != prefs.ExitNodeID {
		slog.Info("Native TUN: taking the exit node in effect into the relaunch options", "exit_node", prefs.ExitNodeID)
		lastOptions.ExitNodeID = prefs.ExitNodeID
	}
	stateMu.Unlock()
}

// ClearNativeTun drops the fd. With relaunch, a running daemon is started again
// in userspace-networking mode; the caller passes false when the whole
// connection is going down, so a daemon the app just stopped is not revived.
func ClearNativeTun(relaunch bool) {
	intent := lifecycleIntent.Load()
	startMu.Lock()
	defer startMu.Unlock()
	stateMu.Lock()
	opt := lastOptions
	running := cmd != nil && cmd.Process != nil && runIntent == intent && externalSocketPath == ""
	nativeTun.Lock()
	had := nativeTun.f != nil
	if had {
		nativeTun.f.Close()
		nativeTun.f = nil
	}
	nativeTun.egress = false
	nativeTun.swapPending = false
	nativeTun.Unlock()
	stateMu.Unlock()
	if had && relaunch && opt != nil && running {
		slog.Info("Native TUN: relaunching the daemon without the VpnService device")
		startLocked(opt, intent)
	}
}

// profileRun identifies the daemon supplying a VPN snapshot. Its state
// directory is files/states/<account ID>. Recheck after a blocking lookup
// so an A -> B -> A transition cannot publish an earlier run's answer.
func profileRun(id string) (uint64, bool) {
	stateMu.Lock()
	defer stateMu.Unlock()
	return daemonGeneration, PC.Socket() != "" && PC.State() != "" &&
		(id == "" || filepath.Base(PC.State()) == id)
}

// GetSelfIPs returns live addresses only. The profile's persistent cache
// in Android supplies the first launch, before this daemon is available.
func GetSelfIPs() string { return selfIPsForRun("") }

// GetSelfIPsForProfile returns the active profile's addresses or an empty
// string when the requested profile has no live daemon.
func GetSelfIPsForProfile(profileID string) string {
	if profileID == "" {
		return ""
	}
	return selfIPsForRun(profileID)
}

func selfIPsForRun(id string) string {
	gen, ok := profileRun(id)
	if !ok || !IsRunning() {
		return ""
	}
	ips := liveSelfIPs()
	if now, ok := profileRun(id); !ok || gen != now {
		return ""
	}
	return ips
}

// liveSelfIPs asks the bus snapshot, then LocalAPI; "" when neither answers.
func liveSelfIPs() string {
	if s := GetBusState(); s.Self != nil {
		if ips := peerIPs(s.Self); len(ips) > 0 {
			return strings.Join(ips, ",")
		}
	}
	data, err := doLocalRequest("GET", "/localapi/v0/status?peers=false", nil)
	if err != nil {
		return ""
	}
	var st struct{ TailscaleIPs []string }
	if json.Unmarshal(data, &st) != nil {
		return ""
	}
	return strings.Join(st.TailscaleIPs, ",")
}

// peerIPs lists a node's addresses without prefix lengths: TailscaleIPs when
// the message carried them, else Addresses (CIDRs) stripped.
func peerIPs(p *BusPeer) []string {
	if len(p.TailscaleIPs) > 0 {
		return p.TailscaleIPs
	}
	var ips []string
	for _, a := range p.Addresses {
		if i := strings.Index(a, "/"); i >= 0 {
			a = a[:i]
		}
		if net.ParseIP(a) != nil {
			ips = append(ips, a)
		}
	}
	return ips
}
