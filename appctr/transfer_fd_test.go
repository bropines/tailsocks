package appctr

import (
	"context"
	"crypto/sha256"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestTransferFileBorrow(t *testing.T) {
	f, err := os.CreateTemp(t.TempDir(), "source")
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	if _, err = f.WriteString("example"); err != nil {
		t.Fatal(err)
	}
	fd := int64(f.Fd())
	for _, size := range []int64{-1, 6, 8} {
		if other, err := transferFile(fd, size); err == nil {
			other.Close()
			t.Fatalf("accepted size %d", size)
		}
	}
	borrowed, err := transferFile(fd, 7)
	if err != nil {
		t.Fatal(err)
	}
	b, err := io.ReadAll(io.NewSectionReader(borrowed, 0, 7))
	borrowed.Close()
	if err != nil || string(b) != "example" {
		t.Fatalf("read: %q, %v", b, err)
	}
	if _, err = f.Stat(); err != nil {
		t.Fatal("Android descriptor closed")
	}
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close()
	defer w.Close()
	if other, err := transferFile(int64(r.Fd()), 0); err == nil {
		other.Close()
		t.Fatal("pipe accepted")
	}
}

func TestTaildropUploadDigest(t *testing.T) {
	for _, s := range []string{"", "hi", strings.Repeat("data", 1<<20)} {
		d := &uploadDigest{Hash: sha256.New(), remaining: int64(len(s))}
		n := len(s) / 2
		d.Write([]byte(s[:n]))
		if len(s) > 0 && d.finished.Load() != nil {
			t.Fatal("partial digest exposed")
		}
		d.Write([]byte(s[n:]))
		if sum := d.finished.Load(); sum == nil || *sum != fmt.Sprintf("%x", sha256.Sum256([]byte(s))) {
			t.Fatal("bad digest")
		}
	}
}

func TestTaildropDirectSocket(t *testing.T) {
	dir := t.TempDir()
	socket := filepath.Join(dir, "daemon.sock")
	ln, err := net.Listen("unix", socket)
	if err != nil {
		t.Fatal(err)
	}
	payload := strings.Repeat("1234", 1<<20)
	srv := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != "PUT" {
			w.Write([]byte("{}"))
			return
		}
		if r.URL.Path != "/localapi/v0/file-put/peer/hello world.bin" {
			t.Errorf("path %q", r.URL.Path)
		}
		data, err := io.ReadAll(r.Body)
		if err != nil || string(data) != payload || r.ContentLength != int64(len(payload)) {
			t.Error("wrong body or length")
		}
		w.Write([]byte("{}"))
	})}
	go srv.Serve(ln)
	defer srv.Close()
	stateMu.Lock()
	oldPC, oldSocket := PC, externalSocketPath
	PC = newPathControl("", socket, "")
	externalSocketPath = socket
	stateMu.Unlock()
	defer func() { stateMu.Lock(); PC, externalSocketPath = oldPC, oldSocket; stateMu.Unlock() }()
	f, err := os.CreateTemp(dir, "file")
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	if _, err = f.WriteString(payload); err != nil {
		t.Fatal(err)
	}
	got := SendDescriptorTracked("job", "peer", "hello world.bin", int64(f.Fd()), int64(len(payload)))
	if got != fmt.Sprintf("OK:%x", sha256.Sum256([]byte(payload))) {
		t.Fatalf("bad result %s", got)
	}
	if SendFileProgress("job") != -1 {
		t.Fatal("not released")
	}
}

func TestTaildropCancelTracking(t *testing.T) {
	start := make(chan struct{})
	done := make(chan string, 1)
	go func() {
		done <- trackSend("cancel", func(ctx context.Context, n *atomic.Int64) string {
			close(start)
			<-ctx.Done()
			return ctx.Err().Error()
		})
	}()
	<-start
	CancelSendFile("cancel")
	select {
	case <-done:
	case <-time.After(time.Second):
		t.Fatal("cancel failed")
	}
	if SendFileProgress("cancel") != -1 {
		t.Fatal("still active")
	}
}
