package appctr

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"
)

// errNotRunning is returned when the daemon process is not active.
var errNotRunning = errors.New("tailscaled is not running")

// socketProbeTTL is how long a liveness probe result stays valid. IsRunning() is
// called on every UI tick, so the probe is cached to avoid a connect() storm.
const socketProbeTTL = 500 * time.Millisecond

var (
	probeMu   sync.Mutex
	probePath string
	probeAt   time.Time
	probeOK   bool
)

// probeSocket reports whether a daemon is actually listening on the Unix socket
// at path. A leftover socket file from a crashed daemon fails this check, which
// os.Stat alone cannot detect.
func probeSocket(path string) bool {
	if path == "" {
		return false
	}
	ok := false
	if _, err := os.Stat(path); err == nil {
		conn, err := net.DialTimeout("unix", path, 500*time.Millisecond)
		if err == nil {
			ok = true
			_ = conn.Close()
		}
	}

	probeMu.Lock()
	probePath = path
	probeAt = time.Now()
	probeOK = ok
	probeMu.Unlock()
	return ok
}

// socketAlive is probeSocket with a short result cache, and no probe at all
// while the bus listener holds a stream open from that very socket.
//
// IsRunning guards almost every bridge call, so in Root Mode a screen that
// polls turned into a connect, an accept (with patch 30's caller check) and a
// close on the root daemon every half second. The stream already proves what
// the probe would: it is open only while the daemon's end is, and it ends the
// moment the daemon goes — faster than the next probe would notice. The probe
// stays for when there is no stream: start-up, after a drop, a socket that
// changed.
func socketAlive(path string) bool {
	if path == "" {
		return false
	}
	if s := busStreamSocket.Load(); s != nil && *s == path {
		return true
	}
	probeMu.Lock()
	if probePath == path && time.Since(probeAt) < socketProbeTTL {
		ok := probeOK
		probeMu.Unlock()
		return ok
	}
	probeMu.Unlock()
	return probeSocket(path)
}

// waitForLocalAPI blocks until the daemon socket accepts connections, the
// timeout expires, or ctx — the run this wait belongs to — is cancelled. Every
// startup path funnels through this so no LocalAPI call is issued before the
// daemon is able to answer it. Reporting false on cancellation matters: the
// socket path is re-read every poll, so a wait that outlived its run would
// otherwise latch onto the successor daemon's socket.
func waitForLocalAPI(ctx context.Context, timeout time.Duration) bool {
	deadline := time.Now().Add(timeout)
	tick := time.NewTicker(250 * time.Millisecond)
	defer tick.Stop()
	for {
		if ctx.Err() != nil {
			return false
		}
		if probeSocket(getPC().Socket()) {
			return true
		}
		if time.Now().After(deadline) {
			return false
		}
		select {
		case <-ctx.Done():
			return false
		case <-tick.C:
		}
	}
}

// sleepCtx pauses for d unless ctx is cancelled first, and reports whether the
// run is still alive. The polling loops use it instead of time.Sleep so a
// released run stops within one interval instead of finishing its schedule.
func sleepCtx(ctx context.Context, d time.Duration) bool {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-t.C:
		return true
	}
}

// localClientMu guards the cached LocalAPI clients below.
var (
	localClientMu   sync.Mutex
	localClientPath string
	localClient     *http.Client // 30s deadline: status, prefs, login and other small exchanges
	localXferClient *http.Client // no deadline: Taildrop file bodies and cert issuance
)

