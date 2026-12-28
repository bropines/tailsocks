#!/bin/bash
set -e

# Check NDK
if [ -z "$ANDROID_NDK_HOME" ]; then
    echo "❌ Error: ANDROID_NDK_HOME is not set! Please export it."
    exit 1
fi

# The core is the tailsocks-core submodule (github.com/bropines/tailsocks-core,
# branch tailsocks): Tailscale with TailSocks' changes as commits. Up to 6.7.x
# it was Tailscale's release archive plus appctr/patches; the fork replaced
# both, so this script only builds what the submodule's commit holds. A change
# to the core is a commit there, then the submodule is moved here.
if [ ! -f tailscale_src/VERSION.txt ]; then
    echo "❌ appctr/tailscale_src is empty. Fetch the core first:" >&2
    echo "   git submodule update --init appctr/tailscale_src" >&2
    exit 1
fi
TS_VERSION="v$(tr -d ' \n\r' < tailscale_src/VERSION.txt)"
TS_COMMIT=$(git -C tailscale_src rev-parse HEAD)
echo "-> Core: tailsocks-core ${TS_COMMIT:0:9} (Tailscale ${TS_VERSION})"

echo "-> Auto-formatting appctr Go files..."
gofmt -w *.go

# Build outputs live in appctr/tmp, never inside the submodule, which has to
# stay exactly the commit it names.
mkdir -p tmp
if [ "$1" == "--clean" ] || [ "$1" == "--force" ]; then
    echo "-> Clean build requested: removing earlier daemon builds."
    rm -f tmp/libtailscale_*.so tmp/libtailscale_*.stamp
fi

# What the daemon is built from: the core's commit, plus any edits not yet
# committed there (work on the core in place). A rebuild relinks when either
# moves; CI and F-Droid always build a clean checkout of the commit.
CORE_DIRTY=$(git -C tailscale_src status --porcelain --untracked-files=normal | sha256sum | cut -d" " -f1)
if [ -n "$(git -C tailscale_src status --porcelain)" ]; then
    echo "⚠️  tailscale_src has uncommitted changes; the build includes them, a release must not."
    CORE_DIRTY="$CORE_DIRTY $(git -C tailscale_src diff HEAD | sha256sum | cut -d" " -f1)"
fi
CORE_STAMP="${TS_COMMIT} ${CORE_DIRTY}"

echo "[2/4] Compiling binaries in PIE mode..."

# The optional workspace applies to the bridge, never to the standalone daemon.
original_work=${GOWORK-}
export GOWORK=off
cd tailscale_src

