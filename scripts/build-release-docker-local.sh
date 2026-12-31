#!/usr/bin/env bash
set -euo pipefail

# Build & test CoreDPC APKs locally inside native linux/arm64 Docker (debian:bookworm-slim)
# with native ARM64 JDK 17 + Bazel 7.4.1 (zero Rosetta on Java/Bazel, avoiding the JDK 11
# ProcessReaper zombie deadlock under Rosetta), using amd64 multiarch libs solely for aapt2/zipalign,
# and sign strictly on the macOS host so private keystores never enter Docker.
# Usage:
#   bash ./scripts/build-release-docker-local.sh [--skip-tests] [--rebuild-image]

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"
cd "$PROJECT_ROOT"

SKIP_TESTS=0
REBUILD_IMAGE=0
for arg in "$@"; do
  case "$arg" in
    --skip-tests)
      SKIP_TESTS=1
      ;;
    --rebuild-image)
      REBUILD_IMAGE=1
      ;;
    -h|--help)
      echo "Usage: bash ./scripts/build-release-docker-local.sh [--skip-tests] [--rebuild-image]"
      exit 0
      ;;
    *)
      echo "ERROR: Unknown argument '$arg'" >&2
      exit 1
      ;;
  esac
done

if ! command -v docker >/dev/null 2>&1 || ! docker info >/dev/null 2>&1; then
  echo "ERROR: Docker / OrbStack is not running. Start OrbStack or Docker Desktop first." >&2
  exit 1
fi

MANIFEST_FILE="$PROJECT_ROOT/src/main/AndroidManifest.xml"
VERSION_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$MANIFEST_FILE" | head -n 1)"
if [[ -z "$VERSION_NAME" ]]; then
  echo "ERROR: Could not extract android:versionName from $MANIFEST_FILE" >&2
  exit 1
fi

# Locate host signing config before starting the Docker build so we fail fast if missing.
SIGNING_ENV="${COREDPC_SIGNING_ENV:-$HOME/.coredpc/signing.env}"
if [[ -f "$SIGNING_ENV" ]]; then
  _CALLER_KEYSTORE="${COREDPC_KEYSTORE:-}"
  _CALLER_KS_PASS="${COREDPC_KS_PASS:-}"
  _CALLER_KEY_PASS="${COREDPC_KEY_PASS:-}"
  _CALLER_ALIAS="${KEYSTORE_ALIAS:-}"
  # shellcheck disable=SC1090
  source "$SIGNING_ENV"
  [[ -n "$_CALLER_KEYSTORE" ]] && COREDPC_KEYSTORE="$_CALLER_KEYSTORE"
  [[ -n "$_CALLER_KS_PASS" ]] && COREDPC_KS_PASS="$_CALLER_KS_PASS"
  [[ -n "$_CALLER_KEY_PASS" ]] && COREDPC_KEY_PASS="$_CALLER_KEY_PASS"
  [[ -n "$_CALLER_ALIAS" ]] && KEYSTORE_ALIAS="$_CALLER_ALIAS"
fi

KEYSTORE="${COREDPC_KEYSTORE:-}"
if [[ -z "$KEYSTORE" ]]; then
  if [[ -f "$HOME/.coredpc/release.keystore" ]]; then
    KEYSTORE="$HOME/.coredpc/release.keystore"
  else
    KEYSTORE="$PROJECT_ROOT/keystore/release.keystore"
  fi
fi
KEYSTORE_ALIAS="${KEYSTORE_ALIAS:-testdpc}"

if [[ ! -f "$KEYSTORE" ]]; then
  echo "ERROR: Signing keystore not found at $KEYSTORE" >&2
  exit 1
fi

export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-tools/sdk}"
BUILD_TOOLS_DIR=""
if [[ -d "$ANDROID_HOME/build-tools/35.0.0" ]]; then
  BUILD_TOOLS_DIR="$ANDROID_HOME/build-tools/35.0.0"
elif [[ -d "$ANDROID_HOME/build-tools" ]]; then
  LATEST_BT="$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | xargs -I{} basename {} | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1 || true)"
  if [[ -n "$LATEST_BT" ]]; then
    BUILD_TOOLS_DIR="$ANDROID_HOME/build-tools/$LATEST_BT"
  fi
