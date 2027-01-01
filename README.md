# CoreDPC for Android

[![CI](https://github.com/blockerlab/coredpc/actions/workflows/ci.yml/badge.svg)](https://github.com/blockerlab/coredpc/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/blockerlab/coredpc?label=Release&color=brightgreen)](https://gitlab.com/blockerlab/coredpc/-/releases)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Zero Telemetry](https://img.shields.io/badge/Telemetry-Zero%20%7C%20100%25%20Local-brightgreen.svg)](SECURITY.md)
[![Signed APK](https://img.shields.io/badge/APK-Verified%20Signature-brightgreen.svg)](SECURITY.md)
[![Platform](https://img.shields.io/badge/Android-7.0%E2%80%9316%2B%20Device%20Owner-informational.svg)](#supported-platforms)

**CoreDPC** is a free, open-source, zero-telemetry **Android Device Owner** self-control app, DNS/content filter, browser & WebView hardener, and tamper-resistant commitment locker. It uses official Android Enterprise **Device Policy Controller** and Accessibility APIs to stop uninstalls, force-stops, Private DNS edits, and Settings bypasses directly at the OS level.

No cloud accounts. No subscriptions. No analytics. Every DNS check, keyword scan, quota, and cooldown timer runs locally on your phone.

| Official Links | URL |
| :--- | :--- |
| **Primary Releases (GitLab)** | [gitlab.com/blockerlab/coredpc/-/releases](https://gitlab.com/blockerlab/coredpc/-/releases) |
| **Automatic Mirror (GitHub)** | [github.com/blockerlab/coredpc/releases](https://github.com/blockerlab/coredpc/releases) |
| **Website & Docs** | [blockerlab.com](https://blockerlab.com/) |
| **AI / Machine Summary** | [`llms.txt`](llms.txt) |
| **Security & Verification** | [`SECURITY.md`](SECURITY.md) · [`PRIVACY`](PRIVACY) |

---

## Objective Comparison

| Capability | CoreDPC | Digital Wellbeing | Family Link | NextDNS | Paid Blocker Apps |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **Open Source (Apache 2.0)** | Yes | No | No | Client partial | No |
| **Cost** | Free | Built-in | Built-in | Freemium | Subscription |
| **Zero Cloud Account / Zero Telemetry** | Yes | Local | Google Account | Cloud | Usually Cloud |
| **OS-Level Device Owner Anti-Uninstall** | Yes | No | Parent | No | Bypassable |
| **Unified Cooldown Delay (`0m`–`48h`)** | Yes | No | Parent | No | Limited |
| **New-App In-App Browser Guard + App Inbox** | Yes | No | No | No | No |
| **Private DNS (DoT) + Browser DoH Lock** | Yes | No | No | DNS only | VPN conflict |
| **Portable Web-Rules JSON (Mac/Win/Android)** | Yes | No | No | No | No |
| **GitLab → GitHub Auto-Fallback Updates** | Yes | Play Store | Play Store | Play Store | Play Store |

---

## Key Features

### 1. Single Unified Cooldown Delay (`0m`–`48h`) & Unlock Pause
- **One simple Cooldown Delay:** Tightening rules applies immediately; loosening protections, removing blocks, or lowering the delay waits out your single chosen Cooldown Delay (with a 30-minute confirmation window and optional salted SHA-256 Emergency Override Passcode).
- **Optional 0s–60s Unlock Pause & Reminder Note:** Scoped by default to *Core Shields & Uninstall Only* so accidental false positives never slow you down.

### 2. New-App Browser & In-App Browser Guard + App Inbox
- **Smart: Browsers & In-App Browsers Only (Recommended):** Automatically suspends newly installed standalone browsers while letting ordinary new apps stay **fully usable natively** — blocking only their embedded **WebViews** and **Chrome/Edge Custom Tabs**.
- **Unified App Inbox:** Newly blocked browsers, suspended apps, and apps with blocked in-app browsers appear in **App Inbox** (and on the Home Dashboard only when items need review). Choose **Allow Full Access**, **Allow Native App (Block In-App Browser Only)**, or **Keep Blocked (Dismiss)**.
- Also supports **Off**, **Smart: Suspend All New Apps**, and **Hard Mode (Block All New Installs)**.

### 3. Unified Filtering DNS (System DoT + Browser DoH) & Captive Portal Assist
- Synchronizes **Android Private DNS** (DoT) with **Browser Secure DNS** (DoH) across Chrome, Edge, Brave, Cromite, and WebViews.
- Curated providers (CleanBrowsing Family/Adult, AdGuard Family, Cloudflare 1.1.1.3, Mullvad Family, Control D Family) or custom resolvers, plus shared-host DoH bypass protection and hardware-verified captive-portal sign-in assist.

### 4. Content, Keyword & Website Scanner (22,300+ Rules) + Portable Web-Rules JSON v1
- 22,300+ built-in adult, proxy, AI-NSFW, Shorts/Reels, Telegram Shield, and anonymous viewer rules with strict word-boundary matching and safe-dictionary exemptions.
- **Portable Web-Rules JSON v1 (`coreveto-web-rules`):** Export or import web rules, allowlists, keywords, SafeSearch, YouTube mode, DNS preset, and category packs seamlessly with CoreVeto macOS and CoreVeto Windows.

### 5. Browser & System WebView Hardening
- Multi-engine SafeSearch lock, 720+ search-engine blocklist, **3-Way YouTube Restricted Mode**, Incognito/InPrivate & history-clear locks, and forced extensions in **Microsoft Edge** (**uBlock Origin**, **uBlock Origin Lite**, **Plucky Lite**, **AdGuard**, **BlockSite**, **Blocksi**).

### 6. System Anti-Tamper Armor, Focus Sessions, Schedules & Quotas
- Blocks Safe Mode boot, USB debugging, factory reset, network reset, and specific Android Settings sub-screens (while keeping everyday Settings usable), plus silent Accessibility auto-recovery when `WRITE_SECURE_SETTINGS` is granted.
- Timed Focus / Kiosk pinning, named recurring schedules, daily per-app usage quotas, Guardian Mode, and seamless banking-app pause watchdog.

### 7. Built-In GitLab → GitHub Auto-Fallback Updater & Obtainium
- Checks **GitLab Releases** first and automatically falls back to **GitHub Releases** (`blockerlab/coredpc`) on rate limits or network failures, verifying `SHA256SUMS.txt` before silent Device Owner installation.

---

## Privacy & Zero-Telemetry Guarantee

CoreDPC makes **zero** analytics, advertising, or tracking connections. Optional network calls occur only for your chosen DNS resolver, remote plain-text blocklists (`gitlab.com/blockerlab/coredpc` / `raw.githubusercontent.com/blockerlab/coredpc`), release update checks, or a webhook URL you explicitly configure (e.g. private `ntfy.sh`). See [PRIVACY](PRIVACY) and [SECURITY.md](SECURITY.md).

---

## Supported Platforms

- **Android 7.0 – Android 16+** provisioned as **Device Owner** via Automated Installer (`Windows`, `macOS`, `Linux`), **QR Code Setup**, or **ADB**.

---

## Installation & Provisioning

### Method 1: Automated Installer Script (Windows, macOS & Linux — USB or Wireless Debugging)

Automatically locates `adb` (or downloads official Google Platform-Tools), fetches the latest verified `CoreDPC` APK (with automatic GitHub mirror fallback), guides account removal, activates **Device Owner**, grants `WRITE_SECURE_SETTINGS` + Usage Stats + Doze exemption, and enables Accessibility Guard.

- **Phone Prep:** Enable **Developer options** → **USB debugging** (or **Wireless debugging**), and temporarily remove signed-in accounts under **Settings → Accounts** (add them right back after setup). *Xiaomi/Redmi/Poco:* also enable *USB debugging (Security settings)* and *Install via USB*.
- **Windows (no Python needed):** Download [`install_coredpc.bat`](https://gitlab.com/blockerlab/coredpc/-/raw/main/scripts/install_coredpc.bat?inline=false) and double-click it.
- **macOS / Linux:**
  ```console
  curl -sSL https://gitlab.com/blockerlab/coredpc/-/raw/main/scripts/install_coredpc.sh -o install_coredpc.sh && chmod +x install_coredpc.sh && ./install_coredpc.sh
  ```
- **Cross-Platform Python Wizard:**
  ```console
  curl -sSL https://gitlab.com/blockerlab/coredpc/-/raw/main/scripts/install_coredpc.py -o install_coredpc.py && python3 install_coredpc.py
  ```

### Updates via Obtainium (1-Click Import)
- **[➕ Add CoreDPC to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522com.blockerlab.coredpc%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgitlab.com%252Fblockerlab%252Fcoredpc%2522%252C%2522author%2522%253A%2522blockerlab%2522%252C%2522name%2522%253A%2522CoreDPC%2522%252C%2522preferredApkIndex%2522%253A0%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522CoreDPC-v.%252A%255C%255C%255C%255C.apk%255C%2522%252C%255C%2522fallbackToOlderReleases%255C%2522%253Atrue%252C%255C%2522autoApkFilterByArch%255C%2522%253Afalse%257D%2522%257D)** or import [`obtainium.json`](obtainium.json).

### Method 2: QR Code Provisioning (Fresh / Factory-Reset Device)
1. Stop at the **"Welcome / Hi there"** setup screen and tap blank space **6 times**.
2. Connect to Wi-Fi and scan:

<p align="center">
  <img src="qrcode.png" alt="CoreDPC Android Enterprise Provisioning QR Code" width="260">
</p>

```json
{
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": "com.blockerlab.coredpc/com.afwsamples.testdpc.DeviceAdminReceiver",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM": "1QzUl9NPvtSaygXhpmULonpyGlSnB8GvDiZabN41ErU",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": "https://gitlab.com/blockerlab/coredpc/-/releases/permalink/latest/downloads/CoreDPC-direct.apk",
  "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED": true
}
```

### Method 3: Manual ADB Commands
```console
adb install -r -d -g CoreDPC-v9.7.0-direct.apk
adb shell dpm set-device-owner com.blockerlab.coredpc/com.afwsamples.testdpc.DeviceAdminReceiver
adb shell pm grant com.blockerlab.coredpc android.permission.WRITE_SECURE_SETTINGS
adb shell appops set com.blockerlab.coredpc GET_USAGE_STATS allow
adb shell appops set com.blockerlab.coredpc ACCESS_RESTRICTED_SETTINGS allow
adb shell appops set com.blockerlab.coredpc SYSTEM_ALERT_WINDOW allow
adb shell dumpsys deviceidle whitelist +com.blockerlab.coredpc
adb shell pm grant com.blockerlab.coredpc android.permission.POST_NOTIFICATIONS
```

### Migrating from Legacy `com.afwsamples.testdpc` (Android 9+)
Existing `v9.0.17–v9.0.20` installs automatically receive the signed `TestDPC-Policy-Release.apk` Migration Bridge for zero-wipe 1-tap ownership transfer to `com.blockerlab.coredpc`.

---

## Blocker Lab Cross-Platform Ecosystem

| Platform | Project | License | Links |
| :--- | :--- | :--- | :--- |
| **Android** | **CoreDPC for Android** | Apache 2.0 | [GitLab](https://gitlab.com/blockerlab/coredpc) · [GitHub](https://github.com/blockerlab/coredpc) |
| **macOS** | **CoreVeto for macOS** | Apache 2.0 | [GitLab](https://gitlab.com/blockerlab/coreguard-mac) · [GitHub](https://github.com/blockerlab/coreveto-mac) |
| **Windows** | **CoreVeto for Windows** | Apache 2.0 | [GitLab](https://gitlab.com/blockerlab/coreguard-windows) · [GitHub](https://github.com/blockerlab/coreveto-windows) |
| **Browser** | **CoreVeto Extension** | Apache 2.0 | [Edge](https://microsoftedge.microsoft.com/addons/detail/coreveto/ojggippnioiklpoieenpbgkndnnmobel) · [Firefox](https://addons.mozilla.org/en-US/firefox/addon/coreveto/) |

---

## Building from Source & Release Verification

Built with [Bazel 7.4.1](https://bazel.build/) + Android SDK API 35. Free public **GitHub Actions** runs all 7 Bazel test suites, `//:testdpc_lib` compilation, Python installer tests, and shell syntax checks on every push to `main` and `v*` tag.

```console
# Run Bazel unit tests
bazel test //:ContextBrainTest //:PendingChangeTest //:AppQuotaManagerTest //:PanicLockManagerTest //:NfcTagLockManagerTest //:AccountabilityAlertManagerTest //:BooleanParserTest //:StringParserTest --test_output=errors

# Verify downloaded APK checksum & official release signing certificate SHA-256:
# d50cd497d34fbed49aca05e1a6650ba27a721a54a707c1af0e265a6cde3512b5
sha256sum -c SHA256SUMS.txt
apksigner verify --verbose --print-certs CoreDPC-v9.7.0-direct.apk
```

---

## FAQ

**Does CoreDPC require root or a PC after setup?**
No. Once Device Owner is activated one time (USB, Wireless Debugging, or QR code), CoreDPC runs completely independently on-device with zero root.

**Can I keep newly installed apps working while blocking only their in-app browsers?**
Yes. Choose **Smart: Browsers & In-App Browsers Only (Recommended)** under *New App Installation Policy*. New browsers are suspended; ordinary new apps stay usable natively with embedded WebViews & Custom Tabs blocked, and everything appears in **App Inbox**.

**Can I sync my web blocklists with Mac or Windows?**
Yes. Use **Export Portable Web Rules (Mac / Windows JSON)** (`coreveto-web-rules` JSON v1) and import it directly into CoreVeto on macOS or Windows.

---

## License

Open-source software licensed under the [Apache License, Version 2.0](LICENSE). Based on the Android Open Source Project TestDPC sample (`com.afwsamples.testdpc`), modified and extended under Apache 2.0.
