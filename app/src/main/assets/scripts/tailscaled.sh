#!/system/bin/sh
# TailSocks Root Autostart Service Script

# %PKG_NAME%, %DAEMON_BIN% and %ENV_FILE% are filled in by
# RootUtils.setServiceScriptInstalled. The script starts the package that
# installed it and no other: the release app and the debug build each have
# their own copy (tailscaled.sh, tailscaled-dev.sh) and their own env file, and
# a copy whose package is gone does nothing.
PKG="%PKG_NAME%"

DATA_DIR="/data/data/$PKG"
[ ! -d "$DATA_DIR" ] && exit 1

# Environment written by TailSocks through su (RootUtils.writeRootEnvFile).
# Only the root-owned copy is honoured: the app data directory is writable by
# the app uid (and by a restored backup), so nothing from there may ever be
# sourced by root. Lines are parsed, not eval'd — the accepted grammar is
# exactly what RootUtils emits, every value single-quoted:
#   export NAME='single-quoted value'   (embedded quotes written as '\'')
# Besides the daemon's own variables (proxy, TS_DNS_FALLBACK, TS_VPN_BYPASS,
# TS_SOCKS5_USER/PASS, TS_TAILDROP_DIR, TS_HONEST_HOSTINFO...) the app records
# here what this script needs to start the daemon the way the app does:
#   TAILSOCKS_STATE_DIR   the active profile's state directory
#   TAILSOCKS_SOCKS_ADDR  --socks5-server, TAILSOCKS_HTTP_ADDR --outbound-http-proxy-listen
#   TAILSOCKS_TUN         tailscale0 or userspace-networking (the Native TUN switch)
#   TAILSOCKS_DIRECT_BOOT '1' when Before-First-Unlock (FBE Direct Boot) is enabled
ENV_FILE="%ENV_FILE%"
ENV_DIR="$(dirname "$ENV_FILE")"
if [ -f "$ENV_FILE" ] && [ "$(stat -c %u "$ENV_FILE" 2>/dev/null)" = "0" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
        case "$line" in
            export\ [A-Z_]*=\'*\')
                name="${line#export }"; name="${name%%=*}"
                case "$name" in *[!A-Z_0-9]*) continue;; esac
                value="${line#*=\'}"; value="${value%\'}"
                value="$(printf '%s' "$value" | sed "s/'\\\\''/'/g")"
                export "$name=$value"
                ;;
        esac
    done < "$ENV_FILE"
fi

# The daemon binary is this package's own libtailscale.so, baked in at install
# time. If that path is stale (the install directory moved and the app has not
# re-installed the script yet), derive it from the package manager — for THIS
# package only, once it is up. Never search the filesystem for a file called
# libtailscale.so: any other app can ship one, and this runs as root.
DAEMON_BIN="%DAEMON_BIN%"
if [ ! -x "$DAEMON_BIN" ]; then
    i=0
    while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ $i -lt 60 ]; do sleep 1; i=$((i+1)); done
    APK_PATH="$(pm path "$PKG" 2>/dev/null | head -n1 | cut -d: -f2)"
    for arch in arm64 arm x86_64 x86; do
        CANDIDATE="$(printf '%s' "$APK_PATH" | sed "s|base.apk|lib/$arch/libtailscale.so|")"
        if [ -n "$APK_PATH" ] && [ -x "$CANDIDATE" ]; then DAEMON_BIN="$CANDIDATE"; break; fi
    done
fi

if [ ! -x "$DAEMON_BIN" ]; then
    exit 1
fi

# Defaults for what the env file above did not set (the file is parsed first,
# so a recorded TS_DNS_FALLBACK wins over the built-in list).
export TS_NO_LOGS_NO_SUPPORT="${TS_NO_LOGS_NO_SUPPORT:-true}"
export TS_AUTH_ONCE="${TS_AUTH_ONCE:-true}"
export TS_DNS_FALLBACK="${TS_DNS_FALLBACK:-1.1.1.1,8.8.8.8}"

# TUN_MODE also decides below whether tailscale0 and the T1 rules exist at all.
TUN_MODE="${TAILSOCKS_TUN:-tailscale0}"
case "$TUN_MODE" in tailscale0|userspace-networking) ;; *) TUN_MODE="tailscale0" ;; esac

BFU_DIR="$ENV_DIR/bfu"
BFU_STATE_DIR="$BFU_DIR/state"
BFU_SOCKET="$BFU_DIR/tailscaled.sock"
BFU_LOGS_DIR="$BFU_DIR/logs"
BFU_LOG_FILE="$BFU_LOGS_DIR/tailscaled.log"

