package appctr

import (
	"context"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/bropines/tailshare"
)

// Optional snapshots are private immutable copies. Never take
// a path from the display name, an Android intent, or a peer's metadata.
func shareSnapshot(dir, uuid string, batch bool) (string, bool) {
	if len(uuid) != 36 || uuid[8] != '-' || uuid[13] != '-' || uuid[18] != '-' || uuid[23] != '-' {
		return "", false
	}
	if b, err := hex.DecodeString(strings.ReplaceAll(uuid, "-", "")); err != nil || len(b) != 16 {
		return "", false
	}
	outbox := filepath.Join(dir, "outbox")
	folder, err := os.Lstat(outbox)
	if err != nil || !folder.IsDir() {
		return "", false
	}
	path := filepath.Join(outbox, uuid)
	file, err := os.Lstat(path)
	if err != nil || (batch && !file.IsDir()) || (!batch && (!file.Mode().IsRegular() || file.Size() > 1<<40)) {
		return "", false
	}
	return path, true
}

func shareOutboxPath(dir, uuid string) (string, bool) { return shareSnapshot(dir, uuid, false) }

// ShareSendFile runs a single queue item. Repeating the same immutable
// source lets the receiver resume its verified partial download. A change
// of local node or peer certificate invalidates the queued authorization.
func ShareSendFile(dir, peerID, uuid, name, mime, kind, self, expectedFingerprint string) string {
	return ShareSendSource(dir, peerID, uuid, name, mime, kind, self, expectedFingerprint, -1, 0, false)
}

// ShareSendSource borrows a SAF descriptor for this call only. -1 selects
// the private queue snapshot used for persistent retries.
func ShareSendSource(dir, peerID, uuid, name, mime, kind, self, expectedFingerprint string, fd, size int64, prehash bool) string {
	if uuid == "" || name == "" || size > 1<<40 {
		return shareResult("invalid_file")
	}
	return shareSend(dir, peerID, self, expectedFingerprint, uuid, 0, func(ctx context.Context, s *shareSession, engine *tailshare.Engine) error {
		if mime == "" {
			mime = "application/octet-stream"
		}
		mime = strings.ToLower(mime)
		if (kind != "image" && kind != "file") || (kind == "image") != strings.HasPrefix(mime, "image/") {
			return errShareFile
		}
		var f *os.File
		var err error
		if fd == -1 {
			path, ok := shareOutboxPath(s.payloadRoot(dir), uuid)
			if !ok {
				return errShareFile
			}
			f, err = os.Open(path)
		} else {
			f, err = transferFile(fd, size)
		}
		if err != nil {
			return errShareFile
		}
		defer f.Close()
		if prehash {
			return engine.SendOpenFilePrehashed(ctx, peerID, f, name, mime)
		}
		return engine.SendOpenFile(ctx, peerID, f, name, mime)
	})
}

// ShareAbort discards the partial. SharePause keeps it for a
// subsequent offer, which still needs fresh user consent.
func ShareAbort(dir, id string) string { return shareStopReceive(dir, id, true) }
func SharePause(dir, id string) string { return shareStopReceive(dir, id, false) }
func shareStopReceive(dir, id string, discard bool) string {
	s := currentShare(dir)
	if s == nil {
		return shareResult("inactive")
	}
	engine, id := s.engineForOffer(id)
	if engine == nil {
		return shareResult("expired")
	}
	if discard {
		return shareError(engine.CancelAndDiscard(id))
	}
	return shareError(engine.Cancel(id))
}

// ShareSendBatch reads the numbered snapshots of one selection. Relative
// display paths are wire metadata only. They never select local files.
func ShareSendBatch(dir, peerID, uuid, manifest, self, pin string) string {
	if uuid == "" {
		return shareResult("invalid_file")
	}
	return shareSend(dir, peerID, self, pin, uuid, 0, func(ctx context.Context, s *shareSession, engine *tailshare.Engine) error {
		items, err := shareItems(s.payloadRoot(dir), uuid, manifest)
		if err != nil {
			return err
		}
		return engine.SendBatch(ctx, peerID, items)
	})
}

