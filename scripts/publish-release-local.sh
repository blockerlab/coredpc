#!/usr/bin/env bash
set -euo pipefail

# Publish locally built & signed CoreDPC APKs to GitLab Releases with zero CI compute.
# Usage:
#   bash ./scripts/publish-release-local.sh [vX.Y.Z] [--reset-token]

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

KEYCHAIN_SERVICE="com.blockerlab.coreveto.gitlab-release-token"
TOKEN_FILE="${HOME}/.config/coreguard-release/gitlab-token"
API="https://gitlab.com/api/v4/projects/blockerlab%2Fcoredpc"
PAT_CREATE_URL="https://gitlab.com/-/user_settings/personal_access_tokens?name=coreveto-local-release&scopes=api"

RESET_TOKEN=0
RAW_TAG=""
for arg in "$@"; do
  case "$arg" in
    --reset-token)
      RESET_TOKEN=1
      ;;
    -h|--help)
      echo "Usage: bash ./scripts/publish-release-local.sh [vX.Y.Z] [--reset-token]"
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

if ! git rev-parse --verify "refs/tags/${TAG}" >/dev/null 2>&1; then
  echo "ERROR: Local git tag ${TAG} does not exist. Create and push it first (with -o ci.skip)." >&2
  exit 1
fi

PYTHON_BIN="/Library/Developer/CommandLineTools/usr/bin/python3"
if [[ ! -x "$PYTHON_BIN" ]]; then
  PYTHON_BIN="python3"
fi

# 1. Locate signed release artifacts (repo root from build_release_apk.sh, or dist/)
DIRECT_NAME="CoreDPC-v${VERSION}-direct.apk"
DIRECT_ALIAS_NAME="CoreDPC-direct.apk"
BRIDGE_NAME="TestDPC-Policy-Release.apk"
BRIDGE_SHA_NAME="TestDPC-Policy-Release.apk.sha256"
SUMS_NAME="SHA256SUMS.txt"

if [[ -f "$DIRECT_NAME" && -f "$BRIDGE_NAME" && -f "$BRIDGE_SHA_NAME" && -f "$SUMS_NAME" ]]; then
  ARTIFACT_DIR="."
elif [[ -f "dist/${DIRECT_NAME}" && -f "dist/${BRIDGE_NAME}" && -f "dist/${BRIDGE_SHA_NAME}" && -f "dist/${SUMS_NAME}" ]]; then
  ARTIFACT_DIR="dist"
else
  echo "ERROR: Missing signed release artifacts for v${VERSION} in repo root or dist/." >&2
  echo "Expected: ${DIRECT_NAME}, ${BRIDGE_NAME}, ${BRIDGE_SHA_NAME}, ${SUMS_NAME}" >&2
  echo "Run: bash ./scripts/build_release_apk.sh" >&2
  exit 1
fi

DIRECT_APK="${ARTIFACT_DIR}/${DIRECT_NAME}"
BRIDGE_APK="${ARTIFACT_DIR}/${BRIDGE_NAME}"
BRIDGE_SHA="${ARTIFACT_DIR}/${BRIDGE_SHA_NAME}"
SUMS_FILE="${ARTIFACT_DIR}/${SUMS_NAME}"

# 2. Verify APK manifests and signatures if Android build-tools are installed locally
SDK_ROOT="${ANDROID_HOME:-$HOME/android-tools/sdk}"
BUILD_TOOLS_DIR=""
if [[ -d "${SDK_ROOT}/build-tools/35.0.0" ]]; then
  BUILD_TOOLS_DIR="${SDK_ROOT}/build-tools/35.0.0"
elif [[ -d "${SDK_ROOT}/build-tools" ]]; then
  LATEST_BT="$(find "${SDK_ROOT}/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | xargs -I{} basename {} | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1 || true)"
  if [[ -n "$LATEST_BT" ]]; then
    BUILD_TOOLS_DIR="${SDK_ROOT}/build-tools/${LATEST_BT}"
  fi
fi

AAPT2_BIN="$(command -v aapt2 || true)"
APKSIGNER_BIN="$(command -v apksigner || true)"
if [[ -z "$AAPT2_BIN" && -n "$BUILD_TOOLS_DIR" && -x "${BUILD_TOOLS_DIR}/aapt2" ]]; then
  AAPT2_BIN="${BUILD_TOOLS_DIR}/aapt2"
fi
if [[ -z "$APKSIGNER_BIN" && -n "$BUILD_TOOLS_DIR" && -x "${BUILD_TOOLS_DIR}/apksigner" ]]; then
  APKSIGNER_BIN="${BUILD_TOOLS_DIR}/apksigner"
fi

