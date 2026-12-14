package appctr

// dns.go — Pure DNS resolution: MagicDNS cache lookup, the daemon's resolver,
// SOCKS5/DoH fallbacks, and the local UDP DNS proxy.
// IPN Bus state (caches, listener) lives in bus.go.

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"golang.org/x/net/dns/dnsmessage"
	"golang.org/x/net/ipv4"
	"golang.org/x/net/proxy"
)

// dnsProxyMaxInFlight is how many queries the proxy answers at once.
const dnsProxyMaxInFlight = 64

func startDNSProxy(ctx context.Context, listenAddr string, fallbacks []string, dohUrl string) error {
	// Kotlin hands over an IPv4 address: a loopback alias, or 0.0.0.0 with LAN
	// access on. Listening on "udp" turns 0.0.0.0 into a dual-stack [::]
	// socket whose local address is not IPv4, and the reply pinning below
	// would silently fall back to the kernel's choice — so bind IPv4 as such.
	network := "udp"
	if host, _, err := net.SplitHostPort(listenAddr); err == nil {
		if ip := net.ParseIP(host); ip != nil && ip.To4() != nil {
			network = "udp4"
		}
	}
	pc, err := net.ListenPacket(network, listenAddr)
	if err != nil {
		return fmt.Errorf("dns proxy listen failed: %w", err)
	}
	defer pc.Close()

	// A reply must leave from the address the query was sent to. With LAN
	// access on, the proxy is bound to the wildcard, and for a client on
	// loopback the kernel then picks 127.0.0.1 as the source whatever alias
	// the client used (the local route for 127.0.0.0/8 has src 127.0.0.1) —
	// so a resolver that asked 127.199.44.20 through a connected UDP socket
	// (AdGuard, anything built on net.Dial) never saw the answer. IP_PKTINFO
	// gives the destination on read and sets the source on write.
	var p4 *ipv4.PacketConn
	if ua, ok := pc.LocalAddr().(*net.UDPAddr); ok && (ua.IP == nil || ua.IP.To4() != nil) {
		p4 = ipv4.NewPacketConn(pc)
		if err := p4.SetControlMessage(ipv4.FlagDst, true); err != nil {
			slog.Warn("DNS proxy: cannot read query destinations, replies use the kernel's source address", "err", err)
			p4 = nil
		}
	}

	socks, user, pass, _ := GConfig.get()
	slog.Info("DNS proxy listening",
		"addr", listenAddr,
		"reply_from", map[bool]string{true: "the address each query arrives at", false: "kernel default"}[p4 != nil],
		"upstream_socks5", socks,
		"socks5_auth", user != "" && pass != "",
		"fallbacks", strings.Join(fallbacks, ","),
		"doh", dohUrl)

	EnsureIPNBusListener()

	go func() {
		<-ctx.Done()
		pc.Close()
	}()

	// A flood of queries — a resolver retrying against a dead upstream, a
	// LAN client gone wrong — must not grow one goroutine, with its sockets
	// and its 64 KiB of buffers, per datagram without limit. Beyond this many
	// in flight a query is dropped; the client retries, as it does after any
	// lost datagram.
	inFlight := make(chan struct{}, dnsProxyMaxInFlight)

	buf := make([]byte, 65535)
	for {
		var (
			n          int
			clientAddr net.Addr
			dst        net.IP
		)
		if p4 != nil {
			var cm *ipv4.ControlMessage
			n, cm, clientAddr, err = p4.ReadFrom(buf)
			if cm != nil {
				dst = cm.Dst
			}
		} else {
			n, clientAddr, err = pc.ReadFrom(buf)
		}
		if err != nil {
			if ctx.Err() != nil {
				return nil
			}
			return err
		}
		select {
		case inFlight <- struct{}{}:
		default:
			continue
		}
		query := make([]byte, n)
		copy(query, buf[:n])
		go func(q []byte, cAddr net.Addr, dst net.IP) {
			defer func() { <-inFlight }()
			started := time.Now()
			parsed := parseDNSQuery(q)
			resp, cached := dnsCacheLookupParsed(parsed)
			if !cached {
				resp = processDNSQuery(q, fallbacks, dohUrl)
				if resp != nil {
					dnsCacheStoreParsed(parsed, resp)
				}
			}
			// The line is off unless the detailed log is on, and slog
			// evaluates its arguments before it asks: the name, the two
			// addresses and the elapsed time were worked out per query for
			// nothing.
			if slog.Default().Enabled(ctx, slog.LevelDebug) {
				var name, qtype string
				if parsed.ok {
					name, qtype = dnsQuestionName(parsed.q)
				} else {
					name, qtype = dnsQuestion(q)
				}
				to := "kernel default"
				if dst != nil {
					to = dst.String()
				}
				slog.Debug("DNS query", "name", name, "type", qtype, "from", cAddr.String(), "to", to,
					"answered", resp != nil, "cached", cached, "ms", time.Since(started).Milliseconds())
			}
			if resp == nil {
				return
			}
			if p4 != nil && dst != nil {
				_, _ = p4.WriteTo(resp, &ipv4.ControlMessage{Src: dst}, cAddr)
			} else {
				_, _ = pc.WriteTo(resp, cAddr)
			}
		}(query, clientAddr, dst)
	}
}

