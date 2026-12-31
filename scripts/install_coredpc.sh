#!/usr/bin/env bash
# CoreDPC Automated Installer & Provisioning Script (macOS & Linux)
# Supports both USB Debugging and Wireless Debugging (Android 11+ Pairing Code / IP:Port).

if [ -z "${BASH_VERSION:-}" ]; then
  if command -v bash >/dev/null 2>&1 && [ -f "$0" ]; then
    exec bash "$0" "$@"
  else
    echo "[ERROR] Please run this installer with bash (e.g. bash install_coredpc.sh)." >&2
    exit 1
  fi
fi

set -e

PACKAGE_NAME="com.blockerlab.coredpc"
LEGACY_PACKAGE_NAME="com.afwsamples.testdpc"
RECEIVER_COMPONENT="com.blockerlab.coredpc/com.afwsamples.testdpc.DeviceAdminReceiver"
ACTIVITY_COMPONENT="com.blockerlab.coredpc/com.afwsamples.testdpc.PolicyManagementActivity"
A11Y_SERVICE="com.blockerlab.coredpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
LEGACY_ACTIVITY_COMPONENT="com.afwsamples.testdpc/com.afwsamples.testdpc.PolicyManagementActivity"
GITLAB_REPO="blockerlab/coredpc"
COREDPC_HOME="${HOME:-/tmp}/.coredpc"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" 2>/dev/null && pwd || pwd)"
ALLOW_PO=0
FLAVOR="direct"
for arg in "$@"; do
  [ "$arg" = "--profile-owner" ] && ALLOW_PO=1
  [ "$arg" = "--fdroid" ] && FLAVOR="fdroid"
done

has_working_python3() {
  local py_bin
  py_bin="$(command -v python3 2>/dev/null || true)"
  [ -n "$py_bin" ] || return 1
  if [ "$(uname -s)" = "Darwin" ] && [ "$py_bin" = "/usr/bin/python3" ]; then
    # Avoid triggering macOS GUI popup to install Xcode Command Line Tools
    xcode-select -p >/dev/null 2>&1 || return 1
  fi
  python3 -c "import sys; sys.exit(0 if sys.version_info >= (3, 7) else 1)" >/dev/null 2>&1
}

run_python_installer() {
  local script_path="$1"
  shift
  if [ ! -t 0 ] && [ -r /dev/tty ]; then
    exec python3 "$script_path" "$@" </dev/tty
  else
    exec python3 "$script_path" "$@"
  fi
}

# If a working python3 is available, prefer the full interactive Python installer (handles split-APK
# account backup/restore, mDNS wireless pairing, OEM diagnostics, and crash recovery).
if has_working_python3; then
  if [ -f "$SCRIPT_DIR/install_coredpc.py" ]; then
    run_python_installer "$SCRIPT_DIR/install_coredpc.py" "$@"
  fi
  CACHED_PY="$COREDPC_HOME/install_coredpc.py"
  if command -v curl >/dev/null 2>&1; then
    mkdir -p "$COREDPC_HOME"
    TMP_PY="$CACHED_PY.tmp"
    for _py_url in \
        "https://gitlab.com/$GITLAB_REPO/-/raw/main/scripts/install_coredpc.py" \
        "https://raw.githubusercontent.com/blockerlab/coredpc/main/scripts/install_coredpc.py"; do
      if curl -fsSL --retry 2 --retry-delay 1 --connect-timeout 6 --max-time 20 -A "CoreDPC-Installer/1.0" \
          "$_py_url" -o "$TMP_PY" 2>/dev/null; then
        if head -n1 "$TMP_PY" | grep -q "^#!.*python3" && grep -q "def provision_device_owner" "$TMP_PY"; then
          mv "$TMP_PY" "$CACHED_PY"
          break
        fi
      fi
      rm -f "$TMP_PY"
    done
  fi
  if [ -f "$CACHED_PY" ]; then
    run_python_installer "$CACHED_PY" "$@"
  fi
fi

