# 🛡️ Using TailSocks DNS with AdGuard

To use TailSocks internal DNS (for `.ts.net` and split-DNS resolution) alongside AdGuard, follow these steps to avoid routing loops and ensure fast resolution.

### 1. Configure TailSocks DNS
*   Open **TailSocks Settings**.
*   In **DNS Settings**, set a **DNS Proxy Listen Address** (e.g., `127.0.0.1:1053`).
*   Ensure the service is **Active**.

### 2. Disable AdGuard Filtering for TailSocks (Crucial!)
To prevent a recursive routing loop (AdGuard -> TailSocks -> AdGuard):
*   Go to AdGuard **App Management**.
*   Find **TailSocks**.
*   **Turn off** "Route traffic through AdGuard" (or "AdGuard protection").

### 3. Configure AdGuard Low-Level Settings
*   Open AdGuard **Settings**.
*   Go to **General Settings** -> **Advanced** -> **Low-level settings**.
*   Find **Fallback upstream servers** (or `dns.fallback_upstream`).
*   Add your TailSocks DNS address on a new line:
    ```text
    127.0.0.1:1053
    ```
*   Find **Fallback domains** (or `dns.fallback_domains`).
*   Add the following patterns to ensure Tailnet domains are resolved via TailSocks:
    ```text
    *.ts.net
    *.YOUR_SPLIT_DOMAIN.site
    ```
    *(Replace `YOUR_SPLIT_DOMAIN.site` with your actual corporate or private domain configured in Tailscale).*
*   **Allow raw Tailnet IPv4 (`100.64.0.0/10`):**
    *   Find **IPv4 ranges excluded from filtering** (or `pref.vpn.ipv4.excluded.routes`).
    *   Remove or comment out `100.64.0.0/10`:
        ```diff
        - 100.64.0.0/10
        + // 100.64.0.0/10
        ```
    *   *Why:* By default, AdGuard excludes CGNAT (`100.64.0.0/10`) from its VPN. Hostnames still work via FakeDNS (`198.18.0.0/15`), but direct connections to `100.x.y.z` (such as KDE Connect or raw IP access) will bypass AdGuard and never reach the TailSocks SOCKS5 proxy.
*   **Allow raw Tailnet IPv6 (`fd7a:115c:a1e0::/48`, optional):**
    *   Find **IPv6 ranges excluded from filtering** (or `pref.vpn.ipv6.excluded.routes`).
    *   By default, AdGuard excludes `f000::/4`, which also covers Tailscale's ULA range (`fd7a:115c:a1e0::/48`). Comment out `f000::/4` and paste the split ranges below instead (copy the block inside `<details>`):
        ```diff
        - f000::/4
        + // f000::/4
        ```

    <details>
    <summary>IPv6 ranges without Tailscale ULA (<code>fd7a:115c:a1e0::/48</code>)</summary>

    ```text
    f000::/5
    f800::/6
    fc00::/8
    fd00::/10
    fd40::/11
    fd60::/12
    fd70::/13
    fd78::/15
    fd7a::/20
    fd7a:1000::/24
    fd7a:1100::/26
    fd7a:1140::/28
    fd7a:1150::/29
    fd7a:1158::/30
    fd7a:115c::/33
    fd7a:115c:8000::/35
    fd7a:115c:a000::/40
    fd7a:115c:a100::/41
    fd7a:115c:a180::/42
    fd7a:115c:a1c0::/43
    fd7a:115c:a1e1::/48
    fd7a:115c:a1e2::/47
    fd7a:115c:a1e4::/46
    fd7a:115c:a1e8::/45
    fd7a:115c:a1f0::/44
    fd7a:115c:a200::/39
    fd7a:115c:a400::/38
    fd7a:115c:a800::/37
    fd7a:115c:b000::/36
    fd7a:115c:c000::/34
    fd7a:115d::/32
    fd7a:115e::/31
    fd7a:1160::/27
    fd7a:1180::/25
    fd7a:1200::/23
    fd7a:1400::/22
    fd7a:1800::/21
    fd7a:2000::/19
    fd7a:4000::/18
    fd7a:8000::/17
    fd7b::/16
    fd7c::/14
    fd80::/9
    fe00::/7
    ```

    </details>

### 4. Connect AdGuard to TailSocks Proxy (Mandatory)
Since TailSocks runs in userspace, resolving a `.ts.net` IP is not enough—AdGuard must also know how to reach that IP. You **must** route the traffic through the SOCKS5 proxy.

#### Option A: Direct Proxy (Simple)
*   In AdGuard, go to **Settings** -> **Proxy**.
*   Add a **SOCKS5 Proxy**: `127.0.0.1:48115` (the default; or your configured port).
*   Enable it for all traffic or use AdGuard's "Proxy applications" rules.
*   If DNS fails with **Route UDP through SOCKS5**, turn that option off and leave the SOCKS5 proxy enabled for TCP. Enable the TailSocks DNS proxy and copy its local address from the DNS proxy card (default `127.0.0.1:1053`) into AdGuard’s DNS server settings. Other UDP traffic will no longer use this SOCKS5 route.
*   A log entry containing `not the port the client announced` points to an incorrect source port in the SOCKS5 request. The message `not the port the client uses` means the source port changed within one association. TailSocks accepts a single sender per association. See [TailSocks #37](https://github.com/bropines/tailsocks/issues/37) and [DnsLibs #288](https://github.com/AdguardTeam/DnsLibs/issues/288).

#### Option B: Chain via Exclave/Rules (Advanced)
If you use a setup like `AdGuard -> Exclave -> TailSocks`, ensure you have a specific routing rule:
*   Route all `*.ts.net` and `100.64.0.0/10` traffic to the TailSocks SOCKS5 proxy.

### 5. FAQ: Internet Routing without an Exit Node
**Question:** If I don't specify an **Exit Node**, where does my traffic go?

**Answer:**
*   **Tailnet Traffic (Internal):** Requests to 100.x.y.z or `*.ts.net` are always routed through the encrypted Tailscale tunnel to your other nodes.
*   **Internet Traffic (Public):** If no Exit Node is selected, the Tailscale daemon simply bridges public requests to your phone's **normal network** (Wi-Fi or 4G/5G). It works like a regular local proxy.
*   **With an Exit Node:** All traffic is encrypted and "shipped" to the Exit Node, making it appear as if you are browsing from that remote machine.

### 6. Verification
Try to ping or open a Tailscale node address (e.g., `my-pc.ts.net`). AdGuard should now forward these specific requests to TailSocks while keeping the rest of your traffic filtered and clean.