// dnsQuestion names the first question of a raw DNS message for the log.
func dnsQuestion(msg []byte) (name, qtype string) {
	var p dnsmessage.Parser
	if _, err := p.Start(msg); err != nil {
		return "?", "?"
	}
	q, err := p.Question()
	if err != nil {
		return "?", "?"
	}
	return dnsQuestionName(q)
}

// dnsQuestionName is q's name and type as the log writes them.
func dnsQuestionName(q dnsmessage.Question) (name, qtype string) {
	return strings.TrimSuffix(q.Name.String(), "."), strings.TrimPrefix(q.Type.String(), "Type")
}

// socksDialContext returns a context-aware dial through the SOCKS5 proxy at
// socks. x/net's SOCKS5 dialer implements proxy.ContextDialer, which lets an
// http.Client deadline or a cancelled request abort the SOCKS handshake too;
// the plain Dial is only the fallback for a dialer that does not.
func socksDialContext(socks, user, pass string) (func(ctx context.Context, network, addr string) (net.Conn, error), error) {
	var auth *proxy.Auth
	if user != "" && pass != "" { // both or neither; see tailscaledCmd
		auth = &proxy.Auth{User: user, Password: pass}
	}
	dialer, err := proxy.SOCKS5("tcp", socks, auth, proxy.Direct)
	if err != nil {
		return nil, err
	}
	if cd, ok := dialer.(proxy.ContextDialer); ok {
		return cd.DialContext, nil
	}
	return func(_ context.Context, network, addr string) (net.Conn, error) {
		return dialer.Dial(network, addr)
	}, nil
}

func forwardDNSviaSOCKS5(query []byte, socksAddr, user, pass, dnsServer string) ([]byte, error) {
	dial, err := socksDialContext(socksAddr, user, pass)
	if err != nil {
		return nil, err
	}
	// The deadline below starts only once the connection exists; without one
	// of its own, a dial to a resolver that never answers held the query for
	// the system's connect timeout, minutes long.
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	conn, err := dial(ctx, "tcp", dnsServer)
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(5 * time.Second))

	length := uint16(len(query))
	buf := make([]byte, 2+len(query))
	buf[0] = byte(length >> 8)
	buf[1] = byte(length)
	copy(buf[2:], query)
	if _, err := conn.Write(buf); err != nil {
		return nil, err
	}

	lenBuf := make([]byte, 2)
	if _, err := io.ReadFull(conn, lenBuf); err != nil {
		return nil, err
	}
	respLen := int(lenBuf[0])<<8 | int(lenBuf[1])
	respBuf := make([]byte, respLen)
	if _, err := io.ReadFull(conn, respBuf); err != nil {
		return nil, err
	}
	return respBuf, nil
}

