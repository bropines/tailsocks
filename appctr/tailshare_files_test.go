package appctr

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/bropines/tailshare"
)

const stagedID = "4470aa20-a611-49fc-bc81-b9cbc9ce1726"

func stageShare(t *testing.T, dir string, data []byte) string {
	t.Helper()
	if err := os.MkdirAll(filepath.Join(dir, "outbox"), 0700); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "outbox", stagedID)
	if err := os.WriteFile(path, data, 0600); err != nil {
		t.Fatal(err)
	}
	return path
}

func TestTailSharePrivateStaging(t *testing.T) {
	dir := t.TempDir()
	path := stageShare(t, dir, []byte("selected"))
	if got, ok := shareOutboxPath(dir, stagedID); !ok || got != path {
		t.Fatal("valid staging copy refused")
	}
	for _, bad := range []string{"", stagedID[1:], path, "../identity.pem", strings.Replace(stagedID, "a", "/", 1), strings.Replace(stagedID, "a", "z", 1)} {
		if _, ok := shareOutboxPath(dir, bad); ok {
			t.Fatalf("invalid path accepted: %q", bad)
		}
	}
	// A new name may not redirect an authorized queue item outside the outbox.
	outside := filepath.Join(dir, "identity.pem")
	if err := os.Rename(path, outside); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(outside, path); err != nil {
		t.Fatal(err)
	}
	if _, ok := shareOutboxPath(dir, stagedID); ok {
		t.Fatal("file symlink accepted")
	}
	other := t.TempDir()
	stageShare(t, other, nil)
	if err := os.Remove(path); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(filepath.Dir(path)); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(filepath.Join(other, "outbox"), filepath.Dir(path)); err != nil {
		t.Fatal(err)
	}
	if _, ok := shareOutboxPath(dir, stagedID); ok {
		t.Fatal("outbox symlink accepted")
	}
}

type testShareEvents chan string

func (c testShareEvents) OnShareEvent(data string) { c <- data }

func TestTailShareEventFields(t *testing.T) {
	events := make(testShareEvents, 1)
	SetShareDelegate(events)
	defer SetShareDelegate(nil)
	dir := t.TempDir()
	notifyShare(dir, "local", "run.", stagedID, tailshare.Event{Type: "progress", Kind: "image", PeerID: "peer", ID: "item", Total: 2 << 30, Done: 100, Outgoing: true, Name: "test.png", MIME: "image/png"})
	var e struct {
		Dir, Self, Kind, Type, PeerId, ID, Name, MIME, UUID string
		Done, Size                                          int64
		Outbound                                            bool
	}
	if err := json.Unmarshal([]byte(<-events), &e); err != nil {
		t.Fatal(err)
	}
	if e.UUID != stagedID || e.Dir != dir || e.Self != "local" || e.Kind != "progress" || e.Type != "image" || e.PeerId != "peer" || e.ID != "run.item" || e.Name != "test.png" || e.MIME != "image/png" || e.Done != 100 || e.Size != 2<<30 || !e.Outbound {
		t.Fatalf("incomplete progress: %+v", e)
	}
}

// Files queued before a profile switch must not be sent to a different
// device after reconnect, even when both share the same StableNodeID.
func TestTailShareOutboxBinding(t *testing.T) {
	dir := t.TempDir()
	stageShare(t, dir, []byte("data"))
	pin := strings.Repeat("ab", 32)
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	shares.Lock()
	shares.dir = dir
	shares.session = &shareSession{engine: &tailshare.Engine{}, ctx: ctx, self: "local", prefix: "run.", pins: map[string]string{"peer": pin}}
	shares.Unlock()
	defer func() {
		shares.Lock()
		shares.dir = ""
		shares.session = nil
		shares.Unlock()
	}()
	send := func(local, fp string) string {
		return ShareSendFile(dir, "peer", stagedID, "item", "image/png", "image", local, fp)
	}
	if send("other", pin) != shareResult("unpaired") || send("local", "") != shareResult("unpaired") || send("local", strings.Repeat("cd", 32)) != shareResult("unpaired") {
		t.Fatal("queued item bound to wrong identity")
	}
	if ShareSendFile(dir, "peer", "../identity.pem", "item", "", "file", "local", pin) != shareResult("invalid_file") {
		t.Fatal("unsafe staging path")
	}
	if ShareSendFile(dir, "peer", stagedID, "item", "text/html", "image", "local", pin) != shareResult("invalid_file") {
		t.Fatal("untrusted image hint")
	}
	if ShareSendText(dir, "peer", strings.Repeat("é", 32769), "local", pin) != shareResult("invalid_text") {
		t.Fatal("oversized text")
	}
	for _, send := range []func(string, string, string, string, string) string{ShareSendText, ShareSendLink} {
		for _, pair := range [][2]string{{"other", pin}, {"local", ""}, {"local", strings.Repeat("cd", 32)}, {"", pin}} {
			if got := send(dir, "peer", "https://example.test/", pair[0], pair[1]); got != shareResult("unpaired") {
				t.Fatal("stale identity accepted", got)
			}
		}
	}
	if ShareAbort(dir, "previous.id") != shareResult("expired") {
		t.Fatal("stale abort allowed")
	}
}

