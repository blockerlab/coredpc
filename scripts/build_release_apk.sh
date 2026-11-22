#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"

cd "$PROJECT_ROOT"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-tools/sdk}"
BUILD_TOOLS_DIR=""
if [ -d "$ANDROID_HOME/build-tools/35.0.0" ]; then
  BUILD_TOOLS_DIR="$ANDROID_HOME/build-tools/35.0.0"
elif [ -d "$ANDROID_HOME/build-tools" ]; then
  LATEST_BT="$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | xargs -I{} basename {} | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1 || true)"
  if [ -n "$LATEST_BT" ]; then
    BUILD_TOOLS_DIR="$ANDROID_HOME/build-tools/$LATEST_BT"
  fi
fi

export PATH="$HOME/android-tools/bin:$ANDROID_HOME/platform-tools${BUILD_TOOLS_DIR:+:$BUILD_TOOLS_DIR}:$HOME/android-tools/jdk/bin:$PATH"

for tool in bazel zipalign apksigner; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "Error: '$tool' not found in PATH (ANDROID_HOME=$ANDROID_HOME)." >&2
    exit 1
  fi
done

echo "==> Running automated test suite..."
bazel test //:PendingChangeTest --test_output=errors

echo "==> Building TestDPC APK..."
bazel build //:testdpc

UNSIGNED_APK="$PROJECT_ROOT/bazel-bin/testdpc_unsigned.apk"
OUTPUT_APK="$PROJECT_ROOT/TestDPC-Policy-Release.apk"
SIGNING_ENV="${COREDPC_SIGNING_ENV:-$HOME/.coredpc/signing.env}"
if [ -f "$SIGNING_ENV" ]; then
  # shellcheck disable=SC1090
  source "$SIGNING_ENV"
fi

KEYSTORE="${COREDPC_KEYSTORE:-$PROJECT_ROOT/keystore/release.keystore}"
if [ ! -f "$KEYSTORE" ] && [ -f "$HOME/.coredpc/release.keystore" ]; then
  KEYSTORE="$HOME/.coredpc/release.keystore"
fi

if [ ! -f "$KEYSTORE" ]; then
  echo "Error: Signing keystore not found at $KEYSTORE"
  echo "Private release keystores are excluded from git so third parties cannot re-sign replacements."
  echo "Provide COREDPC_KEYSTORE=/path/to/your.keystore (and optional COREDPC_KS_PASS / COREDPC_KEY_PASS),"
  echo "or generate your own private keystore with keytool outside version control."
  exit 1
fi

echo "==> Aligning APK with zipalign..."
rm -f "$OUTPUT_APK"
zipalign -p 4 "$UNSIGNED_APK" "$OUTPUT_APK"

echo "==> Signing APK with release key..."
SIGN_ARGS=(--ks "$KEYSTORE")
if [ -n "${COREDPC_KS_PASS:-}" ]; then
  SIGN_ARGS+=(--ks-pass env:COREDPC_KS_PASS)
fi
if [ -n "${COREDPC_KEY_PASS:-}" ]; then
  SIGN_ARGS+=(--key-pass env:COREDPC_KEY_PASS)
fi
apksigner sign "${SIGN_ARGS[@]}" "$OUTPUT_APK"

echo "==> Verifying signature..."
apksigner verify --verbose "$OUTPUT_APK"

echo ""
echo "=========================================================="
echo "SUCCESS! Production-signed release APK created at:"
echo "$OUTPUT_APK"
echo "=========================================================="
