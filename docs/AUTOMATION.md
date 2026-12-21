# ⚡ Tasker & Automation Integration Guide

TailSocks supports comprehensive background automation via **Android Broadcast Intents**. This allows complete control over connections, profiles, exit nodes, DPI bypass, and TUN mode from automation apps like **Tasker**, **MacroDroid**, **Automate**, or **ADB**.

On Android 16+ the same operations are also exposed to on-device assistants through **AppFunctions** (see [Gemini / AppFunctions](#-gemini--appfunctions-android-16) below).

## Network profiles

Open **Network profiles** in Background settings. Add a profile, choose the network type, select trusted exit nodes in order of preference and enable automatic selection for this account. External automation can stay off.

A pinned profile takes precedence on every network. Otherwise an exact Wi-Fi name wins, followed by the connection type, then any network. The first match at each level wins. Android requires precise location access to read Wi-Fi names and may hide the name in the background. Broader rules then apply. Different access points can share a name, so a match cannot establish trust.

After at least 20 seconds offline, TailSocks checks a replacement over the tailnet. Optional automatic return requires a higher-priority node to stay online for at least one minute. The service evaluates these conditions during regular status refreshes, so switching can take longer.

If nothing matches or all candidates are unavailable, the current selection stays in place. Automatic selection suspends automatic fallback to a direct connection. Before the first exit is selected, direct traffic is possible even with Exit Kill Switch enabled. Select an exit before enabling automatic selection if you need that protection. Choosing an exit manually, including None, turns automatic selection off.

The journal keeps up to 50 decisions per account. The ordinary settings export excludes profiles and journal entries. The encrypted full backup includes both. **Test exit node** makes a separate TLS connection through local SOCKS5 to Cloudflare (1.1.1.1) only on request. The test leaves routing unchanged. A failure can also mean the destination itself is blocked.

---

## 🔒 Security & Token Protection

Automation is configured in TailSocks under **Settings → Automation & API**:

* **Allow External Automation:** Master switch. When off, every broadcast is ignored and every mutating AppFunction returns an error.
* **Security Secret Token (required since 4.0.0):** The broadcast receiver is exported with no permission, so without a token any installed app could stop the VPN or reroute your traffic. Since 4.0.0 the receiver **refuses every intent until a token is set**. Use **Generate** to create one and **Copy** to move it into your automation app.

Every intent must carry the token in one of the following string extras (checked in this order): **`secret`**, **`token`**, or **`key`**. The comparison is constant-time; a missing or wrong value is logged and dropped. The token also applies to read-only actions such as `GET_STATUS`.

> If the token is empty you will see `Automation intent rejected: no secret token configured` in logcat and nothing will happen. Set a token instead of turning the check off — there is no way to disable it.

---

## 🎯 Supported Intent Actions

### Target Receiver Specification
* **Package Name:** `io.github.bropines.tailscaled`
* **Component Class:** `io.github.bropines.tailscaled.core.TaskerReceiver` *(optional; recommended on Android 8+, where implicit broadcasts to manifest receivers are not delivered)*
* **Target Type:** Broadcast Receiver
* **Always add:** string extra `secret` (or `token` / `key`) with your token.

### Control Actions

| Action | Short Alias | Extras / Parameters | Description |
|--------|-------------|---------------------|-------------|
| `io.github.bropines.tailscaled.action.CONNECT` | `io.github.bropines.tailscaled.START` | — | Starts the background daemon and connects TailSocks. |
| `io.github.bropines.tailscaled.action.DISCONNECT` | `io.github.bropines.tailscaled.STOP` | — | Disconnects and stops the background daemon. Equivalent to a manual **Stop**: nothing revives the service afterwards (see [Background behaviour](#-background-behaviour)). |
| `io.github.bropines.tailscaled.action.TOGGLE` | `io.github.bropines.tailscaled.TOGGLE` | — | Starts if stopped, stops if running. |
| `io.github.bropines.tailscaled.action.RESTART` | `io.github.bropines.tailscaled.RESTART` | — | Restarts the daemon in place. |
| `io.github.bropines.tailscaled.action.GET_STATUS` | `io.github.bropines.tailscaled.GET_STATUS` | — | Refreshes the widgets / tile state. The resulting `STATUS_CHANGED` broadcast is not visible to other apps (see below). |
| `io.github.bropines.tailscaled.action.SET_EXIT_NODE` | `io.github.bropines.tailscaled.SET_EXIT_NODE` | `exit_node` (String; alias `exit_node_ip`). Tailscale IP of the peer, `best` for the exit node Tailscale recommends right now, or `none` / `disabled` / `off` to clear. | Sets the exit node of the active profile and applies it live if the daemon is running. `best` is resolved once, needs the daemon running, and leaves the exit node unchanged when there is no recommendation. |
| `io.github.bropines.tailscaled.action.SWITCH_ACCOUNT` | `io.github.bropines.tailscaled.SWITCH_ACCOUNT` | `account` (String; aliases `account_id`, `account_name`). Profile ID or name, case-insensitive. | Switches the active profile; the daemon is restarted if it was running. Unknown names are logged and ignored. |
| `io.github.bropines.tailscaled.action.SET_BYEDPI` | `io.github.bropines.tailscaled.SET_BYEDPI` | `enabled` (Boolean, optional), `flags` (String, optional) | Enables/disables the ByeDPI control-plane bypass and/or replaces its flags, then re-applies settings. |
| `io.github.bropines.tailscaled.action.SET_TUN` | `io.github.bropines.tailscaled.SET_TUN` | `enabled` (Boolean, required) | Switches transparent TUN mode on or off and re-applies settings. To enable it, grant VPN consent on the device and turn Root Mode off first. Disabling needs no consent. Ignored without the `enabled` extra. |

Both the long `…action.X` form and the short alias are declared in the manifest and behave identically.

---

## 📡 Automatic Status Broadcasts (Events)

Whenever TailSocks status changes or `GET_STATUS` is requested, TailSocks broadcasts an event intent to **`io.github.bropines.tailscaled.STATUS_CHANGED`** (alias **`io.github.bropines.tailscaled.STATUS`**). The broadcast is scoped to the app's own package (`setPackage`), so it is only delivered to TailSocks' own widgets and Quick Settings tile; **third-party apps such as Tasker cannot receive it**. `GET_STATUS` therefore only refreshes the in-app widgets. To read the state from another app, use the `getStatus()` AppFunction on Android 16+ (see below). For reference, the extras carried by the internal broadcast are:

| Extra Key | Type | Description | Example |
|-----------|------|-------------|---------|
| `running` | Boolean | True if daemon is running | `true` |
| `status` | String | Status text | `"ACTIVE"`, `"STOPPED"`, `"STARTING"` |
| `account` | String | Active profile name | `"Personal"` |
| `account_id` | String | Active profile ID | `"acc_123456"` |
| `exit_node` | String | Active exit node IP | `"100.64.0.1"` |
| `tun_enabled` | Boolean | TUN mode active state | `true` |
| `byedpi_enabled`| Boolean | ByeDPI proxy state | `true` |

---

## 📱 Automation Examples

### 1. MacroDroid / Tasker
* **Target:** Broadcast Receiver
* **Action:** `io.github.bropines.tailscaled.action.CONNECT`
* **Package Name:** `io.github.bropines.tailscaled`
* **Class:** `io.github.bropines.tailscaled.core.TaskerReceiver`
* **Extra 1:** Key: `secret`, Value: `YOUR_TOKEN`

### 2. ADB Command Examples

```bash
# Disconnect (the token is mandatory for every action)
adb shell am broadcast -a io.github.bropines.tailscaled.action.DISCONNECT -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN

# Connect
adb shell am broadcast -a io.github.bropines.tailscaled.action.CONNECT -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN

# Refresh the widgets / tile (the resulting STATUS_CHANGED broadcast stays inside the app)
adb shell am broadcast -a io.github.bropines.tailscaled.action.GET_STATUS -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN

# Set Exit Node / the recommended one / clear it
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_EXIT_NODE -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --es exit_node 100.64.0.1
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_EXIT_NODE -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --es exit_node best
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_EXIT_NODE -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --es exit_node none

# Switch Profile
adb shell am broadcast -a io.github.bropines.tailscaled.action.SWITCH_ACCOUNT -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --es account Work

# Toggle TUN mode / ByeDPI (boolean extras use --ez)
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_TUN -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --ez enabled true
adb shell am broadcast -a io.github.bropines.tailscaled.action.SET_BYEDPI -n io.github.bropines.tailscaled/.core.TaskerReceiver --es secret YOUR_TOKEN --ez enabled true --es flags "-o1 -a1 -r-5+se"
```

---

## 🔗 Links to screens (`tailsocks://`)

A `tailsocks://` link opens a screen of the app and does nothing else — no token, because no link changes a setting or starts anything; that stays with the actions above. `tailcat/add` only fills in a new TailCat connection's editor; saving it is the user's tap.

| Link | Opens |
|---|---|
| `tailsocks://serve` | Serve & Funnel |
| `tailsocks://exitnode` | Exit node picker on the main screen |
| `tailsocks://scan` | QR scanner, over the main screen |
| `tailsocks://tailcat` | TailCat |
| `tailsocks://tailcat/add?cmd=<address or connect command>` | a new TailCat connection, filled in (URL-encode `cmd`) |
| `tailsocks://logs?category=TAILCAT` | Logs on one category (`ALL`, `ERROR`, `CORE`, `TAILSCALE`, `TAILCAT`, …) |
| `tailsocks://settings/<section>` | Settings on a section: `appearance`, `account`, `tunnel`, `proxies`, `dns`, `bypass`, `sharing`, `background`, `backup`, `automation`, `diagnostics`, `advanced`; `theme` and `root` open the theme and Root mode wherever the device keeps them |
| `tailsocks://settings/<section>/<row>` | Settings on one row of a section, brought into view and marked: `tunnel/mode_vpn`, `account/exit_node`, `background/autostart`, `appearance/language`, `bypass/byedpi`, … The rows are the ids of the settings catalogue (`ui/SettingsCatalog.kt`); one that is not on its page right now opens the row that brings it |
| `tailsocks://settings?q=<words>` | Settings with `<words>` typed into their search (URL-encode them): `tailsocks://settings?q=kill%20switch` |
| `tailsocks://peers`, `dns`, `netcheck`, `console`, `files`, `taildrive`, `permissions`, `licenses` | that screen |

```bash
adb shell am start -a android.intent.action.VIEW -d 'tailsocks://logs?category=TAILCAT'
```

**The same links as QR codes.** The app's QR scanner — the main screen's top bar, TailCat's top bar, its empty list and a connection's editor, or `tailsocks://scan` — reads the camera or a picture from the gallery. A `tailsocks://` link it reads opens exactly as if it had been tapped; a TailCat address or connect command opens a new connection's editor, filled in. A TailCat QR code (a card's, or the server's *Connect to this phone*) has two tabs: **Link** — `tailsocks://tailcat/add?cmd=…`, which any phone's camera opens in TailSocks — and **Command**, the `tailcat` lines a computer runs; the scanner reads both. Anything else is only shown, with Copy and, for a web address, Open — nothing in a code is acted on without a tap. The camera permission is asked for when the scanner opens; the gallery needs none.

---

## 🔄 Background behaviour

What happens to the connection when the app is not in the foreground is governed by three settings, all under **Settings → Background & permissions**:

* **Auto-reconnect** (off by default): restarts the daemon when the connection does not come up or drops. Three consecutive unhealthy checks are required before a restart, a daemon waiting for you to sign in is never treated as a failure, and **Restart attempts** caps the number of restarts (0 = unlimited, default 3).
* **Revive service in background** (on by default): an alarm checks every 15 minutes that the service is still alive while you want it running, and starts it again after a background kill (OEM task killers). Turning the switch on offers the "Alarms & reminders" permission, which makes the alarm exact and lets its broadcast start a foreground service from the background; without it the alarm stays inexact and fires later. If the start is refused anyway, the refusal is still written to the log, but you also get a notification that reconnects in one tap, and the next time you open the app it points once at the OEM autostart setting.
* **Keep the connection awake** (off by default): holds a partial wake lock for the whole session so the daemon keeps servicing WireGuard/DERP keepalives in deep sleep. Costs battery. Whether the service starts after a reboot is **Auto-start on Boot**, on the same page.

Two rules hold regardless of these switches:

* **A manual Stop is final.** Stopping from the app, the notification, the Quick Settings tile, a `DISCONNECT` broadcast or the `disconnect` AppFunction clears the desired-running state and cancels the watchdog before any teardown runs. Neither the sticky restart, the 15-minute watchdog nor auto-reconnect revives the service after it.
* **Swiping the app out of Recents keeps the connection.** The service re-requests its own start and re-arms the watchdog, so removing the task does not disconnect you.

---

## 🤖 Gemini / AppFunctions (Android 16+)

TailSocks registers **14 AppFunctions** with the system (`android.app.appfunctions`), so an on-device assistant such as Gemini can control the app in natural language. This requires **Android 16 (API 36) or newer**; on older releases the service is not started and nothing is indexed. Verify registration with `adb shell dumpsys app_function`.

Functions run off the main thread. **All mutating functions obey the *Allow External Automation* switch** — with it off they return `success = false` and the message *"External automation is disabled in TailSocks settings."* The read-only functions always answer. The broadcast token is **not** required for AppFunctions; access is mediated by the system's `BIND_APP_FUNCTION_SERVICE` permission instead.

| Function | Type | Description |
|----------|------|-------------|
| `getStatus()` | read | Connection state, active account, exit node IP, TUN / ByeDPI / MagicDNS / LAN-access flags. |
| `getAvailableExitNodes()` | read | Peers advertised as exit nodes, with online state and which one is active. |
| `getTailnetPeers()` | read | All tailnet peers with name, IP, OS and online state. |
| `getAccounts()` | read | Configured profiles and the active one. |
| `connect(exitNodeIp)` | mutating | Accepts a known exit node IP or `""` to keep the current selection. Rejects `best`, whitespace-only input and unknown IPs before starting. Waits about 6 s after requesting a start and reports success only for `BackendState = Running`. For a recommendation, call `selectExitNode("best")` after connecting. |
| `disconnect()` | mutating | Requests a manual stop. Even if Android accepts the request, `isConnected` may still be true when this returns. |
| `toggle()` | mutating | `disconnect()` if running, otherwise `connect("")`. |
| `selectExitNode(exitNodeIp)` | mutating | Sets the exit node by Tailscale IP (`best` takes the one Tailscale recommends; `off` / `none` / empty clears it) and pushes it to the running daemon. |
| `clearExitNode()` | mutating | Same as `selectExitNode("")`. |
| `switchAccount(accountNameOrId)` | mutating | Switches the active profile by name or ID; restarts the daemon if it was running. |
| `setByeDpi(enabled, flags)` | mutating | Enables/disables the ByeDPI bypass, optionally replacing its flags. |
| `setTunMode(enabled)` | mutating | Enabling requires VPN consent and Root Mode off. Disabling needs no consent. |
| `setAllowLanAccess(enabled)` | mutating | Switches **LAN Access** (binds SOCKS5/HTTP/DNS to `0.0.0.0`). |
| `setMagicDns(enabled)` | mutating | Switches MagicDNS (`accept_dns`). |

If Android refuses a service start, the function returns `success = false`. A profile or setting already saved stays saved. The message distinguishes saving the choice from requesting that the running service apply it.
