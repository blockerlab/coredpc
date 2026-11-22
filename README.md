# CoreDPC (Enterprise Self-Control & Accountability DPC)

**CoreDPC** is an enterprise-grade Android Device Policy Controller (built upon Android Enterprise and TestDPC APIs) designed for digital wellbeing, content filtering, and self-control.

By leveraging Android's native **Device Owner (DO)** architecture, CoreDPC enforces protection policies at the OS level, making rules tamper-resistant and protected against standard uninstallation, force-stopping, or settings bypasses.

---

## Key Features

* **Asymmetric Cooldown Delay Shield**
  * Tightening protections (adding domain blocks, enforcing SafeSearch, enabling DNS filtering, or increasing the delay) takes effect **immediately**.
  * Loosening protections or reducing the delay requires waiting out your configured **Cooldown Delay** (e.g. 5m, 15m, 1h, 6h, 12h, 24h, 48h). Once the countdown finishes, you have a 30-minute confirmation window to apply the change before the request expires automatically.
  * **Minimum Delay for Critical Protections (Two-Tier Delay)**: Keep your everyday delay short (e.g. 0m or 5m) for normal app adjustments while enforcing a longer minimum delay floor on critical filters (Built-in Filter Pack, Unified DNS, SafeSearch, Accessibility Guard).
  * **Emergency Override Passcode (Optional Backup)**: Rely purely on the Cooldown Delay, or optionally set a SHA-256 hashed backup passcode stored in a time-delayed vault (such as `lockbox.pluckeye.net`) or with a trusted person.

* **Unified DNS Filtering (System DoT & Browser DoH)**
  * Automatically synchronizes **Android System Private DNS** (DNS-over-TLS across all apps) and **Browser Secure DNS** (DNS-over-HTTPS across Chrome, Edge, Brave, Cromite, and WebViews).
  * Curated presets: CleanBrowsing Family, CleanBrowsing Adult, AdGuard Family, Cloudflare 1.1.1.3 Family, Mullvad Family, Control D Family, or any custom DoT/DoH resolver (such as NextDNS).
  * **Public Wi-Fi / Captive Portal Sign-In Assist**: Hardware-verified portal check (`ConnectivityManager`) that only activates when a network genuinely requires captive portal sign-in and immediately re-locks your DNS filter as soon as internet access validates.

* **Content, Keyword & Website Scanner**
  * **Built-in Keyword & Domain Filter (22,300+ Rules)**: Curated adult domains, performer names, web proxies, AI-NSFW tools, and anonymous social viewers indexed in O(1) memory. Configurable to block built-in domains either as URL visits only or as on-screen keywords across apps.
  * **Word-Boundary On-Screen Scanner**: Matches on strict word boundaries with safe-dictionary filtering so normal English words and system UI labels are never falsely blocked.
  * **Unified Custom Blocklists & Whitelist**: Manage custom blocked websites, custom on-screen keywords, whitelisted domains/words, and safe/study app exemptions (Google Docs, Keep, Notion, Anki, etc.).
  * **Blocked Events Audit Log**: Accessible from the top Action Bar (`Log` button) to inspect recent keyword, website, browser policy (`ERR_BLOCKED_BY_ADMINISTRATOR`), and DNS (`NXDOMAIN`) blocks.

* **Browser & Android System WebView Hardening**
  * **Multi-Engine SafeSearch**: Enforces SafeSearch in browsers and blocks SafeSearch-Off URL parameters across Google, Bing, DuckDuckGo, Brave Search, Yahoo, Ecosia, and Qwant.
  * **Search Engine Access Control**: Block 720+ alternative/proxy search engines or restrict search strictly to approved engines.
  * **YouTube Restricted Mode**: Enforces Moderate or Strict YouTube Restricted Mode across browsers and WebViews.
  * **Incognito & History Locks**: Disables Incognito/InPrivate tabs and prevents deleting browser history.
  * **Forced Browser Extensions**: Silently installs and locks extensions (uBlock Origin, Plucky Lite, Blocksi, AdGuard, BlockSite) in Microsoft Edge.
  * **In-App Mini-Browser (WebView) Protection**: Injects URL blocklists and SafeSearch into embedded in-app WebViews or automatically closes embedded mini-browsers in selected apps.

* **Application Controls & Protected Apps (Guardian Mode)**
  * **Installation Control**: Choose Unrestricted, Smart Mode (auto-suspend newly installed apps after a setup window), or Block All New Installations.
  * **Suspend & Hide Apps**: Suspend or hide distracting apps with optional **Temporary Unsuspend Leases** (auto-relock after 5m–180m).
  * **Protected Apps (Guardian Mode)**: Per-app protection for companion blockers or essential tools (Block Uninstall, Block Force Stop & Clear Storage, Lock Special Permissions & Battery Optimization, and Accessibility Service Watchdog).

* **System & Network Anti-Tamper Armor**
  * Blocks Safe Mode boot, USB debugging / ADB, Settings factory reset, network settings resets, and Wi-Fi hotspot / tethering changes.
  * Blocks specific Android Settings sub-screens (Private DNS, Developer options, Device admin apps, Proxy, IP settings, Dual apps) while keeping Wi-Fi, Bluetooth, and normal Settings accessible.
  * **Silent Accessibility Auto-Recovery**: When `WRITE_SECURE_SETTINGS` is granted via the installer or ADB, CoreDPC restores its Accessibility Guard in under 5ms if stopped by an OEM battery saver.

