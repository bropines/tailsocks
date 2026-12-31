package appctr

import (
	"io"
	"net"
	"net/netip"
	"slices"
	"strings"
	"sync"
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
		{"off, allowed networks", &StartOptions{ExitGuardAllow: "192.0.2.0/24"}, nil},
		{"on, allowed networks", &StartOptions{ExitGuard: true, ExitGuardAllow: "192.0.2.0/24, fd00:1::/64"}, []string{"TS_EXIT_GUARD=1", "TS_EXIT_GUARD_ALLOW=192.0.2.0/24, fd00:1::/64"}},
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

// With allowed networks the proxy's fallback asks no server in them, no server
// given by name and no DoH: through the SOCKS5 port the daemon would connect
// directly, whatever the name in the question. The others are asked as before.
func TestGuardedFallbackLeavesAllowedServersToTheDaemon(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	var mu sync.Mutex
	var asked []string
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				head := make([]byte, 2)
				if _, err := io.ReadFull(c, head); err != nil {
					return
				}
				if _, err := io.ReadFull(c, make([]byte, head[1])); err != nil {
					return
				}
				c.Write([]byte{5, 0})
				req := make([]byte, 4)
				if _, err := io.ReadFull(c, req); err != nil {
					return
				}
				n := 4
				switch req[3] {
				case 4:
					n = 16
				case 3:
					l := make([]byte, 1)
					if _, err := io.ReadFull(c, l); err != nil {
						return
					}
					n = int(l[0])
				}
				dst := make([]byte, n+2)
				if _, err := io.ReadFull(c, dst); err != nil {
					return
				}
				host := string(dst[:n])
				if req[3] != 3 {
					host = net.IP(dst[:n]).String()
				}
				mu.Lock()
				asked = append(asked, host)
				mu.Unlock()
				c.Write([]byte{5, 5, 0, 1, 0, 0, 0, 0, 0, 0}) // refused
			}()
		}
	}()

	socks, user, pass, dns := GConfig.get()
	GConfig.update(ln.Addr().String(), "", "", "")
	defer GConfig.update(socks, user, pass, dns)
	defer closeDoHClient()
	defer storeExitGuard(nil)
	stateMu.Lock()
	oldOpt := lastOptions
	stateMu.Unlock()
	defer func() {
		stateMu.Lock()
		lastOptions = oldOpt
		stateMu.Unlock()
	}()

	msg := dnsmessage.Message{Header: dnsmessage.Header{ID: 7}, Questions: []dnsmessage.Question{{
		Name: dnsmessage.MustNewName("host.corp.example."), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET,
	}}}
	query, err := msg.Pack()
	if err != nil {
		t.Fatal(err)
	}
	servers := []string{"192.168.7.9:53", "192.0.2.53:53", "[fd00:1::9]:53", "[2001:db8::53]:53", "[::ffff:192.168.7.8]:53", "dns.example:53"}
	all := []string{"192.168.7.9", "192.0.2.53", "fd00:1::9", "2001:db8::53", "192.168.7.8", "dns.example", "doh.example"}
	for _, tt := range []struct {
		name, allow string
		want        []string
	}{
		{"empty list", "", all},
		{"a list", "192.168.7.0/24, fd00:1::/64", []string{"192.0.2.53", "2001:db8::53"}},
		{"a list with a mistake", "192.168.7.0/24,nonsense", nil},
	} {
		opt := &StartOptions{ExitNodeID: "n1", ExitGuard: true, ExitGuardAllow: tt.allow}
		stateMu.Lock()
		lastOptions = opt
		stateMu.Unlock()
		storeExitGuard(opt)
		mu.Lock()
		asked = nil
		mu.Unlock()

		before := slices.Clone(servers)
		var out dnsmessage.Message
		if err := out.Unpack(tryFallbackDNS(query, servers, "https://doh.example/dns-query")); err != nil || out.RCode != dnsmessage.RCodeServerFailure {
			t.Errorf("%s: rcode %v, %v; want SERVFAIL", tt.name, out.RCode, err)
		}
		mu.Lock()
		got := slices.Clone(asked)
		mu.Unlock()
		if !slices.Equal(got, tt.want) {
			t.Errorf("%s: asked %v, want %v", tt.name, got, tt.want)
		}
		if !slices.Equal(servers, before) {
			t.Errorf("%s: the list of servers was changed: %v", tt.name, servers)
		}
		if got := mustAskDaemon(); got != (tt.allow != "") {
			t.Errorf("%s: mustAskDaemon = %v", tt.name, got)
		}
	}
}

func TestExitGuardAllowProblem(t *testing.T) {
	for list, want := range map[string]string{
		"":                            "",
		"192.0.2.0/24, 2001:db8::/32": "",
		"192.0.2.7/24":                "did you mean 192.0.2.0/24",
		"192.0.2.0/24\n10.0.0.0/8":    "not a network",
		"0.0.0.0/0":                   "protect nothing",
	} {
		if got := ExitGuardAllowProblem(list); (got == "") != (want == "") || !strings.Contains(got, want) {
			t.Errorf("%q: %q, want %q", list, got, want)
		}
	}
}

func TestExitProbeExcluded(t *testing.T) {
	old := exitGuardAllow.Load()
	defer exitGuardAllow.Store(old)
	for _, test := range []struct {
		network string
		want    bool
	}{{"1.1.1.0/24", true}, {"1.1.1.1/32", true}, {"1.1.1.2/32", false}} {
		nets := []netip.Prefix{netip.MustParsePrefix(test.network)}
		exitGuardAllow.Store(&nets)
		if ExitProbeExcluded() != test.want {
			t.Fatal(test.network)
		}
	}
}
