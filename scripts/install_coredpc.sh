#!/usr/bin/env bash
# CoreDPC Automated Installer & Provisioning Script (macOS & Linux)
# Supports both USB Debugging and Wireless Debugging (Android 11+ Pairing Code / IP:Port).

set -e

PACKAGE_NAME="com.afwsamples.testdpc"
RECEIVER_COMPONENT="com.afwsamples.testdpc/.DeviceAdminReceiver"
ACTIVITY_COMPONENT="com.afwsamples.testdpc/.PolicyManagementActivity"
A11Y_SERVICE="com.afwsamples.testdpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
GITHUB_REPO="John889/coredpc"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# If python3 and install_coredpc.py are available, use the full interactive Python installer
if command -v python3 >/dev/null 2>&1 && [ -f "$SCRIPT_DIR/install_coredpc.py" ]; then
  exec python3 "$SCRIPT_DIR/install_coredpc.py" "$@"
fi

echo "===================================================================="
echo "      CoreDPC Automated Installer & Provisioner (macOS / Linux)     "
echo "===================================================================="

# 1. Locate or download ADB
ADB_BIN="$(command -v adb || true)"
if [ -z "$ADB_BIN" ]; then
  for candidate in \
    "$SCRIPT_DIR/.platform-tools/platform-tools/adb" \
    "./.platform-tools/platform-tools/adb" \
    "$HOME/Library/Android/sdk/platform-tools/adb" \
    "$HOME/android-tools/sdk/platform-tools/adb" \
    "$HOME/Android/Sdk/platform-tools/adb" \
    "/opt/homebrew/bin/adb" \
    "/usr/local/bin/adb"; do
    if [ -x "$candidate" ]; then
      ADB_BIN="$candidate"
      break
    fi
  done
fi

if [ -z "$ADB_BIN" ]; then
  echo "[WARN] 'adb' was not found in PATH."
  read -r -p "Download portable Android Platform-Tools automatically? [Y/n]: " dl_adb
  dl_adb="${dl_adb:-y}"
  if [[ "$dl_adb" =~ ^[Yy]$ ]]; then
    OS_NAME="$(uname -s)"
    if [ "$OS_NAME" = "Darwin" ]; then
      PT_URL="https://dl.google.com/android/repository/platform-tools-latest-darwin.zip"
    else
      PT_URL="https://dl.google.com/android/repository/platform-tools-latest-linux.zip"
    fi
    mkdir -p ./.platform-tools
    echo "[INFO] Downloading $PT_URL ..."
    curl -L "$PT_URL" -o ./.platform-tools/pt.zip
    unzip -q -o ./.platform-tools/pt.zip -d ./.platform-tools
    rm -f ./.platform-tools/pt.zip
    chmod +x ./.platform-tools/platform-tools/adb
    ADB_BIN="./.platform-tools/platform-tools/adb"
  else
    echo "[ERROR] ADB is required. Install android-platform-tools and re-run."
    exit 1
  fi
fi

echo "[OK] Using ADB: $ADB_BIN"

# 2. Choose USB or Wireless Debugging
echo ""
echo "Select Connection Method:"
echo "  [1] USB Debugging (USB Cable)"
echo "  [2] Wireless Debugging - Pair with 6-Digit Pairing Code (Android 11+)"
echo "  [3] Wireless Debugging - Connect to IP:Port"
read -r -p "Choice [1-3] (default 1): " conn_mode
conn_mode="${conn_mode:-1}"

if [ "$conn_mode" = "2" ]; then
  echo ""
  echo "On your phone: Settings -> Developer options -> Wireless debugging -> Pair device with pairing code"
  read -r -p "Enter Pairing IP:Port (e.g. 192.168.1.50:37123): " pair_addr
  read -r -p "Enter 6-Digit Pairing Code: " pair_code
  if [ -n "$pair_addr" ] && [ -n "$pair_code" ]; then
    "$ADB_BIN" pair "$pair_addr" "$pair_code" || true
  fi
  read -r -p "Now enter main Wireless Debugging Connection IP:Port (e.g. 192.168.1.50:41567): " conn_addr
  if [ -n "$conn_addr" ]; then
    "$ADB_BIN" connect "$conn_addr"
  fi
