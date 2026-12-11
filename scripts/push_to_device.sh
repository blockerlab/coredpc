#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"
cd "$PROJECT_ROOT"

export PATH="$HOME/android-tools/sdk/platform-tools:$PATH"

DEVICE_ENV="${COREDPC_DEVICE_ENV:-$HOME/.coredpc/device.env}"
FLAVOR="direct"
APK_PATH=""
BUILD_FIRST=false
EXPLICIT_APK=false

while [ $# -gt 0 ]; do
  case "$1" in
    --build|-b)
      BUILD_FIRST=true
      ;;
    --flavor)
      if [ $# -lt 2 ] || [ -z "${2:-}" ]; then
        echo "Error: --flavor requires direct, fdroid, or bridge." >&2
        exit 1
      fi
      FLAVOR="$2"
      shift
      ;;
    --flavor=*)
      FLAVOR="${1#--flavor=}"
      ;;
    --apk)
      if [ $# -lt 2 ] || [ -z "${2:-}" ]; then
        echo "Error: --apk requires a file path." >&2
        exit 1
      fi
      APK_PATH="$2"
      EXPLICIT_APK=true
      shift
      ;;
    --apk=*)
      APK_PATH="${1#--apk=}"
      if [ -z "$APK_PATH" ]; then
        echo "Error: --apk= requires a non-empty file path." >&2
        exit 1
      fi
      EXPLICIT_APK=true
      ;;
    --*|-*)
      echo "Error: Unknown option '$1'" >&2
      exit 1
      ;;
    *)
      APK_PATH="$1"
      EXPLICIT_APK=true
      ;;
  esac
  shift
done

MANIFEST_VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$PROJECT_ROOT/src/main/AndroidManifest.xml" | head -n 1)"
if [ "$EXPLICIT_APK" = false ]; then
  case "$FLAVOR" in
    direct)
      APK_PATH="$PROJECT_ROOT/CoreDPC-v${MANIFEST_VERSION}-direct.apk"
      if [ ! -f "$APK_PATH" ]; then
        NEWEST_DIRECT="$(ls -t "$PROJECT_ROOT"/CoreDPC-v*-direct.apk 2>/dev/null | head -n 1 || true)"
        [ -n "$NEWEST_DIRECT" ] && APK_PATH="$NEWEST_DIRECT"
      fi
      ;;
    fdroid)
      APK_PATH="$PROJECT_ROOT/CoreDPC-v${MANIFEST_VERSION}-fdroid.apk"
      if [ ! -f "$APK_PATH" ]; then
        NEWEST_FDROID="$(ls -t "$PROJECT_ROOT"/CoreDPC-v*-fdroid.apk 2>/dev/null | head -n 1 || true)"
        [ -n "$NEWEST_FDROID" ] && APK_PATH="$NEWEST_FDROID"
      fi
      ;;
    bridge)
      APK_PATH="$PROJECT_ROOT/TestDPC-Policy-Release.apk"
      ;;
    *)
      echo "Error: Unknown --flavor '$FLAVOR' (expected direct, fdroid, or bridge)." >&2
      exit 1
      ;;
  esac
fi

if [ "$EXPLICIT_APK" = true ] && [ ! -f "$APK_PATH" ]; then
  echo "Error: Specified APK not found at $APK_PATH" >&2
  exit 1
fi

if [ "$BUILD_FIRST" = true ] || { [ "$EXPLICIT_APK" = false ] && [ ! -f "$APK_PATH" ]; }; then
  "$SCRIPT_DIR/build_release_apk.sh" --flavor "$FLAVOR"
fi

if [ ! -f "$APK_PATH" ]; then
  echo "Error: APK not found at $APK_PATH" >&2
  exit 1
fi

COREDPC_ADB_SERIAL=""
COREDPC_ADB_MODEL=""
COREDPC_ADB_LAST_ENDPOINT=""
if [ -f "$DEVICE_ENV" ]; then
  while IFS='=' read -r env_k env_v; do
    case "$env_k" in
      COREDPC_ADB_SERIAL|COREDPC_ADB_MODEL|COREDPC_ADB_LAST_ENDPOINT)
        env_v="${env_v%\"}"
        env_v="${env_v#\"}"
        env_v="${env_v%\'}"
        env_v="${env_v#\'}"
        printf -v "$env_k" '%s' "$env_v"
        ;;
    esac
  done < "$DEVICE_ENV"
fi

