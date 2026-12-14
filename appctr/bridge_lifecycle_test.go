package appctr

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"sync/atomic"
	"testing"
	"time"

	"github.com/tailscale/tailcat"
	"golang.org/x/net/dns/dnsmessage"
)

func TestTunAtLaunch(t *testing.T) {
	defer ClearNativeTun(false)
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close()
	if _, err := w.WriteString("device"); err != nil {
		t.Fatal(err)
	}
	w.Close()
	for _, tc := range []struct {
		native bool
		want   string
	}{{true, "--tun=android-vpn|3|1|device"}, {false, "--tun=userspace-networking|||"}} {
		c := exec.Command("/bin/sh", "-c", `printf '%s|%s|%s|' "$1" "$TS_TUN_FD" "$TS_ANDROID_VPN_EGRESS"; if [ "$TS_TUN_FD" = 3 ]; then cat <&3; fi`, "child")
		c.Env = []string{"PATH=/usr/bin:/bin"}
		var out bytes.Buffer
		c.Stdout = &out
		SwapNativeTun(dupFD(t, r), false)
		if tc.native {
			SwapNativeTun(dupFD(t, r), true)
		} else {
			ClearNativeTun(false)
		}
		if err := startWithNativeTun(c); err != nil {
			t.Fatal(err)
		}
		ClearNativeTun(false)
		if err := c.Wait(); err != nil {
			t.Fatal(err)
		}
		if got := out.String(); got != tc.want {
			t.Errorf("child got %q, want %q", got, tc.want)
		}
	}
}

func TestStopSupersedesLaunch(t *testing.T) {
	dir := t.TempDir()
	opt := &StartOptions{ExecPath: filepath.Join(dir, "missing"), SocketPath: filepath.Join(dir, "sock"), StatePath: filepath.Join(dir, "state"), DnsProxy: "127.0.0.1:0"}
	gen, _ := profileRun("")
	done := make(chan struct{})
	go func() { defer close(done); Start(opt) }()
	waitEvent(t, "Start waiting for its predecessor", func() bool { now, _ := profileRun(""); return now != gen })
	Stop()
	<-done
	ApplySettings(opt)
	RestartDNS()
	stateMu.Lock()
	defer stateMu.Unlock()
	if cmd != nil || PC.Socket() != "" || daemonCtx != nil || dnsProxyCancel != nil || lastOptions == opt {
		t.Fatal("a stopped launch was published or restarted")
	}
}

func TestAttachRetiresOlderRun(t *testing.T) {
	defer GConfig.update(GConfig.get())
	stateMu.Lock()
	pc, previous := PC, lastOptions
	stateMu.Unlock()
	routeMu.Lock()
	route := defaultRoutePath
	routeMu.Unlock()
	// A real detach retains pairings for the next run of that profile.
	remote.mu.Lock()
	store := remote.store
	remote.mu.Unlock()
	defer func() {
		DetachExternal()
		remote.mu.Lock()
		remote.store = store
		remote.mu.Unlock()
		stateMu.Lock()
		PC, lastOptions = pc, previous
		stateMu.Unlock()
		routeMu.Lock()
		defaultRoutePath = route
		routeMu.Unlock()
	}()

	attach := func(id string) {
		dir := t.TempDir()
		AttachExternal(&StartOptions{ExecPath: filepath.Join(dir, "libtailscale.so"),
			SocketPath: filepath.Join(dir, "sock"), StatePath: filepath.Join(dir, id),
			DnsProxy: "127.0.0.1:0"})
	}
	attach("a")
	oldCtx, intent := currentDaemonCtx(), lifecycleIntent.Load()
	attach("b")
	if oldCtx.Err() == nil || stopExitedRun(runGeneration(oldCtx), intent) {
		t.Fatal("previous run remained active or tore down its successor")
	}
	if _, ok := profileRun("b"); !ok {
		t.Fatal("no successor after attach")
	}
	Stop()
	RestartDNS()
	stateMu.Lock()
	alive := dnsProxyCancel != nil || daemonCtx != nil
	stateMu.Unlock()
	if alive {
		t.Fatal("daemon or DNS resurrected after stop")
	}
	attach("a")
	if _, ok := profileRun("a"); !ok {
		t.Fatal("explicit attach after stop was ignored")
	}
}

