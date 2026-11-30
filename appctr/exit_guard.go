package appctr

// exit_guard.go — the bridge's half of the exit node kill switch. The daemon
// does the work (patch 31, net/tsdial/exit_guard.go); the bridge hands it the
// switch and keeps its own DNS proxy from going around it.

import (
	"sync/atomic"

	"golang.org/x/net/dns/dnsmessage"
)

// exitGuardOn is StartOptions.ExitGuard of the daemon in use, and
// exitGuardDirectDNS whether that daemon may ask for names directly.
var exitGuardOn, exitGuardDirectDNS atomic.Bool

func storeExitGuard(opt *StartOptions) {
	exitGuardOn.Store(opt != nil && opt.ExitGuard)
	exitGuardDirectDNS.Store(directDNSAllowed(opt))
}

// directDNSAllowed: the person allowed it, under the kill switch, and did not
// turn off going around the tailnet's DNS (DnsRescueOff). That switch is for a
// resolver that filters, and a direct question would go past the filter.
func directDNSAllowed(opt *StartOptions) bool {
	return opt != nil && opt.ExitGuard && opt.ExitGuardDNS && !opt.DnsRescueOff
}

// exitGuardEnv is the daemon's environment for the kill switch: nothing while
// it is off, so the daemon is then exactly the one without the switch.
//
// An exit node picked while disconnected reaches the daemon only with the
// first settings sync. TS_EXIT_GUARD_EXPECT tells it one is coming, so nothing
// leaves directly until then.
func exitGuardEnv(opt *StartOptions) []string {
	if opt == nil || !opt.ExitGuard {
		return nil
	}
	env := []string{"TS_EXIT_GUARD=1"}
	if directDNSAllowed(opt) {
		env = append(env, "TS_EXIT_GUARD_DNS=1")
	}
	if opt.ExitGuardCGNAT {
		env = append(env, "TS_EXIT_GUARD_CGNAT=1")
	}
	stateMu.Lock()
	expect := opt.ExitNodeID != ""
	stateMu.Unlock()
	if expect {
		env = append(env, "TS_EXIT_GUARD_EXPECT=1")
	}
	return env
}

// exitGuardEnforcing reports whether the DNS proxy must not send a query
// outside the daemon: the kill switch is on and an exit node is selected, or
// the daemon has not said yet that none is. A stale yes costs nothing — the
// daemon's SOCKS5 port, the way that is left, dials directly by itself when no
// exit node is selected.
func exitGuardEnforcing() bool {
	if !exitGuardOn.Load() {
		return false
	}
	stateMu.Lock()
	selected := lastOptions != nil && lastOptions.ExitNodeID != ""
	stateMu.Unlock()
	if selected {
		return true
	}
	p := GetBusState().Prefs
	return p == nil || p.ExitNodeID != "" || p.ExitNodeIP != "" || p.AutoExitNode != ""
}

// mustAskDaemon reports whether a public name may not skip the daemon's
// resolver while it is slow (resolverPausedUntil). Direct questions are the
// daemon's alone — it knows which names are the tailnet's or split DNS — so
// skipping it would skip them, just when the exit node does not answer.
func mustAskDaemon() bool {
	return exitGuardDirectDNS.Load() && exitGuardEnforcing()
}

// guardedFallbackDNS is tryFallbackDNS under the kill switch: the same
// servers, only through the daemon's SOCKS5 port, where the guard stands.
// Without an answer it says SERVFAIL, so that a client does not wait.
func guardedFallbackDNS(query []byte, fallbacks []string, dohUrl string) []byte {
	if socks, user, pass, _ := GConfig.get(); socks != "" {
		for _, server := range fallbacks {
			if resp, err := forwardDNSviaSOCKS5(query, socks, user, pass, server); err == nil {
				return resp
			}
		}
		// The DoH client dials through the same port when there is one.
		if dohUrl != "none" && dohUrl != "" {
			if resp, err := forwardDNSviaDoH(query, dohUrl); err == nil {
				return resp
			}
		}
	}
	var msg dnsmessage.Message
	if err := msg.Unpack(query); err != nil {
		return nil
	}
	return packServFail(msg)
}