// When the daemon's resolver cannot reach its upstream — an exit node whose
// DoH is out of reach from this network — every query waits out its timeout,
// about five seconds, before the fallback answers: each new name a page needs
// costs five seconds. After one public name took resolverSlow and still got no
// answer, public names go straight to the fallback for resolverPause; then
// the resolver is tried again. Tailnet names always ask it: they must never
// go to a public server.
const (
	resolverSlow  = 2 * time.Second
	resolverPause = 30 * time.Second
)

var resolverPausedUntil atomic.Int64 // Unix milliseconds

// magicDNSQueryName completes the two short spellings of a tailnet name, for
// convenience in lookup tools: a bare host, and "host.ts.net" with the tailnet
// part left out. Only that exact shape is rewritten. Any longer name under
// ts.net is somebody's full name — another tailnet's Funnel host, a node
// shared in from one — and used to be rewritten into this tailnet's suffix
// too, so it never resolved.
func magicDNSQueryName(domain, suffix string) string {
	if suffix == "" {
		return domain
	}
	if !strings.Contains(domain, ".") {
		// "personal-pinus-poco" -> "personal-pinus-poco.tail8a412.ts.net"
		return domain + "." + suffix
	}
	if host, ok := strings.CutSuffix(domain, ".ts.net"); ok && host != "" && !strings.Contains(host, ".") &&
		strings.HasSuffix(suffix, ".ts.net") && domain != suffix {
		// "personal-pinus-poco.ts.net" -> "personal-pinus-poco.tail8a412.ts.net"
		return host + "." + suffix
	}
	return domain
}

// dnsQueryTypeName is t as the daemon's dns-query endpoint names it
// (dnsMessageTypeForString in ipn/localapi), for the record types a client
// asks a resolver for; false for a type the endpoint does not take.
func dnsQueryTypeName(t dnsmessage.Type) (string, bool) {
	switch t {
	case dnsmessage.TypeA:
		return "A", true
	case dnsmessage.TypeAAAA:
		return "AAAA", true
	case dnsmessage.TypeCNAME:
		return "CNAME", true
	case dnsmessage.TypeMX:
		return "MX", true
	case dnsmessage.TypeNS:
		return "NS", true
	case dnsmessage.TypePTR:
		return "PTR", true
	case dnsmessage.TypeSOA:
		return "SOA", true
	case dnsmessage.TypeSRV:
		return "SRV", true
	case dnsmessage.TypeTXT:
		return "TXT", true
	}
	return "", false
}

// dnsAnswersQuestion reports whether resp carries q's record type in its
// question section — that it is an answer to what was asked.
func dnsAnswersQuestion(resp dnsmessage.Message, q dnsmessage.Question) bool {
	return len(resp.Questions) > 0 && resp.Questions[0].Type == q.Type
}

// dnsRescueOff is the user's "do not go around the tailnet's DNS" (Settings →
// DNS, StartOptions.DnsRescueOff). The daemon's own resolver obeys it through
// TS_DNS_RESCUE; this proxy has a fallback of its own, to the public servers,
// for every public name the daemon gave no records for — which sends a name a
// filtering resolver blocked (NXDOMAIN, REFUSED, an empty answer) straight to
// a resolver that will answer it. With the switch off the daemon's verdict is
// the answer, whatever it is, and silence is SERVFAIL.
var dnsRescueOff atomic.Bool

// tailnetReverseZone matches the reverse zones of 100.64.0.0/10 and
// fd7a:115c:a1e0::/48, including queries for the zone itself.
func tailnetReverseZone(domain string) bool {
	const v6 = "0.e.1.a.c.5.1.1.a.7.d.f.ip6.arpa"
	if domain == v6 || strings.HasSuffix(domain, "."+v6) {
		return true
	}
	prefix, ok := strings.CutSuffix(domain, ".100.in-addr.arpa")
	if !ok {
		return false
	}
	octet, err := strconv.Atoi(prefix[strings.LastIndexByte(prefix, '.')+1:])
	return err == nil && octet >= 64 && octet <= 127
}

