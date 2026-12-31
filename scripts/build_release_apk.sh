#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"

cd "$PROJECT_ROOT"

FLAVOR="release"
SKIP_TESTS=0

while [ $# -gt 0 ]; do
  case "$1" in
    --flavor)
      if [ $# -lt 2 ] || [ -z "${2:-}" ]; then
        echo "Error: --flavor requires one of: release, direct, fdroid, bridge, all" >&2
        exit 1
      fi
      FLAVOR="$2"
      shift
      ;;
    --flavor=*)
      FLAVOR="${1#--flavor=}"
      ;;
    --skip-tests)
      SKIP_TESTS=1
      ;;
    -h|--help)
      echo "Usage: $0 [--flavor release|direct|fdroid|bridge|all] [--skip-tests]"
      exit 0
      ;;
    *)
      echo "Error: Unknown argument '$1'" >&2
      exit 1
      ;;
  esac
  shift
done

case "$FLAVOR" in
  release|direct|fdroid|bridge|all) ;;
  *)
    echo "Error: Invalid --flavor '$FLAVOR'. Expected: release, direct, fdroid, bridge, all." >&2
    exit 1
    ;;
esac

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

MANIFEST_FILE="$PROJECT_ROOT/src/main/AndroidManifest.xml"
VERSION_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$MANIFEST_FILE" | head -n 1)"
if [ -z "$VERSION_NAME" ]; then
  echo "Error: Could not extract android:versionName from $MANIFEST_FILE" >&2
  exit 1
fi

SIGNING_ENV="${COREDPC_SIGNING_ENV:-$HOME/.coredpc/signing.env}"
if [ -f "$SIGNING_ENV" ]; then
  # Preserve caller-provided env overrides if already exported
  _CALLER_KEYSTORE="${COREDPC_KEYSTORE:-}"
  _CALLER_KS_PASS="${COREDPC_KS_PASS:-}"
  _CALLER_KEY_PASS="${COREDPC_KEY_PASS:-}"
  _CALLER_ALIAS="${KEYSTORE_ALIAS:-}"
  # shellcheck disable=SC1090
  source "$SIGNING_ENV"
  [ -n "$_CALLER_KEYSTORE" ] && COREDPC_KEYSTORE="$_CALLER_KEYSTORE"
  [ -n "$_CALLER_KS_PASS" ] && COREDPC_KS_PASS="$_CALLER_KS_PASS"
  [ -n "$_CALLER_KEY_PASS" ] && COREDPC_KEY_PASS="$_CALLER_KEY_PASS"
  [ -n "$_CALLER_ALIAS" ] && KEYSTORE_ALIAS="$_CALLER_ALIAS"
fi

KEYSTORE="${COREDPC_KEYSTORE:-}"
if [ -z "$KEYSTORE" ]; then
  if [ -f "$HOME/.coredpc/release.keystore" ]; then
    KEYSTORE="$HOME/.coredpc/release.keystore"
  else
    KEYSTORE="$PROJECT_ROOT/keystore/release.keystore"
  fi
fi
KEYSTORE_ALIAS="${KEYSTORE_ALIAS:-testdpc}"

if [ ! -f "$KEYSTORE" ]; then
  echo "Error: Signing keystore not found at $KEYSTORE"
  echo "Private release keystores are excluded from git so third parties cannot re-sign replacements."
  echo "Provide COREDPC_KEYSTORE=/path/to/your.keystore (and optional COREDPC_KS_PASS / COREDPC_KEY_PASS),"
  echo "or generate your own private keystore with keytool outside version control."
  exit 1
fi

sha256_file() {
  local target="$1"
  if command -v sha256sum >/dev/null 2>&1; then
    (cd "$(dirname "$target")" && sha256sum "$(basename "$target")")
  else
    (cd "$(dirname "$target")" && shasum -a 256 "$(basename "$target")")
  fi
}

# Run native macOS Bazel outside /private/var/tmp (which CoreVeto blocks as a transient drop zone).
BAZEL_STARTUP_ARGS=()
if [ "$(uname -s)" = "Darwin" ]; then
  BAZEL_OUTPUT_USER_ROOT="${COREDPC_BAZEL_OUTPUT_USER_ROOT:-$HOME/Library/Caches/bazel-out}"
  mkdir -p "$BAZEL_OUTPUT_USER_ROOT"
  BAZEL_STARTUP_ARGS+=(--output_user_root="$BAZEL_OUTPUT_USER_ROOT")
elif [ -n "${COREDPC_BAZEL_OUTPUT_USER_ROOT:-}" ]; then
  mkdir -p "$COREDPC_BAZEL_OUTPUT_USER_ROOT"
  BAZEL_STARTUP_ARGS+=(--output_user_root="$COREDPC_BAZEL_OUTPUT_USER_ROOT")
