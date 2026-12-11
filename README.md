# CoreDPC (Enterprise Self-Control & Accountability DPC for Android)

[![Pipeline Status](https://gitlab.com/blockerlab/coredpc/badges/main/pipeline.svg)](https://gitlab.com/blockerlab/coredpc/-/pipelines)
[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![GitLab Release](https://img.shields.io/badge/Releases-v9.1.0-green.svg)](https://gitlab.com/blockerlab/coredpc/-/releases)

**Local-first, zero-telemetry Android Device Owner self-control, DNS/content filter, browser hardener, and tamper-resistant commitment locker.**

**CoreDPC** builds on Android's official **Device Policy Controller (Device Owner)** and Accessibility APIs to enforce protections directly at the OS level—stopping standard uninstalls, force-stops, Private DNS edits, and Settings bypasses with **zero cloud accounts, zero subscriptions, and zero telemetry**.

Part of the open-source **CoreDPC / CoreGuard** ecosystem alongside [CoreGuard for macOS](https://gitlab.com/blockerlab/coreguard-mac) and [CoreGuard for Windows](https://gitlab.com/blockerlab/coreguard-windows), licensed under the **Apache License 2.0**.

---

## Key Features (Product Overview)

### 1. Asymmetric Two-Tier Cooldown Delay Shield
- **Instant Tightening, Delayed Loosening:** Adding domain blocks, turning on SafeSearch, locking DNS filtering, or raising cooldown delays applies **immediately**. Weakening protections, removing blocks, or shortening delays waits out your configured **Cooldown Delay** (`0m`–`48h`) and must be confirmed inside a 30-minute confirmation window once the countdown finishes.
- **Two-Tier Delay Floors:** Keep a short delay for everyday adjustments while enforcing a higher **Minimum Delay Floor** on critical shields (Built-in Filter Pack, Unified DNS, SafeSearch, Accessibility Guard).
- **Optional Emergency Override Passcode:** Rely purely on Cooldown Delay timers, or set an optional SHA-256 backup passcode stored safely with an accountability partner or time-delayed vault (such as `lockbox.pluckeye.net`).

### 2. Unified Filtering DNS (System DoT + Browser DoH) & Captive Portal Assist
- **Synchronized OS & Browser Encrypted DNS:** Automatically pairs **Android System Private DNS** (DNS-over-TLS across every app) with **Browser Secure DNS** (DNS-over-HTTPS across Chrome, Edge, Brave, Cromite, and WebViews).
- **Curated Providers & Custom Resolvers:** Choose CleanBrowsing Family, CleanBrowsing Adult, AdGuard Family, Cloudflare 1.1.1.3 Family, Mullvad Family, Control D Family, or custom DoT/DoH endpoints (such as NextDNS).
- **Shared-Host DoH Bypass Protection:** Blocks whole shared-host DoH endpoints (`doh.cleanbrowsing.org`, `dns.nextdns.io`, `freedns.controld.com`, `dns.google`, `cloudflare-dns.com`, `dns.quad9.net`) in browser `URLBlocklist` whenever Private DNS or Browser DoH is enforced so looser or custom profile-ID DoH paths cannot be abused inside browser tabs—without affecting native DNS resolution or provider dashboards.
- **Hardware-Verified Captive Portal Sign-In Assist:** Detects genuine captive portals via `ConnectivityManager`, grants a temporary sign-in window only when required, and re-locks Private DNS automatically as soon as internet access validates.

### 3. Content, Keyword & Website Scanner (22,300+ Built-In Rules)
- **Built-In Adult, Proxy & AI-NSFW Packs:** Over 22,300+ curated adult domains, performer names, web proxies, AI-NSFW tools, Shorts/Reels filters, Telegram Adult Shield, and anonymous social viewers indexed in O(1) memory, plus auto-syncing remote community lists.
- **Strict Word-Boundary & Safe-Dictionary Scanner:** Matches keywords on strict word boundaries with safe-dictionary exemptions so ordinary English words and system UI labels are not falsely flagged.
- **Unified Allowlists & Audit Log:** Manage custom blocked sites/keywords, subpath allowlist exceptions (`reddit.com/r/learnprogramming`), false-positive ignored words, and trusted productivity apps—plus inspect recent keyword, browser policy (`ERR_BLOCKED_BY_ADMINISTRATOR`), and DNS blocks in the top-bar **Blocked Events Audit Log**.

### 4. Browser & Android System WebView Hardening
- **Multi-Engine SafeSearch & Search Engine Access Control:** Locks strict SafeSearch parameters across Google, Bing, DuckDuckGo, Brave Search, Yahoo, Ecosia, and Qwant, and blocks 720+ alternative/proxy search engines or restricts search exclusively to approved engines.
- **YouTube Restricted Mode, Incognito & History Locks:** Enforces Moderate or Strict YouTube Restricted Mode across browsers and WebViews, disables Incognito/InPrivate tabs, and blocks clearing browsing history.
- **Forced Browser Extensions (Microsoft Edge):** Silently installs and locks extensions (**uBlock Origin**, **Plucky Lite**, **Blocksi**, **AdGuard**, **BlockSite**) in Edge.
- **In-App Mini-Browser (WebView) Protection:** Applies URL blocklists and SafeSearch inside embedded in-app WebViews or automatically closes embedded mini-browsers in selected distraction apps.

### 5. App Controls, Guardian Mode & Banking Watchdog
- **Smart Install Control:** Choose Unrestricted, **Smart Quarantine** (auto-suspends newly installed apps after setup), or **Block All New Installations**.
- **Suspend, Hide & Temporary Unsuspend Leases:** Suspend or hide distracting apps with optional **Temporary Unsuspend Leases** (`5m–180m`) that automatically re-lock when time expires.
- **Guardian Mode (Protected Companion Apps):** Locks companion safety/recovery apps against uninstallation, Force Stop, Clear Storage, special-permission revocation, and battery-optimization tampering.
- **Seamless Banking App Pause:** Includes a temporary banking-app watchdog so strict accessibility shields pause cleanly during verified banking sessions and resume automatically on exit.

### 6. System & Settings Anti-Tamper Armor
- **OS Bypass Locks:** Blocks Safe Mode boot, USB debugging/ADB, factory reset, network settings reset, and hotspot/tethering modifications.
- **Granular Settings Pane Blocking:** Blocks specific Android Settings sub-screens (Private DNS, Developer options, Device admin apps, Proxy, IP settings, Dual apps) and specific in-app UI elements while keeping Wi-Fi, Bluetooth, and everyday Settings usable.
- **Silent Accessibility Auto-Recovery (`<5ms`):** When `WRITE_SECURE_SETTINGS` is provisioned via the installer/ADB, CoreDPC immediately restores its Accessibility Guard if stopped by OEM battery savers.

### 7. Focus Sessions, Kiosk Pinning, Schedules & Daily Quotas
- **Timed App Blocklist & Strict Kiosk Pinning:** Suspend selected distraction apps or pin the device strictly to essential productivity apps for timed commitment blocks.
- **Named Recurring Schedules & Daily Usage Quotas:** Configure day-of-week routines (Bedtime, Work, Study) and per-app daily screen-time budgets (minutes per day).

### 8. Backups, Release Channels & IzzyOnDroid / F-Droid Support
- **Google Drive & Local JSON Backups:** Export/restore full policies cleanly across devices.
- **Two Release Flavors (`com.blockerlab.coredpc`):**
  - **Direct (`CoreDPC-v*-direct.apk`):** Includes verified SHA-256 in-app GitLab Releases updates and full support via Obtainium / `install_coredpc.py` / `.bat` / `.sh`.
  - **IzzyOnDroid / F-Droid (`CoreDPC-v*-fdroid.apk`):** Identical self-control features under Apache 2.0 FOSS, with the in-app self-updater completely disabled/hidden so updates are managed strictly by your F-Droid client (IzzyOnDroid repo, Fastlane metadata under [`fastlane/metadata/android/en-US/`](fastlane/metadata/android/en-US/)).

---

## Privacy & Zero-Telemetry Guarantee

- **100% Local Enforcement:** DNS checks, Accessibility keyword scanning, usage quotas, and Device Owner policies all execute locally on your phone with zero analytics, tracking SDKs, or cloud accounts.
- Optional network connections occur strictly for user-configured DNS resolvers, remote plain-text blocklists (`gitlab.com/blockerlab/coredpc`), or GitLab Release update checks.

---

## Supported Platforms

- **Android 7.0 – Android 16+** provisioned as **Device Owner** via Automated Installer (`Windows`, `macOS`, `Linux`), **QR Code Setup**, or **ADB**.

---

## Allowing & Whitelisting (Websites, Subpages & Apps)

CoreDPC lets you allow entire websites, specific URL subtrees, or keep apps usable while blocking only addictive sections inside them:

### Websites & Specific Subpages
Open **App Shield & Content Filtering → ✅ Allowed Websites, Pages & Ignored Words**:
* **Whole Website**: Enter `wikipedia.org` to allow the entire site.
* **One Section of a Site**: Enter `reddit.com/r/learnprogramming` to allow that section and pages inside it—even when `reddit.com` (or `*`) is blocked.
* **One Exact Video / Page**: Enter `youtube.com/watch?v=dQw4w9WgXcQ` to allow a single page or video while keeping the rest of the site blocked.
* **Block Everything Except This List (`*`)**: Enter `*` under **Blocked Websites**, then list only the sites or sections you want to allow here.
* **Words Blocked by Mistake & Keyword Exemption Toggle**: Enter false-alarm words (e.g. `ualberta.ca`, `chicken breast`) here or tap **Check Log → Allow** in 1 tap—or enable **Skip Blocked-Word Checks on Allowed Pages** to stop keyword scanning on all whitelisted pages.

### Apps & In-App Sections
* **Apps Work Normally by Default**: Apps stay allowed unless added to **App Blocker**, **Schedules**, or **Timed Kiosk** (use **Temporary Unsuspend** for timed breaks).
* **Trusted Apps (Skip Text / Mini-Browser Scanning)**: Add trusted productivity, PDF, note, or coding apps (`Docs`, `Acrobat`, `Gmail`, `Termux`) under **App Shield & Content Filtering → 📱 App Shield & Trusted Apps → 📱 Trusted Apps Exempt from Text Scanner**.
* **Keep App Allowed, Block Distracting Parts Inside It**: Under **App Shield & Content Filtering → 📱 App Shield & Trusted Apps → 🧩 Keep App Allowed, Block Parts Inside It**, keep apps usable while blocking only specific **UI buttons/tabs**, **Android Settings panes**, or distracting **website subpages** (e.g. `reddit.com/r/shorts`).

---

## Installation & Provisioning

### Method 1: Automated Installer Script (Windows, macOS & Linux — USB or Wireless Debugging)

The automated installer scripts in [`scripts/`](scripts/) (also attached to each [GitLab Release](https://gitlab.com/blockerlab/coredpc/-/releases)) handle the entire setup automatically:
* Automatically locates `adb` (or downloads official Google Android Platform-Tools if `adb` is not installed on your computer).
* Supports both **USB Debugging** (USB cable) and **Wireless Debugging** (Android 11+ 6-digit Wi-Fi pairing code or IP:Port).
* Automatically downloads the latest `CoreDPC` release APK from GitLab if not already in the folder.
* Checks for secondary users (Dual Messenger / Secure Folder) and signed-in accounts, guides you through temporary account removal, provisions **Device Owner**, grants `WRITE_SECURE_SETTINGS`, `GET_USAGE_STATS`, and Doze battery exemption, and enables the Accessibility Guard service.

#### Phone Preparation Before Running the Installer:
1. Open **Settings -> About phone** and tap **Build number** 7 times to enable Developer Options.
2. Open **Settings -> Developer options** and enable **USB debugging** (or **Wireless debugging** if connecting over Wi-Fi).
   * *Note for Xiaomi / Redmi / Poco (MIUI & HyperOS)*: In Developer Options, also enable **USB debugging (Security settings)** and **Install via USB**, and turn OFF **Turn on system optimization** (MIUI optimization) at the bottom of Developer Options.
3. Temporarily remove accounts under **Settings -> Accounts** (Android requires zero signed-in accounts at the moment Device Owner is activated; you can add all of your accounts back immediately after the script finishes).

#### Run the Installer (Choose your Operating System):

* **Windows Users (Recommended - No Python or setup needed)**:
  1. Download [`install_coredpc.bat`](https://gitlab.com/blockerlab/coredpc/-/raw/main/scripts/install_coredpc.bat?inline=false) from the repository (or latest release).
  2. Double-click `install_coredpc.bat` (or right-click and select "Open"). If Windows SmartScreen appears, click **More info** -> **Run anyway**.
  * *Why this is easiest for Windows*: Fresh Windows installations do not come with Python installed. The `.bat` installer uses native Windows PowerShell out-of-the-box to automatically fetch ADB platform-tools, download the APK, connect via USB or Wireless Debugging, and provision permissions without needing to install Python or configure environment variables.

* **macOS and Linux Users (One-Line Terminal Command)**:
  Open Terminal and run:
  ```console
  curl -sSL https://gitlab.com/blockerlab/coredpc/-/raw/main/scripts/install_coredpc.sh -o install_coredpc.sh && chmod +x install_coredpc.sh && ./install_coredpc.sh
  ```
  * *Why this is easiest for macOS / Linux*: Modern macOS and Linux distributions have `curl` built-in. This script checks your environment, downloads ADB platform-tools if missing, and completes the setup.

* **Cross-Platform Python Wizard (Any OS with Python 3 installed)**:
  If you already have Python 3 installed on your computer, you can download and run the full interactive wizard directly:
  ```console
  curl -sSL https://gitlab.com/blockerlab/coredpc/-/raw/main/scripts/install_coredpc.py -o install_coredpc.py && python3 install_coredpc.py
  ```
  *(Or run `python3 scripts/install_coredpc.py` from a cloned repository.)*
  * Features an interactive menu with automatic IP and port detection, diagnostics, and guided Wireless Debugging pairing.

### Updates via Obtainium (1-Click Import)

Once CoreDPC is provisioned as Device Owner (using Method 1, 2, or 3 below/above), power users can track and install signed updates directly from GitLab Releases with **[Obtainium](https://obtainium.imranr.dev/)**:

- **[➕ Add CoreDPC to Obtainium (1-Click Redirect)](https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522com.blockerlab.coredpc%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgitlab.com%252Fblockerlab%252Fcoredpc%2522%252C%2522author%2522%253A%2522blockerlab%2522%252C%2522name%2522%253A%2522CoreDPC%2522%252C%2522preferredApkIndex%2522%253A0%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522CoreDPC-.%252A-fdroid%255C%255C%255C%255C.apk%255C%2522%252C%255C%2522fallbackToOlderReleases%255C%2522%253Atrue%252C%255C%2522autoApkFilterByArch%255C%2522%253Afalse%257D%2522%257D)**
- Or import [`obtainium.json`](obtainium.json) manually into Obtainium. It automatically filters releases to `CoreDPC-.*-fdroid\.apk` (`com.blockerlab.coredpc`) so Obtainium manages updates cleanly without duplicating the in-app updater. *(Note: Initial Device Owner activation still requires running one of the setup methods once; Obtainium handles ongoing APK updates afterwards.)*

---

## Migrating from Legacy CoreDPC (`com.afwsamples.testdpc`)

Starting with **`v9.1.0`**, CoreDPC's permanent Android package ID is **`com.blockerlab.coredpc`** so it can coexist cleanly with upstream Google TestDPC on **IzzyOnDroid / F-Droid**.

- **Automatic Zero-Wipe In-App Migration (Android 9+):** Legacy `v9.0.17–v9.0.20` (`com.afwsamples.testdpc`) installations automatically receive the signed **`TestDPC-Policy-Release.apk` v9.1.0 Migration Bridge** first. Open CoreDPC, tap **Migrate Automatically Now**, and confirm **1-Tap Transfer Ownership** — **no factory reset required** and all policies, blocklists, schedules, cooldowns, Panic Lock, Baseline Vault, and Accessibility guards transfer cleanly to `com.blockerlab.coredpc`.
- **Using the Setup Scripts (`install_coredpc.bat` / `.sh` / `.py`):** Running the updated installer against an existing legacy Device Owner device automatically detects `com.afwsamples.testdpc`, installs `com.blockerlab.coredpc`, grants `WRITE_SECURE_SETTINGS` + Usage Access to the new package, launches the 1-Tap Migration Wizard, swaps Accessibility Services atomically, and offers to uninstall the old app cleanly.
- **Android 7 / 8 (`API < 28`):** Android added OS-level `transferOwnership` in Android 9. On Android 7–8, export a Policy Backup JSON, clear Device Owner, provision `com.blockerlab.coredpc`, and import your backup JSON.

---

### Method 2: QR Code Provisioning (Fresh or Factory-Reset Device)

On a brand-new or factory-reset device running Android 7.0+:

1. Turn on the device and stop at the very first **"Welcome / Hi there"** setup screen.
2. **Tap any blank space on the welcome screen 6 times consecutively**.
3. Connect to Wi-Fi when prompted and scan the QR code below with the built-in setup scanner:

<p align="center">
  <img src="qrcode.png" alt="CoreDPC Android Enterprise Provisioning QR Code" width="280">
</p>

#### Provisioning JSON Payload
```json
{
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": "com.blockerlab.coredpc/com.afwsamples.testdpc.DeviceAdminReceiver",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM": "1QzUl9NPvtSaygXhpmULonpyGlSnB8GvDiZabN41ErU",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": "https://gitlab.com/blockerlab/coredpc/-/releases/permalink/latest/downloads/CoreDPC-v9.1.0-direct.apk",
  "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED": true
}
```

---

### Method 3: Manual ADB Commands (USB or Wireless Debugging)

If you already have `adb` installed and prefer running the commands manually:

1. Download `CoreDPC-v<version>-direct.apk` (or `-fdroid.apk` / install from IzzyOnDroid) from [Releases](https://gitlab.com/blockerlab/coredpc/-/releases).
2. Connect via USB cable, or pair via Wireless Debugging:
   ```console
   # Optional: For Wireless Debugging (Android 11+)
   adb pair <PHONE_IP>:<PAIRING_PORT> <6_DIGIT_CODE>
   adb connect <PHONE_IP>:<CONNECTION_PORT>
   ```
3. Install the APK, activate Device Owner, and grant permissions:
   ```console
   adb install -r -d -g CoreDPC-v9.1.0-direct.apk
   adb shell dpm set-device-owner com.blockerlab.coredpc/com.afwsamples.testdpc.DeviceAdminReceiver
   adb shell pm grant com.blockerlab.coredpc android.permission.WRITE_SECURE_SETTINGS
   adb shell appops set com.blockerlab.coredpc GET_USAGE_STATS allow
   adb shell appops set com.blockerlab.coredpc ACCESS_RESTRICTED_SETTINGS allow
   adb shell appops set com.blockerlab.coredpc SYSTEM_ALERT_WINDOW allow
   adb shell dumpsys deviceidle whitelist +com.blockerlab.coredpc
   # Android 13+ only:
   adb shell pm grant com.blockerlab.coredpc android.permission.POST_NOTIFICATIONS
   # Enable Accessibility Guard without clobbering existing enabled services:
   CUR_A11Y=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
   SVC="com.blockerlab.coredpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
   if [ -z "$CUR_A11Y" ] || [ "$CUR_A11Y" = "null" ]; then NEW_A11Y="$SVC"; else NEW_A11Y="$CUR_A11Y:$SVC"; fi
   adb shell settings put secure enabled_accessibility_services "$NEW_A11Y"
   adb shell settings put secure accessibility_enabled 1
   ```

---

## Building from Source

CoreDPC is built using [Bazel](https://bazel.build/):

```console
export ANDROID_HOME=/path/to/android-sdk

# Build all 3 signed release APKs (direct, fdroid, and legacy bridge) + SHA256SUMS.txt
./scripts/build_release_apk.sh --flavor all

# Run automated test suite
bazel test //:PendingChangeTest //:BooleanParserTest //:StringParserTest
```

### Public CI Builds & Release Verification

Every commit to `main` and every `v*` release tag runs an automated test and clean Bazel build in public **[GitLab CI Pipelines](https://gitlab.com/blockerlab/coredpc/-/pipelines)** (`.gitlab-ci.yml`), publishing verified test results, manifest assertions, and build artifacts under `dist/`.

To verify any downloaded release APK against the published checksums and official release signing certificate:

```console
# 1. Verify file SHA-256 against release manifest
sha256sum -c SHA256SUMS.txt

# 2. Verify APK signing certificate SHA-256 equals official CoreDPC release key:
#    d50cd497d34fbed49aca05e1a6650ba27a721a54a707c1af0e265a6cde3512b5
apksigner verify --verbose --print-certs CoreDPC-v9.1.0-fdroid.apk
```

---

## License

This project is open-source software licensed under the [Apache License, Version 2.0](LICENSE).
Based on the Android Open Source Project TestDPC sample (`com.afwsamples.testdpc`), modified and extended under the terms of the Apache 2.0 License.
