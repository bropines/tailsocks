package appctr

import (
	"encoding/json"
	"fmt"
	"log/slog"
	"net/url"
	"os"
	"strings"
	"sync"
)

// Signing out. The daemon's logout asks the control server first and deletes
// the profile only after its answer. Without one the profile stays with its
// node key and its network map, and with the LoggedOut pref. The daemon is then
// Stopped, like one that is only paused, and whatever asked it to run, such as
// coming back to the app, logged it in again with the old key. Removing the
// state file does not help: the running daemon has it in memory, and its next
// write brought the key back. So the profile is deleted here as well.

// logoutMu is held by whatever signs out.
var logoutMu sync.Mutex

// logoutUnconfirmed starts Logout's answer when this device is signed out, but
// the control server has not confirmed it and may still list the device.
const logoutUnconfirmed = "Unconfirmed: "

// Logout signs out, also when the control server does not answer. It returns
// "OK", logoutUnconfirmed with the reason, or "Error: " with the reason when
// the session could not be removed.
func Logout() string { return LogoutState("") }

// LogoutState is Logout for the account whose state folder is stateDir, the
// one wiped while no daemon runs. The last start's folder is another account's
// once the app switched accounts without starting, and there is none after its
// process was restarted. "" is that folder, as Logout has it.
func LogoutState(stateDir string) string {
	logoutMu.Lock()
	defer logoutMu.Unlock()

	var unconfirmed, failed error
	pc := getPC()
	dir := pc.State()
	running := IsRunning()
	if !running && stateDir != "" {
		dir = stateDir
	}
	if running {
		// Asked first: only the profile that was signed out of may be deleted.
		id, idErr := currentProfileID()
		if unconfirmed = LogoutDaemon(); unconfirmed != nil {
			slog.Warn("The control server did not confirm the logout, deleting the profile", "err", unconfirmed)
			if failed = idErr; failed == nil {
				failed = deleteProfile(id)
			}
		}
	} else if unconfirmed = ErrDaemonNotRunning; dir == "" {
		failed = ErrDaemonNotRunning
	}

	if dir != "" {
		slog.Info("Wiping state directory after logout", "dir", dir)
		_ = os.Remove(dir + "/tailscaled.state")
		_ = os.RemoveAll(dir + "/profiles")
	}

	switch {
	case failed != nil:
		slog.Error("Could not sign out", "err", failed)
		return "Error: " + failed.Error()
	case unconfirmed != nil:
		return logoutUnconfirmed + unconfirmed.Error()
	}
	return "OK"
}

// logoutFailed reports whether Logout's answer says that the session is still
// there.
func logoutFailed(answer string) bool { return strings.HasPrefix(answer, "Error: ") }

// currentProfileID is the daemon's current profile; "" for one that is not
// saved.
func currentProfileID() (string, error) {
	data, err := doLocalRequest("GET", "/localapi/v0/profiles/current", nil)
	if err != nil {
		return "", fmt.Errorf("current profile: %w", err)
	}
	var p struct{ ID string }
	if err := json.Unmarshal(data, &p); err != nil {
		return "", fmt.Errorf("current profile: %w", err)
	}
	return p.ID, nil
}

// deleteProfile has the daemon delete a profile: its key, from the memory too,
// and its saved network map. Deleting the current one leaves a new, empty one.
// One that is not there any more is not an error. One that is not saved cannot
// be deleted by its ID; a new one replaces it.
func deleteProfile(id string) error {
	if id == "" {
		if _, err := doLocalRequest("PUT", "/localapi/v0/profiles/", nil); err != nil {
			return fmt.Errorf("new profile: %w", err)
		}
		return nil
	}
	if _, err := doLocalRequest("DELETE", "/localapi/v0/profiles/"+url.PathEscape(id), nil); err != nil {
		return fmt.Errorf("delete profile: %w", err)
	}
	return nil
}

// finishLogout finishes a logout that was cut short, for example when the app
// was closed while the daemon waited for the control server: the profile is
// signed out of, but its node key is still there, and asking the daemon to run
// would log in with it. A new profile that waits for its first login has no
// key. It reports whether the daemon may be asked to run; not while a logout
// goes on or when one could not be finished.
func finishLogout() bool {
	if !logoutMu.TryLock() {
		slog.Info("A logout is in progress, not asking the daemon to run")
		return false
	}
	defer logoutMu.Unlock()

	// Before the check, so that a profile signed in to since is not deleted.
	id, err := currentProfileID()
	unfinished := false
	if err == nil {
		unfinished, err = logoutUnfinished()
	}
	if err != nil {
		// As before: whoever asks gets the same error from the daemon.
		slog.Debug("Could not check for an unfinished logout", "err", err)
		return true
	}
	if !unfinished {
		return true
	}
	slog.Warn("Finishing a logout the control server did not confirm: deleting the profile")
	if err := deleteProfile(id); err != nil {
		slog.Error("Could not finish the logout, not asking the daemon to run", "err", err)
		return false
	}
	return true
}

// logoutUnfinished reports whether the daemon's profile is signed out of but
// still has its node key. One with a login link out is being logged in to.
//
// The status is read first. A login sets the key and clears LoggedOut at once,
// but stays in NeedsLogin until the network map comes. So if the key of a login
// is seen here, LoggedOut is already false below. The other way round, a login
// that ended in between would look like an unfinished logout, and deleting its
// profile would throw it away.
func logoutUnfinished() (bool, error) {
	raw, err := GetStatusJSON(false)
	if err != nil {
		return false, err
	}
	var st struct {
		BackendState string
		AuthURL      string
		HaveNodeKey  bool
	}
	if err := json.Unmarshal([]byte(raw), &st); err != nil {
		return false, err
	}
	if !st.HaveNodeKey || st.AuthURL != "" || st.BackendState != "Stopped" && st.BackendState != "NeedsLogin" {
		return false, nil
	}
	if raw, err = GetPrefsJSON(); err != nil {
		return false, err
	}
	var prefs struct{ LoggedOut bool }
	err = json.Unmarshal([]byte(raw), &prefs)
	return prefs.LoggedOut, err
}