func TestRunScopedData(t *testing.T) {
	var restart, missing atomic.Bool
	serveFakeDaemon(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if restart.Load() {
			stateMu.Lock()
			daemonGeneration++
			stateMu.Unlock()
		}
		switch r.URL.Path {
		case "/localapi/v0/status":
			fmt.Fprint(w, `{"TailscaleIPs":["100.64.0.1"]}`)
		case "/localapi/v0/dns-config":
			if missing.Load() {
				http.Error(w, "no netmap", 503)
				return
			}
			fmt.Fprint(w, `{"Domains":["corp.example."]}`)
		default:
			http.NotFound(w, r)
		}
	}), &StartOptions{})
	if got := GetSelfIPsForProfile("state"); got != "100.64.0.1" {
		t.Fatalf("self IPs = %q", got)
	}
	if got, err := GetSearchDomainsForProfile("state"); got != "corp.example" || err != nil {
		t.Fatalf("domains = %q, %v", got, err)
	}
	if got := GetSelfIPsForProfile("other"); got != "" {
		t.Errorf("other profile got %q", got)
	}
	if _, err := GetSearchDomainsForProfile("other"); err == nil {
		t.Error("wrong profile accepted")
	}
	missing.Store(true)
	if _, err := GetSearchDomainsForProfile("state"); err == nil {
		t.Error("missing netmap treated as an empty list")
	}
	missing.Store(false)
	restart.Store(true)
	if got := GetSelfIPsForProfile("state"); got != "" {
		t.Errorf("new run got old IPs %q", got)
	}
	if _, err := GetSearchDomainsForProfile("state"); err == nil {
		t.Error("new run got old domains")
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	resetBusState()
	if err := applyBusNotify(ctx, busNotify(t, `{"InitialStatus":{"Self":{"ID":"nSelf","NodeID":1,"TailscaleIPs":["100.64.0.1"]}}}`)); err == nil || GetBusState().Self != nil {
		t.Error("retired stream repopulated self")
	}
}

func TestDriveCallChildren(t *testing.T) {
	var c DriveCall
	a, done := c.context(0)
	b, stop := c.context(5000)
	defer stop()
	done()
	if a.Err() == nil || b.Err() != nil {
		t.Fatal("request cleanup affected sibling")
	}
	c.Cancel()
	later, cancel := c.context(0)
	defer cancel()
	if b.Err() != context.Canceled || later.Err() != context.Canceled {
		t.Fatal("cancel must cover current and future requests")
	}
}

func TestGuardedDoHKeepsProxy(t *testing.T) {
	defer GConfig.update(GConfig.get())
	defer closeDoHClient()
	var direct atomic.Bool
	doh := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { direct.Store(true) }))
	defer doh.Close()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	GConfig.update(ln.Addr().String(), "", "", "")
	q := dnsmessage.Message{Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName("example.test."), Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET}}}
	query, err := q.Pack()
	if err != nil {
		t.Fatal(err)
	}
	result := make(chan []byte, 1)
	go func() { result <- guardedFallbackDNS(query, []string{"192.0.2.1:53"}, doh.URL) }()
	ln.(*net.TCPListener).SetDeadline(time.Now().Add(3 * time.Second))
	c, err := ln.Accept()
	if err != nil {
		t.Fatal(err)
	}
	// The daemon vanishes before DNS-over-SOCKS fails and DoH takes over.
	GConfig.update("", "", "", "")
	ln.Close()
	c.Close()
	var reply dnsmessage.Message
	if err := reply.Unpack(<-result); err != nil || reply.RCode != dnsmessage.RCodeServerFailure || direct.Load() {
		t.Fatalf("reply %v, err %v, direct=%v", reply.RCode, err, direct.Load())
	}
}

