#!/usr/bin/env bash
set -euo pipefail

# 1-way local mirror of CoreDPC for Android (code, tag, and signed release APKs)
# to GitHub using only built-in macOS tools (git, curl, security, python3).
# Zero Homebrew / gh CLI required. Tokens are stored strictly in macOS Keychain.
#
# Usage:
#   bash ./scripts/mirror-github-local.sh [vX.Y.Z] [--code-only] [--reset-token]

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

GITHUB_REPO="${COREDPC_GITHUB_REPO:-blockerlab/coredpc}"
GITHUB_REMOTE_URL="https://github.com/${GITHUB_REPO}.git"
GITHUB_API="https://api.github.com/repos/${GITHUB_REPO}"
GITHUB_UPLOADS_API="https://uploads.github.com/repos/${GITHUB_REPO}"
KEYCHAIN_SERVICE="com.blockerlab.coreveto.github-mirror-token"

CODE_ONLY=0
RESET_TOKEN=0
RAW_TAG=""

for arg in "$@"; do
  case "$arg" in
    --code-only)
      CODE_ONLY=1
      ;;
    --reset-token)
      RESET_TOKEN=1
      ;;
    -h|--help)
      echo "Usage: bash ./scripts/mirror-github-local.sh [vX.Y.Z] [--code-only] [--reset-token]"
      exit 0
      ;;
    -*)
      echo "ERROR: Unknown option: $arg" >&2
      exit 1
      ;;
    *)
      if [[ -n "$RAW_TAG" ]]; then
        echo "ERROR: Unexpected extra argument: $arg" >&2
        exit 1
      fi
      RAW_TAG="$arg"
      ;;
  esac
done

MANIFEST_FILE="src/main/AndroidManifest.xml"
MANIFEST_VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$MANIFEST_FILE" | head -n 1)"
if [[ -z "$RAW_TAG" ]]; then
  VERSION="$MANIFEST_VERSION"
  TAG="v${VERSION}"
else
  VERSION="${RAW_TAG#v}"
  TAG="v${VERSION}"
fi

if [[ -z "$VERSION" ]]; then
  echo "ERROR: Could not extract android:versionName from ${MANIFEST_FILE}." >&2
  exit 1
fi

if [[ "$MANIFEST_VERSION" != "$VERSION" ]]; then
  echo "ERROR: ${MANIFEST_FILE} versionName ('${MANIFEST_VERSION}') does not match target version ('${VERSION}')." >&2
  exit 1
fi

PYTHON_BIN="/Library/Developer/CommandLineTools/usr/bin/python3"
if [[ ! -x "$PYTHON_BIN" ]]; then
  PYTHON_BIN="python3"
fi

DIRECT_NAME="CoreDPC-v${VERSION}-direct.apk"
DIRECT_ALIAS_NAME="CoreDPC-direct.apk"
BRIDGE_NAME="TestDPC-Policy-Release.apk"
BRIDGE_SHA_NAME="TestDPC-Policy-Release.apk.sha256"
SUMS_NAME="SHA256SUMS.txt"

ARTIFACT_DIR=""
if [[ "$CODE_ONLY" -eq 0 ]]; then
  if [[ -f "$DIRECT_NAME" && -f "$BRIDGE_NAME" && -f "$BRIDGE_SHA_NAME" && -f "$SUMS_NAME" ]]; then
    ARTIFACT_DIR="."
  elif [[ -f "dist/${DIRECT_NAME}" && -f "dist/${BRIDGE_NAME}" && -f "dist/${BRIDGE_SHA_NAME}" && -f "dist/${SUMS_NAME}" ]]; then
    ARTIFACT_DIR="dist"
  else
    echo "ERROR: Missing signed CoreDPC release APKs for ${TAG} (expected in . or dist/)." >&2
    exit 1
  fi
fi

if [[ "$RESET_TOKEN" -eq 1 ]]; then
  security delete-generic-password -a "$USER" -s "$KEYCHAIN_SERVICE" >/dev/null 2>&1 || true
  echo "Cleared saved GitHub token from macOS Keychain."
fi

TOKEN="${GITHUB_TOKEN:-}"
if [[ -z "$TOKEN" && "$RESET_TOKEN" -eq 0 ]]; then
  TOKEN="$(security find-generic-password -a "$USER" -s "$KEYCHAIN_SERVICE" -w 2>/dev/null || true)"
fi

