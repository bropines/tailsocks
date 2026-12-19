<p align="center">
  <img src="docs/logo.svg" alt="TailSocks Icon" width="128" height="128" />
</p>

<h1 align="center">TailSocks</h1>

<p align="center">
  <strong>Unofficial Tailscale client for Android — a proxy, a VPN, or root routing</strong>
</p>

<p align="center">
  <strong>English</strong> | <a href="readme_ru.md">Русский</a>
</p>

<table align="center">
  <tr>
    <th>Release</th>
    <th>Downloads</th>
    <th>Tailscale core</th>
    <th>License</th>
    <th>Translated</th>
  </tr>
  <tr>
    <td align="center"><a href="https://github.com/bropines/tailsocks/releases/latest"><img src="https://img.shields.io/github/v/release/bropines/tailsocks?style=for-the-badge&logo=github&logoColor=white&label=&color=2ea44f" alt="Release" /></a></td>
    <td align="center"><a href="https://github.com/bropines/tailsocks/releases"><img src="https://img.shields.io/github/downloads/bropines/tailsocks/total?style=for-the-badge&logo=android&logoColor=white&label=&color=3ddc84" alt="Downloads" /></a></td>
    <td align="center"><a href="https://github.com/tailscale/tailscale/releases/tag/v1.106.7"><img src="https://img.shields.io/badge/v1.106.7-blue?style=for-the-badge&logo=tailscale&logoColor=white" alt="Tailscale core" /></a></td>
    <td align="center"><a href="LICENSE"><img src="https://img.shields.io/badge/BSD_3--Clause-orange?style=for-the-badge" alt="License" /></a></td>
    <td align="center"><a href="https://hosted.weblate.org/engage/tailsocks/"><img src="https://img.shields.io/weblate/progress/tailsocks?server=https%3A%2F%2Fhosted.weblate.org&style=for-the-badge&logo=weblate&logoColor=white&label=" alt="Translated" /></a></td>
  </tr>
</table>

<table align="center">
  <tr>
    <td align="center"><a href="https://github.com/bropines/tailsocks/releases/latest"><img src="https://img.shields.io/badge/⬇_Download_APK-Release-2ea44f?style=for-the-badge&logo=android&logoColor=white" alt="Download Release APK" /></a></td>
    <td align="center"><a href="https://f-droid.org/packages/io.github.bropines.tailscaled/"><img src="https://img.shields.io/badge/Get_it_on-F--Droid-1976d2?style=for-the-badge&logo=f-droid&logoColor=white" alt="Get it on F-Droid" /></a></td>
    <td align="center"><a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/bropines/tailsocks"><img src="https://img.shields.io/badge/Get_it_on-Obtainium-7b5cf5?style=for-the-badge" alt="Get it on Obtainium" /></a></td>
  </tr>
  <tr>
    <td align="center" colspan="3"><a href="https://github.com/bropines/tailsocks/releases"><img src="https://img.shields.io/badge/⬇_All_Releases-GitHub-24292e?style=for-the-badge&logo=github&logoColor=white" alt="All Releases" /></a> <a href="https://boosty.to/pinus"><img src="https://img.shields.io/badge/❤️_Donate-Boosty-f15f2c?style=for-the-badge" alt="Donate on Boosty" /></a></td>
  </tr>
</table>

<p align="center">
  <img src="docs/screenshots/en/hero.webp" alt="TailSocks: the main screen, peers and network check" width="100%" />
</p>

<p align="center">
  <a href="https://bropines.github.io/tailsocks/"><strong>📖 The guide: bropines.github.io/tailsocks</strong></a><br/>
  <sub>Setup, connection modes, files, blocked networks, automation, troubleshooting</sub>
</p>

<p align="center">
  <a href="https://keepandroidopen.org/"><img src="https://img.shields.io/badge/🔓_Keep_Android_Open-supported-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Keep Android Open" /></a><br/>
  <sub>From 2027 Google plans to block apps whose developers it has not verified, even outside Play.</sub>
</p>

---

## Your tailnet, your routing rules