// Exercise the exact methods exported to gomobile through the authenticated
// proxy in TestTailShareSOCKSAndWhoIs. No payload in an offer, no client
// success until the received content has been made available to the host.
func testShareContent(t *testing.T, ctx context.Context, android, desktop *tailshare.Engine, events <-chan tailshare.Event, pins map[string]string, androidDir, desktopDir string) {
	t.Helper()
	dir := t.TempDir()
	const prefix = "test."
	shares.Lock()
	shares.dir = dir
	shares.session = &shareSession{engine: android, ctx: ctx, pins: pins, self: rtPhone.id, prefix: prefix}
	shares.Unlock()
	defer func() {
		shares.Lock()
		shares.dir = ""
		shares.session = nil
		shares.Unlock()
	}()
	type variant struct {
		kind     string
		outgoing bool
		send     func() string
	}
	const text = "Привет\nclipboard ✔"
	data := strings.Repeat("data", 1<<15)
	path := stageShare(t, dir, []byte(data))
	direct, err := os.Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer direct.Close()
	sendFD := func(prehash bool) string {
		return ShareSendSource(dir, rtSelf.id, "no-snapshot", "direct.bin", "application/octet-stream", "file",
			rtPhone.id, pins[rtSelf.id], int64(direct.Fd()), int64(len(data)), prehash)
	}
	const batchID = "4470aa20-a611-49fc-bc81-b9cbc9ce1727"
	batchDir := filepath.Join(dir, "outbox", batchID)
	if err := os.Mkdir(batchDir, 0700); err != nil {
		t.Fatal(err)
	}
	const partSize = 5 << 20
	for _, index := range []string{"1", "2"} {
		if err := os.WriteFile(filepath.Join(batchDir, index), []byte(strings.Repeat(index, partSize)), 0600); err != nil {
			t.Fatal(err)
		}
	}
	const manifest = `[{"name":"Top","dir":true},{"name":"Top/A.txt","size":5242880},{"name":"Top/B.txt","size":5242880}]`
	items, err := shareItems(dir, batchID, manifest)
	if err != nil {
		t.Fatal(err)
	}
	const url = "https://example.test/receipt"
	for _, entry := range []variant{
		{"text", true, func() string { return ShareSendText(dir, rtSelf.id, text, rtPhone.id, pins[rtSelf.id]) }},
		{"image", true, func() string {
			return ShareSendFile(dir, rtSelf.id, stagedID, "picture.png", "image/png", "image", rtPhone.id, pins[rtSelf.id])
		}},
		{"file", true, func() string { return sendFD(false) }},
		{"file", true, func() string { return sendFD(true) }},
		{"file", false, func() string {
			return shareError(desktop.SendFile(ctx, rtPhone.id, path, "data.bin", "application/octet-stream"))
		}},
		{"text", false, func() string { return shareError(desktop.SendText(ctx, rtPhone.id, text)) }},
		{"batch", true, func() string { return ShareSendBatch(dir, rtSelf.id, batchID, manifest, rtPhone.id, pins[rtSelf.id]) }},
		{"batch", false, func() string { return shareError(desktop.SendBatch(ctx, rtPhone.id, items)) }},
		{"batch:text", true, func() string {
			return ShareSendBundle(dir, rtSelf.id, batchID, manifest, rtPhone.id, pins[rtSelf.id], "text", text)
		}},
		{"batch:link", true, func() string {
			return ShareSendBundle(dir, rtSelf.id, batchID, manifest, rtPhone.id, pins[rtSelf.id], "link", url)
		}},
		{"batch:link", false, func() string {
			return shareError(desktop.SendBundle(ctx, rtPhone.id, items, []tailshare.Part{{Kind: "link", Value: url}}))
		}},
	} {
		kind, caption, _ := strings.Cut(entry.kind, ":")
		entry.kind = kind
		result := make(chan string, 1)
		go func() { result <- entry.send() }()
		var offerID string
		var received bool
		for !received {
			select {
			case event := <-events:
				if event.Type == "hashing" {
					if !event.Outgoing || event.Tag != "no-snapshot" || offerID != "" {
						t.Fatal("unexpected hash before offer", event.Tag)
					}
					continue
				}
				if event.Type == "progress" {
					if entry.outgoing && event.Outgoing && entry.kind == "batch" && event.Tag != batchID {
						t.Fatalf("missing batch tag: %q", event.Tag)
					}
					continue
				}
				if event.Kind != entry.kind {
					t.Fatalf("expected %s, got %s", entry.kind, event.Kind)
				}
				switch event.Type {
				case "offer":
					if offerID != "" || event.Text != "" || event.Path != "" || event.URL != "" {
						t.Fatal("duplicate or premature payload")
					}
					offerID = event.ID
					if entry.outgoing {
						if err := desktop.Accept(event.ID); err != nil {
							t.Fatal(err)
						}
					} else if ShareAccept(dir, prefix+event.ID) != shareResult("") {
						t.Fatal("cannot accept incoming payload")
					}
				case "received":
					if offerID == "" || offerID != event.ID {
						t.Fatal("missing or wrong offer")
					}
					if event.Kind == "text" {
						if event.Text != text {
							t.Fatal("text did not round-trip")
						}
					} else {
						destDir := androidDir
						if entry.outgoing {
							destDir = desktopDir
						}
						rel, err := filepath.Rel(destDir, event.Path)
						if err != nil || !filepath.IsLocal(rel) {
							t.Fatal("file outside receive directory")
						}
						if entry.kind == "batch" {
							count, total := 3, int64(2*partSize)
							if caption != "" {
								expected := map[string]string{"text": text, "link": url}[caption]
								actual, err := os.ReadFile(filepath.Join(event.Path, "001-"+caption+".txt"))
								if err != nil || string(actual) != expected {
									t.Fatal("missing or changed caption")
								}
								count++
								total += int64(len(expected))
							}
							if event.Count != count || event.Total != total {
								t.Fatal(event)
							}
							for file, index := range map[string]string{"A.txt": "1", "B.txt": "2"} {
								actual, err := os.ReadFile(filepath.Join(event.Path, "Top", file))
								if err != nil || string(actual) != strings.Repeat(index, partSize) {
									t.Fatal("batch did not round-trip", file, err)
								}
							}
						} else {
							actual, err := os.ReadFile(event.Path)
							if err != nil || string(actual) != data {
								t.Fatal("file did not round-trip", err)
							}
						}
					}
					received = true
				default:
					t.Fatalf("unexpected event: %s", event.Type)
				}
			case <-ctx.Done():
				t.Fatalf("timeout: %s", entry.kind)
			}
		}
		if r := <-result; r != shareResult("") {
			t.Fatal(entry.kind, r)
		}
	}
}

