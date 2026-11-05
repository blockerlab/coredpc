# CoreDPC (Enterprise Self-Control & Accountability DPC)
=========================================================

**CoreDPC** is an enterprise-grade Android Device Policy Controller (built upon Android Enterprise and TestDPC APIs) designed for digital wellbeing, content filtering, and robust self-control.

By leveraging Android's native **Device Owner (DO)** architecture, CoreDPC enforces protection policies at the OS kernel level—making rules tamper-proof and immune to standard uninstallation, task killing, or settings tampering.

---

## 🚀 Key Features

* **⏱️ Asymmetric Cooldown Delay Shield**:
  * Tightening protections (adding domain blocks, enforcing SafeSearch, enabling DNS) takes effect **immediately**.
  * Loosening protections or reducing delay requires waiting out an enforced **Cooldown Delay** (e.g. 15m, 1h, 12h, 24h, 48h). Once elapsed, an explicit 30-minute confirmation window prevents impulse decisions.
  * **Two-Tier Minimum Delay**: Keep everyday delay short (e.g. 5m) for normal apps while locking critical filters (Adult Pack, DNS, SafeSearch) behind a longer minimum delay floor.

* **🌐 Unified DNS Filtering (DoT & Browser DoH)**:
  * Automatically synchronizes **Android System Private DNS** (DNS-over-TLS across all apps) and **Browser Secure DNS** (DoH across Chrome, Edge, Brave, and WebViews).
  * One-tap curated resolvers: CleanBrowsing Family, CleanBrowsing Adult, AdGuard Family, Cloudflare 1.1.1.3 Family, Mullvad, Control D, and custom NextDNS profiles.
  * **✈️ Public Wi-Fi / Captive Portal Sign-In Assist**: Hardware-verified assist that temporarily resolves portal splash pages without allowing bypass on validated connections.

* **🛡️ Content, Keyword & Website Scanner**:
  * **Built-in Filter (22,300+ Rules)**: Curated adult domains, performer names, proxy services, AI-NSFW tools, and anonymous viewers indexed in $O(1)$ memory.
  * **Zero-False-Positive On-Screen Scanner**: Word-boundary matching prevents accidental blocking of dictionary words (e.g. *home*, *chat*, *document*).
  * **Custom Blocklists & Whitelist**: Block custom domains and keywords, with an allowed whitelist for false positives and 1-tap safe study app exemptions (Docs, Keep, Notion, etc.).
  * **Browser & DNS Block Audit Log**: View blocked events directly from the top-bar `📋 Log` button.

* **🧭 Browser & Android System WebView Hardening**:
  * **Multi-Engine SafeSearch**: Enforces SafeSearch across Google, Bing, DuckDuckGo, Brave Search, Yahoo, Ecosia, and Qwant.
  * **Incognito / Private Mode Lock**: Disables private browsing across Chromium browsers.
  * **Browser History Lock**: Prevents deleting or clearing browsing history.
  * **Enforced Browser Extensions**: Silently provisions and locks extensions (e.g. uBlock Origin, Plucky Lite, Blocksi, AdGuard) into Microsoft Edge.
  * **Smart WebView Shield**: Enforces your URL blocklist and SafeSearch inside embedded in-app WebViews (Reddit, X, news apps).

* **📱 Application Controls & Guardian Mode**:
  * **Smart Installation Mode**: Automatically enforces rules on newly installed apps or blocks unauthorized app installers.
  * **Temporary Unsuspend Leases**: Unsuspend an app with an automatic re-lock timer (e.g. 15m or 30m).
  * **🛡️ Protected Apps (Guardian Mode)**: Root-level armor for companion blockers (e.g. AppBlock, StayFree, NextDNS) against uninstallation, force-stopping, clearing data, or disabling accessibility.

* **🔒 Anti-Tamper & Bypass Prevention**:
  * Blocks Safe Mode boot, USB debugging / ADB, Settings factory reset, network settings resets, and Wi-Fi hotspot / tethering modifications.
  * Blocks specific sensitive Android Settings screens (Private DNS, Developer options, Device admin apps, Proxy, IP settings).
  * **Silent Auto-Recovery**: Automatically restores background accessibility services in < 5ms if killed by OEM battery savers.

* **🎯 Focus Sessions, Schedules & Daily Quotas**:
  * **Timed Blocklist & Strict Kiosk Mode**: Suspend distraction apps or lock the screen to whitelisted productivity tools.
  * **Recurring Routines**: Configure Bedtime, Work, or Study schedules with day-of-week recurrence.
  * **Daily Usage Quotas**: Automatically suspend apps after a maximum daily screen-time limit.

* **💾 Backup & Automatic GitHub Updates**:
  * Export/import device-named JSON configurations to Google Drive or local storage.
  * Built-in silent background updates directly from GitHub releases.

---

## 📲 Provisioning & Installation

### Option 1: QR Code Provisioning (Fresh / Factory-Reset Device — Recommended)

This is the standard Android Enterprise setup method for establishing **Device Owner** status on Android 7.0+:

1. Factory reset your target Android device (or start a new device out of the box).
2. On the first **"Welcome / Hi there"** setup screen, **tap any blank space 6 times consecutively**.
3. The device will launch its built-in Android Enterprise QR code camera scanner.
4. Connect to Wi-Fi if prompted, then scan this QR code:

<p align="center">
  <img src="qrcode.png" alt="CoreDPC Android Enterprise Provisioning QR Code" width="280">
</p>

#### Provisioning Payload
```json
{
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": "com.afwsamples.testdpc/com.afwsamples.testdpc.DeviceAdminReceiver",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM": "1QzUl9NPvtSaygXhpmULonpyGlSnB8GvDiZabN41ErU=",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": "https://github.com/John889/coredpc/releases/download/v9.0.17/CoreDPC-v9.0.17-release.apk",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM": "5Ld4Ny5aoG6n9QfI0q0GWIG61We5UIzGzHyzM4Iwmuw=",
  "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED": true
}
```

---

### Option 2: ADB Setup (No Factory Reset Required)

If your device is already in use, you can provision CoreDPC via a computer with USB debugging (ensure all accounts under **Settings → Accounts** are temporarily removed before running the command, as required by Android):

1. Download the latest release APK from [Releases](https://github.com/John889/coredpc/releases/latest).
2. Install and grant Device Owner via ADB:

```console
adb install -r CoreDPC-v9.0.17-release.apk
adb shell dpm set-device-owner com.afwsamples.testdpc/.DeviceAdminReceiver
adb shell pm grant com.afwsamples.testdpc android.permission.WRITE_SECURE_SETTINGS
adb shell appops set com.afwsamples.testdpc GET_USAGE_STATS allow
```

3. Launch CoreDPC, configure your desired delay and policies, then re-add your personal accounts.

---

## 🛠️ Building from Source

CoreDPC builds with [Bazel](https://bazel.build/):

```console
# Set Android SDK path
export ANDROID_HOME=/path/to/android-sdk

# Build signed release APK
./scripts/build_release_apk.sh

# Run unit and integration tests
bazel test //:PendingChangeTest
```

---

## 📄 License

Licensed under the [Apache 2.0 License](LICENSE).