fi

if [ "$SKIP_TESTS" != "1" ]; then
  echo "==> Running automated test suite..."
  bazel ${BAZEL_STARTUP_ARGS[@]+"${BAZEL_STARTUP_ARGS[@]}"} test //:ContextBrainTest //:PendingChangeTest //:AppQuotaManagerTest //:PanicLockManagerTest //:NfcTagLockManagerTest //:AccountabilityAlertManagerTest //:BooleanParserTest //:StringParserTest --test_output=errors
fi

build_and_sign_flavor() {
  local bazel_target="$1"
  local unsigned_rel="$2"
  local output_apk="$3"

  echo "==> Building $bazel_target ..."
  bazel ${BAZEL_STARTUP_ARGS[@]+"${BAZEL_STARTUP_ARGS[@]}"} build "$bazel_target"

  local unsigned_apk="$PROJECT_ROOT/$unsigned_rel"
  if [ ! -f "$unsigned_apk" ]; then
    echo "Error: Built unsigned APK not found at $unsigned_apk" >&2
    exit 1
  fi

  echo "==> Aligning $(basename "$output_apk") with zipalign..."
  rm -f "$output_apk" "${output_apk}.idsig"
  zipalign -f -p 4 "$unsigned_apk" "$output_apk"

  echo "==> Signing $(basename "$output_apk") with release key (alias=$KEYSTORE_ALIAS)..."
  local sign_args=(--ks "$KEYSTORE" --ks-key-alias "$KEYSTORE_ALIAS")
  if [ -n "${COREDPC_KS_PASS:-}" ]; then
    sign_args+=(--ks-pass env:COREDPC_KS_PASS)
  fi
  if [ -n "${COREDPC_KEY_PASS:-}" ]; then
    sign_args+=(--key-pass env:COREDPC_KEY_PASS)
  fi
  apksigner sign "${sign_args[@]}" "$output_apk"

  echo "==> Verifying signature for $(basename "$output_apk")..."
  apksigner verify --verbose "$output_apk"
  rm -f "${output_apk}.idsig"
}

DIRECT_APK="$PROJECT_ROOT/CoreDPC-v${VERSION_NAME}-direct.apk"
FDROID_APK="$PROJECT_ROOT/CoreDPC-v${VERSION_NAME}-fdroid.apk"
BRIDGE_APK="$PROJECT_ROOT/TestDPC-Policy-Release.apk"
BUILT_APKS=()

if [ "$FLAVOR" = "fdroid" ] || [ "$FLAVOR" = "all" ]; then
  build_and_sign_flavor "//:coredpc_fdroid" "bazel-bin/coredpc_fdroid_unsigned.apk" "$FDROID_APK"
  BUILT_APKS+=("$FDROID_APK")
fi

if [ "$FLAVOR" = "direct" ] || [ "$FLAVOR" = "release" ] || [ "$FLAVOR" = "all" ]; then
  build_and_sign_flavor "//:coredpc_direct" "bazel-bin/coredpc_direct_unsigned.apk" "$DIRECT_APK"
  BUILT_APKS+=("$DIRECT_APK")
fi

if [ "$FLAVOR" = "bridge" ] || [ "$FLAVOR" = "release" ] || [ "$FLAVOR" = "all" ]; then
  build_and_sign_flavor "//:coredpc_legacy_bridge" "bazel-bin/coredpc_legacy_bridge_unsigned.apk" "$BRIDGE_APK"
  BUILT_APKS+=("$BRIDGE_APK")
  sha256_file "$BRIDGE_APK" > "${BRIDGE_APK}.sha256"
  echo "==> Wrote legacy Bridge digest: ${BRIDGE_APK}.sha256"
fi

SHA256SUMS_FILE="$PROJECT_ROOT/SHA256SUMS.txt"
: > "$SHA256SUMS_FILE"
for candidate in "${BUILT_APKS[@]}"; do
  LINE="$(sha256_file "$candidate")"
  echo "$LINE" >> "$SHA256SUMS_FILE"
  if [ "$candidate" = "$DIRECT_APK" ]; then
    DIRECT_HASH="$(printf '%s' "$LINE" | awk '{print $1}')"
    echo "${DIRECT_HASH}  CoreDPC-direct.apk" >> "$SHA256SUMS_FILE"
  fi
done
echo "==> Wrote unified checksum manifest: $SHA256SUMS_FILE"

echo ""
echo "=========================================================="
echo "SUCCESS! Production-signed release artifact(s) ready:"
for apk in "${BUILT_APKS[@]}"; do
  echo "  - $apk"
done
echo "  - $SHA256SUMS_FILE"
if [ -f "${BRIDGE_APK}.sha256" ]; then
  echo "  - ${BRIDGE_APK}.sha256"
fi
echo "=========================================================="
