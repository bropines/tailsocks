package appctr

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"path"
	"strings"
	"sync"
	"time"

	"tailscale.com/drive"
	"tailscale.com/drive/driveimpl"
)

var (
	// Serialize registration and share changes, but never block Stop on
	// the daemon's LocalAPI. driveServerMu only protects the live instance.
	driveApplyMu       sync.Mutex
	driveServer        *driveimpl.FileServer
	driveServerMu      sync.Mutex
	driveProxyServer   *http.Server
	driveProxyListener net.Listener
	// driveProxyTransport is the reverse proxy's upstream pool. http.Server.
	// Shutdown only closes the listener and the client-facing connections; the
	// connections to the daemon live here and must be closed separately,
	// otherwise every settings apply stranded the previous pool.
	driveProxyTransport *http.Transport
	driveProxyServerMu  sync.Mutex
)

// StartDriveServer starts the built-in Taildrive WebDAV file server
// and registers its local address with the tailscaled daemon.
func StartDriveServer() (string, error) {
	driveApplyMu.Lock()
	defer driveApplyMu.Unlock()
	driveServerMu.Lock()
	if driveServer != nil {
		addr := driveServer.Addr()
		driveServerMu.Unlock()
		slog.Info("Taildrive: Server already running", "port", driveServerPort(addr))
		return addr, nil
	}

	slog.Info("Taildrive: Creating new file server...")
	server, err := driveimpl.NewFileServer()
	if err != nil {
		driveServerMu.Unlock()
		slog.Error("Taildrive: Failed to create file server", "error", err)
		return "", fmt.Errorf("failed to create drive file server: %w", err)
	}
	driveServer = server
	driveServerMu.Unlock()

	go func() {
		err := server.Serve()
		driveServerMu.Lock()
		defer driveServerMu.Unlock()
		if driveServer == server {
			// A normal Stop or failed registration already detached it.
			server.SetShares(nil)
			driveServer = nil
			slog.Error("Taildrive: File server exited unexpectedly", "error", err)
		}
	}()

	addr := server.Addr()
	slog.Info("Taildrive: Server started, registering address", "port", driveServerPort(addr))

	// Register the file server address with the local tailscaled daemon. This
	// is a LocalAPI round-trip of up to the 30s client deadline and runs
	// without driveServerMu, the way UpdateDriveShares does: StopDriveServer is
	// the first thing releaseGoResources calls, and a wedged daemon must not
	// park the whole teardown behind this registration.
	err = SetFileServerAddr(addr)
	if err != nil {
		// Clean up on failure — unless a concurrent Stop already closed and
		// replaced it while the request was in flight.
		driveServerMu.Lock()
		if driveServer == server {
			_ = server.Close()
			driveServer = nil
		}
		driveServerMu.Unlock()
		slog.Error("Taildrive: Failed to register fileserver address", "error", err)
		return "", fmt.Errorf("failed to register drive fileserver address: %w", err)
	}

	if !driveServerActive(server) {
		return "", errors.New("drive server stopped during registration")
	}
	slog.Info("Taildrive: Fileserver address registered OK")
	return addr, nil
}

func driveServerActive(server *driveimpl.FileServer) bool {
	driveServerMu.Lock()
	defer driveServerMu.Unlock()
	return server != nil && driveServer == server
}

// driveServerPort is the port out of a FileServer address, for the log. The
// address is "<secret token>|127.0.0.1:<port>", and the token is all that
// keeps another app on the device out of the shared folders: it must not reach
// a log that is exported and shared.
func driveServerPort(addr string) string {
	if i := strings.LastIndex(addr, ":"); i >= 0 {
		return addr[i+1:]
	}
	return ""
}

// StopDriveServer stops the running WebDAV file server.
func StopDriveServer() {
	driveServerMu.Lock()
	defer driveServerMu.Unlock()

	if driveServer != nil {
		slog.Info("Taildrive: Stopping server")
		// Close only closes the listener. Existing keep-alive connections
		// must not be able to start another request against an old share.
		driveServer.SetShares(nil)
		_ = driveServer.Close()
		driveServer = nil
	}
}

// ShareEntry represents a single folder shared via Taildrive.
type ShareEntry struct {
	Name string `json:"name"`
	Path string `json:"path"`
}