// localClients returns the http.Clients that dial the daemon's Unix socket.
//
// Both share one transport, cached per socket path and reused. Building a
// fresh http.Transport per request leaked a connection every time: after the
// body is closed the connection is parked in that throwaway transport's idle
// pool, and a hand-built transport has no IdleConnTimeout, so neither side
// ever closed it. With the UI polling status every couple of seconds that
// reached the process file descriptor limit — and in Root Mode the descriptors
// piled up inside the long-lived root daemon, which does not restart with the
// app.
//
// Two clients because http.Client.Timeout spans the whole exchange including
// the body: a wedged daemon must not block a status call forever, but a
// Taildrop transfer over DERP or an ACME certificate issuance legitimately
// takes longer than 30s and used to be aborted mid-body.
func localClients(socketPath string) (control, xfer *http.Client) {
	localClientMu.Lock()
	defer localClientMu.Unlock()

	if localClient != nil && localClientPath == socketPath {
		return localClient, localXferClient
	}
	if localClient != nil {
		localClient.CloseIdleConnections()
	}

	tr := &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			var d net.Dialer
			return d.DialContext(ctx, "unix", socketPath)
		},
		MaxIdleConns:        4,
		MaxIdleConnsPerHost: 4,
		IdleConnTimeout:     60 * time.Second,
	}
	localClientPath = socketPath
	localClient = &http.Client{Timeout: 30 * time.Second, Transport: tr}
	localXferClient = &http.Client{Transport: tr}
	return localClient, localXferClient
}

// newLocalClient returns the 30s-deadline client for the daemon socket.
func newLocalClient(socketPath string) *http.Client {
	c, _ := localClients(socketPath)
	return c
}

// newLocalXferClient returns the deadline-free client for bulk transfers.
func newLocalXferClient(socketPath string) *http.Client {
	_, x := localClients(socketPath)
	return x
}

// closeLocalClient drops the cached clients and their idle connections. Called
// when the bridge lets go of a daemon so nothing is left holding its socket.
// One CloseIdleConnections suffices: both clients share the transport.
func closeLocalClient() {
	localClientMu.Lock()
	defer localClientMu.Unlock()
	if localClient != nil {
		localClient.CloseIdleConnections()
		localClient = nil
		localXferClient = nil
		localClientPath = ""
	}
}

// localSocketReady returns the current socket path after the checks every
// LocalAPI request shares: when no socket is configured, or the socket file is
// gone, the request is rejected here instead of producing a connection error
// for every caller.
func localSocketReady() (string, error) {
	sock := getPC().Socket()
	if sock == "" {
		return "", ErrSocketEmpty
	}
	if _, err := os.Stat(sock); err != nil {
		return "", ErrDaemonNotRunning
	}
	return sock, nil
}

// doLocalRequest sends a request to the daemon's Unix socket and returns the
// whole response body. It is the choke point for the small control-plane
// exchanges and carries the 30s deadline.
func doLocalRequest(method, path string, body io.Reader) ([]byte, error) {
	return doLocalRequestWith(newLocalClient, method, path, body)
}

// doLocalXferRequest is doLocalRequest without the 30s deadline, for exchanges
// whose duration is set by the network or the control plane rather than by the
// daemon: certificate issuance and Taildrop uploads.
func doLocalXferRequest(method, path string, body io.Reader) ([]byte, error) {
	return doLocalRequestWith(newLocalXferClient, method, path, body)
}

func doLocalRequestWith(clientFor func(string) *http.Client, method, path string, body io.Reader) ([]byte, error) {
	sock, err := localSocketReady()
	if err != nil {
		return nil, err
	}

	req, err := http.NewRequest(method, "http://local-tailscaled.sock"+path, body)
	if err != nil {
		return nil, err
	}

	resp, err := clientFor(sock).Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()

	data, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, err
	}

	if !localStatusOK(resp.StatusCode) {
		return nil, fmt.Errorf("HTTP %d: %s", resp.StatusCode, string(data))
	}

	return data, nil
}

// doLocalStreamRaw sends a request on the deadline-free client and hands back
// the response whatever its status, body unread, so a large body is not
// buffered in the heap and the caller can judge the status itself (Taildrop
// send: the daemon proxies the peer's status through). The caller must Close
// the body. ctx bounds the exchange; contentLength >= 0 is sent as the
// request's Content-Length so the daemon can forward the declared size.
func doLocalStreamRaw(ctx context.Context, method, path string, body io.Reader, contentLength int64) (*http.Response, error) {
	sock, err := localSocketReady()
	if err != nil {
		return nil, err
	}

	req, err := http.NewRequestWithContext(ctx, method, "http://local-tailscaled.sock"+path, body)
	if err != nil {
		return nil, err
	}
	if contentLength >= 0 {
		req.ContentLength = contentLength
	}

	return newLocalXferClient(sock).Do(req)
}

