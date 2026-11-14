#!/usr/bin/env bash
# CoreDPC Automated Installer & Provisioning Script (macOS & Linux)
# Supports both USB Debugging and Wireless Debugging (Android 11+ Pairing Code / IP:Port).

set -e

PACKAGE_NAME="com.afwsamples.testdpc"
RECEIVER_COMPONENT="com.afwsamples.testdpc/.DeviceAdminReceiver"
ACTIVITY_COMPONENT="com.afwsamples.testdpc/.PolicyManagementActivity"
A11Y_SERVICE="com.afwsamples.testdpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
GITLAB_REPO="blockerguy/coredpc"
A11Y_SHORT="com.afwsamples.testdpc/.policy.selfcontrol.SelfControlAccessibilityService"
COREDPC_HOME="${HOME:-/tmp}/.coredpc"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# If python3 is available, prefer the full interactive Python installer (handles split-APK app
# account backup/restore, mDNS wireless pairing, OEM diagnostics, and crash recovery).
if command -v python3 >/dev/null 2>&1; then
  if [ -f "$SCRIPT_DIR/install_coredpc.py" ]; then
    exec python3 "$SCRIPT_DIR/install_coredpc.py" "$@"
  fi
  CACHED_PY="$COREDPC_HOME/install_coredpc.py"
  if [ ! -f "$CACHED_PY" ] && command -v curl >/dev/null 2>&1; then
    mkdir -p "$COREDPC_HOME"
    TMP_PY="$CACHED_PY.tmp"
    if curl -fsSL --connect-timeout 8 --max-time 25 -A "CoreDPC-Installer/1.0" \
        "https://gitlab.com/$GITLAB_REPO/-/raw/main/scripts/install_coredpc.py" -o "$TMP_PY" 2>/dev/null; then
      if head -n1 "$TMP_PY" | grep -q "^#!.*python3" && grep -q "def provision_device_owner" "$TMP_PY"; then
        mv "$TMP_PY" "$CACHED_PY"
      else
        rm -f "$TMP_PY"
      fi
    else
      rm -f "$TMP_PY"
    fi
  fi
  if [ -f "$CACHED_PY" ]; then
    exec python3 "$CACHED_PY" "$@"
  fi
fi

is_zip_or_apk() {
  local f="$1" min_bytes="${2:-100000}" sz magic
  [ -f "$f" ] || return 1
  sz="$(wc -c < "$f" 2>/dev/null | tr -d '[:space:]')"
  [ -n "$sz" ] && [ "$sz" -ge "$min_bytes" ] 2>/dev/null || return 1
  magic="$(od -An -tx1 -N4 "$f" 2>/dev/null | tr -d '[:space:]')"
  [ "$magic" = "504b0304" ]
}

echo "===================================================================="
echo "      CoreDPC Automated Installer & Provisioner (macOS / Linux)     "
echo "===================================================================="

# 1. Locate or download ADB
ADB_BIN="$(command -v adb || true)"
if [ -z "$ADB_BIN" ]; then
  for candidate in \
    "$COREDPC_HOME/platform-tools/platform-tools/adb" \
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
  if [[ "$dl_adb" =~ ^([Yy]|[Yy][Ee][Ss])$ ]]; then
    for req_cmd in curl unzip; do
      if ! command -v "$req_cmd" >/dev/null 2>&1; then
        echo "[ERROR] '$req_cmd' is required to download portable ADB."
        exit 1
      fi
    done
    OS_NAME="$(uname -s)"
    if [ "$OS_NAME" = "Darwin" ]; then
      PT_URL="https://dl.google.com/android/repository/platform-tools-latest-darwin.zip"
    else
      PT_URL="https://dl.google.com/android/repository/platform-tools-latest-linux.zip"
    fi
    PT_DIR="$COREDPC_HOME/platform-tools"
    mkdir -p "$PT_DIR"
    echo "[INFO] Downloading $PT_URL ..."
    if ! curl -fsSL --connect-timeout 15 --max-time 180 -A "CoreDPC-Installer/1.0" "$PT_URL" -o "$PT_DIR/pt.zip" || ! is_zip_or_apk "$PT_DIR/pt.zip" 100000; then
      rm -f "$PT_DIR/pt.zip"
      echo "[ERROR] Downloaded Platform-Tools archive is missing or invalid."
      exit 1
    fi
    unzip -q -o "$PT_DIR/pt.zip" -d "$PT_DIR"
    rm -f "$PT_DIR/pt.zip"
    chmod +x "$PT_DIR/platform-tools/adb"
    ADB_BIN="$PT_DIR/platform-tools/adb"
  else
    echo "[ERROR] ADB is required. Install android-platform-tools and re-run."
    exit 1
  fi
