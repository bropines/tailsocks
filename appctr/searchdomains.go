package appctr

import (
	"encoding/json"
	"fmt"
	"strings"
)

// GetSearchDomains returns the DNS search domains the tailnet gives this node
// — the MagicDNS suffix and the admin's search domains, in the netmap's order
// — comma-separated, for the TUN device's Builder.addSearchDomain.
//
// Tailscale 1.106 stopped answering single-label names at 100.100.100.100
// (upstream 0a1eb8c4d): "nas" is a root-zone name there, and the operating
// system is expected to expand it with the search domains first. On every
// other platform the daemon's DNS configurator hands the OS those domains; in
// TailSocks the device is built by the app, so without them "nas" stopped
// resolving in TUN mode. The daemon builds its own list from the same field
// (ipn/ipnlocal/node_backend.go: nm.DNS.Domains, only while "Use Tailscale
// DNS" is on, which the caller checks).
//
// "" with no error while the daemon has no netmap yet.
func GetSearchDomains() (string, error) {
	return searchDomainsForRun("")
}

// GetSearchDomainsForProfile distinguishes a valid empty list from a
// missing netmap or a profile switch, so Android can keep its own cache.
func GetSearchDomainsForProfile(profileID string) (string, error) {
	if profileID == "" {
		return "", ErrDaemonNotRunning
	}
	return searchDomainsForRun(profileID)
}

func searchDomainsForRun(profileID string) (string, error) {
	gen, ok := profileRun(profileID)
	if !ok {
		return "", ErrDaemonNotRunning
	}
	if !IsRunning() {
		return "", ErrDaemonNotRunning
	}
	data, err := doLocalRequest("GET", "/localapi/v0/dns-config", nil)
	if err != nil {
		if profileID == "" && strings.Contains(err.Error(), "no netmap") {
			return "", nil
		}
		return "", fmt.Errorf("GetSearchDomains failed: %w", err)
	}
	domains, err := searchDomainsFromDNSConfig(data)
	if err != nil {
		return "", fmt.Errorf("GetSearchDomains: %w", err)
	}
	if now, ok := profileRun(profileID); !ok || now != gen {
		return "", ErrDaemonNotRunning
	}
	return strings.Join(domains, ","), nil
}

// searchDomainsFromDNSConfig takes tailcfg.DNSConfig as LocalAPI's dns-config
// serves it and returns its Domains, lowercased, without the trailing dot,
// each once. A name Android would refuse — empty, with a character outside
// letters, digits, '-' and '.', or longer than DNS allows — is left out
// rather than costing the device.
func searchDomainsFromDNSConfig(data []byte) ([]string, error) {
	var cfg struct {
		Domains []string `json:"Domains"`
	}
	if err := json.Unmarshal(data, &cfg); err != nil {
		return nil, err
	}
	out := make([]string, 0, len(cfg.Domains))
	seen := map[string]bool{}
	for _, d := range cfg.Domains {
		d = strings.ToLower(strings.TrimSuffix(strings.TrimSpace(d), "."))
		if !validSearchDomain(d) || seen[d] {
			continue
		}
		seen[d] = true
		out = append(out, d)
	}
	return out, nil
}

func validSearchDomain(d string) bool {
	if d == "" || len(d) > 253 {
		return false
	}
	for _, label := range strings.Split(d, ".") {
		if label == "" || len(label) > 63 {
			return false
		}
		for _, c := range label {
			if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-') {
				return false
			}
		}
	}
	return true
}