func processDNSQuery(query []byte, fallbacks []string, dohUrl string) []byte {
	var msg dnsmessage.Message
	if err := msg.Unpack(query); err != nil || len(msg.Questions) == 0 {
		return tryFallbackDNS(query, fallbacks, dohUrl)
	}

	q := msg.Questions[0]
	domain := strings.ToLower(strings.Trim(q.Name.String(), "."))

	suffix := getMagicDNSSuffix()
	domain = magicDNSQueryName(domain, suffix)

	strict := dnsRescueOff.Load()
	reverse := tailnetReverseZone(domain)
	if strings.HasSuffix(domain, ".arpa") && !reverse && !strict {
		return tryFallbackDNS(query, fallbacks, dohUrl)
	}

	// A tailnet name must match the suffix on a label boundary, otherwise
	// "evil-tail8a412.ts.net" would be treated as MagicDNS.
	isMagicDNS := suffix != "" && (domain == suffix || strings.HasSuffix(domain, "."+suffix))
	isShortName := !strings.Contains(domain, ".")

	// 1. Look up in the nodes cache (MagicDNS). A cache hit is authoritative:
	// return its response even when the record type does not match (NODATA)
	// rather than nil, so an AAAA lookup for an IPv4-only peer does not fall
	// through to a public resolver and leak the internal name.
	if isMagicDNS || isShortName {
		if ips, ok := nodesCache.Load(domain); ok {
			return packDNSResponse(msg, q, ips.([]string), query)
		}
	}

	// 2. The daemon's resolver, over LocalAPI: MagicDNS, split DNS, search
	// domains and custom records. Split DNS is its job alone — it reaches a
	// resolver inside the tailnet by itself in every mode. The proxy used to
	// forward such a query through the SOCKS5 port first, from a route table
	// that only opening the DNS screen filled, and answered with the
	// resolver's own address as the name's A record when that failed.
	// A public name skips it while the resolver is known not to answer; see
	// resolverPausedUntil.
	private := isMagicDNS || reverse
	if !strict && !private && time.Now().UnixMilli() < resolverPausedUntil.Load() && !mustAskDaemon() {
		return tryFallbackDNS(query, fallbacks, dohUrl)
	}
	// The endpoint takes a few record types by name and answers anything else
	// with an error. Every other question (HTTPS, SVCB, …) used to be sent as
	// an A query, and the A answer went back under the client's ID. A public
	// name goes to the fallback servers instead, which take any type; a tailnet
	// name has no such record, and is never sent to a public server.
	typeStr, known := dnsQueryTypeName(q.Type)
	if !known {
		if private || strict {
			return packNoData(msg)
		}
		return tryFallbackDNS(query, fallbacks, dohUrl)
	}
	path := fmt.Sprintf("/localapi/v0/dns-query?name=%s&type=%s", url.QueryEscape(domain), typeStr)
	asked := time.Now()
	data, err := doLocalRequest("GET", path, nil)
	if err == nil {
		var dnsResp struct{ Bytes []byte }
		if json.Unmarshal(data, &dnsResp) == nil && len(dnsResp.Bytes) >= 4 {
			rcode := dnsResp.Bytes[3] & 0x0F
			var parsedMsg dnsmessage.Message
			// An answer to another question than the one asked is no answer.
			wellFormed := parsedMsg.Unpack(dnsResp.Bytes) == nil && dnsAnswersQuestion(parsedMsg, q)
			if rcode == 0 && wellFormed && len(parsedMsg.Answers) > 0 {
				dnsResp.Bytes[0] = query[0]
				dnsResp.Bytes[1] = query[1]
				return dnsResp.Bytes
			}
			// For a tailnet name, trust the daemon's verdict — including NODATA
			// and NXDOMAIN. Falling through would resend the internal name to a
			// public resolver, leaking it and overriding the correct answer.
			if (private || strict) && wellFormed {
				dnsResp.Bytes[0] = query[0]
				dnsResp.Bytes[1] = query[1]
				return dnsResp.Bytes
			}
		}
	}

	// A tailnet name that reached here has no answer; do not leak it publicly.
	if private {
		return packNoData(msg)
	}
	if strict {
		return packServFail(msg)
	}

	if time.Since(asked) >= resolverSlow {
		resolverPausedUntil.Store(time.Now().Add(resolverPause).UnixMilli())
		slog.Info("DNS proxy: the daemon's resolver is not answering; public names go to the fallback servers for a while", "domain", domain, "waited", time.Since(asked).Round(time.Millisecond))
	}

	// 3. Fallback (public names only)
	return tryFallbackDNS(query, fallbacks, dohUrl)
}

