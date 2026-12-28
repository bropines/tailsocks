package appctr

import (
	"context"
	"errors"
	"log/slog"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// startMu serializes lifecycle transactions. Record the intent before
// waiting for the lock: Stop can supersede an earlier Start while it waits
// for the old process. Internal restarts belong to the existing intent and
// must never create a new one on behalf of an obsolete run.
var startMu sync.Mutex
var lifecycleIntent atomic.Uint64
var runIntent uint64 // guarded by stateMu

func Start(opt *StartOptions) {
	if opt == nil {
		return
	}
	intent := lifecycleIntent.Add(1)
	startMu.Lock()
	defer startMu.Unlock()
	startLocked(opt, intent)
}

func startLocked(opt *StartOptions, intent uint64) {
	if intent != lifecycleIntent.Load() {
		return
	}
	stopLocked()
	time.Sleep(300 * time.Millisecond)
	if intent != lifecycleIntent.Load() {
		return
	}

	// Default the SOCKS address before opt is published: lastOptions readers,
	// GConfig (DNS-over-SOCKS, DoH, Taildrive proxy) and the daemon command
	// line must all see the same address. Defaulting it after GConfig.update
	// left GConfig with "" for the whole run, silently disabling every
	// SOCKS-routed consumer, and mutating opt after it was stored under
	// stateMu raced with its readers.
	if opt.Socks5Server == "" {
		opt.Socks5Server = "127.0.0.1:1055"
	}

	stateMu.Lock()
	PC = newPathControl(opt.ExecPath, opt.SocketPath, opt.StatePath)
	pc := PC
	lastOptions = opt
	dnsRescueOff.Store(opt != nil && opt.DnsRescueOff)
	storeExitGuard(opt)
	daemonStartTime = time.Now()
	runIntent = intent
	ctx := newDaemonRunLocked()
	generation := daemonGeneration
	stateMu.Unlock()

	slog.Info("========================================")
	slog.Info("=== TAILSOCKS GO CORE STARTING ===", "version", coreVersion, "do_reset", opt.DoReset, "has_authkey", opt.AuthKey != "")
	slog.Info("========================================")
	GConfig.update(opt.Socks5Server, opt.Socks5User, opt.Socks5Pass, opt.DnsProxy)
	remoteApply(opt)
	shareStart(ctx, opt)
	reportProcessHandles()

	killLeftoverDaemons()

	if opt.SocketPath != "" {
		_ = os.Remove(opt.SocketPath)
	}

	daemonEnv := append(netmapCacheEnv(opt.NetmapCacheOff), controlPortEnv(opt.ControlPort80)...)
	daemonEnv = append(daemonEnv, dnsRescueEnv(opt.DnsRescueOff)...)
	daemonEnv = append(daemonEnv, httpProxyAuthEnv(opt.HttpProxyAuth)...)
	daemonEnv = append(daemonEnv, exitGuardEnv(opt)...)
	daemonEnv = append(daemonEnv, "TS_ANDROID_NETMON_MINUTES="+strconv.Itoa(int(opt.NetmonPollMinutes)))
	go func() {
		err := tailscaledCmd(pc, generation, opt.DnsFallbacks, opt.Socks5Server, opt.HttpProxy, opt.Socks5User, opt.Socks5Pass, opt.TaildropDir, opt.ControlProxy, hostinfoReport{
			honest:      opt.HonestHostinfo,
			osVersion:   opt.OsVersion,
			deviceModel: opt.DeviceModel,
			pkg:         opt.InstallSource,
		}, daemonEnv)
		if errors.Is(err, errLaunchSuperseded) {
			// A Stop() or another Start() retired this run before its process
			// existed; there is nothing to tear down and nothing to report.
			slog.Info("Daemon launch abandoned, the run was stopped before the process started", "generation", generation)
			return
		}
		if err != nil {
			slog.Error("tailscaled cmd crashed", "err", err)
		}

		// Only the supervisor of the daemon that is still current may tear
		// things down. A restart leaves the previous supervisor parked in
		// Wait(); when its daemon finally exits it used to call Stop(), which
		// by then pointed at the freshly started process — killing the daemon
		// the restart had just brought up and reporting the service as dead.
		if !stopExitedRun(generation, intent) {
			slog.Info("Previous daemon exited after a restart, leaving the current one alone", "generation", generation)
			return
		}

		if opt.CloseCallBack != nil {
			opt.CloseCallBack.Close()
		}
	}()

	go runPostStart(ctx, opt, "Daemon socket never became ready after start")

	if opt.DnsProxy != "" {
		RestartDNS()
	}
}

// Do not let a previous supervisor pass a generation check, pause, and
// then take down a successor. Callbacks run after unlocking.
func stopExitedRun(generation, intent uint64) bool {
	startMu.Lock()
	defer startMu.Unlock()
	if intent != lifecycleIntent.Load() || !isCurrentGeneration(generation) {
		return false
	}
	stopLocked()
	return true
}

func AttachExternal(opt *StartOptions) {
	if opt == nil {
		return
	}
	intent := lifecycleIntent.Add(1)
	startMu.Lock()
	defer startMu.Unlock()
	if intent != lifecycleIntent.Load() {
		return
	}
	// A previous embedded child is ours to retire. An external process
	// has no cmd here, so only its bridge resources are detached.
	stopLocked()
	if intent != lifecycleIntent.Load() {
		return
	}

	stateMu.Lock()
	externalSocketPath = opt.SocketPath
	PC = newPathControl(opt.ExecPath, opt.SocketPath, opt.StatePath)
	lastOptions = opt
	dnsRescueOff.Store(opt != nil && opt.DnsRescueOff)
	storeExitGuard(opt)
	daemonStartTime = time.Now()
	runIntent = intent
	ctx := newDaemonRunLocked()
	pc := PC
	stateMu.Unlock()

	// The root daemon is already running; only the CLI needs its link renewed.
	linkBinaries(pc)

	// The root daemon reads the default route from the same file a child
	// daemon does (TS_NETROUTE_FILE in its env file), so SetDefaultRouteInterface
	// must keep writing it. It is not our child, though: the app wakes it
	// through su (RootUtils.wakeRootDaemon), since a signal from here is refused.
	seedDefaultRoute(pc.DataDir() + "/netroute")

	slog.Info("========================================")
	slog.Info("=== TAILSOCKS GO CORE ATTACHING (ROOT) ===", "version", coreVersion, "do_reset", opt.DoReset, "has_authkey", opt.AuthKey != "")
	slog.Info("========================================")
	GConfig.update(opt.Socks5Server, opt.Socks5User, opt.Socks5Pass, opt.DnsProxy)
	remoteApply(opt)

	go runPostStart(ctx, opt, "Root daemon socket never became ready, aborting attach")

	if opt.DnsProxy != "" {
		RestartDNS()
	}
}

// runPostStart waits for the daemon's LocalAPI and then performs the one-time
// setup of a run: bus listener, authentication and settings sync. Every step
// re-checks ctx: the readiness wait can outlive the run it was started for,
// and waking up on the successor daemon's socket must not apply this run's
// options to it.
func runPostStart(ctx context.Context, opt *StartOptions, notReadyMsg string) {
	if !waitForLocalAPI(ctx, 20*time.Second) {
		if ctx.Err() == nil {
			slog.Error(notReadyMsg)
		}
		return
	}
	if ctx.Err() != nil {
		return
	}
	EnsureIPNBusListener()
	if ctx.Err() != nil {
		return
	}
	if opt.AuthKey != "" {
		if !loginWithKey(opt.AuthKey) {
			// Do not request WantRunning on a control client that failed to start.
			applyWebUI(ctx, opt)
			return
		}
	} else {
		registerMachineWithAuthKey(ctx, opt)
	}
	if ctx.Err() != nil {
		return
	}
	syncSettings(ctx, opt)
}

func RestartDNS() {
	// Replace the listener's cancel atomically with respect to another
	// restart or teardown. A stopped run must not recreate its DNS proxy.
	stateMu.Lock()
	opt := lastOptions
	if dnsProxyCancel != nil {
		dnsProxyCancel()
		dnsProxyCancel = nil
	}
	if opt == nil || opt.DnsProxy == "" || daemonCtx == nil || runIntent != lifecycleIntent.Load() {
		stateMu.Unlock()
		return
	}
	ctx, cancel := context.WithCancel(daemonCtx)
	dnsProxyCancel = cancel
	stateMu.Unlock()

	go func() {
		select {
		case <-ctx.Done():
			return
		case <-time.After(500 * time.Millisecond):
		}

		fallbacks := []string{"8.8.8.8:53", "1.1.1.1:53"}
		if opt.DnsFallbacks != "" {
			fallbacks = strings.Split(opt.DnsFallbacks, ",")
		}

		doh := opt.DohFallback
		if doh == "" {
			doh = "https://1.1.1.1/dns-query"
		}

		slog.Info("Starting DNS proxy", "addr", opt.DnsProxy)
		if err := startDNSProxy(ctx, opt.DnsProxy, fallbacks, doh); err != nil {
			slog.Error("DNS proxy error", "err", err)
		}
	}()
}

func Stop() {
	intent := lifecycleIntent.Add(1)
	startMu.Lock()
	defer startMu.Unlock()
	if intent != lifecycleIntent.Load() {
		return
	}
	nativeTun.Lock()
	nativeTun.swapPending = false
	nativeTun.Unlock()
	stopLocked()
}

// stopLocked is also used internally by Start and TUN replacement. The
// caller owns startMu and has already checked its intent.
func stopLocked() {
	releaseGoResources()
	stateMu.Lock()
	child := cmd
	cmd = nil
	stateMu.Unlock()
	// IsRunning answers false only from here on: tell the app again, after
	// the reset inside releaseGoResources already did (events.go).
	publishBridgeState()

	// Android often calls Stop and Start separately. A later Start cannot
	// see a child we have already unregistered, so wait here, under startMu
	// but outside stateMu. Wait runs before the supervisor takes startMu.
	if child == nil {
		return
	}
	_ = child.Process.Signal(os.Interrupt)
	select {
	case <-child.done:
		return
	case <-time.After(2 * time.Second):
		_ = child.Process.Kill()
	}
	select {
	case <-child.done:
	case <-time.After(2 * time.Second):
		slog.Warn("Timed out waiting for daemon exit after kill", "pid", child.Process.Pid)
	}
}

// DetachExternal releases every Go-side resource bound to an externally managed
// (root) daemon without terminating the daemon process itself. Used when the
// service stops but the user asked the root daemon to keep running.
func DetachExternal() {
	intent := lifecycleIntent.Add(1)
	startMu.Lock()
	defer startMu.Unlock()
	if intent != lifecycleIntent.Load() {
		return
	}
	releaseGoResources()
	publishBridgeState()
	slog.Info("Detached from external daemon")
}

// releaseGoResources tears down everything the bridge owns — bus listener, DNS
// proxy, Taildrive server and proxy, Web UI, the run
// context of the post-start goroutines — and clears the socket path so no
// further LocalAPI request is attempted.
func releaseGoResources() {
	// Invalidate launch, socket and run together before draining listeners.
	// No late runPostStart can subscribe to the retired socket after Stop.
	stateMu.Lock()
	daemonGeneration++
	externalSocketPath = ""
	daemonStartTime = time.Time{}
	PC.SetSocket("")

	cancelDaemonRunLocked()
	if dnsProxyCancel != nil {
		dnsProxyCancel()
		dnsProxyCancel = nil
	}
	stateMu.Unlock()

	// A setup session that is still listening ends with the daemon (setup.go).
	setupDaemonReleased()
	StopWebUI()
	StopDriveServer()
	// The Taildrive reverse proxy dials the SOCKS port of the daemon being
	// released. Kotlin stops it on its own shutdown path only, not when the
	// system destroys the service or the supervisor reports a crash, so the
	// bridge has to be self-sufficient here.
	_ = StopDriveProxy()
	// The remote-management listener answers through the daemon being released.
	remoteRelease()
	shareRelease()
	StopIPNBusListener()
	// After the listener is gone, so a late notification from the old stream
	// cannot repopulate the snapshot with the previous daemon's state. Without
	// the reset GetBackendState/GetLoginURL kept answering from the old run
	// ("Running" for a daemon still in NoState, a dead AuthURL that made
	// SetPrefs a silent no-op) until the new bus stream happened to overwrite it.
	resetBusState()
	FlushDNS()
	// Drop the pooled LocalAPI connection so nothing is left holding the
	// daemon's socket after the bridge has let go of it, and the DoH pool that
	// tunnels through its SOCKS port.
	closeLocalClient()
	closeDoHClient()

}

// killLeftoverDaemons removes any tailscaled a previous process left behind.
// Only the userspace (embedded) mode reaches this, where killing a stray
// daemon is the intent.
func killLeftoverDaemons() {
	_ = exec.Command("/system/bin/killall", "tailscaled").Run()
}