# The version the daemon reports — `tailscale version`, the status, and the
# admin console through Hostinfo. -buildvcs=false (below) leaves Go no VCS
# information to derive one from, and without these stamps every build called
# itself "1.104.0-ERR-BuildInfo". Shaped like Tailscale's own Android builds:
# x.y.z-t<tailsocks-core commit>-g<this repo's commit>. Both come from the
# commits being built, never the clock, so a rebuild stamps the same. (Run from
# inside the submodule, so this repository's commit is asked of the parent.)
APP_COMMIT=$(git -C .. rev-parse HEAD 2>/dev/null || echo "")
TS_SHORT_VER=${TS_VERSION#v}
VERSION_LDFLAGS="-X tailscale.com/version.shortStamp=${TS_SHORT_VER} -X tailscale.com/version.longStamp=${TS_SHORT_VER}-t${TS_COMMIT:0:9}${APP_COMMIT:+-g${APP_COMMIT:0:9}} -X tailscale.com/version.gitCommitStamp=${TS_COMMIT} -X tailscale.com/version.extraGitCommitStamp=${APP_COMMIT}"

# Let GOTOOLCHAIN fetch whatever the upstream module's `go` directive requires.
# Forcing `-go=1.23` here downgraded the module below what v1.102.1 needs
# (generic type aliases, sync.WaitGroup.Go) and reverted it to the unpruned
# module graph, changing transitive versions from what upstream pinned.
# An environment that already chose — GOTOOLCHAIN=local on an F-Droid builder,
# which provides its own Go and allows no download — keeps its choice.
export GOTOOLCHAIN=${GOTOOLCHAIN:-auto}

# The module graph is settled in the core's commit (go.mod, go.sum, anet
# included), so nothing here rewrites it: building never edits the submodule.
GO_VERSION=$(go version)

TAGS="ts_omit_systray,ts_omit_kube,ts_omit_aws,ts_omit_bird,ts_omit_qrcodes,ts_omit_desktop_sessions,ts_omit_dbus,ts_omit_networkmanager,ts_omit_resolved,ts_omit_sdnotify,ts_omit_tpm,ts_omit_logtail,ts_omit_synology,ts_omit_syspolicy,ts_omit_iptables,ts_omit_tap,ts_omit_linuxdnsfight,ts_omit_captiveportal,ts_omit_completion,ts_omit_completion_scripts,ts_omit_oauthkey,ts_omit_syslog,ts_omit_clientupdate,ts_omit_portlist,ts_omit_capture,ts_omit_debugportmapper,ts_omit_wakeonlan,ts_omit_serviceclientprefs,ts_omit_androidbin,ts_omit_androiddns,ts_omit_connreject"

# Everything below must come out byte for byte the same wherever it is built:
# F-Droid rebuilds the release and ships our APK only if its build matches.
# -trimpath drops the build paths; -buildvcs=false keeps git state out of the
# binaries, since F-Droid edits the tree before building and Go would stamp it
# "modified"; the core version carries the commit's time, not the clock's.
export GOFLAGS=-buildvcs=false

# TS_ABIS picks the ABIs to build, space-separated; all four by default.
# F-Droid builds one APK per ABI and asks for just the one it is packaging.
TS_ABIS=${TS_ABIS:-"armeabi-v7a arm64-v8a x86 x86_64"}

# abi -> GOARCH, clang target, file suffix (gomobile takes android/<GOARCH>)
abi_goarch()  { case $1 in armeabi-v7a) echo arm;; arm64-v8a) echo arm64;; x86) echo 386;; x86_64) echo amd64;; *) return 1;; esac; }
abi_clang()   { case $1 in armeabi-v7a) echo armv7a-linux-androideabi21;; arm64-v8a) echo aarch64-linux-android21;; x86) echo i686-linux-android21;; x86_64) echo x86_64-linux-android21;; esac; }
abi_suffix()  { case $1 in armeabi-v7a) echo arm;; arm64-v8a) echo arm64;; x86) echo x86;; x86_64) echo x86_64;; esac; }

# The NDK names its prebuilt toolchain after the build host; on macOS it is
# darwin-x86_64 on Apple silicon too.
case "$(uname -s)" in
    Darwin) NDK_HOST=darwin-x86_64 ;;
    *) NDK_HOST=linux-x86_64 ;;
esac