func localStatusOK(code int) bool {
	return code == http.StatusOK || code == http.StatusNoContent || code == http.StatusCreated
}

// DoLocalAPIRequest executes an arbitrary LocalAPI request (used by the Console screen).
func DoLocalAPIRequest(method, path, body string) string {
	if !IsRunning() {
		return "Error: " + errNotRunning.Error()
	}
	slog.Info("LocalAPI: Manual Request", "method", method, "path", path)
	var b io.Reader
	if body != "" {
		b = strings.NewReader(body)
	}
	data, err := doLocalRequest(method, path, b)
	if err != nil {
		return "Error: " + err.Error()
	}
	return string(data)
}

// Login authenticates via LocalAPI /start.
func Login(authKey string) string {
	if !IsRunning() {
		return "Error: " + errNotRunning.Error()
	}
	if !finishLogout() {
		return "Error: a logout is not finished"
	}
	slog.Info("LocalAPI: [POST] /localapi/v0/start", "has_key", authKey != "")

	stateMu.Lock()
	opt := lastOptions
	stateMu.Unlock()

	// Preferences are pushed through the masked PATCH /prefs endpoint, never
	// through Start's UpdatePrefs, and they straddle the Start: the control
	// server and hostname have to be in place before the daemon builds its
	// control client, WantRunning only after, because that transition is what
	// makes the daemon log in and it must find the client that carries the key.
	if opt != nil {
		applyPreStartPrefs(opt)
	}

	data, _ := json.Marshal(map[string]interface{}{"AuthKey": authKey})

	_, err := doLocalRequest("POST", "/localapi/v0/start", strings.NewReader(string(data)))
	if err != nil {
		return "Error: " + err.Error()
	}

	if opt != nil {
		requestWantRunning()
	}

	if authKey != "" && profileNeedsRegistration() {
		// WantRunning only triggers a login when the pref actually changed, so
		// a profile that has never registered cannot depend on it. Ask for the
		// login outright, the way `tailscale up` does after a Start that
		// carried a key: the daemon registers with the key instead of producing
		// an auth URL.
		slog.Info("LocalAPI: no node key for this profile, requesting login with the auth key")
		if err := LoginInteractive(); err != nil {
			return "Error: could not request login after the auth-key start"
		}
	}

	if authKey == "" {
		slog.Info("LocalAPI: triggering /localapi/v0/login-interactive")
		time.Sleep(300 * time.Millisecond)
		_, err := doLocalRequest("POST", "/localapi/v0/login-interactive", nil)
		if err != nil {
			return "Error: " + err.Error()
		}

		// A slow control server can take several seconds to return a link.
		// The daemon already accepted the request. Only poll for its result.
		for i := 0; i < 15; i++ {
			time.Sleep(300 * time.Millisecond)
			sData, err := doLocalRequest("GET", "/localapi/v0/status?peers=false", nil)
			if err == nil {
				var st struct {
					AuthURL string `json:"AuthURL"`
				}
				if json.Unmarshal(sData, &st) == nil && st.AuthURL != "" {
					// Not the link itself: whoever opens it becomes the owner
					// of this node, and the log is exported and shared.
					slog.Info("LocalAPI: AuthURL ready")
					break
				}
			}
		}
	}
	return "OK"
}

// SetPrefs updates preferences via LocalAPI PATCH (EditPrefs).
func SetPrefs(prefsJson string) string {
	if err := PatchPrefsJSON(prefsJson); err != nil {
		return "Error: " + err.Error()
	}
	// A relaunch of the daemon (native TUN, crash recovery) re-applies
	// lastOptions through syncSettings; a pref changed only here would be
	// reverted by it. Mirror the fields syncSettings owns.
	var patch struct {
		ExitNodeID    *string `json:"ExitNodeID"`
		ExitNodeIDSet bool    `json:"ExitNodeIDSet"`
	}
	if json.Unmarshal([]byte(prefsJson), &patch) == nil && patch.ExitNodeID != nil && patch.ExitNodeIDSet {
		stateMu.Lock()
		if lastOptions != nil {
			lastOptions.ExitNodeID = *patch.ExitNodeID
		}
		stateMu.Unlock()
	}
	return "OK"
}

