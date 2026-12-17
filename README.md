<div align="center">

<img src="assets/images/app_icon.png" width="128" height="128" alt="Ubour Logo" />

# Ubour (عبور)
### Next-Generation Anti-Censorship & Local AdBlock Suite for Android & Windows

[![Latest Release](https://img.shields.io/github/v/release/mohammedjaferalshouha/ubour-vpn?color=10B981&label=Release&logo=github)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-emerald.svg)](LICENSE)
[![CI/CD Build & Test](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/build_release.yml/badge.svg)](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/build_release.yml)
[![Security Scan](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/security_scan.yml/badge.svg)](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/security_scan.yml)
[![CodeQL Analysis](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/codeql.yml/badge.svg)](https://github.com/mohammedjaferalshouha/ubour-vpn/actions/workflows/codeql.yml)
[![Platform: Android](https://img.shields.io/badge/Platform-Android%207.0%2B-blue.svg)](#android-app)
[![Platform: Windows](https://img.shields.io/badge/Platform-Windows%2010%20%2F%2011-0078D6.svg)](#windows-app)
[![Privacy: Zero-Logging](https://img.shields.io/badge/Privacy-100%25%20Local%20%2F%20Zero--Logging-success.svg)](#privacy-security)
[![Knowledge Graph](https://img.shields.io/badge/Architecture-Knowledge%20Graph-8A2BE2.svg)](https://mohammedjaferalshouha.github.io/ubour-vpn/)

**[English](README.md) | [العربية (Arabic)](README.ar.md)**

<br/>

### ⚡ One-Click Direct Downloads (Latest Release — تحميل مباشر بنقرة واحدة)

[![Download Latest Android APK](https://img.shields.io/github/v/release/mohammedjaferalshouha/ubour-vpn?style=for-the-badge&logo=android&logoColor=white&label=Android%20APK%20%28Universal%29&color=3DDC84)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-VPN-Release.apk)
[![Download Latest Windows x64](https://img.shields.io/github/v/release/mohammedjaferalshouha/ubour-vpn?style=for-the-badge&logo=windows&logoColor=white&label=Windows%20x64%20%2864-bit%29&color=0078D6)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-windows-x64.zip)
[![Download Latest Windows x86](https://img.shields.io/github/v/release/mohammedjaferalshouha/ubour-vpn?style=for-the-badge&logo=windows&logoColor=white&label=Windows%20x86%20%2832-bit%29&color=5C2D91)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-windows-x86.zip)
[![Interactive Knowledge Graph](https://img.shields.io/badge/Interactive%20Graph-Explore%20Architecture-8A2BE2?style=for-the-badge&logo=diagram-next&logoColor=white)](https://mohammedjaferalshouha.github.io/ubour-vpn/)
[![All Releases & Archive](https://img.shields.io/badge/All%20Releases-Previous%20Versions%20Archive-orange?style=for-the-badge&logo=github&logoColor=white)](https://github.com/mohammedjaferalshouha/ubour-vpn/releases)

</div>

---

## 📖 Overview & How Ubour Works

**Ubour (عبور)** is an open-source, high-performance censorship circumvention, local ad-blocking, and encrypted tunneling suite built for **Android** and **Windows PC**.

Instead of forcing all your traffic through slow, third-party VPN servers by default, **Ubour** runs directly on your device with flexible modes tailored to your network:

- **Local DPI Circumvention**: Segments TCP/TLS packets and modifies handshake patterns at the local socket/kernel level to bypass Deep Packet Inspection (DPI) censorship without intermediary servers or speed loss.
- **Built-in Local Ad & Tracker Shield**: Integrates 180,000+ blocking rules compiled from **uBlock Origin** and **AdGuard**, filtering ads and trackers locally at the DNS layer before connections leave your device.
- **Smart Cloudflare WARP & VLESS Reality Tunnels**: When a full encrypted tunnel is needed, Ubour provides strict fail-closed **Cloudflare WARP** (with automated fastest-path selection, live server location/latency detection, leak-guarded auto-recovery on network drops, private LAN subnet exclusion, and MASQUE/WireGuard support on Windows) as well as custom **VLESS Reality** endpoints powered by **Sing-box**.
- **Independent DNS & Adaptive IPv6**: Uses neutral standard DNS resolvers (Google DNS, Quad9, AdGuard DNS, Cloudflare DNS) with automatic UDP retry/TCP fallback and intelligent IPv6 handling so IPv4-only networks never stall on dead IPv6 routes.
- **Native Full Speeds**: Direct bypass and local filtering keep 100% of your native ISP bandwidth with minimal latency.

---

## 📸 Screenshots Showcase

<div align="center">
<table>
  <tr>
    <td align="center" width="25%"><b>Main Interface (Connected)</b></td>
    <td align="center" width="25%"><b>Split Tunneling (Excluded)</b></td>
    <td align="center" width="25%"><b>All Apps & Search</b></td>
    <td align="center" width="25%"><b>Settings & Optimization</b></td>
  </tr>
  <tr>
    <td><img src="assets/images/android_main.png" alt="Main Interface" width="100%" /></td>
    <td><img src="assets/images/android_split_tunnel.png" alt="Split Tunneling" width="100%" /></td>
    <td><img src="assets/images/android_all_apps.png" alt="All Apps Search" width="100%" /></td>
    <td><img src="assets/images/android_settings.png" alt="Settings & Battery" width="100%" /></td>
  </tr>
</table>
</div>

---

## 🌟 Detailed Features

<a id="android-app"></a>
### 📱 Android Application (`apk+ublock`)

* **4 Operation Modes**:
  1. *Direct DPI Bypass (100% Speed)*: Pure direct connection using the native **ByeDPI** engine (TCP segmentation, SNI fragmentation, and fake packet injection) without proxy overhead.
  2. *Direct Bypass + AdBlock*: Combines native DPI bypass with the local DNS Ad & Tracker Shield.
  3. *AdBlock Only*: Lightweight battery-saving mode that filters ads and trackers locally without altering packet routing.
  4. *Cloudflare WARP + AdBlock*: Full encrypted Cloudflare WARP tunnel paired with local ad blocking, private LAN exclusion (so local routers and printers keep working normally), and **strict fail-closed leak protection & auto-recovery** (pauses core output during brief physical network drops, seamlessly recovers when connectivity returns, or cleanly stops the VPN after 45s of sustained outage with a notification and in-app alert).
* **⚡ One-Tap Fastest WARP Connect & Smart Endpoint Scanner**:
  * Dedicated **Connect / Switch to Fastest Endpoint** action that probes diverse WARP endpoints and automatically switches to a faster endpoint when available.
  * Full interactive endpoint scanner with background scanning, single-endpoint testing, per-endpoint download speed measurement, cached scan results sorted by speed/latency, and live Cloudflare server location detection (country/city via trace).
  * Displays the active endpoint badge, server location, and live latency directly on the main status view, with per-network endpoint memory across Wi-Fi, Cellular, and Ethernet.
  * Instant **WARP Disconnect Alert Notification** with a one-tap **Reconnect** button if the tunnel drops.
* **Resilient Local AdBlock DNS & Adaptive IPv6**:
  * Over 180,000+ active blocking rules from uBlock Origin and AdGuard.
  * Enhanced `DnsFilterServer` featuring UDP retry, automatic TCP DNS fallback, and smart `AAAA` (IPv6) query handling when the physical network lacks usable global IPv6.
  * Automatic global unicast IPv6 and default IPv6 route detection (`VpnIpv6Helper`) that dynamically configures dual-stack TUN IPv6 routing (`2000::/3`), routes private subnets directly, and blocks port `853` (DoT) leaks to avoid blackholed connections.
* **Background Stability & Battery Optimization Prompt**:
  * Wake/power-lock management and screen/network state monitoring to keep tunnels alive cleanly when the screen turns off.
  * Smart battery exemption prompt (`BatteryPromptReceiver`) with **Approve**, **Ignore**, and **Don't Show Again** controls plus a live status indicator.
* **Split Tunneling with Tabs & Live Search**:
  * Exclude sensitive apps (such as banking apps or government portals like Sanad) so they connect directly outside the VPN.
  * Dedicated **All Apps** and **Excluded Only** tabs with instant search across Arabic names, English names, and package IDs.
* **Custom VLESS Reality, Local Diagnostics & Independent DNS**:
  * Built-in **Sing-box** core (`1.14.9`) supporting custom `vless://` Reality links.
  * Built-in **Diagnostic Log Viewer** in Settings (`DiagnosticLogManager`) with ANSI escape stripping, core-error deduplication, automatic key/token redaction, and explicit Copy / Save / Share actions.
  * Switchable neutral DNS resolvers: Google DNS (`8.8.8.8`), Quad9 (`9.9.9.9`), AdGuard DNS (`94.140.14.14`), and Cloudflare DNS (`1.1.1.1`).
* **Upstream Updates Center & Modern Material 3 UI**:
  * Live version checks against official upstream releases (`sing-box`, `ByeDPI`, and Ubour releases) and one-click filter rule updates.
  * Material 3 interface with dedicated Light and Dark (`values-night`) themes, Arabic (RTL) & English localization, and clean BiDi formatting for endpoints and URLs.
* **Official Production Signing & Automated Verification**:
  * Signed via GitHub Actions encrypted secrets using the official release keystore (V1/V2/V3/V4 schemes) for seamless upgrades over previous official releases.
  * Verified by 53 passing Android unit tests and Android Lint across automated CI/CD.

<a id="windows-app"></a>
### 💻 Windows PC Application (`windows/src/Ubour`)

* **4 Operation Modes**:
  1. *Bypass Only (GoodbyeDPI)*: Direct kernel-level DPI evasion via **WinDivert** with selectable DPI strength levels (`Stable`, `Medium`, `Aggressive`) and native ISP speeds.
  2. *Bypass + AdBlock*: Combines GoodbyeDPI circumvention with local DNS ad and tracker filtering.
  3. *AdBlock Only*: Low-overhead local DNS filtering without packet manipulation.
  4. *Cloudflare WARP*: Multi-protocol encrypted tunnel with selectable transport modes: `Auto (Official)` (MASQUE → WireGuard), `MASQUE (443)` via bundled `usque` v4.2.1 (HTTP/3 QUIC & HTTP/2 TCP+TLS), and `WireGuard` via Wintun & Sing-box.
* **⚡ Smart Fastest Path Selector & Safe Live Switching (`WarpFastestSelector`)**:
  * Dedicated **Connect Fastest** / **Switch to Fastest** button that evaluates both **MASQUE** (HTTP/3 & HTTP/2) and **WireGuard** candidates using a combined latency and throughput quality score.
  * Automatically compares the current active tunnel against faster alternatives and safely restores the previous working connection if switching fails.
* **Real Handshake, MASQUE & Speed WARP Scanner**:
  * Performs real WireGuard handshake probing, MASQUE transport verification, and download speed/location measurements across Cloudflare WARP endpoints and ports (`2408`, `4500`, `1701`, etc.).
* **Leak-Guarded Auto-Reconnect, LAN Exclusion & Watchdog Recovery**:
  * Automatically detects dropped WARP tunnels, enters leak-guarded `RECONNECTING` mode (`StartWarpLeakGuard`) while retrying alternate paths, and cleanly restores normal networking with user notification if all retries fail.
  * Routes local AdBlock DNS queries cleanly over SOCKS5 in MASQUE mode, configures adaptive dual-stack IPv6 DNS (`DnsManager` / `SingboxManager`), excludes private LAN subnets (`ip_is_private`), and rejects DoT (`853`) leaks.
  * Unified Watchdog cleanup (`WatchdogService`) plus system shutdown hooks (`SessionEnding` / process exit) clean up `sing-box`, `usque`, and `WinDivert` and restore pre-session Windows proxy and DNS snapshots even after unexpected termination.
* **Custom Endpoints, Sub-Modes & Local Config**:
  * Configure custom Cloudflare WARP host and port (`WarpEndpointHost`, `WarpEndpointPort`) directly from the UI, switch between *With AdBlock* and *Tunnel Only*, or load a custom local `singbox_warp.json`.
* **Standalone Portable Releases & Auto Updater**:
  * Self-contained portable packages for both `x64` (64-bit) and `x86` (32-bit) Windows with no external runtime installation required.
  * Built-in release updater checking the latest official GitHub release.
* **Rigorous Automated Testing**:
  * Verified by 131 passing Windows unit tests (plus 3 live-network legacy tests skipped offline) across automated CI/CD.

---

## 📦 Direct Downloads & Packages Table (Latest Release)

| Platform | Direct Download Link | Architecture | Type | Status |
| :--- | :--- | :--- | :--- | :--- |
| **Android APK (Latest)** | [📥 **Download Universal APK**](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-VPN-Release.apk) | `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` | Universal Signed Release APK | Verified ✓ |
| **Windows x64 (Latest)** | [📥 **Download Windows x64**](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-windows-x64.zip) | `x64` (64-bit) | Standalone Portable (Win 10/11) | Verified ✓ |
| **Windows x86 (Latest)** | [📥 **Download Windows x86**](https://github.com/mohammedjaferalshouha/ubour-vpn/releases/latest/download/Ubour-windows-x86.zip) | `x86` (32-bit) | Standalone Portable (Win 7/8/10/11) | Verified ✓ |
| **All Releases** | [📚 **View Full Release Archive**](https://github.com/mohammedjaferalshouha/ubour-vpn/releases) | All Platforms | Full Release Changelog & Assets | Complete |

---

## 🛠️ Build & Test Instructions

### Android App
```bash
# Clone the repository
git clone https://github.com/mohammedjaferalshouha/ubour-vpn.git
cd ubour-vpn/apk+ublock

# Run unit tests and lint checks
./gradlew test lint

# Build release APK
./gradlew assembleRelease
```
The output APK is generated at: `app/build/outputs/apk/release/app-release.apk`

> **Release Signing Note:** Production signing keys (`*.jks`, `keystore.properties`) are strictly ignored by `.gitignore` and never committed to the repository. Official releases are signed automatically inside GitHub Actions using encrypted repository secrets so every release preserves the exact same cryptographic signature without exposing private key material.

### Windows PC App
```bash
cd ubour-vpn/windows/src

# Run all Windows unit tests
dotnet test Ubour.Tests/Ubour.Tests.csproj -c Release

# Publish self-contained portable packages
dotnet publish Ubour/Ubour.csproj -c Release -r win-x64 --self-contained true
dotnet publish Ubour/Ubour.csproj -c Release -r win-x86 --self-contained true
```

---

<a id="privacy-security"></a>
## 🔒 Privacy, Security & Signing Integrity

- **Zero Telemetry & Local-Only Diagnostics**: Ubour does not collect, track, or transmit any user browsing history, IP addresses, or DNS queries. Optional on-device diagnostic logs sanitize sensitive keys/tokens and remain strictly local unless explicitly exported by the user.
- **Client-Side Processing**: All packet manipulation and ad filtering happen 100% locally on your device.
- **Protected Release Signing**: The Android release keystore and credentials are excluded from Git via `.gitignore` and injected exclusively at build time through encrypted GitHub Actions secrets.
- **Automated Secret & Security Scanning**: Every push runs `gitleaks` secret leak detection, **CodeQL** static analysis (C#, Java, Kotlin, GitHub Actions), and **Dependabot** dependency monitoring.
- **Security Policy**: Responsible vulnerability disclosure guidelines are documented in [`SECURITY.md`](SECURITY.md).

---

## 🤝 Credits & Acknowledgments

Ubour builds upon outstanding open-source projects:
- **[GoodbyeDPI](https://github.com/ValdikSS/GoodbyeDPI)** by ValdikSS — Windows DPI circumvention utility.
- **[WinDivert](https://github.com/basil00/Divert)** by basil00 — User-mode packet capture and diversion library for Windows.
- **[Wintun](https://www.wintun.net/)** by WireGuard LLC — High-performance TUN driver for Windows.
- **[ByeDPI](https://github.com/hiddify/ByeDPI)** & **[ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid)** by dovecoteescapee & hufrea — Native Android ByeDPI engine.
- **[Sing-box](https://github.com/SagerNet/sing-box)** — Universal proxy platform powering WARP & VLESS Reality.
- **[usque](https://github.com/Diniboy1123/usque)** — Open-source Cloudflare WARP MASQUE engine (MIT License, see [`LICENSE-usque.txt`](LICENSE-usque.txt)).
- **[uBlock Origin](https://github.com/gorhill/uBlock)** by Raymond Hill (gorhill) — Open-source content blocking rules.
- **[AdGuard Filters](https://github.com/AdguardTeam/AdguardFilters)** — Comprehensive ad and tracking protection rulesets.

---

## 📄 License

Distributed under the **MIT License**. See [`LICENSE`](LICENSE) for complete terms.
