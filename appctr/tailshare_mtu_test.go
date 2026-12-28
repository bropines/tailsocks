package appctr

import "testing"

func TestSharePathHint(t *testing.T) {
	const state = `[{"name":"eth0","up":true,"mtu":1280,"addresses":["2001:db8::1"]},{"name":"wlan0","up":true,"mtu":1500,"addresses":["192.168.1.1"]}]`
	for _, tc := range []struct {
		route string
		on    bool
		want  string
	}{
		{"eth0", true, "28116 1280"}, {"wlan0", true, ""}, {"eth0", false, ""}, {"", true, ""}, {"absent", true, ""},
	} {
		if got := sharePathHint(state, tc.route, tc.on); got != tc.want {
			t.Errorf("%+v got %q", tc, got)
		}
	}
}