prompt_read() {
  local prompt_msg="$1" var_name="$2"
  if [ -t 0 ]; then
    read -r -p "$prompt_msg" "$var_name" || true
  elif [ -r /dev/tty ]; then
    read -r -p "$prompt_msg" "$var_name" </dev/tty || true
  else
    printf -v "$var_name" '%s' ""
  fi
}

is_zip_or_apk() {
  local f="$1" min_bytes="${2:-100000}" sz magic
  [ -f "$f" ] || return 1
  sz="$(wc -c < "$f" 2>/dev/null | tr -d '[:space:]')"
  [ -n "$sz" ] && [ "$sz" -ge "$min_bytes" ] 2>/dev/null || return 1
  magic="$(od -An -tx1 -N4 "$f" 2>/dev/null | tr -d '[:space:]')"
  [ "$magic" = "504b0304" ] || return 1
  if command -v unzip >/dev/null 2>&1; then
    unzip -qq -t "$f" >/dev/null 2>&1 || return 1
  fi
  return 0
}

echo "===================================================================="
echo "      CoreDPC Automated Installer & Provisioner (macOS / Linux)     "
echo "===================================================================="

# 1. Locate or download ADB
ADB_BIN="$(command -v adb || true)"
if [ -z "$ADB_BIN" ]; then
  for candidate in \
    "${ANDROID_HOME:+$ANDROID_HOME/platform-tools/adb}" \
    "${ANDROID_SDK_ROOT:+$ANDROID_SDK_ROOT/platform-tools/adb}" \
    "$COREDPC_HOME/platform-tools/platform-tools/adb" \
    "$SCRIPT_DIR/.platform-tools/platform-tools/adb" \
    "./.platform-tools/platform-tools/adb" \
    "$HOME/Library/Android/sdk/platform-tools/adb" \
    "$HOME/android-tools/sdk/platform-tools/adb" \
    "$HOME/Android/Sdk/platform-tools/adb" \
    "/opt/homebrew/bin/adb" \
    "/usr/local/bin/adb" \
    "/usr/bin/adb"; do
    if [ -n "$candidate" ] && [ -x "$candidate" ]; then
      ADB_BIN="$candidate"
      break
    fi
  done
fi

if [ -z "$ADB_BIN" ]; then
  echo "[WARN] 'adb' was not found in PATH."
  prompt_read "Download portable Android Platform-Tools automatically? [Y/n]: " dl_adb
  dl_adb="${dl_adb:-y}"
  if [[ "$dl_adb" =~ ^([Yy]|[Yy][Ee][Ss])$ ]]; then
    OS_NAME="$(uname -s)"
    ARCH_NAME="$(uname -m)"
    if [ "$OS_NAME" = "Linux" ] && [[ "$ARCH_NAME" =~ ^(aarch64|arm64|armv) ]]; then
      echo "[ERROR] ARM Linux ($ARCH_NAME) detected: Google's portable Platform-Tools zip is x86_64 only."
      echo "        Install native ARM adb via your package manager (e.g. 'sudo apt install adb') and re-run."
      exit 1
    fi
    for req_cmd in curl unzip; do
      if ! command -v "$req_cmd" >/dev/null 2>&1; then
        echo "[ERROR] '$req_cmd' is required to download portable ADB."
        exit 1
      fi
    done
    if [ "$OS_NAME" = "Darwin" ]; then
      PT_URL="https://dl.google.com/android/repository/platform-tools-latest-darwin.zip"
    else
      PT_URL="https://dl.google.com/android/repository/platform-tools-latest-linux.zip"
    fi
    PT_DIR="$COREDPC_HOME/platform-tools"
    mkdir -p "$PT_DIR"
    echo "[INFO] Downloading $PT_URL ..."
    if ! curl -fsSL --retry 3 --retry-delay 1 --connect-timeout 15 --max-time 180 -A "CoreDPC-Installer/1.0" "$PT_URL" -o "$PT_DIR/pt.zip" || ! is_zip_or_apk "$PT_DIR/pt.zip" 100000; then
      rm -f "$PT_DIR/pt.zip"
      echo "[ERROR] Downloaded Platform-Tools archive is missing or invalid."
      exit 1
    fi
    unzip -q -o "$PT_DIR/pt.zip" -d "$PT_DIR"
    rm -f "$PT_DIR/pt.zip"
    chmod +x "$PT_DIR/platform-tools/adb"
    ADB_BIN="$PT_DIR/platform-tools/adb"
    if ! "$ADB_BIN" version >/dev/null 2>&1; then
      if [ "$OS_NAME" = "Darwin" ] && [ "$ARCH_NAME" = "arm64" ]; then
        echo "[ERROR] Portable macOS adb requires Rosetta 2 on Apple Silicon."
        echo "        Run 'softwareupdate --install-rosetta --agree-to-license' or 'brew install android-platform-tools'."
        exit 1
      fi
    fi
  else
    echo "[ERROR] ADB is required. Install android-platform-tools and re-run."
    exit 1
  fi
