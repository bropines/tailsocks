package appctr

import (
	"context"
	"net"
	"sync"

	"github.com/bropines/tailshare"
)

// The SDK hashes the snapshot before the first dial. Only a failed connection
// after the offer is a possible retry; parallel chunks normally dial as well.
// SDK progress and the final Send result remain authoritative.
type sharePhaseKey struct{}
type sharePhase struct {
	mu                   sync.Mutex
	started, interrupted bool
	report               func(string)
}

func sharePhaseDial(dial func(context.Context, string) (net.Conn, error)) func(context.Context, string) (net.Conn, error) {
	return func(ctx context.Context, peer string) (net.Conn, error) {
		phase, _ := ctx.Value(sharePhaseKey{}).(*sharePhase)
		if phase == nil {
			return dial(ctx, peer)
		}
		phase.mu.Lock()
		first := !phase.started
		if first {
			phase.started = true
			phase.report("offering")
		} else if phase.interrupted {
			phase.interrupted = false
			phase.report("retrying")
		}
		phase.mu.Unlock()
		conn, err := dial(ctx, peer)
		if err != nil && !first && ctx.Err() == nil {
			phase.mu.Lock()
			phase.interrupted = true
			phase.mu.Unlock()
		}
		return conn, err
	}
}

func shareTrackSend(ctx context.Context, dir, self, peer, tag, prefix string) context.Context {
	phase := &sharePhase{report: func(stage string) {
		notifyShare(dir, self, prefix, tag, tailshare.Event{Type: stage, PeerID: peer, Outgoing: true})
	}}
	return context.WithValue(ctx, sharePhaseKey{}, phase)
}
