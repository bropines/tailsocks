package appctr

import (
	"slices"
	"testing"
)

func TestSearchDomainsFromDNSConfig(t *testing.T) {
	for _, tc := range []struct {
		name string
		json string
		want []string
	}{
		{"none", `{"Resolvers":[{"Addr":"1.1.1.1"}]}`, []string{}},
		{
			"MagicDNS suffix then the admin's",
			`{"Domains":["tail-scale.ts.net","corp.example.com."],"Proxied":true}`,
			[]string{"tail-scale.ts.net", "corp.example.com"},
		},
		{
			"case and repeats",
			`{"Domains":["Tail-Scale.TS.net.","tail-scale.ts.net"]}`,
			[]string{"tail-scale.ts.net"},
		},
		{
			"names Android would refuse are left out",
			`{"Domains":["", ".", "bad domain.com", "under_score.lan", "a..b", "ok.lan"]}`,
			[]string{"ok.lan"},
		},
	} {
		t.Run(tc.name, func(t *testing.T) {
			got, err := searchDomainsFromDNSConfig([]byte(tc.json))
			if err != nil {
				t.Fatal(err)
			}
			if !slices.Equal(got, tc.want) {
				t.Fatalf("got %q, want %q", got, tc.want)
			}
		})
	}
	if _, err := searchDomainsFromDNSConfig([]byte("no netmap")); err == nil {
		t.Fatal("garbage parsed without an error")
	}
}