type offlineRelay struct{}

func (offlineRelay) RoundTrip(*http.Request) (*http.Response, error) {
	return nil, fmt.Errorf("offline")
}

func TestTailcatSingleStart(t *testing.T) {
	old := http.DefaultClient
	http.DefaultClient = &http.Client{Transport: offlineRelay{}}
	defer func() { http.DefaultClient = old }()
	defer TailcatServerStop()
	defer TailcatStop("test")
	priv := tailcat.NewPrivateKey()
	priv.Public.RegionID = 1
	data, err := json.Marshal(priv)
	if err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(t.TempDir(), "key")
	if err := os.WriteFile(path, data, 0600); err != nil {
		t.Fatal(err)
	}
	addr := tcServerAddr(priv)
	check := func(start func() error) {
		t.Helper()
		ready := make(chan struct{})
		results := make(chan error, 8)
		for range cap(results) {
			go func() { <-ready; results <- start() }()
		}
		close(ready)
		winners := 0
		for range cap(results) {
			if err := <-results; err == nil {
				winners++
			} else if err.Error() != "already running" {
				t.Errorf("start: %v", err)
			}
		}
		if winners != 1 {
			t.Fatalf("successful starts = %d, want 1", winners)
		}
	}
	check(func() error { return TailcatStart("test", "test", addr, "", "0:8080", 0, "", "") })
	tcMu.Lock()
	bind := tcConns["test"].lns[0].Addr().String()
	tcMu.Unlock()
	TailcatStop("test")
	ln, err := net.Listen("tcp", bind)
	if err != nil {
		t.Fatal(err)
	}
	ln.Close()
	check(func() error { return TailcatServerStart(path, "8080", false, "", false) })
}

// A full service restart calls Stop and Start separately. By the time Stop
// returns the old child's listeners must be gone, even after a slow SIGINT.
func TestStopReapsEmbeddedDaemon(t *testing.T) {
	routeMu.Lock()
	route := defaultRoutePath
	routeMu.Unlock()
	defer func() {
		routeMu.Lock()
		defaultRoutePath = route
		routeMu.Unlock()
	}()
	for _, tc := range []struct {
		name, trap string
		killed     bool
	}{
		{"graceful", "sleep 0.1; exit 0", false},
		{"unresponsive", "", true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			dir := t.TempDir()
			script := filepath.Join(dir, "daemon.sh")
			body := "#!/bin/sh\ntrap '" + tc.trap + "' INT\ntouch ready\nwhile :; do sleep 0.02; done\n"
			if err := os.WriteFile(script, []byte(body), 0700); err != nil {
				t.Fatal(err)
			}
			pc := newPathControl(script, filepath.Join(dir, "sock"), filepath.Join(dir, "state"))
			stateMu.Lock()
			runIntent = lifecycleIntent.Load()
			gen := daemonGeneration
			stateMu.Unlock()
			result := make(chan error, 1)
			go func() { result <- tailscaledCmd(pc, gen, "", "", "", "", "", "", "", hostinfoReport{}, nil) }()
			defer Stop()
			waitEvent(t, "daemon signal handler", func() bool { _, err := os.Stat(filepath.Join(dir, "ready")); return err == nil })
			stateMu.Lock()
			child := cmd
			stateMu.Unlock()
			if child == nil {
				t.Fatal("child was never registered")
			}
			Stop()
			select {
			case <-child.done:
			default:
				t.Fatal("Stop returned before Wait")
			}
			if err := <-result; (err != nil) != tc.killed {
				t.Fatalf("daemon exit = %v, want killed=%v", err, tc.killed)
			}
		})
	}
}
