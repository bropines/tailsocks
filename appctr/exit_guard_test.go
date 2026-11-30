package appctr

import (
	"net"
	"slices"
	"testing"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

func TestExitGuardEnv(t *testing.T) {
	for _, tt := range []struct {
		name string
		opt  *StartOptions
		want []string
	}{
		{"no options", nil, nil},
		{"off", &StartOptions{ExitNodeID: "n1", ExitGuardCGNAT: true}, nil},
		{"on", &StartOptions{ExitGuard: true}, []string{"TS_EXIT_GUARD=1"}},
		{"on, exit node", &StartOptions{ExitGuard: true, ExitNodeID: "n1"}, []string{"TS_EXIT_GUARD=1", "TS_EXIT_GUARD_EXPECT=1"}},
		{"off, direct DNS", &StartOptions{ExitGuardDNS: true}, nil},
		{"on, direct DNS", &StartOptions{ExitGuard: true, ExitGuardDNS: true}, []string{"TS_EXIT_GUARD=1", "TS_EXIT_GUARD_DNS=1"}},
		{"on, direct DNS, no way around the tailnet's DNS", &StartOptions{ExitGuard: true, ExitGuardDNS: true, DnsRescueOff: true}, []string{"TS_EXIT_GUARD=1"}},
		{"on, foreign CGNAT", &StartOptions{ExitGuard: true, ExitGuardCGNAT: true}, []string{"TS_EXIT_GUARD=1", "TS_EXIT_GUARD_CGNAT=1"}},
	} {
		if got := exitGuardEnv(tt.opt); !slices.Equal(got, tt.want) {
			t.Errorf("%s: %v, want %v", tt.name, got, tt.want)
		}
	}
}

func TestExitGuardEnforcing(t *testing.T) {
	stateMu.Lock()
	oldOpt := lastOptions
	stateMu.Unlock()
	busStateMu.Lock()
	oldPrefs := busState.Prefs
	busStateMu.Unlock()
	set := func(on bool, opt *StartOptions, prefs *BusPrefs) {
		exitGuardOn.Store(on)
		stateMu.Lock()
		lastOptions = opt
		stateMu.Unlock()
		busStateMu.Lock()
		busState.Prefs = prefs
		busStateMu.Unlock()
	}
	defer set(false, oldOpt, oldPrefs)

	for _, tt := range []struct {
		name  string
		on    bool
		opt   *StartOptions
		prefs *BusPrefs
		want  bool
	}{
		{"off", false, &StartOptions{ExitNodeID: "n1"}, &BusPrefs{ExitNodeID: "n1"}, false},
		{"off, nothing known", false, nil, nil, false},
		{"nothing known", true, nil, nil, true},
		{"no exit node", true, &StartOptions{}, &BusPrefs{}, false},
		{"the app's exit node", true, &StartOptions{ExitNodeID: "n1"}, &BusPrefs{}, true},
		{"the daemon's exit node", true, &StartOptions{}, &BusPrefs{ExitNodeID: "n1"}, true},
		{"by address", true, &StartOptions{}, &BusPrefs{ExitNodeIP: "100.64.0.2"}, true},
		{"automatic", true, &StartOptions{}, &BusPrefs{AutoExitNode: "any"}, true},
	} {
		set(tt.on, tt.opt, tt.prefs)
		if got := exitGuardEnforcing(); got != tt.want {
			t.Errorf("%s: %v, want %v", tt.name, got, tt.want)
		}
	}
}

// A slow daemon is skipped as before, unless only it can ask directly.
func TestMustAskDaemon(t *testing.T) {
	stateMu.Lock()
	oldOpt := lastOptions
	stateMu.Unlock()
	set := func(opt *StartOptions) {
		stateMu.Lock()
		lastOptions = opt
		stateMu.Unlock()
		storeExitGuard(opt)
	}
	defer func() {
		set(oldOpt)
		storeExitGuard(nil)
	}()
	for _, tt := range []struct {
		name string
		opt  *StartOptions
		want bool
	}{
		{"no options", nil, false},
		{"kill switch off", &StartOptions{ExitNodeID: "n1", ExitGuardDNS: true}, false},
		{"option off", &StartOptions{ExitNodeID: "n1", ExitGuard: true}, false},
		{"fallback DNS off", &StartOptions{ExitNodeID: "n1", ExitGuard: true, ExitGuardDNS: true, DnsRescueOff: true}, false},
		{"on", &StartOptions{ExitNodeID: "n1", ExitGuard: true, ExitGuardDNS: true}, true},
	} {
		set(tt.opt)
		if got := mustAskDaemon(); got != tt.want {
			t.Errorf("%s: %v, want %v", tt.name, got, tt.want)
		}
	}
}

// Under the kill switch the proxy's fallback sends no datagram to the fallback
// server and answers SERVFAIL; with it off the server is asked as before.
func TestExitGuardKeepsFallbackDNSInside(t *testing.T) {
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer pc.Close()
	asked := make(chan struct{}, 8)
	go func() {
		buf := make([]byte, 2048)
		for {
			n, from, err := pc.ReadFrom(buf)
			if err != nil {
				return
			}
			asked <- struct{}{}
			pc.WriteTo(buf[:n], from)
		}
	}()

	var msg dnsmessage.Message
	msg.ID = 7
	msg.Questions = []dnsmessage.Question{{
		Name: dnsmessage.MustNewName("name.example."), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET,
	}}
	query, err := msg.Pack()
	if err != nil {
		t.Fatal(err)
	}
	socks, user, pass, dns := GConfig.get()
	defer GConfig.update(socks, user, pass, dns)
	defer exitGuardOn.Store(false)
	stateMu.Lock()
	oldOpt := lastOptions
	lastOptions = &StartOptions{ExitNodeID: "n1"}
	stateMu.Unlock()
	defer func() {
		stateMu.Lock()
		lastOptions = oldOpt
		stateMu.Unlock()
	}()

	servers := []string{pc.LocalAddr().String()}
	for _, proxyAddr := range []string{"", "127.0.0.1:1"} { // none, and one that refuses
		GConfig.update(proxyAddr, "", "", "")

		exitGuardOn.Store(true)
		var out dnsmessage.Message
		if err := out.Unpack(tryFallbackDNS(query, servers, "")); err != nil {
			t.Fatalf("SOCKS5 %q: no answer: %v", proxyAddr, err)
		}
		if out.ID != 7 || out.RCode != dnsmessage.RCodeServerFailure {
			t.Errorf("SOCKS5 %q: id %d rcode %v, want SERVFAIL", proxyAddr, out.ID, out.RCode)
		}
		select {
		case <-asked:
			t.Errorf("SOCKS5 %q: the fallback server was asked directly", proxyAddr)
		case <-time.After(100 * time.Millisecond):
		}

		exitGuardOn.Store(false)
		if resp := tryFallbackDNS(query, servers, ""); resp == nil {
			t.Errorf("SOCKS5 %q, switch off: no answer", proxyAddr)
		}
		select {
		case <-asked:
		case <-time.After(2 * time.Second):
			t.Errorf("SOCKS5 %q, switch off: the fallback server was not asked", proxyAddr)
		}
	}
}