fi

echo "[OK] Using ADB: $ADB_BIN"

# 2. Choose USB or Wireless Debugging
connect_wireless() {
  local mode="$1" pair_addr pair_code ip_hint mdns_ep conn_addr
  if [ "$mode" = "2" ]; then
    echo ""
    echo "On your phone: Settings -> Developer options -> Wireless debugging -> Pair device with pairing code"
    prompt_read "Enter Pairing IP:Port (e.g. 192.168.1.50:37123): " pair_addr
    prompt_read "Enter 6-Digit Pairing Code: " pair_code
    pair_addr="${pair_addr// /}"
    pair_code="${pair_code// /}"
    ip_hint="${pair_addr%:*}"
    if [ "$ip_hint" = "$pair_addr" ]; then ip_hint=""; fi
    if [ -n "$pair_addr" ] && [ -n "$pair_code" ]; then
      "$ADB_BIN" pair "$pair_addr" "$pair_code" || true
      sleep 2
      if [ -n "$ip_hint" ]; then
        mdns_ep="$("$ADB_BIN" mdns services 2>/dev/null | tr -d '\r' | awk -v ip="$ip_hint:" '/_adb-tls-connect\._tcp/ && index($NF, ip)==1 {print $NF; exit}' || true)"
      fi
      if [ -z "$mdns_ep" ]; then
        mdns_ep="$("$ADB_BIN" mdns services 2>/dev/null | tr -d '\r' | awk '/_adb-tls-connect\._tcp/ {print $NF; exit}' || true)"
      fi
      if [ -n "$mdns_ep" ]; then
        echo "[INFO] Auto-discovered Wireless Debugging endpoint via mDNS: $mdns_ep"
        if "$ADB_BIN" connect "$mdns_ep"; then
          return 0
        fi
      fi
    fi
    prompt_read "Now enter main Wireless Debugging Connection IP:Port (e.g. ${ip_hint:-192.168.1.50}:41567): " conn_addr
  else
    prompt_read "Enter Device IP:Port (e.g. 192.168.1.50:41567): " conn_addr
  fi
  conn_addr="${conn_addr// /}"
  if [ -n "$conn_addr" ]; then
    if [[ "$conn_addr" == :* ]] && [ -n "${ip_hint:-}" ]; then
      conn_addr="${ip_hint}${conn_addr}"
    elif [[ "$conn_addr" =~ ^[0-9]+$ ]] && [ -n "${ip_hint:-}" ]; then
      conn_addr="${ip_hint}:${conn_addr}"
    elif [[ "$conn_addr" != *:* ]]; then
      conn_addr="$conn_addr:5555"
    fi
    "$ADB_BIN" connect "$conn_addr" || true
  fi
}