GOMOBILE_TARGETS=""
for ABI in $TS_ABIS; do
    GOARCH_ABI=$(abi_goarch "$ABI") || { echo "Unknown ABI in TS_ABIS: $ABI" >&2; exit 1; }
    SUFFIX=$(abi_suffix "$ABI")
    GOMOBILE_TARGETS="${GOMOBILE_TARGETS:+$GOMOBILE_TARGETS,}android/$GOARCH_ABI"
    export CC="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/${NDK_HOST}/bin/$(abi_clang "$ABI")-clang"
    export CGO_ENABLED=1
    if [ "$GOARCH_ABI" = arm ]; then export GOARM=7; else unset GOARM; fi
    # One binary for both roles: ts_include_cli links the CLI into tailscaled,
    # which runs as the CLI when its argv[0] is "tailscale" (or TS_BE_CLI=1) —
    # upstream's own mechanism, cmd/tailscaled/with_cli.go. The two used to be
    # built separately: 39-43 MB per ABI on the device, against 27-30 MB for
    # the one (measured 2026-10-12, 1.104).
    #
    # `go build` cannot tell that the binary is up to date: -buildid= strips the
    # ID it compares, so every run re-linked all four (compilation is cached,
    # the link of a 30 MB binary is not). The stamp is everything the command
    # is given — the core's commit and uncommitted edits, the Go and the C
    # compiler, the flags, the version stamps (this repo's commit among them,
    # so a new commit relinks, as reproducibility needs). --clean starts from
    # nothing.
    OUT="../tmp/libtailscale_${SUFFIX}.so"
    STAMP_FILE="../tmp/libtailscale_${SUFFIX}.stamp"
    DAEMON_LDFLAGS="-s -w -buildid= -checklinkname=0 ${VERSION_LDFLAGS}"
    DAEMON_STAMP=$(printf '%s\n' "$CORE_STAMP" "$GO_VERSION" "$GOFLAGS" "$GOARCH_ABI" "${GOARM:-}" \
        "$CC" "$("$CC" --version 2>/dev/null | head -n 1)" "$TAGS,ts_include_cli" "$DAEMON_LDFLAGS" | sha256sum | cut -d" " -f1)
    if [ -f "$OUT" ] && [ "$(cat "$STAMP_FILE" 2>/dev/null)" = "$DAEMON_STAMP" ]; then
        echo "-> tailscaled [$ABI] is up to date (same sources, compilers and flags); not relinked."
        continue
    fi
    rm -f "$STAMP_FILE"
    echo "-> Compiling tailscaled with the CLI [$ABI]..."
    GOOS=android GOARCH=$GOARCH_ABI go build -v \
        -buildmode=pie \
        -trimpath \
        -tags "$TAGS,ts_include_cli" \
        -ldflags="$DAEMON_LDFLAGS" \
        -o "$OUT" "./cmd/tailscaled"
    echo "$DAEMON_STAMP" > "$STAMP_FILE"
done

cd ..
if [ -n "$original_work" ]; then export GOWORK="$original_work"; else unset GOWORK; fi

echo "[3/4] Building appctr.aar (Gomobile Bridge)..."
GIT_HASH=$(git rev-parse --short=7 HEAD 2>/dev/null || echo "dev")
BUILD_TIME=$(TZ=UTC git log -1 --format=%cd --date=format-local:%Y-%m-%d_%H%M%S 2>/dev/null || echo "unknown")
FULL_CORE_VER="${TS_VERSION}-${GIT_HASH}-${BUILD_TIME}"

mkdir -p tmp
unset CC GOARM
GOWORK=off go mod tidy
gomobile bind -ldflags="-s -w -buildid= -checklinkname=0 -X appctr.coreVersion=${FULL_CORE_VER} ${VERSION_LDFLAGS}" -trimpath -target="$GOMOBILE_TARGETS" -androidapi 21 -tags "$TAGS" -o tmp/appctr.aar -v .
# Which core the bridge and the daemons were built from: Gradle refuses a
# release whose submodule has since moved (verifyGoBridgeFresh).
echo "$TS_COMMIT" > tmp/core.commit
go list -m -f '{{if .Replace}}local{{else}}pinned{{end}}' github.com/bropines/tailshare > tmp/tailshare.source

echo "[4/4] Copying binaries to jniLibs..."
for ABI in $TS_ABIS; do
    SUFFIX=$(abi_suffix "$ABI")
    mkdir -p "../app/src/main/jniLibs/$ABI"
    cp "tmp/libtailscale_${SUFFIX}.so" "../app/src/main/jniLibs/$ABI/libtailscale.so"
    # jniLibs is not tracked, so a checkout built before the CLI moved into the
    # daemon still holds the old separate binary, and Gradle would package it.
    rm -f "../app/src/main/jniLibs/$ABI/libtailscale_cli.so"
done

echo "✅ Done! Ready to assemble APK."
