package appctr

import (
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"sort"
	"strings"
	"sync"
	"testing"
	"time"

	"tailscale.com/drive"
	"tailscale.com/drive/driveimpl"
)

// fakeShareDaemon answers drive/shares the way the daemon's LocalAPI does:
// names kept lower case, DELETE with the name as its body, anything under the
// path a 404.
type fakeShareDaemon struct {
	mu      sync.Mutex
	shares  map[string]string // name → path
	deleted []string
	put     []string
}

func (d *fakeShareDaemon) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if r.URL.Path != "/localapi/v0/drive/shares" {
		http.NotFound(w, r)
		return
	}
	switch r.Method {
	case "GET":
		var out []drive.Share
		for n, p := range d.shares {
			out = append(out, drive.Share{Name: n, Path: p})
		}
		json.NewEncoder(w).Encode(out)
	case "PUT":
		var s drive.Share
		json.NewDecoder(r.Body).Decode(&s)
		n, err := drive.NormalizeShareName(s.Name)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		d.shares[n] = s.Path
		d.put = append(d.put, n)
		w.WriteHeader(http.StatusCreated)
	case "DELETE":
		b, _ := io.ReadAll(r.Body)
		n, _ := drive.NormalizeShareName(string(b))
		if _, ok := d.shares[n]; !ok {
			http.NotFound(w, r)
			return
		}
		delete(d.shares, n)
		d.deleted = append(d.deleted, n)
		w.WriteHeader(http.StatusNoContent)
	default:
		w.WriteHeader(http.StatusMethodNotAllowed)
	}
}

func serveFakeShareDaemon(t *testing.T, d http.Handler) {
	t.Helper()
	dir := t.TempDir()
	sock := filepath.Join(dir, "d.sock")
	ln, err := net.Listen("unix", sock)
	if err != nil {
		t.Fatal(err)
	}
	srv := &http.Server{Handler: d}
	go srv.Serve(ln)
	fs, err := driveimpl.NewFileServer()
	if err != nil {
		t.Fatal(err)
	}
	go fs.Serve()
	stateMu.Lock()
	externalSocketPath = sock
	PC = newPathControl(filepath.Join(dir, "libtailscale.so"), sock, filepath.Join(dir, "state"))
	stateMu.Unlock()
	driveServerMu.Lock()
	driveServer = fs
	driveServerMu.Unlock()
	t.Cleanup(func() {
		driveServerMu.Lock()
		driveServer = nil
		driveServerMu.Unlock()
		fs.Close()
		stateMu.Lock()
		externalSocketPath = ""
		PC = pathControl{}
		stateMu.Unlock()
		closeLocalClient()
		srv.Close()
	})
}