if [[ -n "$AAPT2_BIN" ]]; then
  echo "Verifying APK manifests with aapt2..."
  "$PYTHON_BIN" - "$AAPT2_BIN" "$DIRECT_APK" "$BRIDGE_APK" << 'PYEOF'
import re, subprocess, sys

aapt2 = sys.argv[1]
checks = [
    (sys.argv[2], "com.blockerlab.coredpc", "direct", "true", "false"),
    (sys.argv[3], "com.afwsamples.testdpc", "legacy_bridge", "true", "true"),
]
for apk, exp_pkg, exp_flavor, exp_upd, exp_bridge in checks:
    badging = subprocess.check_output([aapt2, "dump", "badging", apk], text=True)
    m = re.search(r"package:\s*name='([^']+)'", badging)
    assert m and m.group(1) == exp_pkg, f"{apk}: expected pkg {exp_pkg}, got {m.group(1) if m else 'none'}"
    xml = subprocess.check_output([aapt2, "dump", "xmltree", "--file", "AndroidManifest.xml", apk], text=True)
    def meta(key):
        pat = re.search(r'name\(0x[0-9a-fA-F]+\)="' + re.escape(key) + r'".*?\n\s+A:\s+[^\n]*value\([^\)]+\)=([^\n]+)', xml)
        return pat.group(1).strip() if pat else ""
    assert f'"{exp_flavor}"' in meta("coredpc.flavor"), f"{apk}: bad coredpc.flavor {meta('coredpc.flavor')}"
    assert meta("coredpc.self_updater_enabled").startswith(exp_upd), f"{apk}: bad self_updater {meta('coredpc.self_updater_enabled')}"
    assert meta("coredpc.is_legacy_bridge").startswith(exp_bridge), f"{apk}: bad legacy_bridge {meta('coredpc.is_legacy_bridge')}"
    print(f"  [PASS] {apk} -> pkg={exp_pkg}, flavor={exp_flavor}, self_updater={exp_upd}, bridge={exp_bridge}")
PYEOF
fi

if [[ -n "$APKSIGNER_BIN" ]]; then
  echo "Verifying APK signatures with apksigner..."
  export PATH="$HOME/android-tools/jdk/bin:$PATH"
  "$APKSIGNER_BIN" verify "$DIRECT_APK"
  "$APKSIGNER_BIN" verify "$BRIDGE_APK"
  echo "  [PASS] Both APK signatures verified."
fi

# 3. Zero-prompt macOS Keychain token management (shared with CoreVeto macOS/Windows)
if [[ "$RESET_TOKEN" -eq 1 ]]; then
  security delete-generic-password -a "$USER" -s "$KEYCHAIN_SERVICE" >/dev/null 2>&1 || true
  echo "Cleared saved GitLab token from macOS Keychain."
fi

TOKEN="${GITLAB_TOKEN:-}"
if [[ -z "$TOKEN" && "$RESET_TOKEN" -eq 0 ]]; then
  TOKEN="$(security find-generic-password -a "$USER" -s "$KEYCHAIN_SERVICE" -w 2>/dev/null || true)"
fi
if [[ -z "$TOKEN" && "$RESET_TOKEN" -eq 0 && -f "$TOKEN_FILE" ]]; then
  TOKEN="$(tr -d '[:space:]' < "$TOKEN_FILE")"
fi

if [[ -z "$TOKEN" ]]; then
  echo "No GitLab release token found."
  echo "Create a Personal Access Token (scope: api) at:"
  echo "  ${PAT_CREATE_URL}"
  read -r -s -p "Paste GitLab Personal Access Token (saved to macOS Keychain): " TOKEN
  echo ""
  TOKEN="$(printf '%s' "$TOKEN" | tr -d '[:space:]')"
  if [[ -z "$TOKEN" ]]; then
    echo "ERROR: Token cannot be empty." >&2
    exit 1
  fi
  security add-generic-password -a "$USER" -s "$KEYCHAIN_SERVICE" -w "$TOKEN" -U >/dev/null
  echo "Saved token to macOS Keychain (${KEYCHAIN_SERVICE})."
fi

# 4. Ensure SHA256SUMS.txt includes the versionless CoreDPC-direct.apk alias and upload artifacts
DIRECT_SHA="$(shasum -a 256 "$DIRECT_APK" | awk '{print $1}')"
UPLOAD_SUMS_FILE="$SUMS_FILE"
TMP_SUMS_FILE=""
cleanup_tmp_sums() {
  if [[ -n "$TMP_SUMS_FILE" && -f "$TMP_SUMS_FILE" ]]; then
    rm -f "$TMP_SUMS_FILE"
  fi
}
trap cleanup_tmp_sums EXIT

