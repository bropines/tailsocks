package appctr

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"testing"
)

func TestPushRuntimeConfig(t *testing.T) {
	var gotPath string
	var got runtimeConfigPayload
	var retErr error

	oldPost := runtimeConfigPost
	runtimeConfigPost = func(path string, body io.Reader) ([]byte, error) {
		gotPath = path
		if err := json.NewDecoder(body).Decode(&got); err != nil {
			t.Errorf("decode body: %v", err)
		}
		if retErr != nil {
			return nil, retErr
		}
		return []byte(`{"ok":true}`), nil
	}
	t.Cleanup(func() { runtimeConfigPost = oldPost })

	ok := pushRuntimeConfig(context.Background(), &StartOptions{
		DnsRescueOff:   true,
		DnsFallbacks:   "9.9.9.9:53",
		VpnBypassOff:   true,
		Socks5User:     "u",
		Socks5Pass:     "p",
		HttpProxyAuth:  true,
		ExitGuard:      true,
		ExitGuardDNS:   true,
		ExitGuardCGNAT: true,
		ExitGuardAllow: "10.0.0.0/8",
	})
	if !ok {
		t.Fatal("pushRuntimeConfig returned false on success")
	}
	if gotPath != "/localapi/v0/tailsocks-runtime" {
		t.Fatalf("path = %q", gotPath)
	}
	if got.DNSRescue == nil || *got.DNSRescue != false {
		t.Fatalf("DNSRescue = %v, want false", got.DNSRescue)
	}
	if got.DNSFallbacks == nil || *got.DNSFallbacks != "9.9.9.9:53" {
		t.Fatalf("DNSFallbacks = %v, want 9.9.9.9:53", got.DNSFallbacks)
	}
	if got.VPNBypass == nil || *got.VPNBypass != false {
		t.Fatalf("VPNBypass = %v, want false", got.VPNBypass)
	}
	if got.ProxyUser == nil || *got.ProxyUser != "u" || got.ProxyPass == nil || *got.ProxyPass != "p" {
		t.Fatalf("creds = (%v, %v), want (u, p)", got.ProxyUser, got.ProxyPass)
	}
	if got.HTTPAuth == nil || *got.HTTPAuth != true {
		t.Fatalf("HTTPAuth = %v, want true", got.HTTPAuth)
	}
	if got.ExitGuard == nil || !*got.ExitGuard || got.ExitGuardDNS == nil || !*got.ExitGuardDNS ||
		got.ExitGuardCGNAT == nil || !*got.ExitGuardCGNAT || got.ExitGuardAllow == nil || *got.ExitGuardAllow != "10.0.0.0/8" {
		t.Fatalf("exit guard fields mismatch: %+v", got)
	}

	retErr = errors.New("HTTP 404: not found")
	if pushRuntimeConfig(context.Background(), &StartOptions{}) {
		t.Fatal("pushRuntimeConfig returned true on 404")
	}
}