func TestShareBatchUsesOnlyNumberedPrivateFiles(t *testing.T) {
	dir := t.TempDir()
	root := filepath.Join(dir, "outbox", stagedID)
	if err := os.MkdirAll(root, 0700); err != nil {
		t.Fatal(err)
	}
	file := filepath.Join(root, "1")
	if err := os.WriteFile(file, []byte("abc"), 0600); err != nil {
		t.Fatal(err)
	}
	const entries = `[{"name":"Top","dir":true},{"name":"Top/Photo.png","mime":"image/png","size":3}]`
	items, err := shareItems(dir, stagedID, entries)
	if err != nil || len(items) != 2 || items[1].Path != file || items[1].MIME != "image/png" || !items[0].Dir || items[0].Path != "" {
		t.Fatal(items, err)
	}
	if _, err := shareItems(dir, stagedID, strings.Replace(entries, "3", "2", 1)); err == nil {
		t.Fatal("size mismatch")
	}
	if err := os.Remove(file); err != nil {
		t.Fatal(err)
	}
	secret := filepath.Join(dir, "identity.pem")
	if err := os.WriteFile(secret, []byte("key"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(secret, file); err != nil {
		t.Fatal(err)
	}
	if _, err := shareItems(dir, stagedID, entries); err == nil {
		t.Fatal("followed symlink")
	}
}

func TestShareLargeFileAndQuota(t *testing.T) {
	dir := t.TempDir()
	path := stageShare(t, dir, nil)
	for _, size := range []int64{4 << 30, 1 << 40, 1<<40 + 1} {
		if err := os.Truncate(path, size); err != nil {
			t.Fatal(err)
		}
		if _, ok := shareOutboxPath(dir, stagedID); ok != (size <= 1<<40) {
			t.Fatal(size, ok)
		}
	}
	limits, err := readShareLimits(dir)
	if err != nil || limits.Quota != 8<<30 || limits.Rate != 0 || limits.Streams != 4 {
		t.Fatal(limits, err)
	}
	for _, l := range []shareLimits{{Quota: 0}, {Quota: 1<<40 + 1}, {Quota: 8 << 30, Rate: -1}, {Quota: 8 << 30, Rate: 1024}, {Quota: 1 << 30, Rate: 1<<30 + 1}} {
		l.Streams = 4
		if l.valid() {
			t.Fatal(l)
		}
	}
}

func TestShareSendsCancelIndividually(t *testing.T) {
	dir := t.TempDir()
	pin := strings.Repeat("cd", 32)
	ctx, cancel := context.WithTimeout(t.Context(), 4*time.Second)
	defer cancel()
	shares.Lock()
	shares.dir = dir
	shares.session = &shareSession{engine: &tailshare.Engine{}, self: rtSelf.id, ctx: ctx, pins: map[string]string{rtPhone.id: pin}}
	shares.Unlock()
	defer func() {
		shares.Lock()
		shares.dir = ""
		shares.session = nil
		shares.Unlock()
	}()
	type sendResult struct{ tag, reply string }
	started := make(chan string, 3)
	result := make(chan sendResult, 3)
	for _, tag := range []string{"", "small", "large"} {
		go func() {
			reply := shareSend(dir, rtPhone.id, rtSelf.id, pin, tag, 0, func(ctx context.Context, _ *shareSession, _ *tailshare.Engine) error {
				started <- tag
				<-ctx.Done()
				return ctx.Err()
			})
			result <- sendResult{tag, reply}
		}()
	}
	for range 3 {
		select {
		case <-started:
		case <-ctx.Done():
			t.Fatal("serialized sends")
		}
	}
	if ShareCancelFile(dir, "") != shareResult("inactive") || ShareCancelFile(t.TempDir(), "small") != shareResult("inactive") {
		t.Fatal("wrong session cancelled")
	}
	for _, tag := range []string{"small", "", "large"} {
		if tag == "" {
			ShareCancel(dir)
		} else {
			ShareCancelFile(dir, tag)
		}
		select {
		case got := <-result:
			if got.tag != tag || got.reply != shareResult("cancelled") {
				t.Fatal(got)
			}
		case <-ctx.Done():
			t.Fatal("cancel did not wake send", tag)
		}
	}
}

func TestShareCaption(t *testing.T) {
	for _, tc := range []struct {
		kind, value string
		ok          bool
	}{
		{"text", "Привет, мир", true}, {"link", "https://example.org", true},
		{"text", "   ", false}, {"text", "a\x00b", false}, {"text", strings.Repeat("a", 65537), false},
		{"link", "intent://example.org", false}, {"wifi", "network", false}, {"markdown", "hello", false},
	} {
		parts, err := shareCaption(tc.kind, tc.value)
		if (err == nil) != tc.ok {
			t.Fatalf("unexpected validation for %s", tc.kind)
		}
		if tc.ok && (len(parts) != 1 || parts[0].Value != tc.value || parts[0].Kind != tc.kind) {
			t.Fatal("part changed")
		}
	}
}

func TestShareCacheScope(t *testing.T) {
	dir, cache := t.TempDir(), t.TempDir()
	s := &shareSession{self: rtSelf.id, ctx: t.Context(), cacheDir: cache, config: tailshare.Config{ReceiveDir: cache}}
	if s.payloadRoot(dir) != cache {
		t.Fatal("cache ignored")
	}
	shares.Lock()
	shares.dir, shares.session = dir, s
	shares.Unlock()
	defer func() { shares.Lock(); shares.dir, shares.session = "", nil; shares.Unlock() }()
	partial := filepath.Join(cache, "."+strings.Repeat("a", 64)+".part")
	if err := os.WriteFile(partial, []byte("interrupted"), 0600); err != nil {
		t.Fatal(err)
	}
	if ShareClearPartials(dir, "other") != shareResult("inactive") || ShareClearPartials(cache, s.self) != shareResult("inactive") {
		t.Fatal("cross-profile clear")
	}
	if _, err := os.Stat(partial); err != nil {
		t.Fatal(err)
	}
	if got := ShareClearPartials(dir, s.self); got != shareResult("") {
		t.Fatal(got)
	}
	if _, err := os.Stat(partial); !os.IsNotExist(err) {
		t.Fatal("leftover partial")
	}
}
