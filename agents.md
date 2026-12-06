# TailSocks: Developer Agent Guidelines & Project Mandate

This document contains mandatory rules, architectural principles, engineering standards, and practical instructions for any AI coding assistant (agent) or human developer working with the **TailSocks** repository.

---

## 🏗️ Core Architecture & Tech Stack

TailSocks is a hybrid, multi-layer Android client for Tailscale operating in **userspace-networking mode**:

1. **Core (Go Daemon)**: TailSocks' `tailscaled` from the [`tailsocks-core`](https://github.com/bropines/tailsocks-core) fork (the `appctr/tailscale_src` submodule, branch `tailsocks`; Tailscale v1.106.4 with our changes as commits), compiled as the native shared library `libtailscale.so` (PIE). It is the CLI too: built with upstream's `ts_include_cli` tag, it runs as `tailscale` when its argv[0] is `tailscale` (the link in the data directory, `appctr/daemon.go`) or when `TS_BE_CLI=1` (the Root Mode wrapper). There is no `libtailscale_cli.so` any more; never start the binary under another name with CLI arguments — that is a second daemon.
2. **Bridge (Go/Gomobile)**: The `appctr` module provides JNI bindings (`appctr.Appctr` in Kotlin) and handles LocalAPI v0 communication over Unix Domain Sockets (`tailscaled.sock`).
3. **UI (Kotlin/Compose)**: High-density, no-scroll Material 3 dashboard implemented in Jetpack Compose.
4. **TUN Engine**: System-wide transparent VPN routing, two engines (Settings → TUN → TUN engine; `tun_engine` is stored only when the user picks one, so an absent key means the default — `core/TunRoutes.kt`, `TunEngines`). The **native engine** is the default: `TunVpnService` establishes the tunnel and the bridge relaunches `tailscaled` with `--tun=android-vpn` on the inherited fd, so MagicDNS, split DNS and the exit node come from the daemon itself (patches 17–19, MTU 1280, shipped opt-in in 4.2.0). Its router is a no-op, so the Builder carries what the router would install — the node's addresses, the tailnet ranges, accepted subnet routes rebuilt from LocalAPI status (`TunRoutes`), the default route behind an exit node — and Android fixes those at `establish()`: a change rebuilds the device, and the service's refresh tick (`TunVpnService.rebuildReason`) notices the changes that come from the tailnet. A rebuild on the native engine establishes the new device beside the old one and moves the running daemon onto it in place: the bridge hands the fd over `files/tun-swap.sock` (`SwapNativeTun`, `SCM_RIGHTS`, own UID only) and the engine's `androidvpn.SwapDevice` takes it underneath (patch 24, asked for by the author on 2026-10-22). Any refusal falls back to relaunching the daemon on the new device — keep that fallback; "Rebuild the tunnel in place" (`tun_swap_in_place`, on) turns the swap off. **Transparent mode** (`tun_transparent`: off / lockdown, the default / always; `TunTransparent`): without an exit node the device takes `0.0.0.0/0` and netstack ends the host's TCP/UDP outside the tailnet that no peer routes, dialling it from the daemon (patch 25, `wgengine/netstack/local_egress.go`; the flag travels with the device — `TS_ANDROID_VPN_EGRESS` at launch, the swap request); on hev the SOCKS5 proxy dials it. "lockdown" follows `VpnService.isLockdownEnabled()`, which only the running service can ask. `::/0` stays on request (hev cannot fall back from an unreachable IPv6 after the connect). Never call `VpnService.prepare()` as a check — it takes the slot from another VPN app (`core/VpnConsent.kt`). `hev-socks5-tunnel` (C) is the compatibility engine (`tun_engine=hev`): it owns the device and pushes every packet into the daemon's SOCKS5 port. Keep both working. Switching engines still restarts the daemon by design, and `CallbackRouter` of [`docs/NATIVE_TUN_PLAN.md`](docs/NATIVE_TUN_PLAN.md) is not wanted.
5. **DPI Bypass (JNI/C)**: Native JNI ByeDPI implementation binding to a randomized loopback IP/port in `127.0.0.0/8` upon startup to bypass Control Plane SNI-based DPI.