// GetLoginURL returns the authentication URL from IPN bus snapshot or daemon status.
func GetLoginURL() string {
	if !IsRunning() {
		return ""
	}
	bs := GetBusState()
	if bs.AuthURL != "" {
		return bs.AuthURL
	}
	// A running node with the bus attached has no login pending — a link
	// would have arrived as BrowseToURL. The main screen asks every two
	// seconds, and each ask used to cost a status round trip.
	if bs.BackendState == "Running" && busConnected.Load() {
		return ""
	}

	data, err := doLocalRequest("GET", "/localapi/v0/status?peers=false", nil)
	if err != nil {
		return ""
	}

	type status struct {
		AuthURL string `json:"AuthURL"`
	}
	var s status
	if err := json.Unmarshal(data, &s); err != nil {
		return ""
	}
	if s.AuthURL != "" {
		busStateMu.Lock()
		busState.AuthURL = s.AuthURL
		busStateMu.Unlock()
		publishBusChanges()
	}
	return s.AuthURL
}

// GetServeConfig returns the current Serve/Funnel configuration.
func GetServeConfig() string {
	config, err := GetServeConfigJSON()
	if err != nil {
		return fmt.Sprintf(`{"Error": %q}`, err.Error())
	}
	return config
}

// readServeConfig takes the revision and the config from the same response.
func readServeConfig(client *http.Client) ([]byte, string, error) {
	resp, err := client.Get("http://local-tailscaled.sock/localapi/v0/serve-config")
	if err != nil {
		return nil, "", err
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, "", err
	}
	if !localStatusOK(resp.StatusCode) {
		return nil, "", fmt.Errorf("read serve config: HTTP %d", resp.StatusCode)
	}
	return data, resp.Header.Get("ETag"), nil
}

// spliceEtag embeds the ETag into the serve config's JSON so Kotlin can
// extract it for subsequent writes. An emptied serve config marshals to
// exactly "{}", and the old string splice turned that into `{"etag":"…", }`
// — a trailing comma that broke the Serve screen's parse after clearing
// rules. A body that is not an object is returned as it came.
func spliceEtag(body, etag string) string {
	s := strings.TrimSpace(body)
	if s == "" || s == "null" || s == "{}" {
		return fmt.Sprintf(`{"etag":%q}`, etag)
	}
	if strings.HasPrefix(s, "{") {
		return fmt.Sprintf(`{"etag":%q,%s`, etag, s[1:])
	}
	return s
}