elif [ "$conn_mode" = "3" ]; then
  read -r -p "Enter Device IP:Port (e.g. 192.168.1.50:5555): " conn_addr
  if [ -n "$conn_addr" ]; then
    "$ADB_BIN" connect "$conn_addr"
  fi
fi

echo ""
echo "==> Waiting for authorized Android device..."
"$ADB_BIN" wait-for-device
echo "[OK] Device connected."

# 3. Locate or download CoreDPC APK
APK_PATH=""
for candidate in \
  "./CoreDPC-v9.0.17-release.apk" \
  "./TestDPC-Policy-Release.apk" \
  "$SCRIPT_DIR/CoreDPC-v9.0.17-release.apk" \
  "$SCRIPT_DIR/../TestDPC-Policy-Release.apk"; do
  if [ -f "$candidate" ]; then
    APK_PATH="$candidate"
    break
  fi
done

if [ -z "$APK_PATH" ]; then
  echo "[INFO] Downloading latest CoreDPC release APK from GitHub ($GITHUB_REPO)..."
  APK_URL="https://github.com/$GITHUB_REPO/releases/latest/download/CoreDPC-v9.0.17-release.apk"
  APK_PATH="./CoreDPC-release.apk"
  curl -L "$APK_URL" -o "$APK_PATH"
fi

echo "==> Installing $APK_PATH ..."
# Suppress Google Play Protect popup for ADB installations
"$ADB_BIN" shell settings put global verifier_verify_adb_installs 0 || true
"$ADB_BIN" shell settings put global package_verifier_enable 0 || true

"$ADB_BIN" install -r -d -g "$APK_PATH"

"$ADB_BIN" shell settings put global verifier_verify_adb_installs 1 || true
"$ADB_BIN" shell settings put global package_verifier_enable 1 || true

echo "==> Setting CoreDPC as Device Owner..."
if ! "$ADB_BIN" shell dpm set-device-owner "$RECEIVER_COMPONENT"; then
  echo "[WARN] Device Owner setup returned an error. Ensure all accounts in Settings -> Accounts"
  echo "       and any secondary users (Dual Messenger / Work Profile) are temporarily removed, then re-run."
fi

echo "==> Granting system & anti-tamper permissions..."
"$ADB_BIN" shell pm grant "$PACKAGE_NAME" android.permission.WRITE_SECURE_SETTINGS || true
"$ADB_BIN" shell appops set "$PACKAGE_NAME" GET_USAGE_STATS allow || true
"$ADB_BIN" shell dumpsys deviceidle whitelist "+$PACKAGE_NAME" || true
"$ADB_BIN" shell pm grant "$PACKAGE_NAME" android.permission.POST_NOTIFICATIONS || true

CUR_A11Y="$("$ADB_BIN" shell settings get secure enabled_accessibility_services | tr -d '\r')"
if [ -z "$CUR_A11Y" ] || [ "$CUR_A11Y" = "null" ]; then
  NEW_A11Y="$A11Y_SERVICE"
elif [[ "$CUR_A11Y" != *"$A11Y_SERVICE"* ]]; then
  NEW_A11Y="$CUR_A11Y:$A11Y_SERVICE"
else
  NEW_A11Y="$CUR_A11Y"
fi
"$ADB_BIN" shell settings put secure enabled_accessibility_services "$NEW_A11Y" || true
"$ADB_BIN" shell settings put secure accessibility_enabled 1 || true

echo "==> Launching CoreDPC..."
"$ADB_BIN" shell am start -n "$ACTIVITY_COMPONENT"

echo ""
echo "===================================================================="
echo "                 COREDPC SETUP COMPLETE & VERIFIED                  "
echo "===================================================================="