fi

echo "[OK] Using ADB: $ADB_BIN"

# 2. Choose USB or Wireless Debugging
connect_wireless() {
  local mode="$1" pair_addr pair_code mdns_ep conn_addr
  if [ "$mode" = "2" ]; then
    echo ""
    echo "On your phone: Settings -> Developer options -> Wireless debugging -> Pair device with pairing code"
    read -r -p "Enter Pairing IP:Port (e.g. 192.168.1.50:37123): " pair_addr
    read -r -p "Enter 6-Digit Pairing Code: " pair_code
    if [ -n "$pair_addr" ] && [ -n "$pair_code" ]; then
      "$ADB_BIN" pair "$pair_addr" "$pair_code" || true
      sleep 1
      mdns_ep="$("$ADB_BIN" mdns services 2>/dev/null | tr -d '\r' | awk '/_adb-tls-connect\._tcp/ {print $NF; exit}' || true)"
      if [ -n "$mdns_ep" ]; then
        echo "[INFO] Auto-discovered Wireless Debugging endpoint via mDNS: $mdns_ep"
        if "$ADB_BIN" connect "$mdns_ep"; then
          return 0
        fi
      fi
    fi
    read -r -p "Now enter main Wireless Debugging Connection IP:Port (e.g. 192.168.1.50:41567): " conn_addr
  else
    read -r -p "Enter Device IP:Port (e.g. 192.168.1.50:41567 or :5555): " conn_addr
  fi
  conn_addr="${conn_addr// /}"
  if [ -n "$conn_addr" ]; then
    [[ "$conn_addr" == *:* ]] || conn_addr="$conn_addr:5555"
    "$ADB_BIN" connect "$conn_addr" || true
  fi
}

if ! "$ADB_BIN" devices | tr -d '\r' | awk 'NR>1 && $2=="device"' | grep -q .; then
  echo ""
  echo "Select Connection Method:"
  echo "  [1] USB Debugging (USB Cable)"
  echo "  [2] Wireless Debugging - Pair with 6-Digit Pairing Code (Android 11+)"
  echo "  [3] Wireless Debugging - Connect to IP:Port"
  read -r -p "Choice [1-3] (default 1): " conn_mode
  conn_mode="${conn_mode:-1}"
  if [ "$conn_mode" = "2" ] || [ "$conn_mode" = "3" ]; then
    connect_wireless "$conn_mode"
  fi
fi

echo ""
echo "==> Checking for authorized Android device..."
while true; do
  if "$ADB_BIN" devices | tr -d '\r' | awk 'NR>1 && $2=="device"' | grep -q .; then
    break
  fi
  if "$ADB_BIN" devices | tr -d '\r' | awk 'NR>1 && $2=="unauthorized"' | grep -q .; then
    echo "[WARN] Device is unauthorized. Unlock the phone, check 'Always allow', and tap 'Allow'."
  else
    echo "[WARN] No authorized Android device detected yet."
  fi
  read -r -p "Press [Enter] to re-check, 'w' for Wireless Debugging, or 'q' to quit: " dev_act
  case "${dev_act:-}" in
    w|W) connect_wireless 2 ;;
    q|Q) exit 1 ;;
  esac
done

# Pin a single device; with several connected every adb command would fail with "more than one device".
if [ -z "${ANDROID_SERIAL:-}" ]; then
  SERIALS=()
  while IFS= read -r s; do [ -n "$s" ] && SERIALS+=("$s"); done < <("$ADB_BIN" devices | tr -d '\r' | awk 'NR>1 && $2=="device" {print $1}')
  if [ "${#SERIALS[@]}" -eq 0 ]; then
    echo "[ERROR] No authorized device found."
    exit 1
  elif [ "${#SERIALS[@]}" -gt 1 ]; then
    echo "Multiple devices detected:"
    for i in "${!SERIALS[@]}"; do echo "  [$((i + 1))] ${SERIALS[$i]}"; done
    read -r -p "Select device number (default 1): " dev_idx
    dev_idx="${dev_idx:-1}"
    if ! [[ "$dev_idx" =~ ^[0-9]+$ ]] || [ "$dev_idx" -lt 1 ] || [ "$dev_idx" -gt "${#SERIALS[@]}" ]; then dev_idx=1; fi
    export ANDROID_SERIAL="${SERIALS[$((dev_idx - 1))]}"
  else
    export ANDROID_SERIAL="${SERIALS[0]}"
  fi
