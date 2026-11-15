#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"
cd "$PROJECT_ROOT"

export PATH="$HOME/android-tools/sdk/platform-tools:$PATH"

DEVICE_ENV="${COREDPC_DEVICE_ENV:-$HOME/.coredpc/device.env}"
APK_PATH="$PROJECT_ROOT/TestDPC-Policy-Release.apk"
BUILD_FIRST=false

for arg in "$@"; do
  case "$arg" in
    --build|-b)
      BUILD_FIRST=true
      ;;
    *)
      APK_PATH="$arg"
      ;;
  esac
done

if [ "$BUILD_FIRST" = true ] || [ ! -f "$APK_PATH" ]; then
  "$SCRIPT_DIR/build_release_apk.sh"
fi

if [ ! -f "$APK_PATH" ]; then
  echo "Error: APK not found at $APK_PATH"
  exit 1
fi

COREDPC_ADB_SERIAL=""
COREDPC_ADB_MODEL=""
COREDPC_ADB_LAST_ENDPOINT=""
if [ -f "$DEVICE_ENV" ]; then
  # shellcheck disable=SC1090
  source "$DEVICE_ENV"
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
  local prefix="${want_serial%%._adb-tls-connect._tcp}"
  if [ -n "$prefix" ]; then
    local match
    match="$(printf '%s\n' "$connected" | grep -F "$prefix" | head -n 1 || true)"
    if [ -n "$match" ]; then
      printf '%s\n' "$match"
      return 0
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

mkdir -p "$(dirname "$DEVICE_ENV")"
umask 077
cat > "$DEVICE_ENV" <<EOF
COREDPC_ADB_SERIAL="$TARGET"
COREDPC_ADB_MODEL="${MODEL:-$COREDPC_ADB_MODEL}"
COREDPC_ADB_LAST_ENDPOINT="$COREDPC_ADB_LAST_ENDPOINT"
EOF

echo "==> Remembering device ${MODEL:-unknown} ($TARGET) in $DEVICE_ENV"
echo "==> Installing $(basename "$APK_PATH") to $TARGET..."
adb -s "$TARGET" install -r "$APK_PATH"
echo "SUCCESS! Installed $(basename "$APK_PATH") on ${MODEL:-$TARGET}."