if [[ -z "$TOKEN" ]]; then
  echo "No GitHub mirror token found in macOS Keychain (${KEYCHAIN_SERVICE})."
  read -r -s -p "Paste GitHub Personal Access Token (saved to macOS Keychain): " TOKEN
  echo ""
  TOKEN="$(printf '%s' "$TOKEN" | tr -d '[:space:]')"
  if [[ -z "$TOKEN" ]]; then
    echo "ERROR: Token cannot be empty." >&2
    exit 1
  fi
  security add-generic-password -a "$USER" -s "$KEYCHAIN_SERVICE" -w "$TOKEN" -U >/dev/null
  echo "Saved token to macOS Keychain (${KEYCHAIN_SERVICE})."
fi

ASKPASS_SCRIPT="$(mktemp)"
PAYLOAD_JSON="$(mktemp)"
RESPONSE_BODY="$(mktemp)"
trap 'rm -f "$ASKPASS_SCRIPT" "$PAYLOAD_JSON" "$RESPONSE_BODY"' EXIT

cat > "$ASKPASS_SCRIPT" << 'ASKEOF'
#!/bin/sh
case "$1" in
  *Username*) printf '%s\n' "x-access-token" ;;
  *) printf '%s\n' "${GITHUB_MIRROR_ASKPASS_TOKEN:-}" ;;
esac
ASKEOF
chmod 700 "$ASKPASS_SCRIPT"

echo "Pushing main to ${GITHUB_REMOTE_URL}..."
REFS=("refs/heads/main:refs/heads/main")
if git rev-parse --verify "refs/tags/${TAG}" >/dev/null 2>&1; then
  REFS+=("refs/tags/${TAG}:refs/tags/${TAG}")
  echo "Including tag ${TAG}..."
fi

GITHUB_MIRROR_ASKPASS_TOKEN="$TOKEN" \
GIT_ASKPASS="$ASKPASS_SCRIPT" \
GIT_TERMINAL_PROMPT=0 \
  git -c credential.helper= push "$GITHUB_REMOTE_URL" "${REFS[@]}"

if [[ "$CODE_ONLY" -eq 1 ]]; then
  echo "Mirrored code to https://github.com/${GITHUB_REPO} (--code-only)."
  exit 0
fi

if ! git rev-parse --verify "refs/tags/${TAG}" >/dev/null 2>&1; then
  echo "ERROR: Local git tag ${TAG} does not exist." >&2
  exit 1
fi

UPLOAD_NAMES=(
  "$DIRECT_NAME"
  "$DIRECT_ALIAS_NAME"
  "$BRIDGE_NAME"
  "$BRIDGE_SHA_NAME"
  "$SUMS_NAME"
)
UPLOAD_PATHS=(
  "${ARTIFACT_DIR}/${DIRECT_NAME}"
  "${ARTIFACT_DIR}/${DIRECT_NAME}"
  "${ARTIFACT_DIR}/${BRIDGE_NAME}"
  "${ARTIFACT_DIR}/${BRIDGE_SHA_NAME}"
  "${ARTIFACT_DIR}/${SUMS_NAME}"
)

"$PYTHON_BIN" - "$TAG" "${ARTIFACT_DIR}/${SUMS_NAME}" > "$PAYLOAD_JSON" << 'PYEOF'
import json, sys
tag, sums_path = sys.argv[1], sys.argv[2]
with open(sums_path, "r", encoding="utf-8") as fh:
    sums = fh.read().strip()
body = (
    f"CoreDPC for Android {tag} (official mirror of https://gitlab.com/blockerlab/coredpc/-/releases/{tag})\n\n"
    f"- **New / Active Installs (Android 7–16+):** `CoreDPC-v{tag.lstrip('v')}-direct.apk` (also published as versionless `CoreDPC-direct.apk` for QR provisioning)\n"
    "- **Legacy Migration Bridge (`com.afwsamples.testdpc` → `com.blockerlab.coredpc`):** `TestDPC-Policy-Release.apk`\n\n"
    "Verify signing certificate SHA-256 equals:\n"
    "`d50cd497d34fbed49aca05e1a6650ba27a721a54a707c1af0e265a6cde3512b5`\n\n"
    f"### SHA-256 Checksums\n```text\n{sums}\n```"
)
print(json.dumps({
    "tag_name": tag,
    "name": f"CoreDPC for Android {tag}",
    "body": body,
    "draft": False,
    "prerelease": False,
}))
PYEOF

GET_STATUS="$(curl -sS -o "$RESPONSE_BODY" -w "%{http_code}" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Accept: application/vnd.github+json" \
  -H "X-GitHub-Api-Version: 2022-11-28" \
  "${GITHUB_API}/releases/tags/${TAG}")"