### Fundamental Architectural Rules:
* **CLI-less Daemon Management**: Management is 100% CLI-less. Communicate exclusively via the Unix Socket (`tailscaled.sock`) using LocalAPI v0. Do not execute shell commands or wrap CLI binaries unless recovering from process lock.
* **Passive Management**: Trust the Tailscale daemon to manage its own lifecycle, policy synchronization, and connectivity recovery. Do not write aggressive, high-frequency configuration loops or watchdog restarts. The only sanctioned recovery paths are the opt-in ones in `core/ServiceWatchdog.kt` (a 15-minute alarm — exact when *Alarms & reminders* is granted, inexact otherwise — that revives a killed service) and the auto-reconnect check in `TailscaledService` (three unhealthy ticks, bounded attempts, never while the daemon waits for login). Both are cancelled by a manual Stop, which is final — never add code that restarts the service after `desired_running` was cleared. A daemon that exits on its own is *not* a Stop: `onDaemonExited` keeps `desired_running` set and lets those two paths decide what happens next; only when neither may act does the service stand down, with a tap-to-reconnect notification.
* **The exit node kill switch is opt-in** (`core/ExitKillSwitch.kt`, patch 31, `appctr/exit_guard.go`): two switches, off by default — proxy and VPN modes (beta), Root Mode (experimental). Off, `tsdial.Dialer.ExitGuard` is nil and every check allows; keep it so. On, anything new that dials or resolves **for the user** goes through `UserDial`, or asks the guard first and hands the direct connection to `ExitGuard.Track` (it must not outlive an exit node being selected); the daemon's own control, DERP and WireGuard traffic never does, or an exit node could not come back. A refusal is always visible (the `tailsocks-exit-guard` health warning, SERVFAIL for DNS).
* **Automation is gated**: `TaskerReceiver` refuses every broadcast until a secret token is configured (`secret` / `token` / `key` extra); all mutating AppFunctions in `appfunctions/TailSocksFunctions.kt` return an error while *Allow External Automation* is off. Keep both checks when adding actions or functions.
* **Root Mode is a guest on the device**: it routes *below* Android's own VPN plumbing, so every rule it writes can outrank another VPN client's. The tiering that keeps that honest is mandatory and is spelled out under *Root Mode Standards* below. Treat peer names and settings fields as untrusted before they reach a root shell (`RootUtils.shQuote`).
* **Stateless Configuration (Reset-then-Apply)**: Every configuration update (Prefs, Serve/Funnel, Virtual Services) must be explicit. For Serve/Funnel, first POST an empty object `{}` to `/localapi/v0/serve/config` (Reset) to clear stale daemon state, then apply the new configuration.
* **Account Isolation**: Strict filesystem and preference separation per profile. Independent accounts store state in `/files/states/{id}/` and preferences in `appctr_{id}`. Full daemon restart and re-initialization is required on profile switch.
* **Tailscale Core Source Auditing**: ALWAYS inspect the core's source (the `appctr/tailscale_src/` submodule; `git log`/`git diff upstream-tag..` there separates Tailscale's code from ours) before modifying Go bridge code or the core. Design solutions based on native Tailscale patterns rather than guessing.

---

## 📡 Networking, DNS & Serve Standards

