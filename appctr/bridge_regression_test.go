package appctr

import (
	"encoding/json"
	"net"
	"net/http"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/net/dns/dnsmessage"
)

func TestTailnetReverseDNS(t *testing.T) {
	var calls atomic.Int32
	serveFakeDaemon(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/localapi/v0/dns-query" || r.URL.Query().Get("type") != "PTR" {
			http.NotFound(w, r)
			return
		}
		calls.Add(1)
		msg := dnsmessage.Message{Header: dnsmessage.Header{Response: true, RCode: dnsmessage.RCodeNameError}, Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName(r.URL.Query().Get("name") + "."), Type: dnsmessage.TypePTR, Class: dnsmessage.ClassINET}}}
		b, _ := msg.Pack()
		json.NewEncoder(w).Encode(map[string]any{"Bytes": b})
	}), &StartOptions{})
	old := resolverPausedUntil.Swap(time.Now().Add(time.Hour).UnixMilli())
	defer resolverPausedUntil.Store(old)
	for _, domain := range []string{"1.0.64.100.in-addr.arpa.", "1.0.127.100.in-addr.arpa.", "1.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.0.e.1.a.c.5.1.1.a.7.d.f.ip6.arpa."} {
		msg := dnsmessage.Message{Header: dnsmessage.Header{ID: 99}, Questions: []dnsmessage.Question{{Name: dnsmessage.MustNewName(domain), Type: dnsmessage.TypePTR, Class: dnsmessage.ClassINET}}}
		b, _ := msg.Pack()
		var out dnsmessage.Message
		if err := out.Unpack(processDNSQuery(b, []string{"127.0.0.1:1"}, "")); err != nil || out.ID != 99 || out.RCode != dnsmessage.RCodeNameError {
			t.Fatalf("%s: %v %#v", domain, err, out.Header)
		}
	}
	if calls.Load() != 3 {
		t.Fatalf("got %d PTR requests", calls.Load())
	}
}

func TestDriveProxyBindError(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	defer StopDriveProxy()
	if StartDriveProxy(ln.Addr().String(), "", "") == nil {
		t.Fatal("busy port reported as listening")
	}
}

func TestServeStopsOnResetFailure(t *testing.T) {
	var posts atomic.Int32
	serveFakeDaemon(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == "POST" {
			if r.Header.Get("If-Match") != "old" {
				t.Error("lost caller revision")
			}
			posts.Add(1)
			http.Error(w, "conflict", 412)
			return
		}
		if r.URL.Path == "/localapi/v0/status" {
			w.Write([]byte(`{"BackendState":"Running"}`))
			return
		}
		w.Header().Set("ETag", "new")
		w.Write([]byte("{}"))
	}), &StartOptions{})
	if SetServeConfigJSON(`{"TCP":{},"etag":"old"}`) == nil || posts.Load() != 1 {
		t.Fatalf("POST count %d", posts.Load())
	}
}

func TestServeConfigRevisionsAndAdvertisements(t *testing.T) {
	var posts, patches atomic.Int32
	serveFakeDaemon(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/localapi/v0/status":
			w.Write([]byte(`{"BackendState":"Running"}`))
		case "/localapi/v0/serve-config":
			if r.Method == "GET" {
				revision := "original"
				if posts.Load() != 0 {
					revision = "cleared"
				}
				w.Header().Set("ETag", revision)
				w.Write([]byte("{}"))
				return
			}
			want := "original"
			if posts.Add(1) == 2 {
				want = "cleared"
			}
			if got := r.Header.Get("If-Match"); got != want {
				t.Errorf("If-Match=%q, want %q", got, want)
			}
		case "/localapi/v0/prefs":
			if r.Method == "PATCH" {
				patches.Add(1)
				var body struct{ AdvertiseServices []string }
				if err := json.NewDecoder(r.Body).Decode(&body); err != nil || len(body.AdvertiseServices) != 1 || body.AdvertiseServices[0] != "svc:test" {
					t.Errorf("wrong advertised services: %v, %v", body, err)
				}
			}
			w.Write([]byte("{}"))
		default:
			http.NotFound(w, r)
		}
	}), &StartOptions{})
	if got, err := GetServeConfigJSON(); err != nil || got != `{"etag":"original"}` {
		t.Fatalf("config %q, err %v", got, err)
	}
	if err := SetServeConfigJSON(`{"Services":{"svc:test":{}}}`); err != nil {
		t.Fatal(err)
	}
	if posts.Load() != 2 || patches.Load() != 1 {
		t.Fatalf("posts=%d patches=%d", posts.Load(), patches.Load())
	}
}

func TestTailnetReverseZoneBoundaries(t *testing.T) {
	for _, name := range []string{"1.0.63.100.in-addr.arpa", "1.0.128.100.in-addr.arpa", "1.0.64.101.in-addr.arpa", "10.e.1.a.c.5.1.1.a.7.d.f.ip6.arpa", "home.arpa"} {
		if tailnetReverseZone(name) {
			t.Errorf("unexpected tailnet zone: %s", name)
		}
	}
}