if ! "$ADB_BIN" devices | tr -d '\r' | awk 'NR>1 && $2=="device"' | grep -q .; then
  echo ""
  echo "Select Connection Method:"
  echo "  [1] USB Debugging (USB Cable)"
  echo "  [2] Wireless Debugging - Pair with 6-Digit Pairing Code (Android 11+)"
  echo "  [3] Wireless Debugging - Connect to IP:Port"
  prompt_read "Choice [1-3] (default 1): " conn_mode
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
  prompt_read "Press [Enter] to re-check, 'w' for Wireless Debugging, or 'q' to quit: " dev_act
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
    prompt_read "Select device number (default 1): " dev_idx
    dev_idx="${dev_idx:-1}"
    if ! [[ "$dev_idx" =~ ^[0-9]+$ ]] || [ "$dev_idx" -lt 1 ] || [ "$dev_idx" -gt "${#SERIALS[@]}" ]; then dev_idx=1; fi
    export ANDROID_SERIAL="${SERIALS[$((dev_idx - 1))]}"
  else
    export ANDROID_SERIAL="${SERIALS[0]}"
  fi
fi
echo "[OK] Device connected: $ANDROID_SERIAL"

# 3. Locate local APK or download latest CoreDPC release from GitLab
mkdir -p "$COREDPC_HOME/downloads"
APK_PATH=""
for search_dir in "." "$SCRIPT_DIR" "$SCRIPT_DIR/.."; do
  for candidate in "$search_dir"/CoreDPC-v*-"${FLAVOR}".apk; do
    [ -e "$candidate" ] || continue
    if is_zip_or_apk "$candidate" 500000; then
      APK_PATH="$candidate"
      break 2
    fi
  done
done
if [ -z "$APK_PATH" ]; then
  for candidate in "./CoreDPC-release.apk" "$SCRIPT_DIR/CoreDPC-release.apk"; do
    if is_zip_or_apk "$candidate" 500000; then
      APK_PATH="$candidate"
      break
    fi
  done
fi

if [ -z "$APK_PATH" ] && command -v curl >/dev/null 2>&1; then
  echo "[INFO] Checking latest '$FLAVOR' CoreDPC release on GitLab ($GITLAB_REPO)..."
  ENCODED_REPO="${GITLAB_REPO//\//%2F}"
  RELEASE_JSON="$(curl -fsSL --retry 2 --connect-timeout 10 --max-time 20 -A "CoreDPC-Installer/1.0" \
    "https://gitlab.com/api/v4/projects/$ENCODED_REPO/releases?per_page=5" 2>/dev/null || true)"
  REL_TAG=""
  APK_URL=""
  APK_NAME=""
  if [ -n "$RELEASE_JSON" ]; then
    PARSED_REL=""
    if has_working_python3; then
      PARSED_REL="$(printf '%s' "$RELEASE_JSON" | python3 -c '
import json, re, sys
repo = sys.argv[1]
flavor = sys.argv[2]
suffix = f"-{flavor}.apk"
try:
    rels = json.load(sys.stdin)
except Exception:
    sys.exit(0)
if isinstance(rels, dict):
    rels = [rels]
if not isinstance(rels, list):
    sys.exit(0)
for rel in rels:
    if not isinstance(rel, dict) or rel.get("upcoming_release"):
        continue
    tag = (rel.get("tag_name") or "").strip()
    url = ""
    chosen_name = ""
    assets = rel.get("assets") or {}
    links = assets.get("links") if isinstance(assets, dict) else []
    apks = []
    for link in links or []:
        cand = (link.get("direct_asset_url") or link.get("url") or "").strip()
        name = (link.get("name") or "").strip() or cand.split("/")[-1].split("?")[0]
        if cand.lower().startswith("https://") and (name.lower().endswith(".apk") or re.search(r"\.apk($|\?)", cand, re.I)):
            apks.append((name, cand))
    for name, cand in apks:
        if name.lower().endswith(suffix):
            url, chosen_name = cand, name
            break
    if not url:
        is_multi = any(n.lower().endswith("-direct.apk") or n.lower().endswith("-fdroid.apk") for n, _ in apks)
        if not is_multi and apks:
            chosen_name, url = apks[0]
    if not url and flavor == "direct" and rel.get("description"):
        m = re.search(r"((?:https://[^\s)\]\x22\x27<>]+|/uploads/[^\s)\]\x22\x27<>]+)\.apk)", rel["description"], re.I)
        if m:
            found = m.group(1)
            url = f"https://gitlab.com/{repo}{found}" if found.startswith("/") else found
            chosen_name = url.split("/")[-1].split("?")[0]
    if url.lower().startswith("https://"):
        print(tag)
        print(url)
        print(chosen_name)
        break