* **Userspace Mode:** Operates natively in userspace-networking mode without requiring Android's `VpnService` permission, enabling coexistence with system ad-blockers and other VPN apps.
* **DNS Wrapping:** MagicDNS and Split DNS resolution are handled via a custom Go-based DNS server (port 1053) that answers tailnet names from memory and hands every other name — split-DNS routes included — to the daemon's own resolver over LocalAPI (`dns-query`). Public names fall back when the daemon cannot answer: Direct UDP → DNS-over-TCP through SOCKS5 → DoH.
* **Tailscale Services (`svc:`):** Virtual services host named endpoints (e.g. `svc:name`). They require manual approval in the Tailscale Admin Console after creation in the app. L3 TUN mode for virtual IPs is unsupported; use port-specific Serve/Funnel rules.
* **Hostinfo masquerade (patch 06):** by default the daemon tells the coordination server `OS = linux`, `DeviceModel = Tailsocks`. In both modes it says `App = tailsocks` (until 5.3 the masquerade said `tailscale-cli`): every peer receives `App`, and patch 27 puts it into the status, so the app badges the peers that run TailSocks (`PeerData.isTailSocks`). It was added on 2026-05-07 on the belief that the coordinator ignored advertised services from Android nodes; that was never measured, nothing in the client reads these fields for behaviour, and Serve/Funnel work here because of patch 05 (the `!android` build tag on `ipn/localapi/cert.go`), not because of this. *Report the real OS* is a **profile** property (`honest_hostinfo` in `appctr_<id>`, `core/ProfileHostinfo.kt`), chosen when the profile is created — onboarding login step and the *Add account* dialog — and sets `TS_HONEST_HOSTINFO=1` so the daemon reports `OS = android` with the real model, Android version and install source, the way the official client does. It is per profile because **the coordination server binds a node to the OS it registered with** (measured 2026-09-07 on the Redmi: flipping it on a registered node gives health «node OS changed since last connection, was node state copied between devices?», no netmap, no capabilities). The Settings switch therefore changes an unregistered profile freely and, for a registered one (`ProfileHostinfo.isRegistered`: `was_logged_in` or a `NodeID` in the state file), offers a new profile instead; the service surfaces the refusal if it ever happens. Also measured: a node registered as Android from the start receives the same `https`/`funnel` capabilities, gets certificates, serves Funnel from the public internet, and the console names it after the device model. The knob is read at daemon start, so any change restarts the daemon; the root env file carries it too.
* **NAT Traversal:** Monitor NAT connectivity through real-time `InMagicSock` status notifications. Avoid disrupting the `magicsock` engine with unnecessary restarts.
* **Netmap cache (tailscaled 1.104+, `core/NetmapCache.kt`):** the daemon saves the last network map in `<statedir>/profile-data/<profile>/netmap-cache/` and starts from it before control answers — upstream's feature, compiled in (never add `ts_omit_cachenetmap`) and governed by control: only a node granted the `cache-network-maps` attribute writes or reads it. Ours is only the local override, `TS_USE_CACHED_NETMAP=false` from the Settings switch (userspace launch and the root env file alike), the server's verdict read from `Self.CapMap`, and the LocalAPI `clear-netmap-cache` action. Backups leave the cache out. The state directory is the same per-account `files/states/<id>` in every mode; in Root Mode the files are root's until `handStateBackToApp`.

### Root Mode Standards

Root Mode installs policy routing and iptables rules below netd. The full
reference, with the measurements behind it, is [`docs/ROOT.md`](docs/ROOT.md);
these are the rules a change must not break.

