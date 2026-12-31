package appctr

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
)

type runtimeConfigPayload struct {
	DNSRescue      *bool   `json:"dnsRescue,omitempty"`
	DNSFallbacks   *string `json:"dnsFallbacks,omitempty"`
	VPNBypass      *bool   `json:"vpnBypass,omitempty"`
	ProxyUser      *string `json:"proxyUser,omitempty"`
	ProxyPass      *string `json:"proxyPass,omitempty"`
	HTTPAuth       *bool   `json:"httpAuth,omitempty"`
	ExitGuard      *bool   `json:"exitGuard,omitempty"`
	ExitGuardDNS   *bool   `json:"exitGuardDNS,omitempty"`
	ExitGuardCGNAT *bool   `json:"exitGuardCGNAT,omitempty"`
	ExitGuardAllow *string `json:"exitGuardAllow,omitempty"`
}

// runtimeConfigPost is overridden in unit tests.
var runtimeConfigPost = func(path string, body io.Reader) ([]byte, error) {
	return doLocalRequest(http.MethodPost, path, body)
}

// pushRuntimeConfig updates live daemon settings (DNS rescue, DNS fallbacks,
// VPN bypass mark, SOCKS5/HTTP proxy credentials, HTTP auth switch, and the
// exit-node kill switch) through the fork's /localapi/v0/tailsocks-runtime
// endpoint so changing them does not drop the daemon or tear down active
// WireGuard/SSH sessions.
//
// Returns true when the running daemon accepted the update (HTTP 2xx). An older
// daemon returns 404, in which case callers fall back to restarting.
func pushRuntimeConfig(ctx context.Context, opt *StartOptions) bool {
	if opt == nil || (ctx != nil && ctx.Err() != nil) {
		return false
	}
	user, pass := "", ""
	if opt.Socks5User != "" && opt.Socks5Pass != "" {
		user, pass = opt.Socks5User, opt.Socks5Pass
	}
	dnsRescue := !opt.DnsRescueOff
	fallbacks := opt.DnsFallbacks
	vpnBypass := !opt.VpnBypassOff
	httpAuth := opt.HttpProxyAuth
	exitGuard := opt.ExitGuard
	exitGuardDNS := opt.ExitGuardDNS
	exitGuardCGNAT := opt.ExitGuardCGNAT
	exitGuardAllow := opt.ExitGuardAllow

	body, err := json.Marshal(runtimeConfigPayload{
		DNSRescue:      &dnsRescue,
		DNSFallbacks:   &fallbacks,
		VPNBypass:      &vpnBypass,
		ProxyUser:      &user,
		ProxyPass:      &pass,
		HTTPAuth:       &httpAuth,
		ExitGuard:      &exitGuard,
		ExitGuardDNS:   &exitGuardDNS,
		ExitGuardCGNAT: &exitGuardCGNAT,
		ExitGuardAllow: &exitGuardAllow,
	})
	if err != nil {
		return false
	}

	if _, err := runtimeConfigPost("/localapi/v0/tailsocks-runtime", bytes.NewReader(body)); err != nil {
		slog.Info("Runtime config endpoint unavailable or rejected update, will fall back if needed", "err", err)
		return false
	}
	slog.Info("Applied runtime daemon config without restart")
	return true
}
