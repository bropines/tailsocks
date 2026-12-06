# TailSocks — instructions for Claude Code sessions

Loaded automatically at the start of every session in this repository. It is a
pointer, nothing more; the substance lives in the files it names.

1. **Read [`agents.md`](agents.md) first.** It is the project mandate:
   architecture, networking and Root Mode rules, the build and patch pipeline,
   UI standards, and the working agreements — including *never* `git push`
   without the author's explicit «пушь».
2. Unreleased work is at the top of [`CHANGELOG.md`](CHANGELOG.md). Extend that
   section in its own style whenever you change behaviour.
3. Plans and leftovers: [`docs/ROADMAP.md`](docs/ROADMAP.md). TUN mode runs on
   the native engine by default — `tailscaled` owns the `VpnService` fd (shipped
   in 4.2.0, the default since 2026-10) — with `hev-socks5-tunnel` kept as the
   compatibility engine. A rebuilt device moves to the running daemon in place
   (patch 24, relaunch as the fallback) and transparent mode carries all traffic
   under Android's lockdown (patch 25); [`docs/NATIVE_TUN_PLAN.md`](docs/NATIVE_TUN_PLAN.md)
   is the design behind it. Taildrive reaches the daemon through its own socket
   (`files/drive.sock`, patch 26; `appctr/drive_client.go`, `core/TaildriveBridge.kt`):
   the app speaks no HTTP and uses no SOCKS5 for it — keep it that way.
4. Building: [`docs/BUILDING.md`](docs/BUILDING.md). Run `appctr/build.sh` after
   any Go or core change, or the APK will not contain it. The core is the
   [`tailsocks-core`](https://github.com/bropines/tailsocks-core) submodule in
   `appctr/tailscale_src` (Tailscale with our changes as commits; "patch NN"
   is the commit `android: NN-name` there).
5. Devices arrive over `adb connect` from the author, who writes in Russian —
   answer in Russian. Never `adb uninstall` without asking.
6. Threat model. The device owner is trusted: what they type — a control or
   Headscale URL, a proxy, ByeDPI flags, a Serve target, a Taildrop folder —
   is configuration, not attacker input, and `http://` to a private network
   (LAN, tailnet `100.64.0.0/10`, `*.ts.net`, `*.local`, this device) is a
   normal setup (`BaseUrlRules.isPrivateHost`). The boundaries that are real
   and stay tight: other apps on the device (FileProvider/SAF document ids,
   exported components, the local listeners and their auth), peers on the
   tailnet (remote management, Taildrop, Taildrive), and the public internet
   (no secret over cleartext there). A new restriction outside these — a
   blocked scheme, range, flag, name or file — is asked about first, and any
   refusal shows its reason; never a silent `null`.
