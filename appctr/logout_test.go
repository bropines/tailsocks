package appctr

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// signedIn is a daemon that runs with an account.
func signedIn() fakeState {
	return fakeState{state: "Running", clientURL: defaultControlURL, haveNodeKey: true, wantRunning: true, profile: "ab12"}
}

// cutShort is a daemon that was signed out of, but could not tell the control
// server and kept the profile.
func cutShort() fakeState {
	s := signedIn()
	s.state, s.wantRunning, s.loggedOut = "Stopped", false, true
	return s
}

func TestLogout(t *testing.T) {
	for _, tt := range []struct {
		name                 string
		offline, undeletable bool
		profile, want, last  string
		keepsKey             bool
	}{
		{"the server answers", false, false, "ab12", "OK", "logout", false},
		{"it does not", true, false, "ab12", logoutUnconfirmed, "DELETE profile ab12", false},
		{"it does not, a profile that is not saved", true, false, "", logoutUnconfirmed, "PUT profile ", false},
		{"nor can the profile be deleted", true, true, "ab12", "Error: ", "DELETE profile ab12", true},
	} {
		t.Run(tt.name, func(t *testing.T) {
			s := signedIn()
			s.offline, s.undeletable, s.profile = tt.offline, tt.undeletable, tt.profile
			d := newFakeDaemon(s)
			serveFakeDaemon(t, d, &StartOptions{})

			answer := Logout()
			if !strings.HasPrefix(answer, tt.want) || logoutFailed(answer) != tt.keepsKey {
				t.Errorf("Logout: %q, want %q", answer, tt.want)
			}
			got := d.snapshot()
			if got.haveNodeKey != tt.keepsKey || got.calls[len(got.calls)-1] != tt.last {
				t.Errorf("key %v, calls %q", got.haveNodeKey, got.calls)
			}
		})
	}
}

// Without a daemon the saved session is removed, but nobody told the server.
func TestLogoutWithoutADaemon(t *testing.T) {
	dir := t.TempDir()
	stateMu.Lock()
	PC = newPathControl("", filepath.Join(dir, "d.sock"), dir)
	stateMu.Unlock()
	t.Cleanup(func() {
		stateMu.Lock()
		PC = pathControl{}
		stateMu.Unlock()
	})
	file := filepath.Join(dir, "tailscaled.state")
	if err := os.WriteFile(file, []byte("{}"), 0o600); err != nil {
		t.Fatal(err)
	}
	if answer := Logout(); !strings.HasPrefix(answer, logoutUnconfirmed) {
		t.Errorf("Logout: %q", answer)
	}
	if _, err := os.Stat(file); !os.IsNotExist(err) {
		t.Errorf("the saved session: %v", err)
	}

	stateMu.Lock()
	PC = pathControl{}
	stateMu.Unlock()
	if answer := Logout(); !logoutFailed(answer) {
		t.Errorf("Logout with nothing to remove: %q, want an error", answer)
	}
}

// Whatever makes the app ask the daemon to run, it does not log in again with
// the key of a logout that was cut short.
func TestNothingResumesALogoutThatWasCutShort(t *testing.T) {
	const key = "tskey-auth-test"
	for name, run := range map[string]func(*StartOptions){
		"registration":                func(o *StartOptions) { registerMachineWithAuthKey(context.Background(), o) },
		"back in the app, with a key": func(o *StartOptions) { o.AuthKey = key; ReUp() },
		"registration, with a key":    func(o *StartOptions) { o.AuthKey = key; registerMachineWithAuthKey(context.Background(), o) },
		"a new key":                   func(o *StartOptions) { Login(key) },
		"a change of the settings":    func(o *StartOptions) { syncSettings(context.Background(), o) },
		"registration, another server": func(o *StartOptions) {
			o.LoginServer = fakeHeadscale
			registerMachineWithAuthKey(context.Background(), o)
		},
		"registration after a new core": func(o *StartOptions) { registerMachineWithAuthKey(context.Background(), o) },
	} {
		for _, undeletable := range []bool{false, true} {
			t.Run(name, func(t *testing.T) {
				s := cutShort()
				s.undeletable = undeletable
				if name == "registration after a new core" {
					s.state = "NeedsLogin" // the cached map is not loaded
				}
				d := newFakeDaemon(s)
				opt := &StartOptions{}
				serveFakeDaemon(t, d, opt)

				run(opt)
				for end := time.Now().Add(5 * time.Second); indexOf(d.snapshot().calls, "DELETE") < 0 && time.Now().Before(end); {
					time.Sleep(5 * time.Millisecond)
				}
				time.Sleep(50 * time.Millisecond)

				got := d.snapshot()
				if got.resumed {
					t.Errorf("logged in again with the old key: %q", got.calls)
				}
				if indexOf(got.calls, "DELETE profile ab12") < 0 {
					t.Errorf("the logout was not finished: %q", got.calls)
				}
				if undeletable && (indexOf(got.calls, "login") >= 0 || indexOf(got.calls, "start") >= 0 || indexOf(got.calls, "prefs") >= 0) {
					t.Errorf("went on with the old session: %q", got.calls)
				}
			})
		}
	}
}