// UpdateDriveShares updates the active share configuration in the WebDAV server
// and notifies the tailscaled daemon via LocalAPI PUT /localapi/v0/drive/shares.
// Expects a JSON array of ShareEntry objects: [{"Name": "share1", "Path": "/sdcard/share1"}]
func UpdateDriveShares(sharesJson string) error {
	var entries []ShareEntry
	if err := json.Unmarshal([]byte(sharesJson), &entries); err != nil {
		return fmt.Errorf("invalid shares JSON: %w", err)
	}

	driveServerMu.Lock()
	server := driveServer
	driveServerMu.Unlock()

	driveApplyMu.Lock()
	defer driveApplyMu.Unlock()
	if !driveServerActive(server) {
		return errors.New("drive server is not running")
	}

	// Validate the entire list before issuing any destructive operations.
	wanted := make(map[string]string, len(entries))
	for i, entry := range entries {
		name, err := drive.NormalizeShareName(entry.Name)
		if err != nil || strings.TrimSpace(entry.Path) == "" {
			return fmt.Errorf("invalid share %q", entry.Name)
		}
		if _, dup := wanted[name]; dup {
			return fmt.Errorf("duplicate share %q", name)
		}
		entries[i].Name = name
		entries[i].Path = path.Clean(entry.Path) // as LocalAPI stores it
		wanted[name] = entries[i].Path
	}

	raw, err := GetDriveSharesJSON()
	var current []drive.Share
	if err == nil {
		err = json.Unmarshal([]byte(raw), &current)
	}
	if err != nil {
		// We cannot confirm any paths. Do not keep serving a folder the
		// user may have just removed, or guess which daemon entries to delete.
		server.SetShares(nil)
		return fmt.Errorf("list drive shares: %w", err)
	}

	// A name alone grants access to the directory behind it. Retire
	// removed and moved paths even if a subsequent DELETE or PUT fails.
	// Only expose paths both sides agree on, never a rejected replacement.
	confirmed := make(map[string]string)
	for _, share := range current {
		if p, ok := wanted[share.Name]; ok && p == share.Path {
			confirmed[share.Name] = p
		}
	}
	driveServerMu.Lock()
	if driveServer != server {
		driveServerMu.Unlock()
		return errors.New("drive server stopped during update")
	}
	server.SetShares(confirmed)
	driveServerMu.Unlock()

	var failures []error
	for _, share := range current {
		if _, keep := wanted[share.Name]; keep {
			continue
		}
		if !driveServerActive(server) {
			return errors.New("drive server stopped during update")
		}
		if err := DeleteDriveShare(share.Name); err != nil {
			failures = append(failures, fmt.Errorf("remove share %q: %w", share.Name, err))
		}
	}
	for _, entry := range entries {
		if _, unchanged := confirmed[entry.Name]; unchanged {
			continue
		}
		if !driveServerActive(server) {
			return errors.New("drive server stopped during update")
		}
		if err := PutDriveShare(entry.Name, entry.Path); err != nil {
			failures = append(failures, fmt.Errorf("register share %q: %w", entry.Name, err))
			continue
		}
		driveServerMu.Lock()
		if driveServer != server {
			driveServerMu.Unlock()
			return errors.New("drive server stopped during update")
		}
		server.LockShares()
		server.AddShareLocked(entry.Name, entry.Path)
		server.UnlockShares()
		driveServerMu.Unlock()
	}
	return errors.Join(failures...)
}

// StartDriveProxy starts the WebDAV reverse-proxy on the specified local address
// with optional Basic Authentication, in front of the daemon's Taildrive
// (100.100.100.100:8080) — reached through its socket; see drive_local.go.
func StartDriveProxy(localAddr, username, password string) error {
	driveProxyServerMu.Lock()
	defer driveProxyServerMu.Unlock()

	if driveProxyServer != nil {
		slog.Info("Taildrive Proxy: Recreating proxy to apply new settings", "addr", localAddr, "has_auth", username != "")
		// The old listener is closed by now, so the new one can bind the
		// same address; the old sessions — the old credentials' — end in
		// the background, cut after the grace period if still running.
		old, oldTransport := detachDriveProxyLocked()
		go retireDriveProxy(old, oldTransport, driveProxyGrace)
	}

	ln, err := net.Listen("tcp", localAddr)
	if err != nil {
		return fmt.Errorf("listen for Taildrive proxy: %w", err)
	}
	driveProxyListener = ln
	transport := newDriveTransport()
	reverseProxy := newDriveReverseProxy(transport)

	// Basic Auth when credentials are provided, and never a browser's request
	// on behalf of a web page: see driveProxyHostAllowed.
	auth := username != "" && password != ""
	handler := http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		if req.Header.Get("Origin") != "" || !driveProxyHostAllowed(req.Host, driveProxySelfName()) {
			http.Error(w, "Forbidden", http.StatusForbidden)
			return
		}
		if auth {
			u, p, ok := req.BasicAuth()
			// Both compared, in constant time: how long a refusal took must
			// not say how much of a guess was right.
			userOK := subtle.ConstantTimeCompare([]byte(u), []byte(username)) == 1
			passOK := subtle.ConstantTimeCompare([]byte(p), []byte(password)) == 1
			if !ok || !userOK || !passOK {
				w.Header().Set("WWW-Authenticate", `Basic realm="Taildrive Proxy"`)
				http.Error(w, "Unauthorized", http.StatusUnauthorized)
				return
			}
		}
		reverseProxy.ServeHTTP(w, req)
	})

	server := &http.Server{
		Addr:    localAddr,
		Handler: handler,
		// A client that connects and sends nothing must not hold a
		// connection for ever; bodies — files — take what they take.
		ReadHeaderTimeout: 10 * time.Second,
	}
	driveProxyServer = server
	driveProxyTransport = transport

	go func() {
		slog.Info("Taildrive Proxy: Server started listening", "addr", localAddr)
		if err := server.Serve(ln); err != nil && err != http.ErrServerClosed {
			slog.Error("Taildrive Proxy: Server error", "error", err)
			driveProxyServerMu.Lock()
			if driveProxyServer == server {
				driveProxyServer = nil
				driveProxyListener = nil
				driveProxyTransport = nil
				transport.CloseIdleConnections()
			}
			driveProxyServerMu.Unlock()
		}
	}()

	return nil
}