TailSocks started as a way to reach a [Tailscale](https://tailscale.com/) network over **SOCKS5** while keeping Android’s VPN slot free. That’s still how **Proxy mode** works. TailSocks only handles connections you send to its local SOCKS5 or HTTP proxy. You can open your home NAS in a browser and keep your usual VPN, firewall and DNS settings for everything else.

[See how it works with RethinkDNS, AdGuard and NekoBox ↓](#proxy-examples)

TailSocks runs a full Tailscale node on Android phones and, experimentally, Android TV. You can also use **VPN mode** for split or full tunneling, or **Root Mode** for a kernel interface with policy routing. The app shows which peers you reach directly and which use a relay.

---

## ✨ Features

**Connecting** — [connection modes](https://bropines.github.io/tailsocks/connection-modes/)

- **Three modes:** a local SOCKS5/HTTP proxy that needs no VPN permission, a system-wide VPN (TUN), or Root Mode on a real `tailscale0` (experimental).
- **[Exit nodes](https://tailscale.com/kb/1103/exit-nodes), [MagicDNS](https://tailscale.com/kb/1081/magicdns), split DNS** and accepted subnet routes; the proxies can be opened to your Wi-Fi.
- **Blocked networks:** built-in ByeDPI, a control plane proxy, port 443 for the control connection, a start from the saved network map — [details](https://bropines.github.io/tailsocks/censorship/).

**Files and services**

- **[Taildrop](https://tailscale.com/kb/1106/taildrop):** send from any app's Share menu, receive into a folder of your choice — [files](https://bropines.github.io/tailsocks/files/).
- **[Taildrive](https://tailscale.com/kb/1369/taildrive):** share folders, browse other devices' shares, download them in a queue — several files at once — and play films with seeking.
- **[Serve & Funnel](https://tailscale.com/kb/1242/tailscale-serve)** and Tailscale Services (`svc:`), with TLS certificate export.

**Managing**

- **Several accounts**, Headscale, and a main account that cannot be deleted.
- **Remote management (experimental):** manage another device's TailSocks over the tailnet after pairing with a code.
- **Admin console:** the Tailscale API — devices, DNS, users, keys, the policy — behind a biometric lock.
- **Automation:** token-protected broadcasts for Tasker, AppFunctions for assistants on Android 16+, `tailsocks://` links — [automation](https://bropines.github.io/tailsocks/automation/).
- **Backups:** full encrypted backups and per-account exports.

**Using it**

- **An honest main screen:** what is wrong, and the one action that helps.
- **Android TV (experimental):** the same APK, the whole app on a remote, sign-in by QR code.
- **Settings search** in English and Russian, forgiving typos and the wrong keyboard layout.
- **Material 3** themes and dynamic colour, two panes on tablets and foldables, widgets, a Quick Settings tile.
- **Translated** on [Hosted Weblate](https://hosted.weblate.org/engage/tailsocks/).

---

<a name="proxy-examples"></a>

## 🔀 Using TailSocks alongside another VPN

Choose **Proxy** in TailSocks and connect to your tailnet. Copy the SOCKS5 address from **Settings → Local proxies** (default `127.0.0.1:48115`). Keep **one** of the apps below in Android’s VPN slot. Make sure its rules allow TailSocks to reach the network without sending its own traffic back to the proxy.

Each example opens the same home NAS. Replace `nas.example.ts.net` and `100.101.2.3` with your device’s full MagicDNS name and Tailscale IP.

**Test from Termux.** If your NAS serves HTTP on port `8080`, try this with your own hostname. The `socks5h` scheme asks the proxy to resolve the name.

```sh
curl --proxy socks5h://127.0.0.1:48115 http://nas.example.ts.net:8080/
```

### RethinkDNS · Choose by site

Keep [RethinkDNS](https://www.rethinkdns.com/faq) running. In a browser that supports per-site proxy rules, send the NAS hostname to TailSocks over SOCKS5. Enable **proxy DNS** for that rule so TailSocks receives the hostname. Leave other sites on the browser’s default route.

If RethinkDNS also routes traffic through a VPN, choose **Exclude** for **TailSocks** to let it use the underlying network directly. This also takes TailSocks outside RethinkDNS’s DNS and firewall rules. **Bypass DNS & Firewall** can still send traffic through the VPN, so [Netcheck may show the VPN’s NAT and port mapping](https://github.com/bropines/tailsocks/discussions/23#discussioncomment-20528794). Keep the browser in RethinkDNS.

![The browser sends the NAS hostname to TailSocks over SOCKS5. Other sites use RethinkDNS.](docs/routing/rethinkdns-en.svg)

### AdGuard · Choose by app

Add TailSocks as an [outbound SOCKS5 proxy](https://adguard.com/kb/adguard-for-android/solving-problems/outbound-proxy/) in AdGuard. Select the app you use for the NAS and exclude TailSocks itself from AdGuard routing. This applies to the selected app’s other connections too. For access by IP, check [AdGuard’s excluded ranges and DNS settings](docs/ADGUARD.md).

![AdGuard forwards the selected app through TailSocks to the NAS. Other apps keep AdGuard filtering without the proxy.](docs/routing/adguard-en.svg)

### NekoBox · Choose by destination IP

In [NekoBox](https://github.com/MatsuriDayo/NekoBoxForAndroid), add a SOCKS5 profile for TailSocks. Place a rule for `100.101.2.3/32` above broader rules and select that profile as its outbound. Use `100.64.0.0/10` only if you want to match the entire shared IPv4 range, which can include addresses outside your tailnet.

![NekoBox routes one NAS IP through TailSocks. Other destinations follow the existing direct or proxy route.](docs/routing/nekobox-en.svg)

---

## 📸 Screenshots

<table>
  <tr>
    <td width="25%" align="center"><img src="docs/screenshots/en/main.webp" alt="Connected" /><br/><sub>Connected, with a summary of the tailnet</sub></td>
    <td width="25%" align="center"><img src="docs/screenshots/en/main-problem.webp" alt="Relay problem" /><br/><sub>What is wrong, and the one action that helps</sub></td>
    <td width="25%" align="center"><img src="docs/screenshots/en/peers.webp" alt="Peers" /><br/><sub>Peers, pinged all at once</sub></td>
    <td width="25%" align="center"><img src="docs/screenshots/en/netcheck.webp" alt="Network check" /><br/><sub>Home relay and DERP latencies</sub></td>
  </tr>
  <tr>
    <td colspan="2" align="center"><img src="docs/screenshots/en/settings-wide.webp" alt="Settings, two panes" /><br/><sub>Settings side by side on a wide screen</sub></td>
    <td colspan="2" align="center"><img src="docs/screenshots/en/tablet.webp" alt="Tablet" /><br/><sub>Tablets and foldables get two panes</sub></td>
  </tr>
</table>

<sub>Rendered from an invented tailnet by the app's own preview tests — see <a href="scripts/readme_shots.py"><code>scripts/readme_shots.py</code></a>.</sub>

---

## 🚀 Download

Grab the APK from [Releases](https://github.com/bropines/tailsocks/releases/latest), install it from [F-Droid](https://f-droid.org/packages/io.github.bropines.tailscaled/) (built from source, with the same signature, so the two update each other), or add the repository to [Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/bropines/tailsocks). The same APK installs on Android TV. First steps: [getting started](https://bropines.github.io/tailsocks/getting-started/).

Betas of the next version come out as GitHub pre-releases: the app offers them once *Receive beta versions* is on (Settings → Appearance & language), Obtainium once *Include prereleases* is on for it.

> **Supported architectures:** `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`  
> **Minimum Android version:** 7.0 (API 24)

---

## 📚 Documentation

**Using TailSocks:** [bropines.github.io/tailsocks](https://bropines.github.io/tailsocks/).

**Developing it:** [Building](docs/BUILDING.md) · [Architecture](docs/ARCHITECTURE.md) · [Root guide](docs/ROOT.md) · [Serve & Funnel](docs/SERVE_FUNNEL_GUIDE.md) · [Contributing](CONTRIBUTING.md) · [Translating](docs/TRANSLATING.md) · [Roadmap](docs/ROADMAP.md) · [Changelog](CHANGELOG.md)

---

## 🤝 Credits & Acknowledgements

| | |
|-|-|
| **App & Patches** | [Bropines](https://github.com/bropines) — app development, architecture, and the majority of upstream patches |
| **Initial Android Patches** | [Asutorufa](https://github.com/Asutorufa) — original Android networking (`anet`) and network monitor (`netmon`) [patches](https://github.com/Asutorufa/tailscale) that served as a starting point |
| **DPI Bypass** | [hufrea/byedpi](https://github.com/hufrea/byedpi) — local HTTP/SOCKS5 DPI bypass utility |
| **TUN Engine (compatibility)** | [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) — native SOCKS5-to-TUN implementation |
| **Core Engine** | [Tailscale Inc.](https://github.com/tailscale/tailscale) — userspace networking engine (`tsnet`) |
| **AI Assistant** | [Google Gemini](https://gemini.google.com/) — interface development, LocalAPI research, and patch engineering |
| **AI Assistant** | [Claude](https://claude.com/claude-code) by Anthropic, in Claude Code — daemon and bridge fixes (login, network-change handling, the Android 10 crashes), the adaptive layouts, device-free preview screenshots, and the distribution research |

---

## 📜 License

Distributed under the **BSD-3-Clause** License. See [`LICENSE`](LICENSE) for details.

*Tailscale, Taildrop, Taildrive, MagicDNS, and Funnel are trademarks of Tailscale Inc. This project is an independent open-source contribution and is not affiliated with Tailscale Inc.*