if ! grep -Eq "[[:space:]\*]${DIRECT_ALIAS_NAME}$" "$SUMS_FILE"; then
  TMP_SUMS_FILE="$(mktemp -t coredpc-sums.XXXXXX)"
  awk -v alias_line="${DIRECT_SHA}  ${DIRECT_ALIAS_NAME}" -v direct_name="$DIRECT_NAME" '
    { print }
    $NF == direct_name && !added { print alias_line; added = 1 }
    END { if (!added) print alias_line }
  ' "$SUMS_FILE" > "$TMP_SUMS_FILE"
  UPLOAD_SUMS_FILE="$TMP_SUMS_FILE"
fi

PKG_BASE="${API}/packages/generic/coredpc/${VERSION}"
echo "[1/5] Uploading ${ARTIFACT_DIR}/${BRIDGE_NAME}..."
curl --fail-with-body -sS \
  --header "PRIVATE-TOKEN: ${TOKEN}" \
  --upload-file "${ARTIFACT_DIR}/${BRIDGE_NAME}" \
  "${PKG_BASE}/${BRIDGE_NAME}" >/dev/null

echo "[2/5] Uploading ${ARTIFACT_DIR}/${BRIDGE_SHA_NAME}..."
curl --fail-with-body -sS \
  --header "PRIVATE-TOKEN: ${TOKEN}" \
  --upload-file "${ARTIFACT_DIR}/${BRIDGE_SHA_NAME}" \
  "${PKG_BASE}/${BRIDGE_SHA_NAME}" >/dev/null

echo "[3/5] Uploading ${ARTIFACT_DIR}/${DIRECT_NAME} as ${DIRECT_ALIAS_NAME}..."
curl --fail-with-body -sS \
  --header "PRIVATE-TOKEN: ${TOKEN}" \
  --upload-file "${DIRECT_APK}" \
  "${PKG_BASE}/${DIRECT_ALIAS_NAME}" >/dev/null

echo "[4/5] Uploading ${ARTIFACT_DIR}/${DIRECT_NAME}..."
curl --fail-with-body -sS \
  --header "PRIVATE-TOKEN: ${TOKEN}" \
  --upload-file "${DIRECT_APK}" \
  "${PKG_BASE}/${DIRECT_NAME}" >/dev/null

echo "[5/5] Uploading ${SUMS_NAME}..."
curl --fail-with-body -sS \
  --header "PRIVATE-TOKEN: ${TOKEN}" \
  --upload-file "${UPLOAD_SUMS_FILE}" \
  "${PKG_BASE}/${SUMS_NAME}" >/dev/null

# 5. Create/update release and attach links in exact order (matches .gitlab-ci.yml)
echo "Publishing GitLab Release ${TAG}..."
GITLAB_TOKEN="$TOKEN" "$PYTHON_BIN" - "$TAG" "$VERSION" "$PKG_BASE" "$API" "$UPLOAD_SUMS_FILE" << 'PYEOF'
import json, os, sys, urllib.error, urllib.parse, urllib.request

tag, ver, pkg_base, api_project, sums_file = sys.argv[1:6]
token = os.environ["GITLAB_TOKEN"]
rel_url = f"{api_project}/releases"
enc_tag = urllib.parse.quote(tag, safe="")

with open(sums_file, "r", encoding="utf-8") as fh:
    sums = fh.read().strip()

desc = (
    f"**Download `CoreDPC-v{ver}-direct.apk`** under **Packages** below "
    "(or use the automated setup scripts / Obtainium).\n\n"
    f"### CoreDPC {tag}\n"
    f"- **Main APK (`com.blockerlab.coredpc`):** `CoreDPC-v{ver}-direct.apk`\n"
    "- **Legacy Auto-Migration Bridge (`TestDPC-Policy-Release.apk` under *Other*):** Only for existing `v9.0.17–v9.0.20` (`com.afwsamples.testdpc`) installs migrating seamlessly in 1 tap without resetting the device.\n\n"
    f"### SHA-256 Checksums\n```text\n{sums}\n```"
)

def api_req(method, url, payload=None):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"PRIVATE-TOKEN": token, "User-Agent": "CoreDPC-LocalPublisher/1.0"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            raw = r.read().decode("utf-8", errors="replace")
            return r.status, (json.loads(raw) if raw.strip() else {})
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", errors="replace")