* **Three tiers, installed separately.** **T1 — tailnet reachability**: table `53`, two rules at priority 100, the `TAILSOCKS_MARK` mangle chain, the `tailscale0` FORWARD pair, `/etc/hosts` publication. **T2 — default-route capture**: one rule at priority 200 into the daemon's own table `52`, the LAN `throw` routes, the per-app exclusions at priority 190. **T3 — device-wide DNS**: the `TAILSOCKS_DNS` nat chain and its two `nat OUTPUT` hooks.
* **T1 coexists with anything; T2 and T3 have exactly one owner per device.** When another VPN client holds Android's VPN slot, T2/T3 are yielded — entirely, or narrowed to exactly the uids that client bypasses (matched by the netId netd stamps into the mark), with that client's own DNS left alone. The sticky "take the device anyway" override is the only way past this, and it must keep saying what it costs. Never install a device-wide tier without running the coexistence check first.
* **Table `53`, never `1099`.** `1099` is inside netd's per-network table space; it was ours up to 3.5.x and the migration exists only to delete it. Steer by masked fwmark `0x1000000/0x1000000` — never a bare `--set-mark`, which overwrites Android's own fwmark bits.
* **Per-app exclusion is a routing rule, not a mark.** `ip rule … uidrange <uid> goto <netd's lowest priority> priority 190`: the target priority is *discovered* at runtime (`16000` was hardcoded before 4.0.0 and is not universal) and the rule is read back, because the kernel accepts an unresolvable `goto` and then silently skips it. The old `TAILSOCKS_BYPASS` mangle-mark chain is gone and must not return — a mark set in `mangle OUTPUT` arrives after the kernel has already chosen the route and the source address.
* **Device-wide tiers are gated, not assumed.** T2 goes in only once the daemon is *known* to mark its own sockets (`SO_MARK 0x2000000`, patch 16) — otherwise table `52`'s default route swallows the tunnel's own packets. Two witnesses, in order: the probe line in the current run's log, and — when the log is merely silent, which is normal for a boot-started daemon whose start has scrolled away — a check that the running `libtailscale.so` is the binary we ship (`/proc/<pid>/exe` under our `nativeLibraryDir`). Keep both; an explicit negative *from the daemon* still wins, and "cannot tell" still means no priority 200. T3 is armed only while MagicDNS actually answers. Interfaces holding an address inside `100.64.0.0/10` get a `throw` route, so a carrier CGNAT range or a foreign tunnel living there is not captured.
* **The boot script installs the routing half of T1 and nothing else.** At `late_start` there is no `PackageManager`, so it cannot resolve packages to uids and cannot install the exclusions and LAN `throw` routes that make T2/T3 safe — and no other VPN client has started yet, so a coexistence check there would answer "the device is free" every time. `/etc/hosts` publication is not in it either: the MagicDNS host entries are written by `RootUtils.updateRootHosts` from the app's peer-refresh tick, which needs a peer list and therefore an app process. The app installs the rest of T1 and all of T2/T3 on its first `Running` tick. State the cost plainly wherever it matters: with *Keep the connection awake* off, a reboot leaves no exit node and no device-wide MagicDNS until the app is opened, and tailnet *addresses* are reachable while tailnet *names* are not.
* **The boot script starts the daemon the way the app does, from the root-owned env file.** `/data/adb/tailsocks/control_proxy.env` is written by `RootUtils.writeRootEnvFile` on every Root Mode start (the app's own launch and the attach to a boot-started daemon) and carries, besides the proxy and daemon variables, the active profile's state directory, the SOCKS5/HTTP listen addresses, the SOCKS5 credentials and the tunnel mode. The script *parses* it and accepts only `export NAME='value'` lines — every value must go through `shQuote`; an unquoted line is silently dropped, which is how *Ignore other VPNs* reverted after every reboot up to 4.1.0. Both launch paths set the same modes: log 644, socket 666, state directory 700.
* **Chain hygiene.** MARK/DNAT rules go only inside `TAILSOCKS_MARK` / `TAILSOCKS_DNS`; `OUTPUT` carries only the jump into those chains (guarded with `-C`), and `FORWARD` only the `tailscale0` ACCEPT pair.

---

## 🛠️ Build System, Compilation & Patch Pipeline

Modifications to native assets or core logic require executing the build pipeline:

### 1. Compile the Go Core (`appctr`)
When Go code, bridge JNI bindings, or the core are modified:
```bash
cd appctr
bash build.sh
```
*   **The core is a submodule**: `appctr/tailscale_src` is [`bropines/tailsocks-core`](https://github.com/bropines/tailsocks-core), branch `tailsocks` — Tailscale with every TailSocks change as a commit (the former patches 01–42 are the commits `android: NN-name`). `build.sh` builds exactly the commit the submodule names, never edits it, and cross-compiles one native `libtailscale.so` (daemon and CLI, `ts_include_cli`) for 4 target architectures (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`). A fresh clone needs `git submodule update --init --recursive`.
*   **Changing the core**: commit in the submodule (or in the core's own clone), push that branch, then move the submodule here and commit the new pointer. A Tailscale update is a merge of the upstream tag into `tailsocks` there. Up to 6.7.x the core was Tailscale's release archive plus `appctr/patches/`; that pipeline is gone. Never commit compiled binary `.so` files.

### 2. Compile the Android APK
```bash
# Release Build — requires a real keystore; the build refuses to sign with the debug key
KEYSTORE_FILE="$PWD/tailsocks.jks" KEYSTORE_PASSWORD=... \
KEY_ALIAS=... KEY_PASSWORD=... ./gradlew app:assembleRelease

# Debug/Dev Build (application id suffix .dev, no keystore needed)
./gradlew app:assembleDebug
```
*   **The release build refuses two things**: signing with the debug key (all four `KEYSTORE_*` variables are required; keystore `tailsocks.jks` at the repo root), and a stale Go bridge — `verifyGoBridgeFresh` fails the build if `appctr/tmp/appctr.aar` is older than any `appctr/*.go` file or was built from another core commit than the submodule names. Run `appctr/build.sh` after *every* Go or core change; without it an APK does not contain the change.
*   **R8 is on** for release (`isMinifyEnabled`/`isShrinkResources`). Do not introduce reflection-based JSON (use `kotlinx.serialization` via `core/AppJson.kt`), `getIdentifier`, or dynamically named resources — they break silently in a shrunk build.
*   **JNI keep check**: `verifyReleaseNativeMethods` runs after `minifyReleaseWithR8` and before `assembleRelease`/`bundleRelease`; it fails the build if any `external fun` is missing from R8's `seeds.txt` or a native member shows up in `usage.txt`. New `external fun`s need a plain `-keep` for `native <methods>` in `app/proguard-rules.pro`.
*   **Backups are versioned** (`core/BackupFormat.kt`): bump `CURRENT_FORMAT_VERSION` only when the archive layout changes so that older builds can no longer read it; a restore refuses archives from a newer app version or format.

---

## 📂 Project Layout

* [`app/src/main/java/io/github/bropines/tailscaled/`](app/src/main/java/io/github/bropines/tailscaled/) — Kotlin Android source code.
  * [`admin/`](app/src/main/java/io/github/bropines/tailscaled/admin/) — Device & network management via Tailscale Admin API.
  * [`core/`](app/src/main/java/io/github/bropines/tailscaled/core/) — Background services, VPN tunnel, ByeDPI JNI, account storage, tasker receiver.
  * [`ui/`](app/src/main/java/io/github/bropines/tailscaled/ui/) — Jetpack Compose dashboards, settings, serve UI, and dialogs.
* [`appctr/`](appctr/) — Go Gomobile bridge and core engine.
  * [`tailscale_src/`](appctr/tailscale_src/) — The core: the `tailsocks-core` submodule (Tailscale with our commits).

---

## 🎨 UI & UX Standards (Jetpack Compose)

* **Compose Architecture & Material 3**:
  - The UI is built entirely with Jetpack Compose using Material 3 design tokens.
  - Rely on `androidx.compose.material3.*` components (`Card`, `Surface`, `Scaffold`, `ModalBottomSheet`, `AlertDialog`).
  - Colors, shapes, and typography must dynamically adapt via `TailSocksTheme`, which supports multiple presets, AMOLED pure black mode, and dynamic color (`dynamicLightColorScheme` / `dynamicDarkColorScheme`). Use semantic colors (e.g., `MaterialTheme.colorScheme.surfaceContainerHigh`) rather than hardcoded hex values.

* **High-Density 2×4 Grid Dashboard**:
  - The main dashboard ([`MainScreen.kt`](app/src/main/java/io/github/bropines/tailscaled/ui/MainScreen.kt), window layouts in [`MainWindows.kt`](app/src/main/java/io/github/bropines/tailscaled/ui/MainWindows.kt)) utilizes a dense, scroll-free vertical layout encapsulated in a `Column`.
  - Core control is a large `StatusCard` ([`MainStatusCard.kt`](app/src/main/java/io/github/bropines/tailscaled/ui/MainStatusCard.kt)) with `MaterialTheme.shapes.extraLarge` (28.dp) corners serving as the primary connection toggle.
  - Sub-menus are arranged in a 2×4 grid using `Row` components where each `MenuCard` uses `Modifier.weight(1f)` for a precise 2-column distribution.

* **Component & Layout Patterns**:
  - **Top bar**: every screen uses `AppTopBar` ([`ui/AppTopBar.kt`](app/src/main/java/io/github/bropines/tailscaled/ui/AppTopBar.kt)) — title, optional one-line subtitle, back arrow, actions — never a bare `TopAppBar`.
  - **Corners**: three radii, from `MaterialTheme.shapes` ([`ui/theme/Shape.kt`](app/src/main/java/io/github/bropines/tailscaled/ui/theme/Shape.kt)): `small` (8.dp) for badges, tags and chips; `medium` (12.dp) for fields, buttons and rows inside a card or sheet; `large` (16.dp) for cards and banners on the screen background. Pills and bars take `CircleShape`. No literal `RoundedCornerShape(n.dp)`.
  - **Cards & Surfaces**: Extensively use `ElevatedCard` or `Surface` with `MaterialTheme.shapes.large` for list items and configuration containers.
  - **Pull-To-Refresh**: Use Material 3's `PullToRefreshBox` with `rememberPullToRefreshState` for lists requiring manual sync (e.g., Logs, Files). The Peers list is the exception: there a pull at the top brings out the search, and refresh is the top bar's button.
  - **Horizontal Pager**: Use `HorizontalPager` for tabbed views (e.g., Serve/Funnel/Logs in [`ServeActivity.kt`](app/src/main/java/io/github/bropines/tailscaled/ui/ServeActivity.kt)).
  - **Chip-Based Controls**: For mutually exclusive settings (e.g., Serve Mode [Web/TCP], Transport [HTTP/HTTPS]), use `FilterChip` organized in horizontally scrollable rows: `Row(horizontalArrangement = Arrangement.spacedBy(8.dp))`.

* **Dialog & BottomSheet Patterns**:
  - Favor `ModalBottomSheet` (with `rememberModalBottomSheetState(skipPartiallyExpanded = true)`) for quick selections (Exit Nodes, Account Switcher).
  - Use `AlertDialog` for settings, creation forms, and destructive actions. Forms within dialogs should use `OutlinedTextField` and `FilterChip` stacked with `Arrangement.spacedBy(12.dp)`.

* **State Management & Reactivity**:
  - **Local State**: Use `remember { mutableStateOf(...) }` for ephemeral UI state.
  - **Preference Sync**: Use `DisposableEffect` with `SharedPreferences.OnSharedPreferenceChangeListener` to react to global/account preference changes instantly across the app.
  - **Side Effects**: Use `LaunchedEffect` and `CoroutineScope(Dispatchers.IO)` for backend API calls via `Appctr`, returning state to the main thread via `withContext(Dispatchers.Main)`. Never block the UI thread during JNI calls.

* **KISS & DRY Principles**: Keep code simple and reusable. Reuse common utilities in [`Utils.kt`](app/src/main/java/io/github/bropines/tailscaled/core/Utils.kt) and preferences in [`GlobalSettings.kt`](app/src/main/java/io/github/bropines/tailscaled/core/GlobalSettings.kt).

---

## 📝 Versioning & CI/CD Integration

* **The version is [`version.properties`](version.properties)**: `VERSION_NAME` and `VERSION_CODE` (major×1000000 + minor×10000 + patch×100). The release commit bumps both and is tagged `v<VERSION_NAME>`; CI refuses a tag that disagrees, and F-Droid reads the two lines from the tag to find updates. `versionName` is exactly `4.5.2` in a release and `4.5.2-dev` in a debug build; the commit is `BuildConfig.GIT_HASH`, shown in About and in the diagnostics. Builds up to 4.5.1 read `v4.5.1-c76dbb.release`, so version parsing in Kotlin (`core/AppVersion.kt`, `isVersionNewer`) still reads past a `v` prefix and whatever follows the version — all but `-beta.N`.
* **Two channels, told apart by the tag — the procedure is [`docs/RELEASING.md`](docs/RELEASING.md); read it before cutting a release.** A beta is `v5.1.0-beta.N` (N from 1 to 9) with its release's code − 100 + 10×N. CI builds it exactly as it builds a release and publishes it as a pre-release; the in-app updater offers it only with *Receive beta versions* on; F-Droid never sees it. The rule between name and code is written once, in `buildSrc`'s `ReleaseVersion`: Gradle refuses a build that breaks it, and CI runs the same file against the tag. A beta gets no changelog section — the work stays under `[Unreleased]`, which is what its release notes and its "What's new" show. "Beta" is a build; a feature of a stable build whose behaviour may still change is "experimental".
* **Release builds are reproducible — keep them so.** F-Droid rebuilds each release APK and ships ours only if its build matches byte for byte (docs/DISTRIBUTION.md, "Reproducible build"). So: one APK for every channel — never a build-time difference between GitHub and F-Droid; the GitHub updater is gated at run time by `UpdateChannel.selfUpdate()`, and anything new that fetches or installs an APK goes behind it. Nothing in the build may depend on the clock, the checkout path, git state or the runner's defaults (the core is built in `/home/vagrant/build/io.github.bropines.tailscaled` with the pinned Go and NDK). `-PselfUpdate=false` still exists for builders that do not reproduce the release.
* **`tailsocks://` links open screens and nothing else** (`ui/DeepLinks.kt`, handled in `MainActivity.handleIntent`; table in `docs/AUTOMATION.md`). Never let a link change state — that is the token-guarded `TaskerReceiver`'s job. When driving a device, `adb shell am start -a android.intent.action.VIEW -d tailsocks://tailcat` beats tapping through menus.
* **Tailcat runs in the bridge, in the app process** (`appctr/tailcat.go` for connections, `appctr/tailcat_server.go` for this phone as a server, `TailcatService`, `TailcatScreen` — the Tailcat side of `ServeActivity`), not in the daemon: its clients have their own WireGuard engines and network monitors, which find interfaces through the getter in `appctr/netmon_android.go` and are woken on network changes by `netmon.WakePollingMonitors` (patch 21) via `InjectNetworkState`. So anything that reports the network to the bridge must keep doing so with the daemon stopped. The client key is a file (`files/tailcat/client.key`), never a preference. A connection's output goes to its card and to the shared log (category TAILCAT, and logcat); `TC_BIN=<tailcat> go test -run 'TestTailcat(Server)?Live'` in `appctr` exercises both against the real CLI. The server key (`files/tailcat/server.json`) has its relay region fixed, so the address survives restarts. A card's switch is remembered (`enabled`): `TailscaledService` calls `TailcatService.resume` in `startTailscale()` and `suspend` in `stopMe()`.
* **One APK per ABI**: each split carries `VERSION_CODE` + 1–4 (armeabi-v7a, arm64-v8a, x86, x86_64), the universal APK `VERSION_CODE`. `-PtargetAbi=<abi>` and `TS_ABIS=<abi>` build a single ABI.
* **CI builds releases only**: `android.yml` runs on a `v*` tag and on a manual run, never on a push to `main` or a pull request — check a change locally (`./gradlew :app:assembleDebug`) before tagging.
* **CI/CD Checkout depth**: keep `fetch-depth: 0` in GitHub Actions checkouts: the tag check and the commit hash need the history.
* **Changelog Rules**: Track changes in [`CHANGELOG.md`](CHANGELOG.md):
  - Always record new changes under a bumped version header (`## [X.Y.Z] - YYYY-MM-DD`). Do not append changes to an already released or tagged version header.
  - **One terse line per change.** An entry names *what* changed in one sentence of about twenty words at most, under Added / Changed / Fixed / Security. The *why*, the mechanism and the measurements belong in the commit message body — that is where a reader who wants them goes. CI copies the tagged section into the GitHub release notes verbatim, so a long entry is a long release page. Calibrate against the `[4.1.1]` section; the `[4.0.0]` and `[4.1.0]` sections are the style to avoid.
  - Facts only: no discarded experiments, no marketing, no internal names (classes, file paths, constants, resource ids, API payloads).
  - **Two files.** [`CHANGELOG_RU.md`](CHANGELOG_RU.md) is the Russian twin of the recent sections, the text the "What's new" dialog shows in a Russian interface (a version it lacks falls back to English): extend both files together, in the same commit, with the same groups and as many bullets; `ChangelogTest` fails when the newest section or `[Unreleased]` has no counterpart.

---

## 🐙 Development Workflow & Git Standards (WSL / Local)

1. **Professional Code Quality**:
   - Write clean, production-grade, highly maintainable code. Avoid quick hacks, temporary workarounds, or silent error suppression.
2. **Local Iterative Development Cycle**:
   - **Step 1 (Implement)**: Write high-quality code modifications.
   - **Step 2 (Local Commit)**: Make an incremental local commit using Conventional Commit format:
     - `feat(ui): add per-app TUN routing selector`
     - `fix(daemon): resolve ETag synchronization failure in Serve API`
     - `refactor(admin): migrate TailscaleApiClient to OkHttp`
     - `docs: update Russian documentation for v3.1.5`
   - **Step 3 (User Verification)**: Prompt the user to test and verify the build/feature on their device or local environment.
   - **Step 4 (Push Approval)**: never push — see *Working agreements* below.
3. **Skill & Local Artifact Isolation**:
   - Do NOT commit files inside `.agents/`, `.skills/`, `skills-lock.json`, or `.gemini/` directories. Verify that these remain untracked using `git status`.
4. **Devices and how to drive them**:
   - Test devices arrive over `adb connect` from the author: a non-rooted daily phone, a rooted phone (APatch), and a Magisk WSA image (x86_64). Root Mode work can only be verified on the rooted ones.
   - On a release build the app's components are not exported, so `adb shell am start`/`am broadcast` cannot reach them. Two ways in: drive the UI with `uiautomator dump` plus `input tap`, or, on a rooted device, go through a root shell — `su -c 'am start-foreground-service -n io.github.bropines.tailscaled/.core.TailscaledService -a START_ACTION'`.
   - **On WSA prefer the root shell.** `uiautomator dump` there returns `null root node` whenever the Windows-side window is unfocused, so the UI route is unreliable on exactly the image most often used for Root Mode work.
5. **CRITICAL ADB & Data Preservation Rules**:
   - **NEVER execute `adb uninstall` without explicit user permission.**
   - If uninstallation is ever required and explicitly approved by the user, **ALWAYS pass the `-k` flag (`adb uninstall -k <package_name>`)** to preserve the user's state, account profiles, keys, and preferences in internal storage.
   - Never run destructive commands that wipe user data or state without prior confirmation.

---

## 🤖 AI Agent Communication Directives

* **User Language Matching**: Always communicate with the user in **whatever language they write in** (e.g. if the user writes in Russian, respond in clear, professional Russian; if in English, respond in English).
* **Code & Commit Language**: Write all code, logs, inline comments, commit messages, and documentation strictly in **English**.
* **Professional & Minimalist Tone**: Avoid fluff, marketing jargon, or unnecessary adjectives in code, commit logs, and documentation. Focus on factual, concise engineering.
* **Strings**: every new string goes in English to `values/` and in Russian to `values-ru/`; other languages come from Hosted Weblate ([`docs/TRANSLATING.md`](docs/TRANSLATING.md)). A screen with many strings gets its own `strings_<area>.xml`, which also keeps parallel work from colliding in `strings.xml`. `translatable="false"` is only for strings with no language in them — brand and protocol names, addresses, bare formats.
* **Documentation is bilingual**: every user- or contributor-facing document has a Russian twin, wherever it lives and whatever the naming shape — `docs/ROOT.md` / `docs/ROOT_RU.md`, `readme.md` / `readme_ru.md`, `CONTRIBUTING.md` / `CONTRIBUTING_RU.md`. Change one, change the other in the same commit; never leave a twin behind. One deliberate exception: [`docs/NATIVE_TUN_PLAN.md`](docs/NATIVE_TUN_PLAN.md) is an internal design document for unwritten code and stays English-only until the work lands — do not translate it, and mark the link as English-only when a Russian document points at it.

---

## 🤝 Working agreements & handoffs between sessions

* **Never run `git push`** — the author publishes, and only after he has tested the build and said so («пушь» / «все хорошо»). Commit locally as much as you like. Never run any other git command that writes to the remote.
* **Every Go or core change goes through `appctr/build.sh`** before an APK means anything; `verifyGoBridgeFresh` enforces it for releases.
* **Daemon changes are commits in `tailsocks-core`** (branch `tailsocks`), one change per commit, then the submodule pointer moves here. The core's own session or clone may hold work in progress: never push it without the author's «пушь». Never commit compiled `.so` files.
* **Where the work is written down**: `CHANGELOG.md`'s top section is the unreleased work — extend it in its own style whenever you change behaviour. [`docs/ROADMAP.md`](docs/ROADMAP.md) (with its `_RU` twin) carries what is planned and what is left over, including the open Root Mode device verification and the optional-CLI-binary decision. [`docs/NATIVE_TUN_PLAN.md`](docs/NATIVE_TUN_PLAN.md) is the design behind the native engine, which shipped by the short road (4.2.0) and is TUN's default since 2026-10; its fd swap, `CallbackRouter` and `SCM_RIGHTS` stay there for the record and are not wanted. Its research appendix is in `docs/research/`.
* **When you pick up planned work**: read `CHANGELOG.md` (top section), `docs/BUILDING.md`, the plan document, then `git log --oneline -40`. Do not re-derive decisions the document records as decided; if you disagree, say so in the document instead of silently diverging. When a plan is finished or abandoned, update or delete it — a stale brief is worse than none.
