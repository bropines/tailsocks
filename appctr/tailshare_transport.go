package appctr

import (
	"context"
	"net"
	"net/netip"
	"strconv"

	"github.com/bropines/tailshare"
)

// The daemon owns the tailnet stack. Neither a system dial nor a SOCKS
// fallback to another host is acceptable when the proxy is unavailable.
type shareTransport struct {
	self              string
	api               remoteLocalAPI
	socks, user, pass string
}

// RemoteAddr on the raw connection may be the local SOCKS proxy.
type shareSOCKSConn struct {
	net.Conn
	dest netip.Addr
}

func (t shareTransport) dial(ctx context.Context, id string) (net.Conn, error) {
	addr, err := netip.ParseAddrPort(t.socks)
	if err != nil || !addr.Addr().IsLoopback() || addr.Port() == 0 {
		return nil, errRemoteNoTunnel
	}
	if err := t.checkSelf(id); err != nil {
		return nil, err
	}
	// Reuse the status lookup without reusing any management client or cache.
	resolver := remoteClientEnv{api: t.api}
	dest, err := resolver.peerAddr(id)
	if err != nil {
		return nil, err
	}
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	dial, err := socksDialContext(t.socks, t.user, t.pass)
	if err != nil {
		return nil, err
	}
	c, err := dial(ctx, "tcp", net.JoinHostPort(dest.String(), strconv.Itoa(tailshare.Port)))
	if err != nil {
		return nil, err
	}
	return &shareSOCKSConn{c, dest}, nil
}

func (t shareTransport) validateReuse(ctx context.Context, id string, c net.Conn) error {
	s, ok := c.(*shareSOCKSConn)
	if !ok || s == nil {
		return errRemoteNoPeer
	}
	if err := t.checkSelf(id); err != nil {
		return err
	}
	resolver := remoteClientEnv{api: t.api}
	dest, err := resolver.peerAddr(id)
	if err != nil {
		return err
	}
	if dest != s.dest {
		return errRemoteNoPeer
	}
	return ctx.Err()
}

func (t shareTransport) identify(ctx context.Context, c net.Conn) (string, error) {
	caller, err := loopbackCaller(t.api, c.RemoteAddr().String())
	if err != nil {
		return "", err
	}
	if err := ctx.Err(); err != nil {
		return "", err
	}
	if err := t.checkSelf(caller.NodeID); err != nil {
		return "", err
	}
	return caller.NodeID, ctx.Err()
}

func (t shareTransport) checkSelf(peer string) error {
	raw, err := t.api.get("/localapi/v0/status?peers=false")
	if err != nil {
		return err
	}
	self, err := remoteSelfFromStatus(raw)
	if err != nil || self.BackendState != "Running" || self.TUN || self.NodeID != t.self || self.NodeID == peer {
		return errRemoteNoCaller
	}
	return nil
}
