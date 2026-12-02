package appctr

import (
	"slices"
	"testing"
)

// The HTTP proxy asks for no password unless the app's switch is on: the
// daemon asks whenever TS_HTTP_PROXY_AUTH is not 0 (patch 41).
func TestHttpProxyAuthEnv(t *testing.T) {
	if env := httpProxyAuthEnv(false); !slices.Equal(env, []string{"TS_HTTP_PROXY_AUTH=0"}) {
		t.Errorf("off: env = %q", env)
	}
	if env := httpProxyAuthEnv(true); len(env) != 0 {
		t.Errorf("on: env = %q, want nothing", env)
	}
}
