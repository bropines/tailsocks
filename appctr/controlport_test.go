package appctr

import (
	"slices"
	"testing"
)

// Port 443 only is the default and sets upstream's knob; asking for port 80
// first is an explicit preference since Tailscale 1.106.5.
func TestControlPortEnv(t *testing.T) {
	if env := controlPortEnv(false); !slices.Equal(env, []string{"TS_FORCE_NOISE_443=true"}) {
		t.Errorf("port 443 only: env = %q", env)
	}
	if env := controlPortEnv(true); !slices.Equal(env, []string{"TS_PREFER_NOISE_HTTP=true"}) {
		t.Errorf("port 80 first: env = %q", env)
	}
}
