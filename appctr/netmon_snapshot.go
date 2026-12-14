package appctr

import (
	"encoding/json"
	"net"
	"net/netip"

	"tailscale.com/net/netmon"
)

// snapshotInterfaces decodes NetworkSnapshot.interfacesJson. LikelyHomeRouterIP
// needs both the host address and the subnet to find the gateway's interface.
func snapshotInterfaces(state string) []netmon.Interface {
	var list []struct {
		Name          string         `json:"name"`
		Addresses     []string       `json:"addresses"`
		PrefixLengths map[string]int `json:"prefixLengths"`
		Up            bool           `json:"up"`
		MTU           int            `json:"mtu"`
	}
	if state == "" || json.Unmarshal([]byte(state), &list) != nil {
		return nil
	}
	ret := make([]netmon.Interface, 0, len(list))
	for _, iface := range list {
		if !iface.Up {
			continue
		}
		ni := netmon.Interface{Interface: &net.Interface{Name: iface.Name, MTU: iface.MTU, Flags: net.FlagUp}}
		for _, addr := range iface.Addresses {
			ip, err := netip.ParseAddr(addr)
			if err != nil {
				continue
			}
			ip = ip.Unmap()
			bits := ip.BitLen()
			prefix, ok := iface.PrefixLengths[addr]
			if !ok || prefix <= 0 || prefix > bits {
				prefix = bits
			}
			ni.AltAddrs = append(ni.AltAddrs, &net.IPNet{IP: ip.AsSlice(), Mask: net.CIDRMask(prefix, bits)})
		}
		if len(ni.AltAddrs) > 0 {
			ret = append(ret, ni)
		}
	}
	return ret
}