func shareItems(dir, uuid, manifest string) ([]tailshare.Item, error) {
	root, ok := shareSnapshot(dir, uuid, true)
	if !ok || len(manifest) > 12<<20 {
		return nil, errShareFile
	}
	var entries []struct {
		Name, MIME string
		Dir        bool
		Size       int64
	}
	if json.Unmarshal([]byte(manifest), &entries) != nil || len(entries) == 0 || len(entries) > 4096 {
		return nil, errShareFile
	}
	items := make([]tailshare.Item, len(entries))
	for i, e := range entries {
		item := tailshare.Item{Name: e.Name, MIME: e.MIME, Dir: e.Dir}
		if !e.Dir {
			item.Path = filepath.Join(root, strconv.Itoa(i))
			st, err := os.Lstat(item.Path)
			if err != nil || !st.Mode().IsRegular() || st.Size() != e.Size || e.Size > 1<<40 {
				return nil, errShareFile
			}
		}
		items[i] = item
	}
	return items, nil
}

// ShareSendBundle keeps the explicitly selected caption in memory. All regular
// files use the same numbered private snapshots as an ordinary batch.
func ShareSendBundle(dir, peerID, uuid, manifest, self, pin, kind, value string) string {
	parts, err := shareCaption(kind, value)
	if err != nil {
		return shareError(err)
	}
	if uuid == "" {
		return shareResult("invalid_file")
	}
	return shareSend(dir, peerID, self, pin, uuid, 0, func(ctx context.Context, s *shareSession, engine *tailshare.Engine) error {
		items, err := shareItems(s.payloadRoot(dir), uuid, manifest)
		if err != nil {
			return err
		}
		if len(items) >= 4096 {
			return errShareFile
		}
		return engine.SendBundle(ctx, peerID, items, parts)
	})
}

func shareCaption(kind, value string) ([]tailshare.Part, error) {
	if kind != "text" && kind != "link" || strings.TrimSpace(value) == "" {
		return nil, errShareFile
	}
	parts := []tailshare.Part{{Kind: kind, Value: value}}
	if err := tailshare.ValidateParts(parts); err != nil {
		return nil, err
	}
	return parts, nil
}

func (s *shareSession) payloadRoot(dir string) string {
	if filepath.IsAbs(s.cacheDir) {
		return s.cacheDir
	}
	return dir
}

func ShareClearPartials(dir, self string) string {
	s := currentShare(dir)
	if s == nil || s.self != self {
		return shareResult("inactive")
	}
	_, err := tailshare.ClearPartials(s.config.ReceiveDir)
	return shareError(err)
}

func ShareDiscardSend(dir, tag string) string {
	s := currentShare(dir)
	if s == nil || tag == "" {
		return shareResult("inactive")
	}
	s.sendMu.Lock()
	defer s.sendMu.Unlock()
	if stop := s.discards[tag]; stop != nil {
		stop()
		return shareResult("")
	}
	return shareResult("inactive")
}

func SharePartialsJSON(dir, self string) string {
	s := currentShare(dir)
	if s == nil || s.self != self {
		return shareResult("inactive")
	}
	list, err := tailshare.ListPartials(s.config.ReceiveDir)
	if err != nil {
		return shareError(err)
	}
	if list == nil {
		list = []tailshare.Partial{}
	}
	raw, _ := json.Marshal(map[string]any{"ok": true, "partials": list})
	return string(raw)
}

func ShareDiscardPartial(dir, self, key string) string {
	s := currentShare(dir)
	if s == nil || s.self != self {
		return shareResult("inactive")
	}
	return shareError(tailshare.DiscardPartial(s.config.ReceiveDir, key))
}