# Whether Credential Encrypted (CE) app storage (/data/data/$PKG) is unlocked.
# On FBE devices (`ro.crypto.type=file`) CE stays locked until the user enters
# their lock-screen credential after reboot, and every mkdir/open inside
# /data/data/$PKG fails with ENOKEY until then.
ce_unlocked() {
    [ "$(getprop ro.crypto.type 2>/dev/null)" != "file" ] && return 0
    [ "$(getprop sys.user.0.ce_available 2>/dev/null)" = "true" ] && [ -d "$DATA_DIR/files" ] && return 0
    if [ -d "$DATA_DIR/files" ] && mkdir "$DATA_DIR/files/.ce_probe_$$" 2>/dev/null; then
        rmdir "$DATA_DIR/files/.ce_probe_$$" 2>/dev/null || true
        return 0
    fi
    return 1
}

# Wait for tailscale0 and apply table 53 policy routing.
# Rules live in dedicated chains so they stay idempotent across reboots
# and can be removed in one shot; TailSocks uses the same layout.
#
# Tailnet reachability only (docs/ROOT.md §4, tier T1). The two
# device-wide tiers — the pref-200 catch-all into the daemon's table 52
# and the TAILSOCKS_DNS redirect — are deliberately NOT installed here,
# because every softener they need is out of reach at late_start: the
# LAN throw routes and the per-app exclusions need packages resolved to
# uids (no PackageManager this early), and the decision whether this
# device is even ours needs another VPN client that has not started yet.
# The app installs both tiers, with their exemptions, on its first Running
# tick; until then this device has tailnet reachability and nothing else.
apply_t1_routing() {
    [ "$TUN_MODE" = "tailscale0" ] || return 0
    for j in $(seq 1 30); do
        if ip link show tailscale0 >/dev/null 2>&1; then
            # Every iptables call passes -w (wait for the xtables lock), as
            # RootUtils does: netd may be restoring its chains at boot.
            #
            # Drop rules left by TailSocks 3.5.x, which appended to OUTPUT directly
            # and used the bare mark 1099 (it overwrote Android's own fwmark bits).
            while iptables -w -t mangle -D OUTPUT -d 100.64.0.0/10 -j MARK --set-mark 1099 2>/dev/null; do :; done
            while ip6tables -w -t mangle -D OUTPUT -d fd7a:115c:a1e0::/48 -j MARK --set-mark 1099 2>/dev/null; do :; done
            while ip rule del fwmark 1099 table 1099 2>/dev/null; do :; done
            while ip rule del fwmark 1099 lookup 1099 2>/dev/null; do :; done
            while iptables -w -t nat -D OUTPUT -p udp --dport 53 -j DNAT --to-destination 100.100.100.100:53 2>/dev/null; do :; done
            while iptables -w -t nat -D OUTPUT -p tcp --dport 53 -j DNAT --to-destination 100.100.100.100:53 2>/dev/null; do :; done
            while iptables -w -t nat -D OUTPUT -d 100.64.0.0/10 -p udp --dport 53 -j ACCEPT 2>/dev/null; do :; done
            while iptables -w -t nat -D OUTPUT -d 100.64.0.0/10 -p tcp --dport 53 -j ACCEPT 2>/dev/null; do :; done

            # And the tier every build up to 4.0 wrote into table 1099, by
            # content and never with a flush.
            while ip rule del fwmark 0x1000000/0x1000000 table 1099 2>/dev/null; do :; done
            while ip rule del to 100.64.0.0/10 iif lo table 1099 2>/dev/null; do :; done
            while ip rule del to 100.64.0.0/10 table 1099 2>/dev/null; do :; done
            while ip -6 rule del fwmark 0x1000000/0x1000000 table 1099 2>/dev/null; do :; done
            while ip -6 rule del to fd7a:115c:a1e0::/48 iif lo table 1099 2>/dev/null; do :; done
            while ip -6 rule del to fd7a:115c:a1e0::/48 table 1099 2>/dev/null; do :; done
            ip route del 100.64.0.0/10 dev tailscale0 table 1099 2>/dev/null || true
            ip -6 route del fd7a:115c:a1e0::/48 dev tailscale0 table 1099 2>/dev/null || true

            # Same layout as RootUtils.applyTailscale0Routing, table included:
            # a single high fwmark bit set through a mask so Android's
            # netId/flag bits survive, steering into table 53.
            ip route replace 100.64.0.0/10 dev tailscale0 table 53 metric 1
            ip rule del fwmark 0x1000000/0x1000000 table 53 2>/dev/null || true
            ip rule add fwmark 0x1000000/0x1000000 table 53 priority 100
            while ip rule del to 100.64.0.0/10 iif lo table 53 2>/dev/null; do :; done
            while ip rule del to 100.64.0.0/10 table 53 2>/dev/null; do :; done
            ip rule add to 100.64.0.0/10 iif lo table 53 priority 100

            iptables -w -t mangle -N TAILSOCKS_MARK 2>/dev/null || iptables -w -t mangle -F TAILSOCKS_MARK
            iptables -w -t mangle -A TAILSOCKS_MARK -j MARK --set-xmark 0x1000000/0x1000000
            iptables -w -t mangle -C OUTPUT -d 100.64.0.0/10 -j TAILSOCKS_MARK 2>/dev/null || iptables -w -t mangle -A OUTPUT -d 100.64.0.0/10 -j TAILSOCKS_MARK

            iptables -w -C FORWARD -o tailscale0 -j ACCEPT 2>/dev/null || iptables -w -I FORWARD -o tailscale0 -j ACCEPT
            iptables -w -C FORWARD -i tailscale0 -j ACCEPT 2>/dev/null || iptables -w -I FORWARD -i tailscale0 -j ACCEPT

            ip -6 route replace fd7a:115c:a1e0::/48 dev tailscale0 table 53 metric 1 2>/dev/null || true
            ip -6 rule del fwmark 0x1000000/0x1000000 table 53 2>/dev/null || true
            ip -6 rule add fwmark 0x1000000/0x1000000 table 53 priority 100 2>/dev/null || true
            while ip -6 rule del to fd7a:115c:a1e0::/48 iif lo table 53 2>/dev/null; do :; done
            while ip -6 rule del to fd7a:115c:a1e0::/48 table 53 2>/dev/null; do :; done
            ip -6 rule add to fd7a:115c:a1e0::/48 iif lo table 53 priority 100 2>/dev/null || true

            ip6tables -w -t mangle -N TAILSOCKS_MARK 2>/dev/null || ip6tables -w -t mangle -F TAILSOCKS_MARK
            ip6tables -w -t mangle -A TAILSOCKS_MARK -j MARK --set-xmark 0x1000000/0x1000000 2>/dev/null || true
            ip6tables -w -t mangle -C OUTPUT -d fd7a:115c:a1e0::/48 -j TAILSOCKS_MARK 2>/dev/null || ip6tables -w -t mangle -A OUTPUT -d fd7a:115c:a1e0::/48 -j TAILSOCKS_MARK 2>/dev/null || true

            ip6tables -w -C FORWARD -o tailscale0 -j ACCEPT 2>/dev/null || ip6tables -w -I FORWARD -o tailscale0 -j ACCEPT 2>/dev/null || true
            ip6tables -w -C FORWARD -i tailscale0 -j ACCEPT 2>/dev/null || ip6tables -w -I FORWARD -i tailscale0 -j ACCEPT 2>/dev/null || true

            break
        fi
        sleep 1
    done
}

