#!/bin/bash
set -e

# Change directory to the appctr directory
cd "$(dirname "$0")/.."

# Remove stray patch leftovers before diffing: a failed/fuzzy `patch` run drops
# *.orig and *.rej files under tailscale_src, and the directory diffs (03/07)
# would otherwise sweep them into the generated patches.
find tailscale_src \( -name "*.orig" -o -name "*.rej" \) -delete 2>/dev/null || true

# Find Tailscale version from TAILSCALE_VERSION file or tailscale_src
TS_VERSION=$(cat TAILSCALE_VERSION 2>/dev/null || cat tailscale_src/VERSION.txt 2>/dev/null || echo "v1.98.3")
TS_VERSION="${TS_VERSION#v}"
echo "-> Target Tailscale version: v$TS_VERSION"

# Ensure orig directory exists. The archive is checked against
# TAILSCALE_SHA256 as build.sh checks its own: these are the sources every
# patch is computed against, and `curl | tar` took whatever arrived.
if [ ! -d "orig" ]; then
    echo "-> Downloading clean sources to orig/..."
    TARBALL="tailscale-v${TS_VERSION}.tar.gz"
    curl -fsSL -o "$TARBALL" "https://github.com/tailscale/tailscale/archive/refs/tags/v${TS_VERSION}.tar.gz"
    ACTUAL_SHA=$(sha256sum "$TARBALL" | cut -d" " -f1)
    EXPECTED_SHA=$(awk -v v="v${TS_VERSION}" '!/^#/ && $2 == v { print $1 }' TAILSCALE_SHA256 2>/dev/null)
    if [ -z "$EXPECTED_SHA" ] || [ "$ACTUAL_SHA" != "$EXPECTED_SHA" ]; then
        rm -f "$TARBALL"
        echo "❌ The v${TS_VERSION} archive does not match appctr/TAILSCALE_SHA256 (expected '${EXPECTED_SHA:-none}', got $ACTUAL_SHA)." >&2
        echo "   build.sh records the hash of a new version; run it first." >&2
        exit 1
    fi
    tar -xzf "$TARBALL"
    rm -f "$TARBALL"
    mv tailscale-${TS_VERSION} orig
fi

# d A B: the unified diff of one file, A being orig/<path> or /dev/null (a
# file the patch creates). The headers carry the names alone: diff writes
# each file's mtime after them, so a regenerate after a fresh download
# rewrote every patch — and PATCH_STAMP with it — when no hunk had moved.
# Exit status 1 is "they differ"; 2 is trouble (a file that is not there, a
# target that moved upstream), which `|| true` used to swallow together with
# 1: in a multi-file patch the lost file simply vanished from it, and the
# patch was not empty, so the empty-patch guard below could not see it.
d() {
    local rc=0
    diff -u --label "$1" --label "$2" "$1" "$2" || rc=$?
    if [ "$rc" -gt 1 ]; then
        echo "❌ diff failed (status $rc): $1 $2" >&2
        exit 1
    fi
}

# dr A B: the same for two directories, files created on either side
# included. --label cannot name every file of a recursive diff, so the
# timestamp is cut from the two header lines that follow each "diff" line.
dr() {
    local rc=0 out
    out=$(mktemp)
    diff -N -r -u -x "*.orig" -x "*.rej" "$1" "$2" > "$out" || rc=$?
    if [ "$rc" -gt 1 ]; then
        rm -f "$out"
        echo "❌ diff failed (status $rc): $1 $2" >&2
        exit 1
    fi
    awk '/^diff /{ h = 2; print; next } h > 0 && /^(---|\+\+\+) /{ sub(/\t.*/, ""); h--; print; next } { h = 0; print }' "$out"
    rm -f "$out"
}