' "$GITLAB_REPO" "$FLAVOR" 2>/dev/null || true)"
    fi
    if [ -z "$PARSED_REL" ]; then
      PARSED_REL="$(printf '%s' "$RELEASE_JSON" | tr -d '\n\r' | sed 's/"tag_name"/\n"tag_name"/g' | awk -v repo="$GITLAB_REPO" -v fl="$FLAVOR" '
        /^"tag_name"[[:space:]]*:/ {
          if ($0 ~ /"upcoming_release"[[:space:]]*:[[:space:]]*true/) next
          line = $0
          tag = ""
          if (match(line, /^"tag_name"[[:space:]]*:[[:space:]]*"[^"]+"/)) {
            t = substr(line, RSTART, RLENGTH)
            sub(/^"tag_name"[[:space:]]*:[[:space:]]*"/, "", t)
            sub(/"$/, "", t)
            tag = t
          }
          url = ""
          tmp = line
          pat = "-" fl "\\.apk"
          while (match(tmp, /"(direct_asset_url|url)"[[:space:]]*:[[:space:]]*"https:\/\/[^"]*\.apk([^"]*)"/)) {
            m = substr(tmp, RSTART, RLENGTH)
            sub(/^"[^"]+"[[:space:]]*:[[:space:]]*"/, "", m)
            sub(/"$/, "", m)
            if (m ~ pat || url == "") {
              url = m
              if (m ~ pat) break
            }
            tmp = substr(tmp, RSTART + RLENGTH)
          }
          if (url ~ /^https:\/\//) {
            print tag
            print url
            exit
          }
        }
      ' || true)"
    fi
    if [ -n "$PARSED_REL" ]; then
      REL_TAG="$(printf '%s\n' "$PARSED_REL" | sed -n '1p')"
      APK_URL="$(printf '%s\n' "$PARSED_REL" | sed -n '2p')"
      APK_NAME="$(printf '%s\n' "$PARSED_REL" | sed -n '3p')"
    fi
  fi
  if [ -z "$APK_URL" ] || [[ ! "$APK_URL" =~ ^https:// ]]; then
    APK_NAME="CoreDPC-v9.5.0-${FLAVOR}.apk"
    APK_URL="https://gitlab.com/$GITLAB_REPO/-/releases/permalink/latest/downloads/$APK_NAME"
  fi
  if [ -n "$APK_NAME" ] && is_zip_or_apk "$COREDPC_HOME/downloads/$APK_NAME" 500000; then
    APK_PATH="$COREDPC_HOME/downloads/$APK_NAME"
    echo "[OK] Using cached latest release ($REL_TAG): $APK_PATH"
  elif [ -n "$REL_TAG" ] && is_zip_or_apk "$COREDPC_HOME/downloads/CoreDPC-${REL_TAG}-${FLAVOR}.apk" 500000; then
    APK_PATH="$COREDPC_HOME/downloads/CoreDPC-${REL_TAG}-${FLAVOR}.apk"
    echo "[OK] Using cached latest release ($REL_TAG): $APK_PATH"
  else
    if [ -n "$APK_NAME" ]; then
      CANDIDATE_DL="$COREDPC_HOME/downloads/$(basename "$APK_NAME")"
    elif [ -n "$REL_TAG" ]; then
      CANDIDATE_DL="$COREDPC_HOME/downloads/CoreDPC-${REL_TAG}-${FLAVOR}.apk"
    else
      CANDIDATE_DL="$COREDPC_HOME/downloads/CoreDPC-${FLAVOR}-latest.apk"
    fi
    if curl -fsSL --retry 3 --retry-delay 1 --connect-timeout 15 --max-time 180 -A "CoreDPC-Installer/1.0" "$APK_URL" -o "$CANDIDATE_DL.part" 2>/dev/null \
        && is_zip_or_apk "$CANDIDATE_DL.part" 500000; then
      mv "$CANDIDATE_DL.part" "$CANDIDATE_DL"
      APK_PATH="$CANDIDATE_DL"
    elif curl -fsSL --retry 2 --retry-delay 1 --connect-timeout 15 --max-time 180 -A "CoreDPC-Installer/1.0" \
        "https://github.com/blockerlab/coredpc/releases/latest/download/CoreDPC-${FLAVOR}.apk" -o "$CANDIDATE_DL.part" 2>/dev/null \
        && is_zip_or_apk "$CANDIDATE_DL.part" 500000; then
      mv "$CANDIDATE_DL.part" "$CANDIDATE_DL"
      APK_PATH="$CANDIDATE_DL"
    else
      rm -f "$CANDIDATE_DL.part"
    fi
  fi
fi

# Offline fallback to cached downloads
if [ -z "$APK_PATH" ]; then
  for candidate in "$COREDPC_HOME/downloads"/CoreDPC-*-"${FLAVOR}".apk "$COREDPC_HOME/downloads/CoreDPC-release.apk"; do
    [ -e "$candidate" ] || continue
    if is_zip_or_apk "$candidate" 500000; then
      APK_PATH="$candidate"
      break
    fi
  done
fi

while [ -z "$APK_PATH" ]; do
  echo "[WARN] Could not locate or download a valid CoreDPC APK automatically."
  prompt_read "Enter full path to CoreDPC APK (or 'q' to quit): " custom_apk
  custom_apk="${custom_apk%\"}"
  custom_apk="${custom_apk#\"}"
  custom_apk="${custom_apk%\'}"
  custom_apk="${custom_apk#\'}"
  custom_apk="${custom_apk/#\~/$HOME}"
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
VVAI_CAPTURED=0
ORIG_VVAI=""
if VVAI_RAW="$("$ADB_BIN" shell settings get global verifier_verify_adb_installs 2>/dev/null)"; then
  ORIG_VVAI="$(printf '%s' "$VVAI_RAW" | tr -d '\r')"
  VVAI_CAPTURED=1
fi
PVE_CAPTURED=0
ORIG_PVE=""
if PVE_RAW="$("$ADB_BIN" shell settings get global package_verifier_enable 2>/dev/null)"; then
  ORIG_PVE="$(printf '%s' "$PVE_RAW" | tr -d '\r')"
  PVE_CAPTURED=1
fi
restore_setting() {
  if [ -z "$2" ] || [ "$2" = "null" ]; then
    "$ADB_BIN" shell settings delete global "$1" >/dev/null 2>&1 || true
  else
    "$ADB_BIN" shell settings put global "$1" "$2" >/dev/null 2>&1 || true
  fi
}
restore_verifier() {
  if [ "$VVAI_CAPTURED" = "1" ]; then
    restore_setting verifier_verify_adb_installs "$ORIG_VVAI"
  fi
  if [ "$PVE_CAPTURED" = "1" ]; then
    restore_setting package_verifier_enable "$ORIG_PVE"
  fi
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

DP_OUT="$("$ADB_BIN" shell dumpsys device_policy 2>/dev/null | tr -d '\r' || true)"
DO_OK=0
PO_OK=0
if printf '%s\n' "$DP_OUT" | grep -q "ComponentInfo{${PACKAGE_NAME}/"; then
  echo "[OK] $PACKAGE_NAME is already Device Owner on this device."
  DO_OK=1
elif printf '%s\n' "$DP_OUT" | grep -q "ComponentInfo{${LEGACY_PACKAGE_NAME}/"; then
  echo ""
  echo "==> Legacy CoreDPC (${LEGACY_PACKAGE_NAME}) Device Owner detected!"
  if [ -n "$SDK_INT" ] && [ "$SDK_INT" -ge 28 ] 2>/dev/null; then
    echo "    Android 9+ supports zero-wipe ownership transfer to ${PACKAGE_NAME}."
    LEGACY_VC="$("$ADB_BIN" shell dumpsys package "$LEGACY_PACKAGE_NAME" 2>/dev/null | tr -d '\r' | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p' | head -n 1 || true)"
    if [ "${LEGACY_VC:-0}" -lt 9100 ] 2>/dev/null; then
      BRIDGE_LOCAL=""
      for b in "./TestDPC-Policy-Release.apk" "$SCRIPT_DIR/TestDPC-Policy-Release.apk" "$SCRIPT_DIR/../TestDPC-Policy-Release.apk" "$COREDPC_HOME/downloads/TestDPC-Policy-Release.apk"; do
        if is_zip_or_apk "$b" 500000; then BRIDGE_LOCAL="$b"; break; fi
      done
      if [ -z "$BRIDGE_LOCAL" ] && command -v curl >/dev/null 2>&1; then
        BRIDGE_URL="https://gitlab.com/$GITLAB_REPO/-/releases/permalink/latest/downloads/TestDPC-Policy-Release.apk"
        BRIDGE_GH_URL="https://github.com/blockerlab/coredpc/releases/latest/download/TestDPC-Policy-Release.apk"
        BRIDGE_DL="$COREDPC_HOME/downloads/TestDPC-Policy-Release.apk"
        (curl -fsSL --retry 2 --connect-timeout 15 --max-time 180 -A "CoreDPC-Installer/1.0" "$BRIDGE_URL" -o "$BRIDGE_DL.part" 2>/dev/null \
          || curl -fsSL --retry 2 --connect-timeout 15 --max-time 180 -A "CoreDPC-Installer/1.0" "$BRIDGE_GH_URL" -o "$BRIDGE_DL.part" 2>/dev/null) \
          && mv "$BRIDGE_DL.part" "$BRIDGE_DL" || rm -f "$BRIDGE_DL.part"
        is_zip_or_apk "$BRIDGE_DL" 500000 && BRIDGE_LOCAL="$BRIDGE_DL"
      fi
      if [ -n "$BRIDGE_LOCAL" ]; then
        echo "==> Upgrading legacy ${LEGACY_PACKAGE_NAME} to v9.1.0+ Migration Bridge..."
        "$ADB_BIN" install -r -d "$BRIDGE_LOCAL" || true
      fi
    fi
    "$ADB_BIN" shell pm grant "$PACKAGE_NAME" android.permission.WRITE_SECURE_SETTINGS || true
    "$ADB_BIN" shell appops set "$PACKAGE_NAME" GET_USAGE_STATS allow || true
    "$ADB_BIN" shell am start -n "$LEGACY_ACTIVITY_COMPONENT" --es coredpc_quick_action open_migration >/dev/null 2>&1 || true
    echo "==> Tap 'Migrate Automatically Now' on your phone to complete 1-tap Transfer Ownership."
    for _poll in $(seq 1 40); do
      sleep 3
      CUR_DP="$("$ADB_BIN" shell dumpsys device_policy 2>/dev/null | tr -d '\r' || true)"
      if printf '%s\n' "$CUR_DP" | grep -q "ComponentInfo{${PACKAGE_NAME}/"; then
        DO_OK=1
        break
      fi
    done
  else
    echo "[WARN] Android API < 28 does not support OS transferOwnership."
    echo "       Export Backup JSON in legacy CoreDPC, clear Device Owner, then re-run this script."
  fi
else
  echo "==> Setting CoreDPC as Device Owner..."
  while true; do
    DO_OUT="$("$ADB_BIN" shell dpm set-device-owner "$RECEIVER_COMPONENT" 2>&1 || true)"
    echo "$DO_OUT"
    if printf '%s' "$DO_OUT" | grep -q "Success"; then
      DO_OK=1
      break
    fi
    echo ""
    echo "[WARN] Device Owner setup did not succeed yet."
    echo "       Ensure accounts in Settings -> Accounts and secondary users (Dual Messenger / Secure Folder / Work Profile) are removed."
    echo "  [1] Open Accounts settings on phone & Retry"
    echo "  [2] Retry Device Owner now"
    echo "  [S] Skip (continue with partial setup)"
    prompt_read "Select [1/2/S] (default S): " do_choice
    case "${do_choice:-s}" in
      1)
        "$ADB_BIN" shell am start -a android.settings.SYNC_SETTINGS >/dev/null 2>&1 || true
        prompt_read "Remove accounts on your phone, then press [Enter] to retry..." _
        ;;
      2) ;;
      *)
        if [ "$ALLOW_PO" = "1" ]; then
          CUR_USR="$("$ADB_BIN" shell am get-current-user 2>/dev/null | tr -d '\r[:space:]' || true)"
          if ! [[ "$CUR_USR" =~ ^[0-9]+$ ]]; then
            CUR_USR="0"
          fi
          PO_OUT="$("$ADB_BIN" shell dpm set-profile-owner --user "$CUR_USR" "$RECEIVER_COMPONENT" 2>&1 || true)"
          echo "$PO_OUT"
          if printf '%s' "$PO_OUT" | grep -q "Success"; then
            PO_OK=1
          fi
        fi
        break
        ;;
    esac
  done
fi

echo "==> Granting system & anti-tamper permissions..."
"$ADB_BIN" shell pm grant "$PACKAGE_NAME" android.permission.WRITE_SECURE_SETTINGS || true
"$ADB_BIN" shell appops set "$PACKAGE_NAME" GET_USAGE_STATS allow || true
"$ADB_BIN" shell appops set "$PACKAGE_NAME" ACCESS_RESTRICTED_SETTINGS allow || true
"$ADB_BIN" shell appops set "$PACKAGE_NAME" SYSTEM_ALERT_WINDOW allow || true
"$ADB_BIN" shell dumpsys deviceidle whitelist "+$PACKAGE_NAME" || true
"$ADB_BIN" shell pm grant "$PACKAGE_NAME" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

if A11Y_RAW="$("$ADB_BIN" shell settings get secure enabled_accessibility_services 2>/dev/null)"; then
  CUR_A11Y="$(printf '%s' "$A11Y_RAW" | tr -d '\r')"
  # Strip any stale legacy com.afwsamples.testdpc entries and append com.blockerlab.coredpc component
  CLEAN_A11Y=""
  IFS=':' read -ra _a11y_parts <<< "$CUR_A11Y"
  _has_new=0
  for _part in "${_a11y_parts[@]}"; do
    [ -z "$_part" ] || [ "$_part" = "null" ] && continue
    case "$_part" in
      "${LEGACY_PACKAGE_NAME}/"*) continue ;;
      "$A11Y_SERVICE") _has_new=1 ;;
    esac
    CLEAN_A11Y="${CLEAN_A11Y:+${CLEAN_A11Y}:}${_part}"
  done
  if [ "$_has_new" = "0" ]; then
    NEW_A11Y="${CLEAN_A11Y:+${CLEAN_A11Y}:}${A11Y_SERVICE}"
  else
    NEW_A11Y="$CLEAN_A11Y"
  fi
  "$ADB_BIN" shell settings put secure enabled_accessibility_services "$NEW_A11Y" || true
  "$ADB_BIN" shell settings put secure accessibility_enabled 1 || true
else
  echo "[WARN] Could not read enabled_accessibility_services; skipping automatic update to avoid overwriting existing services."
fi

echo "==> Launching CoreDPC..."
"$ADB_BIN" shell am start -n "$ACTIVITY_COMPONENT" >/dev/null 2>&1 || true

if [ "$DO_OK" = "1" ] && "$ADB_BIN" shell pm path "$LEGACY_PACKAGE_NAME" >/dev/null 2>&1; then
  prompt_read "Uninstall legacy $LEGACY_PACKAGE_NAME cleanly now? [Y/n]: " rm_old
  if [ -z "$rm_old" ] || [[ "$rm_old" =~ ^([Yy]|[Yy][Ee][Ss])$ ]]; then
    "$ADB_BIN" uninstall "$LEGACY_PACKAGE_NAME" || true
  fi
fi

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