// A pause, a login that waits for the user and one that has just ended are not
// logouts.
func TestFinishLogoutLeavesTheRestAlone(t *testing.T) {
	for name, change := range map[string]func(*fakeState){
		"running":         func(s *fakeState) { s.state, s.loggedOut = "Running", false },
		"paused":          func(s *fakeState) { s.loggedOut = false },
		"key expired":     func(s *fakeState) { s.state, s.loggedOut = "NeedsLogin", false },
		"never signed in": func(s *fakeState) { s.state, s.haveNodeKey, s.profile = "NeedsLogin", false, "" },
		"a link is out":   func(s *fakeState) { s.state, s.authURL = "NeedsLogin", "https://login.example/a" },
		"starting":        func(s *fakeState) { s.state = "Starting" },
		// The login sets the key and clears LoggedOut at once, but stays in
		// NeedsLogin until the map comes.
		"a login ends between the requests": func(s *fakeState) {
			s.state, s.haveNodeKey = "NeedsLogin", false
			s.afterRead = func(d *fakeDaemon) { d.haveNodeKey, d.loggedOut = true, false }
		},
	} {
		t.Run(name, func(t *testing.T) {
			s := cutShort()
			change(&s)
			d := newFakeDaemon(s)
			serveFakeDaemon(t, d, &StartOptions{})
			for range 2 {
				if !finishLogout() {
					t.Error("the daemon may not be asked to run")
				}
			}
			if got := d.snapshot(); len(got.calls) != 0 {
				t.Errorf("calls %q", got.calls)
			}
		})
	}
}

// A paused session is still resumed, and not while a logout goes on.
func TestAPausedSessionIsResumedButNotDuringALogout(t *testing.T) {
	s := cutShort()
	s.loggedOut = false
	d := newFakeDaemon(s)
	opt := &StartOptions{AuthKey: "tskey-auth-test"}
	serveFakeDaemon(t, d, opt)

	logoutMu.Lock()
	ReUp()
	logoutMu.Unlock()
	if got := d.snapshot(); len(got.calls) != 0 {
		t.Errorf("during a logout: calls %q", got.calls)
	}
	ReUp()
	if got := d.snapshot(); !got.wantRunning || indexOf(got.calls, "DELETE") >= 0 {
		t.Errorf("not resumed: calls %q", got.calls)
	}
}

// A reset that cannot remove the old session does not go on with it, and is
// tried again.
func TestAResetThatFailsIsTriedAgain(t *testing.T) {
	s := signedIn()
	s.offline, s.undeletable = true, true
	d := newFakeDaemon(s)
	opt := &StartOptions{DoReset: true}
	serveFakeDaemon(t, d, opt)

	registerMachineWithAuthKey(context.Background(), opt)
	if got := d.snapshot(); got.resumed || indexOf(got.calls, "login") >= 0 || !opt.DoReset {
		t.Errorf("went on: calls %q, reset %v", got.calls, opt.DoReset)
	}
	d.mu.Lock()
	d.undeletable = false
	d.mu.Unlock()
	registerMachineWithAuthKey(context.Background(), opt)
	if got := d.snapshot(); got.resumed || got.haveNodeKey || opt.DoReset || indexOf(got.calls, "login on ") < 0 {
		t.Errorf("not tried again: calls %q, reset %v", got.calls, opt.DoReset)
	}
}

// With no daemon, the folder the app names is the one wiped: the last start's
// is another account's once the app switched accounts without starting, and
// there is none after the app's process was restarted.
func TestLogoutStateWithoutADaemon(t *testing.T) {
	last, open := t.TempDir(), t.TempDir()
	stateMu.Lock()
	PC = newPathControl("", filepath.Join(last, "d.sock"), last)
	stateMu.Unlock()
	t.Cleanup(func() {
		stateMu.Lock()
		PC = pathControl{}
		stateMu.Unlock()
	})
	for _, dir := range []string{last, open} {
		if err := os.WriteFile(filepath.Join(dir, "tailscaled.state"), []byte("{}"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if answer := LogoutState(open); !strings.HasPrefix(answer, logoutUnconfirmed) {
		t.Errorf("LogoutState: %q", answer)
	}
	if _, err := os.Stat(filepath.Join(open, "tailscaled.state")); !os.IsNotExist(err) {
		t.Errorf("the open account's session: %v", err)
	}
	if _, err := os.Stat(filepath.Join(last, "tailscaled.state")); err != nil {
		t.Errorf("the other account's session is gone: %v", err)
	}

	stateMu.Lock()
	PC = pathControl{}
	stateMu.Unlock()
	if err := os.WriteFile(filepath.Join(open, "tailscaled.state"), []byte("{}"), 0o600); err != nil {
		t.Fatal(err)
	}
	if answer := LogoutState(open); logoutFailed(answer) {
		t.Errorf("LogoutState after a restart of the app: %q", answer)
	}
	if _, err := os.Stat(filepath.Join(open, "tailscaled.state")); !os.IsNotExist(err) {
		t.Errorf("the session after a restart of the app: %v", err)
	}
}