func packDNSResponse(msg dnsmessage.Message, q dnsmessage.Question, ips []string, query []byte) []byte {
	msg.Response = true
	msg.Authoritative = true
	msg.RecursionAvailable = true
	for _, ipStr := range ips {
		ip := net.ParseIP(ipStr)
		if ip == nil {
			continue
		}
		if ip4 := ip.To4(); ip4 != nil && q.Type == dnsmessage.TypeA {
			var a [4]byte
			copy(a[:], ip4)
			msg.Answers = append(msg.Answers, dnsmessage.Resource{
				Header: dnsmessage.ResourceHeader{Name: q.Name, Type: dnsmessage.TypeA, Class: dnsmessage.ClassINET, TTL: 60},
				Body:   &dnsmessage.AResource{A: a},
			})
		} else if q.Type == dnsmessage.TypeAAAA && ip.To4() == nil {
			// Only real IPv6. net.ParseIP("100.64.0.1").To16() is non-nil, so
			// without the To4()==nil guard an IPv4 peer answered AAAA as a bogus
			// ::ffff: mapped address.
			if ip6 := ip.To16(); ip6 != nil {
				var aaaa [16]byte
				copy(aaaa[:], ip6)
				msg.Answers = append(msg.Answers, dnsmessage.Resource{
					Header: dnsmessage.ResourceHeader{Name: q.Name, Type: dnsmessage.TypeAAAA, Class: dnsmessage.ClassINET, TTL: 60},
					Body:   &dnsmessage.AAAAResource{AAAA: aaaa},
				})
			}
		}
	}
	// Always return a well-formed response. Zero answers become NODATA rather
	// than nil, so the caller does not fall through to a public resolver.
	if packed, err := msg.Pack(); err == nil {
		return packed
	}
	return nil
}

// packNoData returns an authoritative NOERROR response with no answers.
func packNoData(msg dnsmessage.Message) []byte {
	msg.Response = true
	msg.Authoritative = true
	msg.RecursionAvailable = true
	msg.Answers = nil
	msg.Authorities = nil
	msg.Additionals = nil
	if packed, err := msg.Pack(); err == nil {
		return packed
	}
	return nil
}

// packServFail answers msg's question with SERVFAIL: there was nobody to ask.
func packServFail(msg dnsmessage.Message) []byte {
	msg.Response = true
	msg.RecursionAvailable = true
	msg.RCode = dnsmessage.RCodeServerFailure
	msg.Answers = nil
	msg.Authorities = nil
	msg.Additionals = nil
	if packed, err := msg.Pack(); err == nil {
		return packed
	}
	return nil
}

func tryFallbackDNS(query []byte, fallbacks []string, dohUrl string) []byte {
	if exitGuardEnforcing() {
		return guardedFallbackDNS(query, fallbacks, dohUrl)
	}
	socks, user, pass, _ := GConfig.get()

	// First try to route fallbacks via SOCKS5 TCP
	if socks != "" {
		for _, server := range fallbacks {
			resp, err := forwardDNSviaSOCKS5(query, socks, user, pass, server)
			if err == nil {
				return resp
			}
		}
	}

	// Fallback to direct UDP if SOCKS5 fails or is not configured
	for _, server := range fallbacks {
		resp, err := forwardDNSviaUDP(query, server)
		if err == nil {
			return resp
		}
	}

	// Fallback to DoH (which will go via SOCKS5 if socks is set)
	if dohUrl != "none" && dohUrl != "" {
		resp, err := forwardDNSviaDoH(query, dohUrl, socks, user, pass)
		if err == nil {
			return resp
		}
	}
	return nil
}