stop_bfu_daemon() {
    if pgrep -f -- "--socket=$BFU_SOCKET" >/dev/null 2>&1 || [ -S "$BFU_SOCKET" ]; then
        pkill -15 -f -- "--socket=$BFU_SOCKET" 2>/dev/null || true
        k=0
        while [ $k -lt 10 ] && pgrep -f -- "--socket=$BFU_SOCKET" >/dev/null 2>&1; do sleep 0.1; k=$((k+1)); done
        pkill -9 -f -- "--socket=$BFU_SOCKET" 2>/dev/null || true
        rm -f "$BFU_SOCKET"
    fi
}

# Start the Before-First-Unlock daemon from /data/adb/tailsocks/bfu while CE
# storage is still locked. Never touches /data/data/$PKG.
start_bfu_daemon() {
    mkdir -p "$BFU_LOGS_DIR"
    chmod 700 "$BFU_DIR" "$BFU_STATE_DIR" "$BFU_LOGS_DIR" 2>/dev/null || true

    if ! pgrep -f -- "--socket=$BFU_SOCKET" >/dev/null 2>&1; then
        if [ -f "$BFU_LOG_FILE" ]; then
            LOG_SIZE="$(wc -c < "$BFU_LOG_FILE" 2>/dev/null || echo 0)"
            if [ "$LOG_SIZE" -gt 2097152 ] 2>/dev/null; then
                tail -n 500 "$BFU_LOG_FILE" > "$BFU_LOG_FILE.tmp" && mv "$BFU_LOG_FILE.tmp" "$BFU_LOG_FILE"
            fi
        fi
        echo "TailSocks: daemon start (BFU)" >> "$BFU_LOG_FILE"
        (
            export TS_LOGS_DIR="$BFU_LOGS_DIR"
            unset TS_NETROUTE_FILE
            unset TS_TAILDROP_DIR
            umask 022
            set -- --statedir="$BFU_STATE_DIR" --socket="$BFU_SOCKET" --tun="$TUN_MODE"
            [ -n "$TAILSOCKS_SOCKS_ADDR" ] && [ "$TAILSOCKS_SOCKS_ADDR" != "none" ] && set -- "$@" --socks5-server="$TAILSOCKS_SOCKS_ADDR"
            [ -n "$TAILSOCKS_HTTP_ADDR" ] && set -- "$@" --outbound-http-proxy-listen="$TAILSOCKS_HTTP_ADDR"
            nohup "$DAEMON_BIN" "$@" >> "$BFU_LOG_FILE" 2>&1 &
        )
    fi

    for i in $(seq 1 30); do
        if [ -S "$BFU_SOCKET" ] || [ -e "$BFU_SOCKET" ]; then
            chmod 600 "$BFU_SOCKET" 2>/dev/null || true
            chmod 700 "$BFU_STATE_DIR" 2>/dev/null || true
            apply_t1_routing
            break
        fi
        sleep 0.2
    done
}