fi
echo "[OK] Device connected: $ANDROID_SERIAL"

# 3. Locate or download CoreDPC APK
mkdir -p "$COREDPC_HOME/downloads"
APK_PATH=""
for candidate in \
  "./CoreDPC-v9.0.17-release.apk" \
  "./TestDPC-Policy-Release.apk" \
  "$SCRIPT_DIR/CoreDPC-v9.0.17-release.apk" \
  "$SCRIPT_DIR/../TestDPC-Policy-Release.apk" \
  "$SCRIPT_DIR/../bazel-bin/testdpc.apk" \
  "$COREDPC_HOME/downloads/TestDPC-Policy-Release.apk" \
  "$COREDPC_HOME/downloads/CoreDPC-release.apk"; do
  if is_zip_or_apk "$candidate" 500000; then
    APK_PATH="$candidate"
    break
  fi
done

if [ -z "$APK_PATH" ] && command -v curl >/dev/null 2>&1; then
  echo "[INFO] Fetching latest CoreDPC release APK from GitLab ($GITLAB_REPO)..."
  ENCODED_REPO="${GITLAB_REPO//\//%2F}"
  RELEASE_JSON="$(curl -fsSL --connect-timeout 10 --max-time 20 -A "CoreDPC-Installer/1.0" \
    "https://gitlab.com/api/v4/projects/$ENCODED_REPO/releases?per_page=5" 2>/dev/null || true)"
  APK_URL="$(printf '%s' "$RELEASE_JSON" | grep -oE '"(direct_asset_url|url)": *"[^"]*\.apk[^"]*"' | head -n1 | sed -E 's/.*"(https[^"]*)".*/\1/' || true)"
  if [ -z "$APK_URL" ]; then
    REL_UPLOAD="$(printf '%s' "$RELEASE_JSON" | grep -oE '/uploads/[^)[:space:]"'"'"']+\.apk' | head -n1 || true)"
    if [ -n "$REL_UPLOAD" ]; then
      APK_URL="https://gitlab.com/$GITLAB_REPO$REL_UPLOAD"
    fi
  fi
  if [ -z "$APK_URL" ]; then
    APK_URL="https://gitlab.com/$GITLAB_REPO/-/releases/permalink/latest/downloads/TestDPC-Policy-Release.apk"
  fi
  CANDIDATE_DL="$COREDPC_HOME/downloads/TestDPC-Policy-Release.apk"
  if curl -fsSL --connect-timeout 15 --max-time 180 -A "CoreDPC-Installer/1.0" "$APK_URL" -o "$CANDIDATE_DL.part" 2>/dev/null \
      && is_zip_or_apk "$CANDIDATE_DL.part" 500000; then
    mv "$CANDIDATE_DL.part" "$CANDIDATE_DL"
    APK_PATH="$CANDIDATE_DL"
  else
    rm -f "$CANDIDATE_DL.part"
  fi
fi

while [ -z "$APK_PATH" ]; do
  echo "[WARN] Could not locate or download a valid CoreDPC APK automatically."
  read -r -p "Enter full path to CoreDPC APK (or 'q' to quit): " custom_apk
  custom_apk="${custom_apk%\"}"
  custom_apk="${custom_apk#\"}"
  custom_apk="${custom_apk%\'}"
  custom_apk="${custom_apk#\'}"
  [ "$custom_apk" = "q" ] || [ "$custom_apk" = "Q" ] && exit 1
  if is_zip_or_apk "$custom_apk" 500000; then
    APK_PATH="$custom_apk"
  else
    echo "[ERROR] Invalid or missing APK: $custom_apk"
  fi
done

echo "==> Installing $APK_PATH ..."
# Suppress Google Play Protect popup for ADB installations, then restore the ORIGINAL values
# (even if the install fails and 'set -e' aborts the script).
ORIG_VVAI="$("$ADB_BIN" shell settings get global verifier_verify_adb_installs 2>/dev/null | tr -d '\r' || true)"
ORIG_PVE="$("$ADB_BIN" shell settings get global package_verifier_enable 2>/dev/null | tr -d '\r' || true)"
restore_setting() {
  if [ -z "$2" ] || [ "$2" = "null" ]; then
    "$ADB_BIN" shell settings delete global "$1" >/dev/null 2>&1 || true
  else
    "$ADB_BIN" shell settings put global "$1" "$2" >/dev/null 2>&1 || true
  fi
}
restore_verifier() {
  restore_setting verifier_verify_adb_installs "$ORIG_VVAI"
  restore_setting package_verifier_enable "$ORIG_PVE"
  trap - EXIT
}
trap restore_verifier EXIT
"$ADB_BIN" shell settings put global verifier_verify_adb_installs 0 || true
"$ADB_BIN" shell settings put global package_verifier_enable 0 || true

SDK_INT="$("$ADB_BIN" shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' || true)"
if [ -n "$SDK_INT" ] && [ "$SDK_INT" -lt 23 ] 2>/dev/null; then
  "$ADB_BIN" install -r -d "$APK_PATH"
else
  "$ADB_BIN" install -r -d -g "$APK_PATH" || "$ADB_BIN" install -r -d "$APK_PATH"
fi

restore_verifier

echo "==> Setting CoreDPC as Device Owner..."
DO_OK=0
PO_OK=0
while true; do
  DO_OUT="$("$ADB_BIN" shell dpm set-device-owner "$RECEIVER_COMPONENT" 2>&1 || true)"
  echo "$DO_OUT"
  if printf '%s' "$DO_OUT" | grep -q "Success"; then
    DO_OK=1
    break
  fi
  echo ""
  echo "[WARN] Device Owner setup did not succeed yet."
  echo "       Ensure accounts in Settings -> Accounts and secondary users (Dual Messenger / Work Profile) are removed."
  echo "  [1] Open Accounts settings on phone & Retry"
  echo "  [2] Retry Device Owner now"
  echo "  [3] Try Profile Owner (User 0) fallback"
  echo "  [S] Skip (continue with partial setup)"
  read -r -p "Select [1/2/3/S] (default S): " do_choice
  case "${do_choice:-s}" in
    1)
      "$ADB_BIN" shell am start -a android.settings.SYNC_SETTINGS >/dev/null 2>&1 || true
      read -r -p "Remove accounts on your phone, then press [Enter] to retry..." _
      ;;
    2) ;;
    3)
      PO_OUT="$("$ADB_BIN" shell dpm set-profile-owner --user 0 "$RECEIVER_COMPONENT" 2>&1 || true)"
      echo "$PO_OUT"
      if printf '%s' "$PO_OUT" | grep -q "Success"; then
        PO_OK=1
      fi
      break
      ;;
    *) break ;;
  esac