if [[ "$GET_STATUS" == "200" ]]; then
  RELEASE_ID="$("$PYTHON_BIN" -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["id"])' "$RESPONSE_BODY")"
  echo "GitHub Release ${TAG} already exists (id=${RELEASE_ID}); updating notes and assets..."
  PATCH_STATUS="$(curl -sS -o "$RESPONSE_BODY" -w "%{http_code}" \
    -X PATCH \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    -H "Content-Type: application/json" \
    --data-binary "@${PAYLOAD_JSON}" \
    "${GITHUB_API}/releases/${RELEASE_ID}")"
  if [[ "$PATCH_STATUS" != "200" ]]; then
    echo "ERROR: Failed to update GitHub release ${TAG} (HTTP ${PATCH_STATUS}):" >&2
    cat "$RESPONSE_BODY" >&2
    echo "" >&2
    exit 1
  fi
elif [[ "$GET_STATUS" == "404" ]]; then
  CREATE_STATUS="$(curl -sS -o "$RESPONSE_BODY" -w "%{http_code}" \
    -X POST \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    -H "Content-Type: application/json" \
    --data-binary "@${PAYLOAD_JSON}" \
    "${GITHUB_API}/releases")"
  if [[ "$CREATE_STATUS" != "201" ]]; then
    echo "ERROR: Failed to create GitHub release ${TAG} (HTTP ${CREATE_STATUS}):" >&2
    cat "$RESPONSE_BODY" >&2
    echo "" >&2
    exit 1
  fi
  RELEASE_ID="$("$PYTHON_BIN" -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["id"])' "$RESPONSE_BODY")"
  echo "Created GitHub Release ${TAG} (id=${RELEASE_ID})."
else
  echo "ERROR: Failed to query GitHub release ${TAG} (HTTP ${GET_STATUS}):" >&2
  cat "$RESPONSE_BODY" >&2
  echo "" >&2
  exit 1
fi

ASSETS_STATUS="$(curl -sS -o "$RESPONSE_BODY" -w "%{http_code}" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Accept: application/vnd.github+json" \
  -H "X-GitHub-Api-Version: 2022-11-28" \
  "${GITHUB_API}/releases/${RELEASE_ID}/assets")"
if [[ "$ASSETS_STATUS" == "200" ]]; then
  EXISTING_IDS="$("$PYTHON_BIN" - "$RESPONSE_BODY" "${UPLOAD_NAMES[@]}" << 'PYEOF'
import json, sys
assets = json.load(open(sys.argv[1], encoding="utf-8"))
wanted = set(sys.argv[2:])
for asset in assets:
    if asset.get("name") in wanted:
        print(f"{asset['id']} {asset['name']}")
PYEOF
)"
  while IFS= read -r line; do
    [[ -z "$line" ]] && continue
    ASSET_ID="${line%% *}"
    ASSET_NAME="${line#* }"
    echo "Removing existing GitHub asset ${ASSET_NAME} (id=${ASSET_ID})..."
    curl -fsS -X DELETE \
      -H "Authorization: Bearer ${TOKEN}" \
      -H "Accept: application/vnd.github+json" \
      -H "X-GitHub-Api-Version: 2022-11-28" \
      "${GITHUB_API}/releases/assets/${ASSET_ID}" >/dev/null
  done <<< "$EXISTING_IDS"
fi

TOTAL="${#UPLOAD_NAMES[@]}"
for i in "${!UPLOAD_NAMES[@]}"; do
  name="${UPLOAD_NAMES[$i]}"
  path="${UPLOAD_PATHS[$i]}"
  case "$name" in
    *.apk) CONTENT_TYPE="application/vnd.android.package-archive" ;;
    *.sha256|*.txt) CONTENT_TYPE="text/plain; charset=utf-8" ;;
    *) CONTENT_TYPE="application/octet-stream" ;;
  esac
  echo "[$((i + 1))/${TOTAL}] Uploading ${name} (from ${path}) to GitHub Release ${TAG}..."
  UP_STATUS="$(curl -sS -o "$RESPONSE_BODY" -w "%{http_code}" \
    -X POST \
    -H "Authorization: Bearer ${TOKEN}" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    -H "Content-Type: ${CONTENT_TYPE}" \
    --data-binary "@${path}" \
    "${GITHUB_UPLOADS_API}/releases/${RELEASE_ID}/assets?name=${name}")"
  if [[ "$UP_STATUS" != "201" ]]; then
    echo "ERROR: Failed to upload ${name} (HTTP ${UP_STATUS}):" >&2
    cat "$RESPONSE_BODY" >&2
    echo "" >&2
    exit 1
  fi
done

unset TOKEN
echo "Published GitHub Release mirror ${TAG}."
echo "Live URL: https://github.com/${GITHUB_REPO}/releases/tag/${TAG}"