# Start the normal CE-backed daemon once /data/data/$PKG is unlocked.
start_ce_daemon() {
    LOGS_DIR="$DATA_DIR/logs"
    mkdir -p "$LOGS_DIR"

    # State Directory Resolution:
    # 1. The active profile the app recorded (TAILSOCKS_STATE_DIR), if it holds state
    #    (Android's context.filesDir uses /data/user/0/$PKG while DATA_DIR is /data/data/$PKG)
    # 2. Check default state dir
    # 3. Search for any existing tailscaled.state in states/
    # 4. Fallback to states/root
    STATE_DIR="$DATA_DIR/files/states/default"
    case "$TAILSOCKS_STATE_DIR" in
        "$DATA_DIR"/files/states/*|"/data/user/0/$PKG"/files/states/*)
            [ -f "$TAILSOCKS_STATE_DIR/tailscaled.state" ] && STATE_DIR="$TAILSOCKS_STATE_DIR" ;;
    esac
    if [ ! -f "$STATE_DIR/tailscaled.state" ]; then
        FOUND_STATE="$(find "$DATA_DIR/files/states" -name "tailscaled.state" 2>/dev/null | head -n1)"
        if [ -n "$FOUND_STATE" ]; then
            STATE_DIR="$(dirname "$FOUND_STATE")"
        else
            STATE_DIR="$DATA_DIR/files/states/root"
        fi
    fi
    mkdir -p "$STATE_DIR"

    SOCKET_PATH="$DATA_DIR/files/tailscaled.sock"
    LOG_FILE="$LOGS_DIR/tailscaled.log"
    export TS_LOGS_DIR="${TS_LOGS_DIR:-$LOGS_DIR}"

    # One launcher at a time per socket, and none while a daemon for it runs — the
    # same guard as the app's (RootUtils.launchGuardScript).
    TS_LAUNCH_LOCK="$DATA_DIR/files/root-daemon-launch.lock"
    ts_launch_lock() {
        mkdir "$TS_LAUNCH_LOCK" 2>/dev/null && (set -C; echo $$ > "$TS_LAUNCH_LOCK/pid") 2>/dev/null && return 0
        h=$(cat "$TS_LAUNCH_LOCK/pid" 2>/dev/null)
        b=$(stat -c %Y "$TS_LAUNCH_LOCK" 2>/dev/null) || b=$(date +%s)
        if [ $(($(date +%s) - b)) -le 60 ]; then
            [ -z "$h" ] && return 1
            kill -0 "$h" 2>/dev/null && return 1
        fi
        rm -rf "$TS_LAUNCH_LOCK"
        mkdir "$TS_LAUNCH_LOCK" 2>/dev/null || return 1
        (set -C; echo $$ > "$TS_LAUNCH_LOCK/pid") 2>/dev/null
    }
    TS_LAUNCH=0
    if ts_launch_lock; then
        if pgrep -f -- "--socket=$SOCKET_PATH" >/dev/null 2>&1; then
            stop_bfu_daemon
            rm -rf "$TS_LAUNCH_LOCK"
        else
            TS_LAUNCH=1
        fi
    fi

    # umask 022: received Taildrop files are created 0666 minus umask, and the app
    # must be able to read them while the daemon runs (same line in RootUtils).
    umask 022
    if [ "$TS_LAUNCH" = 1 ]; then
        # Hand off from any BFU daemon started before first unlock: stop it first
        # so its flushed state is intact, then copy back if newer.
        if pgrep -f -- "--socket=$BFU_SOCKET" >/dev/null 2>&1 || [ -S "$BFU_SOCKET" ]; then
            stop_bfu_daemon
            if [ -f "$BFU_STATE_DIR/tailscaled.state" ] && { [ ! -f "$STATE_DIR/tailscaled.state" ] || [ "$BFU_STATE_DIR/tailscaled.state" -nt "$STATE_DIR/tailscaled.state" ]; }; then
                cp -f "$BFU_STATE_DIR/tailscaled.state" "$STATE_DIR/tailscaled.state" && chmod 600 "$STATE_DIR/tailscaled.state"
            fi
        fi

        # Log rotation: if log > 2MB, keep last 500 lines
        if [ -f "$LOG_FILE" ]; then
            LOG_SIZE="$(wc -c < "$LOG_FILE" 2>/dev/null || echo 0)"
            if [ "$LOG_SIZE" -gt 2097152 ] 2>/dev/null; then
                tail -n 500 "$LOG_FILE" > "$LOG_FILE.tmp" && mv "$LOG_FILE.tmp" "$LOG_FILE"
            fi
        fi

        echo "TailSocks: daemon start" >> "$LOG_FILE"

        set -- --statedir="$STATE_DIR" --socket="$SOCKET_PATH" --tun="$TUN_MODE"
        [ -n "$TAILSOCKS_SOCKS_ADDR" ] && [ "$TAILSOCKS_SOCKS_ADDR" != "none" ] && set -- "$@" --socks5-server="$TAILSOCKS_SOCKS_ADDR"
        [ -n "$TAILSOCKS_HTTP_ADDR" ] && set -- "$@" --outbound-http-proxy-listen="$TAILSOCKS_HTTP_ADDR"
        nohup "$DAEMON_BIN" "$@" >> "$LOG_FILE" 2>&1 &
        # The lock is held until the daemon is visible to pgrep: released earlier,
        # another launcher could look in the moment between fork and exec.
        i=0
        while [ $i -lt 30 ] && ! pgrep -f -- "--socket=$SOCKET_PATH" >/dev/null 2>&1; do sleep 0.1; i=$((i+1)); done
        rm -rf "$TS_LAUNCH_LOCK"
    fi

    chmod 644 "$LOG_FILE" 2>/dev/null || true

    # Wait for daemon socket then apply table 53 routing safely
    for i in $(seq 1 30); do
        if [ -S "$SOCKET_PATH" ] || [ -e "$SOCKET_PATH" ]; then
            chmod 666 "$SOCKET_PATH"
            chcon u:object_r:app_data_file:s0 "$SOCKET_PATH" 2>/dev/null || true
            chmod 700 "$STATE_DIR" 2>/dev/null || true
            apply_t1_routing
            break
        fi
        sleep 0.2
    done
}

if ce_unlocked; then
    start_ce_daemon
else
    # FBE device before first unlock (BFU): /data/data/$PKG is encrypted.
    # If the user opted into Direct Boot and a state mirror exists under
    # /data/adb/tailsocks/bfu, bring the tailnet up immediately.
    if [ "$TAILSOCKS_DIRECT_BOOT" = "1" ] && [ -f "$BFU_STATE_DIR/tailscaled.state" ]; then
        start_bfu_daemon
    fi
    # In either case, wait in a detached background shell until the user unlocks
    # once, then start (or hand off to) the normal CE daemon automatically so the
    # device never stays offline after unlock even if OEM restrictions block
    # BootReceiver.
    (
        while ! ce_unlocked; do
            sleep 2
        done
        start_ce_daemon
    ) </dev/null >/dev/null 2>&1 &
fi