# Clean old patch files
echo "-> Cleaning old patches..."
rm -f patches/*.patch

# Re-create atomic patches by running diff on modified components
echo "-> Generating atomic patches..."

# 01-enable-socks-android.patch (net/netns/socks.go and netns.go)
{
    d orig/net/netns/socks.go tailscale_src/net/netns/socks.go
    d orig/net/netns/netns.go tailscale_src/net/netns/netns.go
} > patches/01-enable-socks-android.patch

# 02-socks5-auth.patch (cmd/tailscaled/proxy.go)
d orig/cmd/tailscaled/proxy.go tailscale_src/cmd/tailscaled/proxy.go > patches/02-socks5-auth.patch

# 03-taildrop-monolithic-fs.patch (feature/taildrop)
# Includes send.go: the receiver counts the bytes it writes again, so
# Notify.IncomingFiles reports progress (upstream 1.84+ copies past the counter).
# A PUT claims its name before it opens the file (a second one cut the file of
# the transfer already running) and cuts off what a longer partial file left.
# Rename tries the same name again if the earlier file was taken while the two
# were compared; the sender got a 500 for a file that had all arrived.
dr orig/feature/taildrop tailscale_src/feature/taildrop > patches/03-taildrop-monolithic-fs.patch

# 05-localapi-cert.patch (ipn/localapi)
{
    d orig/ipn/localapi/cert.go tailscale_src/ipn/localapi/cert.go
    d orig/ipn/localapi/disabled_stubs.go tailscale_src/ipn/localapi/disabled_stubs.go
} > patches/05-localapi-cert.patch

# 06-android-netmon.patch (creates cmd/tailscaled/fix_android_netmon.go)
d /dev/null tailscale_src/cmd/tailscaled/fix_android_netmon.go > patches/06-android-netmon.patch

# 07-taildrive-android.patch (drive, and its callers in cmd/tailscaled and a test)
# Taildrive dials remote peers through the userspace dialer: drive/ changes
# driveimpl.NewFileSystemForRemote's signature (and its Android build), the
# other three files are its callers. Until 6.1 the callers were a patch of
# their own (10-taildrive-userspace-dial), which could not be applied or
# dropped without this one.
{
    dr orig/drive tailscale_src/drive
    d orig/cmd/tailscaled/tailscaled_drive.go tailscale_src/cmd/tailscaled/tailscaled_drive.go
    d orig/cmd/tailscaled/tailscaled_windows.go tailscale_src/cmd/tailscaled/tailscaled_windows.go
    d orig/ipn/ipnlocal/local_test.go tailscale_src/ipn/ipnlocal/local_test.go
} > patches/07-taildrive-android.patch

# 08-netstack-cgnat.patch (cmd/tailscaled/tailscaled.go)
# NOTE: in Tailscale v1.102.1 the UseNetstackForIP hook moved out of
# cmd/tailscaled/netstack.go into cmd/tailscaled/tailscaled.go. Diffing the old
# file produced an empty patch that `|| true` swallowed, silently dropping the
# TailscaleServiceIP netstack route (Taildrive/WebDAV). Keep this pointed at
# whichever file currently defines the hook.
d orig/cmd/tailscaled/tailscaled.go tailscale_src/cmd/tailscaled/tailscaled.go > patches/08-netstack-cgnat.patch

# 09-netstack-loopback.patch (net/tstun/wrap.go and wgengine/netstack/netstack.go,
# and creates wgengine/netstack/own_flow_test.go)
# Packets netstack owns stay in gVisor: with the fake TUN of userspace
# networking, and on Android's VPN for the daemon's own connections to the
# service IP (SOCKS5 to Taildrive and MagicDNS).
{
    d orig/net/tstun/wrap.go tailscale_src/net/tstun/wrap.go
    d orig/wgengine/netstack/netstack.go tailscale_src/wgengine/netstack/netstack.go
    d /dev/null tailscale_src/wgengine/netstack/own_flow_test.go
} > patches/09-netstack-loopback.patch

# 11-noop-dns-fallback.patch (net/dns/noop.go)
d orig/net/dns/noop.go tailscale_src/net/dns/noop.go > patches/11-noop-dns-fallback.patch

# 12-socket-permissions.patch (safesocket/unixsocket.go)
d orig/safesocket/unixsocket.go tailscale_src/safesocket/unixsocket.go > patches/12-socket-permissions.patch

# 13-android-osrouter.patch (wgengine/router/osrouter/router_linux.go, net/netmon/netmon_linux.go, and net/netmon/netmon_polling.go)
# router_linux.go: build tag flip plus the Root Mode gates (isAndroid): no
# netfilter runner, no 52xx ip rules (stale ones purged at Up), routes always
# into table 52. The app supplies the pref-200 rule that consults table 52.
{
    d orig/wgengine/router/osrouter/router_linux.go tailscale_src/wgengine/router/osrouter/router_linux.go
    d orig/net/netmon/netmon_linux.go tailscale_src/net/netmon/netmon_linux.go
    d orig/net/netmon/netmon_polling.go tailscale_src/net/netmon/netmon_polling.go
} > patches/13-android-osrouter.patch

# 16-android-somark.patch (net/netns/netns_android.go) — companion of 13.
# Root Mode: tailscaled marks its own sockets with SO_MARK 0x2000000
# (netns.TailsocksBypassMark, must equal RootUtils.kt BYPASS_MARK) so the app's
# 'fwmark 0x0/0x2020000 iif lo lookup 52' rule at pref 200 exempts the tunnel's
# own WireGuard/DERP/control traffic from the exit-node default route.
d orig/net/netns/netns_android.go tailscale_src/net/netns/netns_android.go > patches/16-android-somark.patch

# 14-dns-forwarder-netstack.patch (net/dns/resolver/forwarder.go)
# Two fixes in the same file:
#  - Split-DNS resolvers on tailnet IPs are dialled through netstack in
#    userspace-networking mode instead of an OS socket the OS cannot route.
#  - The DNS rescue (TS_DNS_RESCUE, on by default): when every upstream for a
#    query that took the default route fails, retry it once against the OS base
#    config (TS_DNS_FALLBACK) instead of handing the device SERVFAIL. Keeps the
#    phone resolving while an exit node's peerapi DoH endpoint answers 403.
#  - Its test: TestForwarderNetstackUpstream/tcp, upstream's, failed now and
#    then (and release builds with it) when UDP answered before TCP had dialed.
{
    d orig/net/dns/resolver/forwarder.go tailscale_src/net/dns/resolver/forwarder.go
    d orig/net/dns/resolver/forwarder_test.go tailscale_src/net/dns/resolver/forwarder_test.go
} > patches/14-dns-forwarder-netstack.patch

# 15-dnscache-static-hosts.patch (net/dnscache/dnscache.go)
# TS_STATIC_HOSTS lets the control host's pinned resolver answer for the
# control-proxy hostname (the app pre-resolves it); it was set by the app for
# years but nothing in the daemon ever read it.
d orig/net/dnscache/dnscache.go tailscale_src/net/dnscache/dnscache.go > patches/15-dnscache-static-hosts.patch

# 18-android-vpn-tun.patch (creates cmd/tailscaled/android_vpn.go)
# Native TUN: --tun=android-vpn builds the wireguard-go device from the
# VpnService fd in TS_TUN_FD; the matching tryEngine/getLocalBackend edits in
# tailscaled.go travel in 08 (whole-file diff).
d /dev/null tailscale_src/cmd/tailscaled/android_vpn.go > patches/18-android-vpn-tun.patch

# 19-android-vpn-netstack.patch (cmd/tailscaled/netstack.go)
# Native TUN: in android-vpn mode the host stack owns inbound traffic to the
# node's address (ProcessLocalIPs stays false) while gVisor claims replies to
# its own dials (CheckLocalTransportEndpoints), and the daemon dials peers
# through netstack because its UID is excluded from the VPN.
d orig/cmd/tailscaled/netstack.go tailscale_src/cmd/tailscaled/netstack.go > patches/19-android-vpn-netstack.patch

# 20-socks5-resilience.patch (net/socks5/socks5.go)
# The served SOCKS5 proxy keeps serving: a transient accept error backs off
# instead of ending Serve (whose return kills the daemon), the handshake has a
# deadline so a silent client cannot hold a descriptor forever, and an outbound
# dial gets long enough to ride out a DERP reconnect.
d orig/net/socks5/socks5.go tailscale_src/net/socks5/socks5.go > patches/20-socks5-resilience.patch

# 21-netmon-wake-pollers.patch (net/netmon/polling.go)
# WakePollingMonitors wakes every polling monitor in the process. tailcat's
# client runs inside the app with a monitor of its own that nothing else can
# reach, and on Android the poll is ten minutes; the bridge calls this when the
# network moves.
d orig/net/netmon/polling.go tailscale_src/net/netmon/polling.go > patches/21-netmon-wake-pollers.patch

# 22-android-remote-port.patch (creates cmd/tailscaled/android_remote.go and two tests)
# Remote management on a real TUN (--tun=android-vpn, Root Mode's tailscale0):
# while the app's switch file exists, netstack keeps TCP port 28115 of the
# node's own addresses and forwards it to the bridge's loopback listener with
# the peer in the proxy map, as userspace-networking does for every port; a
# LocalAPI path tells the bridge whether it does. The option this sets,
# netstack.Impl.ProcessLocalTCPPort, travels in 09 and the one call from
# newNetstack in 19 (whole-file diffs).
{
    d /dev/null tailscale_src/cmd/tailscaled/android_remote.go
    d /dev/null tailscale_src/cmd/tailscaled/android_remote_test.go
    d /dev/null tailscale_src/wgengine/netstack/local_tcp_port_test.go
} > patches/22-android-remote-port.patch

# 23-android-loopback-guard.patch (creates wgengine/netstack/loopback_guard.go,
# cmd/tailscaled/android_loopback.go, their tests, and a test hook in ipnlocal)
# Upstream netstack hands a tailnet connection to the node's own address that
# nothing took first (Serve, the peerAPI, quad-100) to the same port on
# 127.0.0.1, which in userspace networking opened every loopback listener of
# the device — the app's SOCKS5, HTTP, DNS and Taildrive proxies among them —
# to the tailnet. Impl.GuardLoopback refuses those flows (a RST, a dropped UDP
# flow) the app's policy in files/tailnet-reach does not allow: by default the
# app's own listeners the person did not open, in strict mode every port but
# those opened; the remote-management port follows 22's switch in both. The
# one call from newNetstack travels in 19 (whole-file diff).
{
    d /dev/null tailscale_src/wgengine/netstack/loopback_guard.go
    d /dev/null tailscale_src/wgengine/netstack/loopback_guard_test.go
    d /dev/null tailscale_src/cmd/tailscaled/android_loopback.go
    d /dev/null tailscale_src/cmd/tailscaled/android_loopback_test.go
    d /dev/null tailscale_src/ipn/ipnlocal/fortest_tailsocks.go
} > patches/23-android-loopback-guard.patch

# 24-android-vpn-swap.patch (creates net/androidvpn, its tests and
# cmd/tailscaled/android_vpn_swap.go)
# The native TUN engine moves to a new VpnService device without a restart:
# Android fixes a VPN's routes at establish(), so an exit node switched on or
# off or other accepted subnet routes mean a new interface. androidvpn's
# SwapDevice is the engine's device for its whole life and takes the new one
# underneath; the app hands its descriptor over files/tun-swap.sock
# (SCM_RIGHTS, own UID only). Any refusal and the app relaunches the daemon on
# the new device as before. realtun_test.go swaps real kernel TUN devices:
#   ANDROIDVPN_REAL_TUN=1 unshare -rn go test -run RealTUN ./net/androidvpn/
# The two calls from newAndroidVPNTUN travel in 18 (whole-file diff).
{
    d /dev/null tailscale_src/net/androidvpn/swap.go
    d /dev/null tailscale_src/net/androidvpn/swap_test.go
    d /dev/null tailscale_src/net/androidvpn/handoff.go
    d /dev/null tailscale_src/net/androidvpn/handoff_other.go
    d /dev/null tailscale_src/net/androidvpn/handoff_test.go
    d /dev/null tailscale_src/net/androidvpn/realtun_test.go
    d /dev/null tailscale_src/cmd/tailscaled/android_vpn_swap.go
} > patches/24-android-vpn-swap.patch

# 25-android-vpn-transparent.patch (creates wgengine/netstack/local_egress.go,
# its test, cmd/tailscaled/android_vpn_egress.go and an ipnlocal test hook)
# Transparent mode on Android's VPN: under Android's lockdown ("Block
# connections without VPN") with no exit node the app routes everything into
# the VPN, and netstack ends the host's TCP/UDP connections outside the tailnet
# that no peer routes, dialling them from the daemon (which the VPN leaves
# out). The flag travels with each device: TS_ANDROID_VPN_EGRESS at launch,
# the swap request in 24. The intercept's one call travels in 09 and the
# attach in 19 (whole-file diffs).
{
    d /dev/null tailscale_src/wgengine/netstack/local_egress.go
    d /dev/null tailscale_src/wgengine/netstack/local_egress_test.go
    d /dev/null tailscale_src/cmd/tailscaled/android_vpn_egress.go
    d /dev/null tailscale_src/ipn/ipnlocal/fortest_tailsocks_egress.go
} > patches/25-android-vpn-transparent.patch

# 26-android-drive-socket.patch (creates wgengine/netstack/taildrive_local.go
# and cmd/tailscaled/android_drive.go)
# Taildrive for the app without the SOCKS5 port: the daemon serves what
# answers at 100.100.100.100:8080 on drive.sock beside its own socket, to its
# own UID and the app's (the owner of that directory; in Root Mode the daemon
# is root). The app's client (calls into the bridge, appctr/drive_client.go)
# and the bridge's WebDAV proxy dial it. The call that starts it travels in 19.
{
    d /dev/null tailscale_src/wgengine/netstack/taildrive_local.go
    d /dev/null tailscale_src/cmd/tailscaled/android_drive.go
} > patches/26-android-drive-socket.patch

# 27-peer-app.patch (ipn/ipnstate, ipn/ipnlocal/local.go)
# PeerStatus carries the peer's Hostinfo.App, so the app can tell the peers that
# run TailSocks (App "tailsocks", set in patch 06) from the official client;
# local.go fills it, for the peers and for the node itself. Until 6.1 local.go
# was a patch of its own (04-vip-services, named for what it did up to 5.8.1)
# that compiled only together with this one.
{
    d orig/ipn/ipnstate/ipnstate.go tailscale_src/ipn/ipnstate/ipnstate.go
    d /dev/null tailscale_src/ipn/ipnstate/tailsocks_app_test.go
    d orig/ipn/ipnlocal/local.go tailscale_src/ipn/ipnlocal/local.go
} > patches/27-peer-app.patch

# 28-android-ssh.patch (ssh/tailssh, feature/ssh, util/osuser, envknob/featureknob)
# Tailscale SSH on Android, for Root Mode only (issue #16): the build tags let
# tailssh build for Android; featureknob refuses a daemon that is not root (the
# app's own daemon also starts with TS_DISABLE_SSH_SERVER, appctr/daemon.go);
# util/osuser knows root and shell, with the groups adbd gives shell (inet
# among them), since Android has no passwd database; sessions get adb shell's
# PATH and the Android variables, never the daemon's environment; the
# incubator switches users itself, as Android has no login and its su is not
# util-linux su; the pty naming that incubator_linux.go (D-Bus, left out)
# carries is kept in incubator_android.go. bionic's setuid changes only the
# calling thread (the daemon links it through cgo), so SFTP is not served
# inside the incubator: after the drop it execs `be-child sftp`.
# Since 1.104.5 every session and forward goes through upstream's privileged
# monitor (be-child monitor); its files carried `linux && !android` and are
# built for Android too. Its forwarding children take the user's credentials
# through SysProcAttr.Credential, set by Go's raw syscalls in the forked child,
# so the bionic thread caveat above does not reach them.
{
    for f in tailssh user user_unix session sftp c2n hostkeys listen process_unix incubator \
        connmonitor fwdchild fwdmonitor monitor monitor_client monitor_rpc monitor_linux sessmonitor; do
        d orig/ssh/tailssh/$f.go tailscale_src/ssh/tailssh/$f.go
    done
    d /dev/null tailscale_src/ssh/tailssh/incubator_android.go
    d orig/feature/ssh/ssh.go tailscale_src/feature/ssh/ssh.go
    d orig/envknob/featureknob/featureknob.go tailscale_src/envknob/featureknob/featureknob.go
    d orig/util/osuser/user.go tailscale_src/util/osuser/user.go
    d orig/util/osuser/group_ids.go tailscale_src/util/osuser/group_ids.go
    d /dev/null tailscale_src/util/osuser/android.go
    d /dev/null tailscale_src/util/osuser/android_test.go
} > patches/28-android-ssh.patch

# 29-proxy-loopback-guard.patch (creates cmd/tailscaled/proxy_guard.go)
# A SOCKS5 or HTTP proxy that is open beyond the device — bound to the Wi-Fi
# ("LAN access") or let through by the tailnet-reach policy — refuses loopback
# destinations: a neighbour's CONNECT 127.0.0.1:port used to reach every
# localhost listener of the phone, past the netstack guard of 23, which a
# proxy dial never meets. proxy_reach.go carries the policy's answer from
# android_loopback.go (23) to the proxies; the two calls in proxy.go travel in
# 02 and the one in android_loopback.go in 23 (whole-file diffs).
{
    d /dev/null tailscale_src/cmd/tailscaled/proxy_guard.go
    d /dev/null tailscale_src/cmd/tailscaled/proxy_guard_test.go
    d /dev/null tailscale_src/cmd/tailscaled/proxy_reach.go
    d /dev/null tailscale_src/cmd/tailscaled/proxy_reach_test.go
} > patches/29-proxy-loopback-guard.patch

# 30-android-localapi-callers.patch (creates cmd/tailscaled/localapi_guard_android.go)
# LocalAPI asks who is calling. Upstream trusts every caller on Android and 12
# makes the socket 0666 for a root daemon, which left the app's data directory
# mode as the only thing between any process and a root daemon's whole API.
# Root, the daemon's UID and the owner of the socket's directory (the app) are
# let in, as on drive.sock (26); everyone else is closed at accept. The one
# call from startIPNServer travels in 08 (whole-file diff).
{
    d /dev/null tailscale_src/cmd/tailscaled/localapi_guard_android.go
    d /dev/null tailscale_src/cmd/tailscaled/localapi_guard_android_test.go
    d /dev/null tailscale_src/cmd/tailscaled/localapi_guard_other.go
} > patches/30-android-localapi-callers.patch

# 31-exit-guard.patch (net/tsdial/tsdial.go, ipn/ipnlocal/node_backend.go; creates
# net/tsdial/exit_guard.go, net/tsdial/exit_allow.go, net/exitallow, net/exitblock, ipn/ipnlocal/tailsocks_exit_guard.go, cmd/tailscaled/exit_guard*.go
# and tests)
# The exit node kill switch, off unless TS_EXIT_GUARD=1: while an exit node is
# selected and has no route, the proxies dial nothing around it, look up no
# names, and the DNS forwarder asks no upstream; tailnet addresses no peer has
# are never dialed on the device's own network. In Root Mode net/exitblock also
# keeps unreachable default routes in table 52 under the exit node's, for when
# tailscale0 is gone; its test needs a kernel:
#   EXITBLOCK_REAL=1 unshare -rn go test -run Real ./net/exitblock/
# The direct connections the proxies and transparent mode already hold are
# closed when an exit node is selected: a check at the dial alone lets an open
# one (an HTTP keep-alive, a CONNECT tunnel, a SOCKS5 session) go on past it.
# Off, the guard is nil and every check allows. Its calls from the forwarder
# travel in 14, from local.go in 27, from tailscaled.go in 08, from
# local_egress.go in 25 and from netstack.go in 09; the SOCKS5 UDP relay that
# dials a closed target again is in 20 (whole-file diffs).
# TS_EXIT_GUARD_ALLOW lists networks that are dialed directly (exit_allow.go);
# empty, nothing changes. The tailnet's addresses come first, and a list with a
# mistake stops the start. node_backend.go keeps whether subnet routes are
# accepted, which says whose an address is.
# A public name asked directly goes with a dot at the end, so Go adds none of
# the system's search domains to it: only the name itself was checked, and the
# longer one (name.<tailnet>) would leave on the device's own network. Its test
# replaces what Go read from /etc/resolv.conf, hence a tag and the linkname flag:
#   go test -tags tailsocks_fake_resolv -ldflags=-checklinkname=0 -run TestExitSearch ./net/tsdial
{
    d orig/net/tsdial/tsdial.go tailscale_src/net/tsdial/tsdial.go
    d orig/ipn/ipnlocal/node_backend.go tailscale_src/ipn/ipnlocal/node_backend.go
    d /dev/null tailscale_src/net/tsdial/exit_guard.go
    d /dev/null tailscale_src/net/tsdial/exit_guard_test.go
    d /dev/null tailscale_src/net/tsdial/exit_guard_track_test.go
    d /dev/null tailscale_src/net/tsdial/exit_search_test.go
    d /dev/null tailscale_src/net/socks5/socks5_exit_guard_test.go
    d /dev/null tailscale_src/net/dns/resolver/exit_guard_test.go
    d /dev/null tailscale_src/ipn/ipnlocal/tailsocks_exit_guard.go
    d /dev/null tailscale_src/ipn/ipnlocal/tailsocks_exit_guard_test.go
    d /dev/null tailscale_src/cmd/tailscaled/exit_guard.go
    d /dev/null tailscale_src/cmd/tailscaled/exit_guard_linux.go
    d /dev/null tailscale_src/cmd/tailscaled/exit_guard_other.go
    d /dev/null tailscale_src/net/exitblock/exitblock.go
    d /dev/null tailscale_src/net/exitblock/exitblock_test.go
    d /dev/null tailscale_src/net/tsdial/exit_allow.go
    d /dev/null tailscale_src/net/tsdial/exit_allow_test.go
    d /dev/null tailscale_src/net/dns/resolver/exit_allow_test.go
    d /dev/null tailscale_src/ipn/ipnlocal/tailsocks_exit_allow_test.go
    d /dev/null tailscale_src/cmd/tailscaled/exit_guard_allow_test.go
    d /dev/null tailscale_src/net/exitallow/exitallow.go
    d /dev/null tailscale_src/net/exitallow/exitallow_test.go
} > patches/31-exit-guard.patch

# 32-http-proxy-exit-path.patch (creates net/tsdial/exit_path.go and its test)
# The HTTP proxy's kept connections are dropped when the exit node changes: one
# made through a node that no longer carries the traffic goes nowhere, and the
# next request waited on it; a direct one went on past a newly selected node.
# Not part of the kill switch. The Dialer's field and LocalBackend.ExitPath
# travel in 31, the proxy's transport in 02 and the call that joins them in 08.
{
    d /dev/null tailscale_src/net/tsdial/exit_path.go
    d /dev/null tailscale_src/net/tsdial/exit_path_test.go
} > patches/32-http-proxy-exit-path.patch

# 33-localhost.patch (creates net/tsdial/localhost.go and its test)
# localhost is this device, always, and nobody is asked for it. UserDial looked
# it up among the tailnet's devices first, so one of that name got what was
# meant for this device; with the kill switch it could then go to DNS. The call
# travels in 31 (tsdial.go).
{
    d /dev/null tailscale_src/net/tsdial/localhost.go
    d /dev/null tailscale_src/net/tsdial/localhost_test.go
} > patches/33-localhost.patch

# 34-socks5-udp-sender.patch (creates net/socks5/udp_sender.go,
# proxymap/tailsocks_peer.go, wgengine/netstack/proxy_udp_test.go and tests)
# The password is asked for on the TCP connection alone, and a client's
# datagrams come to a random port of their own, where upstream takes them from
# anyone and answers whoever sent the last one. They must now be from the
# client's IP address and from one port. Unless the app's policy says
# "proxy-udp open", they must also be from the same device of the tailnet, or,
# like the client, from none. The calls travel in 20 (socks5.go) and 02
# (proxy.go). The rule and the policy's line are in 29 (proxy_reach.go) and 23.
{
    d /dev/null tailscale_src/net/socks5/udp_sender.go
    d /dev/null tailscale_src/net/socks5/udp_sender_test.go
    d /dev/null tailscale_src/proxymap/tailsocks_peer.go
    d /dev/null tailscale_src/proxymap/tailsocks_peer_test.go
    d /dev/null tailscale_src/wgengine/netstack/proxy_udp_test.go
} > patches/34-socks5-udp-sender.patch

# 35-control-plain-http.patch (control/controlhttp, control/ts2021)
# A control server given as http:// is dialed over HTTP first, and port 443 is
# only the fallback. TS_FORCE_NOISE_443, which the app sets by default, left
# only port 443 for those given by name or by a 100.64.0.0/10 address, as
# upstream assumes HTTPS there. So did any dial of the last two minutes, and
# each retry started them anew. Servers given as https:// are dialed as before.
# A server on localhost or a private address has no HTTPS port at all: when
# HTTP fails there, the dial ends at once with its reason instead of waiting out
# the timeout (the desktop's 99m-no-https-port).
{
    d orig/control/controlhttp/constants.go tailscale_src/control/controlhttp/constants.go
    d orig/control/controlhttp/client.go tailscale_src/control/controlhttp/client.go
    d orig/control/ts2021/client.go tailscale_src/control/ts2021/client.go
    d /dev/null tailscale_src/control/controlhttp/plain_http_test.go
    d /dev/null tailscale_src/control/ts2021/plain_http_test.go
    d /dev/null tailscale_src/control/controlhttp/tailsocks_no_https_test.go
} > patches/35-control-plain-http.patch

# 36-proxy-peers.patch (creates cmd/tailscaled/proxy_peers.go; proxymap/proxymap.go)
# The proxies' clients that are peers. netstack asks the policy only when a
# connection starts, so one that was open when the proxy was closed to the
# tailnet went on, and the guard of 29 then let it through to localhost. Who a
# connection is from is now found out once, peers never get to localhost, not
# over a kept connection of a local app either, and their connections end
# about a second after the closing. The proxy map keeps ended flows for
# a while, for Peer (34) alone, as what they sent may not have been read yet.
# Peers are told this node's Tailscale address for UDP. The rest is in 02
# (proxy.go), 20 (socks5.go: Admit, UDPContext, UDPBindAddr), 23
# (PeerBehind's neighbour OwnAddr, and what sets it), 29 (proxyGuards) and 34
# (the proxy map's Peer).
{
    d orig/proxymap/proxymap.go tailscale_src/proxymap/proxymap.go
    d /dev/null tailscale_src/cmd/tailscaled/proxy_peers.go
    d /dev/null tailscale_src/cmd/tailscaled/proxy_peers_test.go
    d /dev/null tailscale_src/net/socks5/admit_test.go
} > patches/36-proxy-peers.patch

# 37-fresh-and-idle.patch (creates cmd/tailscaled/fresh.go, wgengine/netstack/udp_idle.go)
# How old the tailnet-reach policy and remote management's switch are is not
# counted by the wall clock: once that was set back, closing a port or turning
# remote management off did nothing until it got there again. A UDP flow is
# taken down once: a packet that was just being copied could extend its timer
# after that, and the second time removed the proxy map's record of a new flow
# on the same port. The rest is in 09 (netstack.go: forwardUDP), 22
# (android_remote.go: keeps, look) and 23 (android_loopback.go: current).
{
    d /dev/null tailscale_src/cmd/tailscaled/fresh.go
    d /dev/null tailscale_src/cmd/tailscaled/fresh_test.go
    d /dev/null tailscale_src/wgengine/netstack/udp_idle.go
    d /dev/null tailscale_src/wgengine/netstack/udp_idle_test.go
} > patches/37-fresh-and-idle.patch

# 38-logged-out-cache.patch (ipn/ipnlocal's test)
# Start does not load the saved network map of a profile that was logged out
# of. After a logout the control server did not answer, both are still there,
# and loading the map cleared LoggedOut. The change is in 27 (local.go), and
# two upstream tests that need a logged-in profile are in 07 (local_test.go).
# The second test here is for what appctr/logout.go relies on.
{
    d /dev/null tailscale_src/ipn/ipnlocal/logged_out_cache_test.go
} > patches/38-logged-out-cache.patch

# 39-no-hostinfo.patch (wgengine/magicsock, ipn/ipnlocal's test)
# A control server may send a peer without Hostinfo, and reading a field of
# the missing one panics. Pinging a peer that has no name either, and naming it
# on magicsock's debug page, now give no name instead. The other places are in
# 27 (local.go: peerCanProxyDNS, for an exit node without the capability
# version) and 03 (feature/taildrop: isTVOS, with its test).
{
    d orig/wgengine/magicsock/magicsock.go tailscale_src/wgengine/magicsock/magicsock.go
    d orig/wgengine/magicsock/debughttp.go tailscale_src/wgengine/magicsock/debughttp.go
    d /dev/null tailscale_src/wgengine/magicsock/tailsocks_no_hostinfo_test.go
    d /dev/null tailscale_src/ipn/ipnlocal/tailsocks_exit_dns_test.go
} > patches/39-no-hostinfo.patch

# 40-proxy-password-log.patch (creates net/proxyurl; derphttp, netmon, tshttpproxy)
# A control proxy over HTTP with a user name and password went into tailscaled's
# log whole: the proxy in use, the network state at each start and change, a
# refused CONNECT and the start of the Proxy-Authorization header. The log names
# the proxy without either now (proxyurl.ForLog; url.Redacted keeps the name,
# and some proxies take a token as the name). The bridge's own lines already
# hid them (redactProxyURL). The desktop app's 90-proxy-password-log, as it is;
# the Windows file is never built here and is kept so both stay the same.
{
    d /dev/null tailscale_src/net/proxyurl/proxyurl.go
    d /dev/null tailscale_src/net/proxyurl/proxyurl_test.go
    d orig/net/tshttpproxy/tshttpproxy.go tailscale_src/net/tshttpproxy/tshttpproxy.go
    d orig/net/tshttpproxy/tshttpproxy_windows.go tailscale_src/net/tshttpproxy/tshttpproxy_windows.go
    d /dev/null tailscale_src/net/tshttpproxy/tshttpproxy_log_test.go
    d orig/net/netmon/state.go tailscale_src/net/netmon/state.go
    d /dev/null tailscale_src/net/netmon/proxy_log_test.go
    d orig/derp/derphttp/derphttp_client.go tailscale_src/derp/derphttp/derphttp_client.go
    d /dev/null tailscale_src/derp/derphttp/derphttp_proxy_log_test.go
} > patches/40-proxy-password-log.patch

# 41-http-proxy-auth.patch (creates cmd/tailscaled/proxy_auth.go)
# The HTTP proxy can ask for the SOCKS5 proxy's user name and password. Every
# request is checked, after the peers' check (36) and before anything is
# resolved or dialed, and the next handler never sees the header. The app's
# switch is off by default: TS_HTTP_PROXY_AUTH=0 leaves the HTTP proxy as it
# was, Android's own proxy settings cannot send a password, and the user name
# is not checked then. Unset, it asks, as in the desktop app's
# 60-http-proxy-auth, which this is. The handler chain is in 02 (proxy.go).
{
    d /dev/null tailscale_src/cmd/tailscaled/proxy_auth.go
    d /dev/null tailscale_src/cmd/tailscaled/proxy_auth_test.go
} > patches/41-http-proxy-auth.patch

# 42-own-dns.patch (creates net/tsdial/own_dns.go, proxy_doh.go, net/dns/tailsocks_own.go, cmd/tailscaled/own_dns.go; net/dns/manager.go)
# In userspace networking the proxies looked up every name that is not a
# MagicDNS device's with the system's resolver: split DNS names did not resolve,
# and the names went to the device's DNS. They go to quad-100's resolver now
# (dns.Manager.Query, as LocalBackend.QueryDNS), with the tailnet's search
# domains and never the system's, after the kill switch's check (31) and with
# no fallback; a failure says why. A DNS server of TS_DNS_FALLBACK in an allowed
# network keeps its public names under the kill switch. With the noop
# configurator quad-100 gets a "." route where upstream left it to the OS: the
# tailnet's resolvers, or TS_DNS_FALLBACK, whose ports noop.go (11) now keeps.
# TS_PROXY_DNS_DOH=URL sends the names that are not the tailnet's to that DoH
# server through UserDial; tailscaled does not start with a wrong one. Wired in
# 08 (tailscaled.go: setOwnDNS) only with onlyNetstack: in VPN mode the OS DNS
# is quad-100 already. From the desktop app's 99o-own-dns.
{
    d orig/net/dns/manager.go tailscale_src/net/dns/manager.go
    d /dev/null tailscale_src/net/dns/tailsocks_own.go
    d /dev/null tailscale_src/net/dns/tailsocks_own_test.go
    d /dev/null tailscale_src/net/tsdial/own_dns.go
    d /dev/null tailscale_src/net/tsdial/own_dns_test.go
    d /dev/null tailscale_src/net/tsdial/proxy_doh.go
    d /dev/null tailscale_src/cmd/tailscaled/own_dns.go
} > patches/42-own-dns.patch

# Guard: a zero-byte patch means its targets carry none of their changes any
# more — the changes moved to another file, which is how 08-netstack-cgnat was
# silently lost during the v1.102.1 bump (its old target still existed, and
# `|| true` hid the rest). d and dr now stop on a target that is not there; a
# target that is there with no changes is caught here. Refuse to finish with
# any empty patch so it can never ship blank.
empty=""
for p in patches/*.patch; do
    [ -s "$p" ] || empty="$empty $(basename "$p")"
done
if [ -n "$empty" ]; then
    echo "❌ Empty patch(es) generated:$empty" >&2
    echo "   A diff target likely moved. Fix the diff path in this script before committing." >&2
    exit 1
fi

echo "✅ Atomic patches generated successfully in appctr/patches/."