done

echo "==> Granting system & anti-tamper permissions..."
"$ADB_BIN" shell pm grant "$PACKAGE_NAME" android.permission.WRITE_SECURE_SETTINGS || true
"$ADB_BIN" shell appops set "$PACKAGE_NAME" GET_USAGE_STATS allow || true
"$ADB_BIN" shell appops set "$PACKAGE_NAME" ACCESS_RESTRICTED_SETTINGS allow || true
"$ADB_BIN" shell appops set "$PACKAGE_NAME" SYSTEM_ALERT_WINDOW allow || true
"$ADB_BIN" shell dumpsys deviceidle whitelist "+$PACKAGE_NAME" || true
"$ADB_BIN" shell pm grant "$PACKAGE_NAME" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

CUR_A11Y="$("$ADB_BIN" shell settings get secure enabled_accessibility_services 2>/dev/null | tr -d '\r' || true)"
if [ -z "$CUR_A11Y" ] || [ "$CUR_A11Y" = "null" ]; then
  NEW_A11Y="$A11Y_SERVICE"
elif [[ ":$CUR_A11Y:" != *":$A11Y_SERVICE:"* ]] && [[ ":$CUR_A11Y:" != *":$A11Y_SHORT:"* ]]; then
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
if [ "$DO_OK" = "1" ]; then
  echo "                 COREDPC SETUP COMPLETE & VERIFIED                  "
elif [ "$PO_OK" = "1" ]; then
  echo "           COREDPC PROFILE OWNER SETUP COMPLETE & VERIFIED          "
else
  echo "       COREDPC INSTALLED (PARTIAL SETUP - DEVICE OWNER PENDING)     "
fi
echo "===================================================================="