func forwardDNSviaUDP(query []byte, server string) ([]byte, error) {
	conn, err := net.DialTimeout("udp", server, 3*time.Second)
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(3 * time.Second))
	if _, err := conn.Write(query); err != nil {
		return nil, err
	}
	// The largest datagram a reply can be, from a pool: a fresh 64 KiB per
	// attempt for answers of a few hundred bytes. The answer is copied out.
	bp := dnsUDPBufs.Get().(*[]byte)
	defer dnsUDPBufs.Put(bp)
	buf := *bp
	n, err := conn.Read(buf)
	if err != nil {
		return nil, err
	}
	// Verify the reply's transaction ID matches the query's first two bytes.
	// A spoofed or stale UDP datagram with the wrong ID must be treated as a
	// failure so it is not returned as the answer.
	if n < 2 || len(query) < 2 || buf[0] != query[0] || buf[1] != query[1] {
		return nil, fmt.Errorf("dns udp: transaction ID mismatch")
	}
	return bytes.Clone(buf[:n]), nil
}

var dnsUDPBufs = sync.Pool{New: func() any {
	b := make([]byte, 65535)
	return &b
}}

// dohClient is the cached DoH http.Client, keyed by the SOCKS configuration it
// dials through. Building a transport per query parked every DoH connection in
// a throwaway idle pool with no IdleConnTimeout — one fd, one TLS session and a
// readLoop goroutine leaked per fallback query, precisely when connectivity
// was already bad enough to reach the DoH step. One transport serves every DoH
// URL: the pool inside it is keyed by host.
var (
	dohClientMu  sync.Mutex
	dohClientKey string
	dohClient    *http.Client
)

func dohHTTPClient(socks, user, pass string) (*http.Client, error) {
	key := socks + "\x00" + user + "\x00" + pass
	dohClientMu.Lock()
	defer dohClientMu.Unlock()
	if dohClient != nil && dohClientKey == key {
		return dohClient, nil
	}
	if dohClient != nil {
		// The SOCKS settings changed; the old pool points at the old proxy.
		dohClient.CloseIdleConnections()
	}

	tr := &http.Transport{
		Proxy:               http.ProxyFromEnvironment,
		DialContext:         (&net.Dialer{Timeout: 5 * time.Second}).DialContext,
		ForceAttemptHTTP2:   true, // a custom DialContext otherwise disables h2 for direct DoH
		MaxIdleConns:        4,
		MaxIdleConnsPerHost: 4,
		IdleConnTimeout:     60 * time.Second,
		TLSHandshakeTimeout: 5 * time.Second,
	}
	if socks != "" {
		// A configured SOCKS transport is mandatory, including when a
		// future dialer implementation validates its address at construction.
		dial, err := socksDialContext(socks, user, pass)
		if err != nil {
			return nil, err
		}
		tr.Proxy = nil
		tr.DialContext = dial
	}
	dohClient = &http.Client{Timeout: 5 * time.Second, Transport: tr}
	dohClientKey = key
	return dohClient, nil
}

// closeDoHClient drops the cached DoH pool. Its connections tunnel through the
// daemon's SOCKS port, so they must not outlive the daemon.
func closeDoHClient() {
	dohClientMu.Lock()
	defer dohClientMu.Unlock()
	if dohClient != nil {
		dohClient.CloseIdleConnections()
		dohClient = nil
		dohClientKey = ""
	}
}

func forwardDNSviaDoH(query []byte, dohUrl, socks, user, pass string) ([]byte, error) {
	encoded := base64.RawURLEncoding.EncodeToString(query)
	client, err := dohHTTPClient(socks, user, pass)
	if err != nil {
		return nil, err
	}

	url := dohUrl
	if strings.Contains(url, "?") {
		url += "&dns=" + encoded
	} else {
		url += "?dns=" + encoded
	}
	req, err := http.NewRequest("GET", url, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/dns-message")
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("doh status: %d", resp.StatusCode)
	}
	// A DNS message is at most 64 KiB; a server that sends more is not
	// answering the query, and must not be read into memory to the end.
	return io.ReadAll(io.LimitReader(resp.Body, 64<<10))
}
