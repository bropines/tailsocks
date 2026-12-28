package appctr

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"

	"tailscale.com/atomicfile"
)

type shareLimits struct {
	Quota   int64
	Rate    int64
	Streams int
}

func (l shareLimits) valid() bool {
	return l.Streams >= 1 && l.Streams <= 32 && l.Quota >= 1<<30 && l.Quota <= 1<<40 && (l.Rate == 0 || l.Rate >= 64<<10 && l.Rate <= 1<<30)
}
func readShareLimits(store string) (shareLimits, error) {
	l := shareLimits{Streams: 4} // Existing limits.json files predate stream selection.
	data, err := os.ReadFile(filepath.Join(store, "limits.json"))
	if errors.Is(err, os.ErrNotExist) {
		return shareLimits{Quota: 8 << 30, Streams: 4}, nil
	}
	if err != nil || json.Unmarshal(data, &l) != nil || !l.valid() {
		return l, errors.New("invalid TailShare limits")
	}
	return l, nil
}

func (l shareLimits) effectiveStreams(conserve bool) int {
	if conserve {
		return min(2, l.Streams)
	}
	return l.Streams
}

// ShareSetLimits replaces both engines, applying the same policy to LAN
// and tailnet. The UI disables this action during pending transfers.
func ShareSetLimits(dir, self string, quota, rate, streams int64) string {
	if streams < 1 || streams > 32 {
		return shareResult("invalid_limits")
	}
	l := shareLimits{Quota: quota, Rate: rate, Streams: int(streams)}
	if !l.valid() {
		return shareResult("invalid_limits")
	}
	shares.Lock()
	defer shares.Unlock()
	s := shares.session
	if s == nil || dir != shares.dir || self != s.self || s.ctx.Err() != nil {
		return shareResult("inactive")
	}
	if s.limits == l {
		return shareResult("")
	}
	s.sendMu.Lock()
	busy := len(s.sends) > 0 || len(s.receiving) > 0
	if !busy {
		s.changing = true
	}
	s.sendMu.Unlock()
	if busy {
		return shareResult("busy")
	}
	data, err := json.Marshal(l)
	if err != nil || atomicfile.WriteFile(filepath.Join(s.store, "limits.json"), data, 0600) != nil {
		s.sendMu.Lock()
		s.changing = false
		s.sendMu.Unlock()
		return shareResult("storage")
	}
	shares.stop()
	shares.reconcile()
	return shareResult(shares.problem)
}