fi
export PATH="$HOME/android-tools/jdk/bin${BUILD_TOOLS_DIR:+:$BUILD_TOOLS_DIR}:$PATH"

if ! command -v apksigner >/dev/null 2>&1; then
  echo "ERROR: Host 'apksigner' not found (ANDROID_HOME=$ANDROID_HOME)." >&2
  exit 1
fi

BUILDER_IMAGE="coredpc-builder:bookworm-arm64-v1"
if [[ "$REBUILD_IMAGE" -eq 1 ]] || ! docker image inspect "$BUILDER_IMAGE" >/dev/null 2>&1; then
  echo "==> Building cached local ARM64 Docker builder image (${BUILDER_IMAGE})..."
  docker build --platform linux/arm64 -t "$BUILDER_IMAGE" - <<'DOCKERFILE'
FROM debian:bookworm-slim
ENV DEBIAN_FRONTEND=noninteractive
RUN dpkg --add-architecture amd64 \
 && apt-get -o Acquire::ForceIPv4=true -o Acquire::Retries=5 -o Acquire::http::Timeout=30 update \
 && apt-get -o Acquire::ForceIPv4=true -o Acquire::Retries=5 -o Acquire::http::Timeout=30 install -y --no-install-recommends \
      openjdk-17-jdk-headless curl unzip git python3 ed gcc g++ ca-certificates rsync \
      libc6:amd64 libstdc++6:amd64 zlib1g:amd64 \
 && rm -rf /var/lib/apt/lists/*
DOCKERFILE
fi

echo "==> Building & testing CoreDPC v${VERSION_NAME} inside cached ${BUILDER_IMAGE} on ext4 (zero GitLab CI, keystore NOT mounted)..."
docker run --rm --platform linux/arm64 \
  -v "$PROJECT_ROOT:/work" \
  -v "coredpc-bazel-arm64:/bazel-ext4" \
  -w /work \
  -e "SKIP_TESTS=${SKIP_TESTS}" \
  -e "VERSION_NAME=${VERSION_NAME}" \
  "$BUILDER_IMAGE" \
  bash -lc '
    set -euo pipefail
    export DEBIAN_FRONTEND=noninteractive
    export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"

    BAZEL_VERSION="7.4.1"
    BAZEL_SHA256="d7aedc8565ed47b6231badb80b09f034e389c5f2b1c2ac2c55406f7c661d8b88"
    ANDROID_CMDLINETOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"

    mkdir -p /bazel-ext4/bazel /bazel-ext4/android-sdk /bazel-ext4/repo-cache /bazel-ext4/user-root /bazel-ext4/src /work/dist

    BAZEL_BIN="/bazel-ext4/bazel/bazel-${BAZEL_VERSION}-arm64"
    if [ ! -x "$BAZEL_BIN" ]; then
      echo "==> Downloading Bazel ${BAZEL_VERSION} (linux-arm64)..."
      curl -fsSL "https://github.com/bazelbuild/bazel/releases/download/${BAZEL_VERSION}/bazel-${BAZEL_VERSION}-linux-arm64" -o "${BAZEL_BIN}.tmp"
      echo "${BAZEL_SHA256}  ${BAZEL_BIN}.tmp" | sha256sum -c -
      chmod +x "${BAZEL_BIN}.tmp"
      mv "${BAZEL_BIN}.tmp" "$BAZEL_BIN"
    fi
    ln -sf "$BAZEL_BIN" /usr/local/bin/bazel

    export ANDROID_HOME="/bazel-ext4/android-sdk"
    if [ ! -d "$ANDROID_HOME/platforms/android-35" ] || [ ! -d "$ANDROID_HOME/build-tools/35.0.0" ]; then
      if [ -d "/work/.ci-cache/android-sdk/platforms/android-35" ] && [ -d "/work/.ci-cache/android-sdk/build-tools/35.0.0" ]; then
        echo "==> Seeding Android SDK 35 from /work/.ci-cache onto ext4..."
        rsync -a /work/.ci-cache/android-sdk/ "$ANDROID_HOME/"
      else
        SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
        if [ ! -x "$SDKMANAGER" ]; then
          echo "==> Downloading Android command-line tools..."
          TMP_ZIP="$(mktemp /tmp/cmdtools-XXXXXX.zip)"
          curl -fsSL "$ANDROID_CMDLINETOOLS_URL" -o "$TMP_ZIP"
          TMP_UNZIP="$(mktemp -d /tmp/cmdtools-XXXXXX)"
          unzip -q "$TMP_ZIP" -d "$TMP_UNZIP"
          mkdir -p "$ANDROID_HOME/cmdline-tools"
          rm -rf "$ANDROID_HOME/cmdline-tools/latest"
          mv "$TMP_UNZIP/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
          rm -rf "$TMP_ZIP" "$TMP_UNZIP"
        fi
        yes | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses >/dev/null || true
        echo "==> Installing Android API 35 platform & build-tools 35.0.0..."
        "$SDKMANAGER" --sdk_root="$ANDROID_HOME" "platforms;android-35" "build-tools;35.0.0" >/dev/null
      fi
    fi

    if [ -d "/work/.ci-cache/bazel-repo-cache/content_addressable" ] && [ ! -f "/bazel-ext4/.repo-cache-seeded" ]; then
      echo "==> Seeding Bazel repository cache onto ext4..."
      rsync -a --ignore-existing /work/.ci-cache/bazel-repo-cache/ /bazel-ext4/repo-cache/
      touch /bazel-ext4/.repo-cache-seeded
    fi

    echo "==> Syncing repo sources onto native Linux ext4 (/bazel-ext4/src)..."
    rsync -a --delete \
      --exclude=".git" \
      --exclude=".ci-cache" \
      --exclude="dist" \
      --exclude="bazel-*" \
      --exclude="*.apk" \
      --exclude="*.apk.sha256" \
      --exclude="SHA256SUMS.txt" \
      --exclude="keystore" \
      /work/ /bazel-ext4/src/

    mkdir -p /bazel-ext4/src/libs
    cp -f "$ANDROID_HOME/platforms/android-35/android.jar" /bazel-ext4/src/libs/android.jar
    export PATH="$ANDROID_HOME/build-tools/35.0.0:$PATH"
    cd /bazel-ext4/src

    BAZEL_STARTUP=(--output_user_root=/bazel-ext4/user-root --host_jvm_args=-Xmx2048m)
    BAZEL_COMMON=(
      --repository_cache=/bazel-ext4/repo-cache
      --spawn_strategy=local
      --tool_java_runtime_version=local_jdk
      --java_runtime_version=local_jdk
      --noexperimental_check_desugar_deps
      --jobs=6
      --http_timeout_scaling=3.0
    )

    if [ "$SKIP_TESTS" != "1" ]; then
      echo "==> Running Bazel unit tests (7 targets, native ARM64 JDK 17)..."
      bazel "${BAZEL_STARTUP[@]}" test "${BAZEL_COMMON[@]}" \
        //:ContextBrainTest //:PendingChangeTest //:AppQuotaManagerTest //:PanicLockManagerTest //:NfcTagLockManagerTest //:AccountabilityAlertManagerTest //:BooleanParserTest //:StringParserTest \
        --test_output=errors
    else
      echo "==> Skipping Bazel unit tests (--skip-tests)."
    fi

    echo "==> Building release APK flavors (direct + legacy bridge)..."
    bazel "${BAZEL_STARTUP[@]}" build "${BAZEL_COMMON[@]}" //:coredpc_direct //:coredpc_legacy_bridge

    DIRECT_UNSIGNED="/work/dist/CoreDPC-v${VERSION_NAME}-direct-unsigned.apk"
    BRIDGE_UNSIGNED="/work/dist/TestDPC-Policy-Release-unsigned.apk"

    echo "==> Zipaligning unsigned APKs..."
    zipalign -f -p 4 bazel-bin/coredpc_direct_unsigned.apk "$DIRECT_UNSIGNED"
    zipalign -f -p 4 bazel-bin/coredpc_legacy_bridge_unsigned.apk "$BRIDGE_UNSIGNED"

    python3 - "$DIRECT_UNSIGNED" "$BRIDGE_UNSIGNED" <<'\''PYEOF'\''
import re, subprocess, sys

checks = [
    (sys.argv[1], "com.blockerlab.coredpc", "direct", "true", "false"),
    (sys.argv[2], "com.afwsamples.testdpc", "legacy_bridge", "true", "true"),
]
for apk, exp_pkg, exp_flavor, exp_upd, exp_bridge in checks:
    badging = subprocess.check_output(["aapt2", "dump", "badging", apk], text=True)
    m = re.search(r"package:\s*name='\''([^'\'']+)'\''", badging)
    assert m and m.group(1) == exp_pkg, f"{apk}: expected pkg {exp_pkg}, got {m.group(1) if m else '\''none'\''}"
    xml = subprocess.check_output(["aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", apk], text=True)
    def meta(key):
        pat = re.search(r"name\(0x[0-9a-fA-F]+\)=\"" + re.escape(key) + r"\".*?\n\s+A:\s+[^\n]*value\([^\)]+\)=([^\n]+)", xml)
        return pat.group(1).strip() if pat else ""
    assert f"\"{exp_flavor}\"" in meta("coredpc.flavor"), f"{apk}: bad coredpc.flavor {meta('\''coredpc.flavor'\'')}"
    assert meta("coredpc.self_updater_enabled").startswith(exp_upd), f"{apk}: bad self_updater {meta('\''coredpc.self_updater_enabled'\'')}"
    assert meta("coredpc.is_legacy_bridge").startswith(exp_bridge), f"{apk}: bad legacy_bridge {meta('\''coredpc.is_legacy_bridge'\'')}"
    print(f"VERIFIED aapt2 manifest: {apk} -> pkg={exp_pkg}, flavor={exp_flavor}, self_updater={exp_upd}, bridge={exp_bridge}")
PYEOF
  '

echo "==> Signing release APKs strictly on macOS host (alias=${KEYSTORE_ALIAS})..."
DIRECT_APK="$PROJECT_ROOT/CoreDPC-v${VERSION_NAME}-direct.apk"
BRIDGE_APK="$PROJECT_ROOT/TestDPC-Policy-Release.apk"
cp "$PROJECT_ROOT/dist/CoreDPC-v${VERSION_NAME}-direct-unsigned.apk" "$DIRECT_APK"
cp "$PROJECT_ROOT/dist/TestDPC-Policy-Release-unsigned.apk" "$BRIDGE_APK"

sha256_file() {
  local target="$1"
  if command -v sha256sum >/dev/null 2>&1; then
    (cd "$(dirname "$target")" && sha256sum "$(basename "$target")")
  else
    (cd "$(dirname "$target")" && shasum -a 256 "$(basename "$target")")
  fi
}

for apk in "$DIRECT_APK" "$BRIDGE_APK"; do
  sign_args=(--ks "$KEYSTORE" --ks-key-alias "$KEYSTORE_ALIAS")
  [[ -n "${COREDPC_KS_PASS:-}" ]] && sign_args+=(--ks-pass env:COREDPC_KS_PASS)
  [[ -n "${COREDPC_KEY_PASS:-}" ]] && sign_args+=(--key-pass env:COREDPC_KEY_PASS)
  apksigner sign "${sign_args[@]}" "$apk"
  apksigner verify --verbose "$apk"
  rm -f "${apk}.idsig"
done

sha256_file "$BRIDGE_APK" > "${BRIDGE_APK}.sha256"
{
  DIRECT_LINE="$(sha256_file "$DIRECT_APK")"
  DIRECT_HASH="$(printf '%s' "$DIRECT_LINE" | awk '{print $1}')"
  echo "$DIRECT_LINE"
  echo "${DIRECT_HASH}  CoreDPC-direct.apk"
  sha256_file "$BRIDGE_APK"
} > "$PROJECT_ROOT/SHA256SUMS.txt"

echo ""
echo "=========================================================="
echo "SUCCESS! Production-signed CoreDPC v${VERSION_NAME} ready:"
echo "  - $DIRECT_APK"
echo "  - $BRIDGE_APK"
echo "  - ${BRIDGE_APK}.sha256"
echo "  - $PROJECT_ROOT/SHA256SUMS.txt"
cat "$PROJECT_ROOT/SHA256SUMS.txt"
echo "=========================================================="
