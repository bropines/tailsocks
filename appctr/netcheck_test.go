package appctr

import (
	"net/netip"
	"testing"

	"tailscale.com/net/netcheck"
	"tailscale.com/net/netmon"
	"tailscale.com/types/opt"
)

func TestNetcheckSnapshotGateway(t *testing.T) {
	ifaces := snapshotInterfaces(`[
 {"name":"wlan0","up":true,"addresses":["192.168.3.22","2001:db8::1"],"prefixLengths":{"192.168.3.22":24,"2001:db8::1":64}},
 {"name":"other","up":false,"addresses":["10.1.1.1"]}]`)
	if len(ifaces) != 1 || !ifaces[0].IsUp() {
		t.Fatalf("interfaces: %+v", ifaces)
	}
	var prefixes []netip.Prefix
	err := netmon.InterfaceList(ifaces).ForeachInterfaceAddress(func(_ netmon.Interface, p netip.Prefix) { prefixes = append(prefixes, p) })
	if err != nil || len(prefixes) != 2 || prefixes[0] != netip.MustParsePrefix("192.168.3.22/24") || prefixes[1] != netip.MustParsePrefix("2001:db8::1/64") {
		t.Fatalf("prefixes: %v, error: %v", prefixes, err)
	}
	if !prefixes[0].Contains(netip.MustParseAddr("192.168.3.1")) || prefixes[0].Contains(netip.MustParseAddr("192.168.4.1")) {
		t.Fatal("gateway subnet mismatch")
	}
}

func TestNetcheckSnapshotMissingPrefixes(t *testing.T) {
	ifaces := snapshotInterfaces(`[{"name":"wlan0","up":true,"addresses":["192.168.3.22","2001:db8::1","bad"],"prefixLengths":{"2001:db8::1":-1}}]`)
	if len(ifaces) != 1 || len(ifaces[0].AltAddrs) != 2 || ifaces[0].AltAddrs[0].String() != "192.168.3.22/32" || ifaces[0].AltAddrs[1].String() != "2001:db8::1/128" {
		t.Fatalf("expected host routes, got %+v", ifaces)
	}
}

func TestPortMappingSummary(t *testing.T) {
	for _, tc := range []struct {
		r    netcheck.Report
		want string
	}{
		{netcheck.Report{}, "not checked"},
		{netcheck.Report{UPnP: opt.False, PMP: opt.False, PCP: opt.False}, "none detected"},
		{netcheck.Report{UPnP: opt.True, PMP: opt.True, PCP: opt.True}, "UPnP, NAT-PMP, PCP"},
		{netcheck.Report{PMP: opt.True}, "NAT-PMP"},
	} {
		if got := portMappingSummary(&tc.r); got != tc.want {
			t.Errorf("got %q, want %q", got, tc.want)
		}
	}
}

func TestPortMappingSkipReason(t *testing.T) {
	for _, tc := range []struct {
		gw    netip.Addr
		found bool
		want  string
	}{
		{netip.Addr{}, false, "no_gateway"},
		{netip.MustParseAddr("203.0.113.1"), false, "non_private_gateway"},
		{netip.MustParseAddr("192.168.10.1"), false, "no_matching_interface"},
		{netip.MustParseAddr("192.168.10.1"), true, ""},
	} {
		if got := portMappingSkipReason(tc.gw, tc.found); got != tc.want {
			t.Errorf("%v found=%v: %q, want %q", tc.gw, tc.found, got, tc.want)
		}
	}
}