// The POCO's case: the daemon listed a share the app had removed long ago,
// and the app's "Taildrop" was taken off and put back on every apply.
func TestUpdateDriveSharesRemovesWhatIsGoneAndKeepsTheRest(t *testing.T) {
	d := &fakeShareDaemon{shares: map[string]string{
		"downloads": "/storage/emulated/0/Download",
		"sdcard":    "/storage/emulated/0",
		"taildrop":  "/storage/emulated/0/Download/Taildrop",
	}}
	serveFakeShareDaemon(t, d)

	err := UpdateDriveShares(`[{"name":"sdcard","path":"/storage/emulated/0"},{"name":"Taildrop","path":"/storage/emulated/0/Download/Taildrop"}]`)
	if err != nil {
		t.Fatal(err)
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	var names []string
	for n := range d.shares {
		names = append(names, n)
	}
	sort.Strings(names)
	if strings.Join(names, ",") != "sdcard,taildrop" {
		t.Errorf("the daemon shares %v, want sdcard and taildrop", names)
	}
	if !slices.Equal(d.deleted, []string{"downloads"}) {
		t.Errorf("deleted %v, want only the share that is gone", d.deleted)
	}
}

func TestDeleteDriveShareSendsTheNameAsTheBody(t *testing.T) {
	d := &fakeShareDaemon{shares: map[string]string{"old share": "/x"}}
	serveFakeShareDaemon(t, d)
	if err := DeleteDriveShare("Old Share"); err != nil {
		t.Fatal(err)
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if len(d.shares) != 0 {
		t.Errorf("still shared: %v", d.shares)
	}
}

// An apply with nothing changed asks the daemon for its list and puts
// nothing; a moved share and a new one are put, and only they.
func TestUpdateDriveSharesPutsOnlyWhatChanged(t *testing.T) {
	d := &fakeShareDaemon{shares: map[string]string{
		"sdcard":   "/storage/emulated/0",
		"taildrop": "/storage/emulated/0/Download/Taildrop",
	}}
	serveFakeShareDaemon(t, d)

	same := `[{"name":"sdcard","path":"/storage/emulated/0"},{"name":"Taildrop","path":"/storage/emulated/0/Download/Taildrop"}]`
	if err := UpdateDriveShares(same); err != nil {
		t.Fatal(err)
	}
	d.mu.Lock()
	if len(d.put) != 0 || len(d.deleted) != 0 {
		t.Errorf("unchanged shares: put %v, deleted %v, want neither", d.put, d.deleted)
	}
	d.put = nil
	d.mu.Unlock()

	changed := `[{"name":"sdcard","path":"/storage/emulated/0/DCIM"},{"name":"Taildrop","path":"/storage/emulated/0/Download/Taildrop"},{"name":"music","path":"/storage/emulated/0/Music"}]`
	if err := UpdateDriveShares(changed); err != nil {
		t.Fatal(err)
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	put := slices.Clone(d.put)
	sort.Strings(put)
	if !slices.Equal(put, []string{"music", "sdcard"}) {
		t.Errorf("put %v, want the moved share and the new one", put)
	}
	if d.shares["sdcard"] != "/storage/emulated/0/DCIM" {
		t.Errorf("sdcard is at %q", d.shares["sdcard"])
	}
}

func TestDriveServerUnexpectedExitAllowsRestart(t *testing.T) {
	serveFakeDaemon(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusCreated)
	}), &StartOptions{})
	defer StopDriveServer()
	addr, err := StartDriveServer()
	if err != nil {
		t.Fatal(err)
	}
	driveServerMu.Lock()
	server := driveServer
	driveServerMu.Unlock()
	// Simulate Serve returning without a stop requested by the app.
	if err := server.Close(); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(2 * time.Second)
	for driveServerActive(server) {
		if time.Now().After(deadline) {
			t.Fatal("exited server still recorded as running")
		}
		time.Sleep(time.Millisecond)
	}
	next, err := StartDriveServer()
	if err != nil {
		t.Fatal(err)
	}
	if next == addr {
		t.Fatal("restart reused a dead address")
	}
}

func TestStopDriveServerDuringRegistration(t *testing.T) {
	registering, release := make(chan struct{}), make(chan struct{})
	serveFakeDaemon(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/localapi/v0/drive/fileserver-address" {
			close(registering)
			<-release
		}
		w.WriteHeader(http.StatusCreated)
	}), &StartOptions{})
	defer StopDriveServer()
	result := make(chan error, 1)
	go func() { _, err := StartDriveServer(); result <- err }()
	select {
	case <-registering:
	case <-time.After(2 * time.Second):
		close(release)
		t.Fatal("registration never started")
	}
	stopped := make(chan struct{})
	go func() { StopDriveServer(); close(stopped) }()
	select {
	case <-stopped:
	case <-time.After(2 * time.Second):
		t.Error("stop blocked by registration")
	}
	close(release)
	if err := <-result; err == nil {
		t.Error("start reported success after stop")
	}
}

func TestUpdateDriveSharesOnlyServesConfirmedPaths(t *testing.T) {
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "check"), []byte("test"), 0600); err != nil {
		t.Fatal(err)
	}
	d := &fakeShareDaemon{shares: map[string]string{"old": dir, "move": "/old", "keep": dir}}
	serveFakeShareDaemon(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == "DELETE" {
			http.Error(w, "delete refused", 403)
			return
		}
		if r.Method == "PUT" {
			body, _ := io.ReadAll(r.Body)
			var share drive.Share
			json.Unmarshal(body, &share)
			if share.Name == "move" {
				http.Error(w, "move refused", 403)
				return
			}
			r.Body = io.NopCloser(strings.NewReader(string(body)))
		}
		d.ServeHTTP(w, r)
	}))
	driveServerMu.Lock()
	server := driveServer
	driveServerMu.Unlock()
	server.SetShares(map[string]string{"old": dir, "move": dir, "keep": dir})
	entries, _ := json.Marshal([]ShareEntry{{"Keep", dir}, {"move", dir}, {" New ", dir}})
	err := UpdateDriveShares(string(entries))
	if err == nil || !strings.Contains(err.Error(), "delete refused") || !strings.Contains(err.Error(), "move refused") {
		t.Fatalf("expected both errors, got %v", err)
	}
	token, _, _ := strings.Cut(server.Addr(), "|")
	for name, want := range map[string]int{"old": 404, "move": 404, "keep": 200, "new": 200} {
		req := httptest.NewRequest("GET", "/"+token+"/"+name+"/check", nil)
		res := httptest.NewRecorder()
		server.ServeHTTP(res, req)
		if res.Code != want {
			t.Errorf("%s returned %d, want %d", name, res.Code, want)
		}
	}
}