* **Focus Sessions, Scheduled Routines & Daily Quotas**
  * **Timed App Blocklist**: Suspend selected distraction apps for a timed session while keeping the rest of your phone available.
  * **Strict Kiosk Pinning**: Pin the screen to an allowlist of essential productivity tools.
  * **Automated Schedules & Daily Screen-Time Quotas**: Create recurring day-of-week routines (Bedtime, Work, Study) and daily per-app usage limits (minutes per day).

* **Backup, Export/Import & Silent GitLab Updates**
  * Save device-named configuration files (`.json`) to Google Drive or local storage, import configurations across devices, and check for silent background APK updates from GitLab Releases.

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

The automated installer scripts in [`scripts/`](scripts/) (also attached to each [GitLab Release](https://gitlab.com/blockerguy/coredpc/-/releases)) handle the entire setup automatically:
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
  1. Download [`install_coredpc.bat`](https://gitlab.com/blockerguy/coredpc/-/raw/main/scripts/install_coredpc.bat?inline=false) from the repository (or latest release).
  2. Double-click `install_coredpc.bat` (or right-click and select "Open"). If Windows SmartScreen appears, click **More info** -> **Run anyway**.
  * *Why this is easiest for Windows*: Fresh Windows installations do not come with Python installed. The `.bat` installer uses native Windows PowerShell out-of-the-box to automatically fetch ADB platform-tools, download the APK, connect via USB or Wireless Debugging, and provision permissions without needing to install Python or configure environment variables.

* **macOS and Linux Users (One-Line Terminal Command)**:
  Open Terminal and run:
  ```console
  curl -sSL https://gitlab.com/blockerguy/coredpc/-/raw/main/scripts/install_coredpc.sh -o install_coredpc.sh && chmod +x install_coredpc.sh && ./install_coredpc.sh
  ```
  * *Why this is easiest for macOS / Linux*: Modern macOS and Linux distributions have `curl` built-in. This script checks your environment, downloads ADB platform-tools if missing, and completes the setup.

* **Cross-Platform Python Wizard (Any OS with Python 3 installed)**:
  If you already have Python 3 installed on your computer, you can download and run the full interactive wizard directly:
  ```console
  curl -sSL https://gitlab.com/blockerguy/coredpc/-/raw/main/scripts/install_coredpc.py -o install_coredpc.py && python3 install_coredpc.py
  ```
  *(Or run `python3 scripts/install_coredpc.py` from a cloned repository.)*
  * Features an interactive menu with automatic IP and port detection, diagnostics, and guided Wireless Debugging pairing.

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
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": "com.afwsamples.testdpc/com.afwsamples.testdpc.DeviceAdminReceiver",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM": "1QzUl9NPvtSaygXhpmULonpyGlSnB8GvDiZabN41ErU",
  "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": "https://gitlab.com/blockerguy/coredpc/-/releases/permalink/latest/downloads/TestDPC-Policy-Release.apk",
  "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED": true
}
```

---

### Method 3: Manual ADB Commands (USB or Wireless Debugging)

If you already have `adb` installed and prefer running the commands manually:

1. Download `TestDPC-Policy-Release.apk` from [Releases](https://gitlab.com/blockerguy/coredpc/-/releases).
2. Connect via USB cable, or pair via Wireless Debugging:
   ```console
   # Optional: For Wireless Debugging (Android 11+)
   adb pair <PHONE_IP>:<PAIRING_PORT> <6_DIGIT_CODE>
   adb connect <PHONE_IP>:<CONNECTION_PORT>
   ```
3. Install the APK, activate Device Owner, and grant permissions:
   ```console
   adb install -r -d -g TestDPC-Policy-Release.apk
   adb shell dpm set-device-owner com.afwsamples.testdpc/.DeviceAdminReceiver
   adb shell pm grant com.afwsamples.testdpc android.permission.WRITE_SECURE_SETTINGS
   adb shell appops set com.afwsamples.testdpc GET_USAGE_STATS allow
   adb shell appops set com.afwsamples.testdpc ACCESS_RESTRICTED_SETTINGS allow
   adb shell appops set com.afwsamples.testdpc SYSTEM_ALERT_WINDOW allow
   adb shell dumpsys deviceidle whitelist +com.afwsamples.testdpc
   # Android 13+ only:
   adb shell pm grant com.afwsamples.testdpc android.permission.POST_NOTIFICATIONS
   # Enable Accessibility Guard without clobbering existing enabled services:
   CUR_A11Y=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
   SVC="com.afwsamples.testdpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
   if [ -z "$CUR_A11Y" ] || [ "$CUR_A11Y" = "null" ]; then NEW_A11Y="$SVC"; else NEW_A11Y="$CUR_A11Y:$SVC"; fi
   adb shell settings put secure enabled_accessibility_services "$NEW_A11Y"
   adb shell settings put secure accessibility_enabled 1
   ```

---

## Building from Source

CoreDPC is built using [Bazel](https://bazel.build/):

```console
export ANDROID_HOME=/path/to/android-sdk

# Build signed production release APK (outputs TestDPC-Policy-Release.apk)
./scripts/build_release_apk.sh

# Run automated test suite
bazel test //:PendingChangeTest
```

---

## License

This project is open-source software licensed under the [Apache License, Version 2.0](LICENSE).
Based on the Android Open Source Project TestDPC sample (`com.afwsamples.testdpc`), modified and extended under the terms of the Apache 2.0 License.