// SetServeConfig updates the Serve/Funnel configuration.
func SetServeConfig(configJson string) string {
	if !IsRunning() {
		return "Error: " + errNotRunning.Error()
	}

	state := GetBackendState()
	if state != "Running" {
		return "Error: Backend is not in Running state (current: " + state + "). Wait a few seconds."
	}

	// Extract the ETag from the incoming JSON (embedded by GetServeConfig).
	var tmp map[string]interface{}
	if err := json.Unmarshal([]byte(configJson), &tmp); err != nil {
		return "Error: invalid JSON: " + err.Error()
	}
	etag, _ := tmp["etag"].(string)
	delete(tmp, "etag")

	// DON'T delete Services! It's a valid part of the daemon's ServeConfig in this version.
	cleanJson, _ := json.Marshal(tmp)

	stateMu.Lock()
	socket := PC.Socket()
	stateMu.Unlock()

	client := newLocalClient(socket)

	// Keep a caller's revision even if the latest GET shows a newer one.
	// For an unversioned write, guard the snapshot used for AdvertiseServices.
	before, currentTag, err := readServeConfig(client)
	if err != nil {
		return "Error (Read): " + err.Error()
	}
	if etag == "" {
		etag = currentTag
	}
	if etag == "" {
		return "Error: missing Serve configuration revision"
	}
	servicesBefore := serveServiceNames(before)
	servicesAfter := serveServiceNames(cleanJson)

	// STEP 1: Full reset of ServeConfig.
	slog.Info("LocalAPI: ServeConfig [Step 1/2] Resetting config", "if_match", etag)
	resetReq, _ := http.NewRequest("POST", "http://local-tailscaled.sock/localapi/v0/serve-config", strings.NewReader("{}"))
	resetReq.Header.Set("If-Match", etag)
	resetResp, err := client.Do(resetReq)
	if err != nil {
		return "Error (Reset): " + err.Error()
	}
	data, _ := io.ReadAll(resetResp.Body)
	resetResp.Body.Close()
	// Never proceed after a failed reset. In particular a stale If-Match
	// must not be retried as an unconditional write.
	if resetResp.StatusCode != http.StatusOK && resetResp.StatusCode != http.StatusNoContent {
		return fmt.Sprintf("HTTP %d: %s", resetResp.StatusCode, string(data))
	}
	nextEtag := resetResp.Header.Get("ETag")
	if string(cleanJson) == "{}" {
		if err := syncAdvertisedServices(servicesBefore, nil); err != nil {
			slog.Error("LocalAPI: AdvertiseServices sync failed", "err", err)
			return "Error (AdvertiseServices): " + err.Error()
		}
		return "OK"
	}

	if nextEtag == "" {
		// The core returns the revision on GET only. Do not adopt another
		// writer's revision if it has already installed new rules.
		data, tag, err := readServeConfig(client)
		if err != nil {
			return "Error (Read after reset): " + err.Error()
		}
		var empty map[string]json.RawMessage
		if json.Unmarshal(data, &empty) != nil || len(empty) != 0 || tag == "" {
			return "Error: cannot confirm empty Serve configuration after reset"
		}
		nextEtag = tag
	}

	time.Sleep(200 * time.Millisecond)

	// STEP 2: Apply the new config.
	slog.Info("LocalAPI: ServeConfig [Step 2/2] Applying new config", "if_match", nextEtag, "payload", string(cleanJson))

	applyReq, _ := http.NewRequest("POST", "http://local-tailscaled.sock/localapi/v0/serve-config", strings.NewReader(string(cleanJson)))
	applyReq.Header.Set("If-Match", nextEtag)

	// A concurrent writer may already have installed rules after the reset.
	// Only withdraw the old services if the daemon still has our empty config.
	applyFailed := func() {
		if _, tag, err := readServeConfig(client); err != nil || tag != nextEtag {
			return
		}
		if err := syncAdvertisedServices(servicesBefore, nil); err != nil {
			slog.Error("LocalAPI: AdvertiseServices sync failed", "err", err)
		}
	}

	applyResp, err := client.Do(applyReq)
	if err != nil {
		applyFailed()
		return "Error (Apply): " + err.Error()
	}
	defer applyResp.Body.Close()

	applyData, _ := io.ReadAll(applyResp.Body)
	if applyResp.StatusCode != http.StatusOK && applyResp.StatusCode != http.StatusNoContent {
		applyFailed()
		slog.Error("LocalAPI: SetServeConfig [Apply] failed", "status", applyResp.StatusCode, "body", string(applyData))
		return fmt.Sprintf("HTTP %d: %s", applyResp.StatusCode, string(applyData))
	}

	finalEtag := applyResp.Header.Get("ETag")
	slog.Info("LocalAPI: Apply successful", "status", applyResp.StatusCode, "final_etag", finalEtag)

	// STEP 3: AdvertiseServices follows the config that is now in place, so a
	// failed write leaves the list alone.
	if err := syncAdvertisedServices(servicesBefore, servicesAfter); err != nil {
		slog.Error("LocalAPI: AdvertiseServices sync failed", "err", err)
		return "Error (AdvertiseServices): " + err.Error()
	}
	return "OK"
}

// GetCertificatePair returns the PEM-encoded certificate and private key pair for a domain.
func GetCertificatePair(domain string) string {
	if !IsRunning() {
		return "Error: " + errNotRunning.Error()
	}
	slog.Info("LocalAPI: [GET] /localapi/v0/cert/" + domain + "?type=pair")
	// ACME issuance routinely takes 30-90s; the daemon only answers once the
	// certificate exists, so this must not run under the 30s client deadline.
	data, err := doLocalXferRequest("GET", "/localapi/v0/cert/"+domain+"?type=pair", nil)
	if err != nil {
		return "Error: " + err.Error()
	}
	return string(data)
}