// driveProxyHostAllowed reports whether a request's Host header is one a
// WebDAV client that was given this proxy's address would send: an IP
// address, localhost, or this node's own MagicDNS name (selfDNSName, full or
// short) for a client elsewhere in the tailnet. Any other name is a browser
// sent here by a web page whose own name was pointed at the device (DNS
// rebinding) — the proxy rewrites Host on the way to the daemon, so without
// this check such a page could read and write every Taildrive share. The
// remote-management endpoint refuses the same way (remoteHostIsAddress).
func driveProxyHostAllowed(host, selfDNSName string) bool {
	if remoteHostIsAddress(host) {
		return true
	}
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	host = strings.ToLower(strings.TrimSuffix(host, "."))
	if host == "" {
		return false
	}
	if host == "localhost" {
		return true
	}
	self := strings.ToLower(strings.TrimSuffix(selfDNSName, "."))
	if self == "" {
		return false
	}
	short, _, _ := strings.Cut(self, ".")
	return host == self || host == short
}

// driveProxySelfName is this node's MagicDNS name as the bus last gave it, ""
// before it has: read per request, so it must not cost a LocalAPI round trip.
func driveProxySelfName() string {
	self := GetBusState().Self
	if self == nil {
		return ""
	}
	if self.DNSName != "" {
		return self.DNSName
	}
	return self.Name // a tailcfg.Node (SelfChange) names itself here
}

// driveProxyGrace is how long a stopped proxy lets the requests in flight
// finish before it cuts them.
var driveProxyGrace = 3 * time.Second

// detachDriveProxyLocked takes the proxy out of the globals and closes its
// listener at once — Shutdown with a context already done closes the
// listeners, waits for the accept loops to let go and returns — so the
// address is free for a successor. What it is still serving is left to
// retireDriveProxy. Caller holds driveProxyServerMu; shared by the re-apply
// path and StopDriveProxy so neither can forget the transport again.
func detachDriveProxyLocked() (*http.Server, *http.Transport) {
	srv, tr := driveProxyServer, driveProxyTransport
	driveProxyServer, driveProxyTransport = nil, nil
	if srv != nil {
		done, cancel := context.WithCancel(context.Background())
		cancel()
		_ = srv.Shutdown(done)
		// Serve may not have registered the listener with http.Server yet.
		if driveProxyListener != nil {
			_ = driveProxyListener.Close()
			driveProxyListener = nil
		}
	}
	return srv, tr
}

// retireDriveProxy gives a detached proxy's requests driveProxyGrace to
// finish, then closes what is left and the upstream pool. Without the Close
// a transfer still running when the grace ran out kept streaming through the
// old transport after the proxy reported itself stopped (CloseIdleConnections
// does not touch a busy connection) — the old credentials' sessions included.
// It runs without driveProxyServerMu: holding the lock for the grace period
// made Stop()/Start() wait behind it.
func retireDriveProxy(srv *http.Server, tr *http.Transport, grace time.Duration) error {
	if srv == nil {
		return nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), grace)
	defer cancel()
	err := srv.Shutdown(ctx)
	if err != nil {
		_ = srv.Close()
	}
	if tr != nil {
		tr.CloseIdleConnections()
	}
	return err
}

// StopDriveProxy stops the WebDAV reverse-proxy.
func StopDriveProxy() error {
	driveProxyServerMu.Lock()
	srv, tr := detachDriveProxyLocked()
	driveProxyServerMu.Unlock()

	if srv == nil {
		slog.Debug("Taildrive Proxy: Server is not running")
		return nil
	}

	slog.Info("Taildrive Proxy: Stopping server...")
	err := retireDriveProxy(srv, tr, driveProxyGrace)
	if err != nil {
		slog.Error("Taildrive Proxy: Error stopping server", "error", err)
	} else {
		slog.Info("Taildrive Proxy: Server stopped OK")
	}
	return err
}