find_connected_target() {
  local want_serial="$1"
  local connected
  connected="$(adb devices | awk 'NR>1 && $2=="device" {print $1}')"
  if [ -z "$connected" ]; then
    return 1
  fi
  if [ -n "$want_serial" ] && printf '%s\n' "$connected" | grep -Fxq "$want_serial"; then
    printf '%s\n' "$want_serial"
    return 0
  fi
  if [ -n "$want_serial" ]; then
    local prefix="${want_serial%%._adb-tls-connect._tcp}"
    if [ "$prefix" != "$want_serial" ] && [ -n "$prefix" ]; then
      local match
      match="$(printf '%s\n' "$connected" | awk -v p="$prefix" 'index($0, p ".") == 1 || $0 == p {print; exit}' || true)"
      if [ -n "$match" ]; then
        printf '%s\n' "$match"
        return 0
      fi
    fi
  fi
  if [ -n "$COREDPC_ADB_LAST_ENDPOINT" ] && printf '%s\n' "$connected" | grep -Fxq "$COREDPC_ADB_LAST_ENDPOINT"; then
    printf '%s\n' "$COREDPC_ADB_LAST_ENDPOINT"
    return 0
  fi
  printf '%s\n' "$connected" | head -n 1
  return 0
}

TARGET="$(find_connected_target "$COREDPC_ADB_SERIAL" || true)"

# If not connected yet, try mDNS Wireless Debugging auto-discovery or last saved IP:port
MDNS_ENDPOINT=""
if [ -n "$COREDPC_ADB_SERIAL" ]; then
  PREFIX="${COREDPC_ADB_SERIAL%%._adb-tls-connect._tcp}"
  MDNS_ENDPOINT="$(adb mdns services 2>/dev/null | awk -v p="$PREFIX" '$1==p && $2=="_adb-tls-connect._tcp" {print $3; exit}' || true)"
fi

if [ -z "$TARGET" ] && [ -n "$MDNS_ENDPOINT" ]; then
  echo "==> Reconnecting via Wireless Debugging mDNS ($MDNS_ENDPOINT)..."
  adb connect "$MDNS_ENDPOINT" || true
  TARGET="$(find_connected_target "$COREDPC_ADB_SERIAL" || true)"
fi

if [ -z "$TARGET" ] && [ -n "$COREDPC_ADB_LAST_ENDPOINT" ]; then
  echo "==> Trying remembered Wireless Debugging endpoint ($COREDPC_ADB_LAST_ENDPOINT)..."
  adb connect "$COREDPC_ADB_LAST_ENDPOINT" || true
  TARGET="$(find_connected_target "$COREDPC_ADB_SERIAL" || true)"
fi

if [ -z "$TARGET" ]; then
  echo "Error: No authorized ADB device found."
  echo "Turn on Wireless Debugging on your phone (or plug in USB), then re-run:"
  echo "  ./scripts/push_to_device.sh"
  exit 1
fi

MODEL="$(adb -s "$TARGET" shell getprop ro.product.model 2>/dev/null | tr -d '\r' || true)"
LIVE_PREFIX="${TARGET%%._adb-tls-connect._tcp}"
LIVE_MDNS="$(adb mdns services 2>/dev/null | awk -v p="$LIVE_PREFIX" '$1==p && $2=="_adb-tls-connect._tcp" {print $3; exit}' || true)"
if [ -n "$LIVE_MDNS" ]; then
  COREDPC_ADB_LAST_ENDPOINT="$LIVE_MDNS"
elif [[ "$TARGET" == *:* ]]; then
  COREDPC_ADB_LAST_ENDPOINT="$TARGET"
fi

sanitize_env_val() {
  printf '%s' "$1" | tr -d '\r\n"'\''$`\\'
}

mkdir -p "$(dirname "$DEVICE_ENV")"
umask 077
{
  printf 'COREDPC_ADB_SERIAL="%s"\n' "$(sanitize_env_val "$TARGET")"
  printf 'COREDPC_ADB_MODEL="%s"\n' "$(sanitize_env_val "${MODEL:-$COREDPC_ADB_MODEL}")"
  printf 'COREDPC_ADB_LAST_ENDPOINT="%s"\n' "$(sanitize_env_val "$COREDPC_ADB_LAST_ENDPOINT")"
} > "$DEVICE_ENV"

echo "==> Remembering device ${MODEL:-unknown} ($TARGET) in $DEVICE_ENV"
echo "==> Installing $(basename "$APK_PATH") to $TARGET..."
adb -s "$TARGET" install -r "$APK_PATH"

TARGET_PKG=""
if command -v aapt2 >/dev/null 2>&1; then
  TARGET_PKG="$(aapt2 dump badging "$APK_PATH" 2>/dev/null | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -n 1 || true)"
fi
if [ -z "$TARGET_PKG" ]; then
  if [ "$FLAVOR" = "bridge" ] || [[ "$(basename "$APK_PATH")" == TestDPC* ]]; then
    TARGET_PKG="com.afwsamples.testdpc"
  else
    TARGET_PKG="com.blockerlab.coredpc"
  fi
fi
adb -s "$TARGET" shell am start -n "${TARGET_PKG}/com.afwsamples.testdpc.PolicyManagementActivity" >/dev/null 2>&1 || true
echo "SUCCESS! Installed $(basename "$APK_PATH") ($TARGET_PKG) on ${MODEL:-$TARGET}."