# Exact link order so GitLab id DESC places TestDPC-Policy-Release.apk LAST among .apk links,
# while keeping ONLY CoreDPC-v<ver>-direct.apk under Packages (link_type='package').
links = [
    {"name": "TestDPC-Policy-Release.apk", "url": f"{pkg_base}/TestDPC-Policy-Release.apk", "filepath": "/TestDPC-Policy-Release.apk", "link_type": "other"},
    {"name": "TestDPC-Policy-Release.apk.sha256", "url": f"{pkg_base}/TestDPC-Policy-Release.apk.sha256", "filepath": "/TestDPC-Policy-Release.apk.sha256", "link_type": "other"},
    {"name": "CoreDPC-direct.apk", "url": f"{pkg_base}/CoreDPC-direct.apk", "filepath": "/CoreDPC-direct.apk", "link_type": "other"},
    {"name": f"CoreDPC-v{ver}-direct.apk", "url": f"{pkg_base}/CoreDPC-v{ver}-direct.apk", "filepath": f"/CoreDPC-v{ver}-direct.apk", "link_type": "package"},
    {"name": "SHA256SUMS.txt", "url": f"{pkg_base}/SHA256SUMS.txt", "filepath": "/SHA256SUMS.txt", "link_type": "other"},
    {"name": "install_coredpc.bat", "url": f"https://gitlab.com/blockerlab/coredpc/-/raw/{tag}/scripts/install_coredpc.bat", "filepath": "/install_coredpc.bat", "link_type": "other"},
    {"name": "install_coredpc.sh", "url": f"https://gitlab.com/blockerlab/coredpc/-/raw/{tag}/scripts/install_coredpc.sh", "filepath": "/install_coredpc.sh", "link_type": "other"},
    {"name": "install_coredpc.py", "url": f"https://gitlab.com/blockerlab/coredpc/-/raw/{tag}/scripts/install_coredpc.py", "filepath": "/install_coredpc.py", "link_type": "other"},
]

st, resp = api_req("POST", rel_url, {"name": f"CoreDPC {tag}", "tag_name": tag, "description": desc})
if st == 409:
    ust, uresp = api_req("PUT", f"{rel_url}/{enc_tag}", {"name": f"CoreDPC {tag}", "description": desc})
    if ust != 200:
        raise SystemExit(f"Release update failed: HTTP {ust} {uresp}")
    _, old = api_req("GET", f"{rel_url}/{enc_tag}/assets/links")
    if isinstance(old, list):
        for l in old:
            if "id" in l:
                api_req("DELETE", f"{rel_url}/{enc_tag}/assets/links/{l['id']}")
elif st not in (200, 201):
    hint = "\nTip: re-run with --reset-token to replace the saved GitLab token in macOS Keychain." if st in (401, 403) else ""
    raise SystemExit(f"Release creation failed: HTTP {st} {resp}{hint}")

for spec in links:
    lst, lresp = api_req("POST", f"{rel_url}/{enc_tag}/assets/links", spec)
    if lst not in (200, 201):
        raise SystemExit(f"Link attach failed for {spec['name']}: HTTP {lst} {lresp}")

vst, vdata = api_req("GET", f"{rel_url}/{enc_tag}")
if vst != 200:
    raise SystemExit(f"Failed verifying release: HTTP {vst}")
raw_links = (vdata.get("assets") or {}).get("links") or []
names = [l.get("name", "") for l in raw_links]
pkgs = [l.get("name", "") for l in raw_links if l.get("link_type") == "package"]
apks = [n for n in names if n.lower().endswith(".apk")]
shas = [n for n in names if n.lower().endswith(".sha256")]
assert pkgs == [f"CoreDPC-v{ver}-direct.apk"], f"Expected only direct APK under Packages, got {pkgs}"
assert not any("-fdroid.apk" in n.lower() for n in names), f"Unexpected -fdroid.apk in release links: {names}"
assert apks[0] == f"CoreDPC-v{ver}-direct.apk", f"Expected versioned direct APK first: {apks}"
assert "CoreDPC-direct.apk" in apks, f"Missing versionless CoreDPC-direct.apk alias: {apks}"
assert apks[-1] == "TestDPC-Policy-Release.apk", f"Unexpected APK order: {apks}"
assert shas == ["TestDPC-Policy-Release.apk.sha256"], f"Unexpected .sha256 links: {shas}"
print("VERIFIED live GitLab release link order:", names)
PYEOF

echo "Live URL: https://gitlab.com/blockerlab/coredpc/-/releases/${TAG}"

if [[ "${COREDPC_SKIP_GITHUB_MIRROR:-0}" != "1" && -f "${REPO_ROOT}/scripts/mirror-github-local.sh" ]]; then
  if [[ -n "${GITHUB_TOKEN:-}" ]] || security find-generic-password -a "$USER" -s "com.blockerlab.coreveto.github-mirror-token" >/dev/null 2>&1; then
    echo ""
    echo "Mirroring release ${TAG} to GitHub..."
    bash "${REPO_ROOT}/scripts/mirror-github-local.sh" "${TAG}"
  fi
fi
