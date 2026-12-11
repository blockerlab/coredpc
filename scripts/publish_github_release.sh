#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"
cd "$PROJECT_ROOT"

ALLOW_DIRTY=0
INCLUDE_BRIDGE=1
POSITIONAL=()
for arg in "$@"; do
  case "$arg" in
    --allow-dirty)
      ALLOW_DIRTY=1
      ;;
    --no-bridge)
      INCLUDE_BRIDGE=0
      ;;
    -h|--help)
      POSITIONAL=()
      break
      ;;
    --*)
      echo "Error: Unknown option '$arg'" >&2
      exit 1
      ;;
    *)
      POSITIONAL+=("$arg")
      ;;
  esac
done

TAG="${POSITIONAL[0]:-}"
TITLE="${POSITIONAL[1]:-CoreDPC $TAG}"
NOTES="${POSITIONAL[2]:-CoreDPC $TAG (com.blockerlab.coredpc) with F-Droid/IzzyOnDroid flavor and zero-wait legacy Bridge migration.}"

if [ -z "$TAG" ]; then
  echo "=========================================================="
  echo "CoreDPC GitLab Release Publisher"
  echo "=========================================================="
  echo "Usage: $0 [--allow-dirty] [--no-bridge] <tag_name> [release_title] [release_notes]"
  echo ""
  echo "Example:"
  echo "  $0 v9.1.0 \"CoreDPC v9.1.0\" \"IzzyOnDroid flavor & seamless com.blockerlab.coredpc migration\""
  echo "=========================================================="
  exit 1
fi

if [ "$ALLOW_DIRTY" != "1" ] && [ -n "$(git status --porcelain)" ]; then
  echo "Error: Git working tree is not clean. Commit or stash changes before publishing (or pass --allow-dirty)." >&2
  exit 1
fi

MANIFEST_FILE="$PROJECT_ROOT/src/main/AndroidManifest.xml"
MANIFEST_VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$MANIFEST_FILE" | head -n 1)"
TAG_VERSION="${TAG#[vV]}"
if [ -z "$MANIFEST_VERSION" ] || [ "$MANIFEST_VERSION" != "$TAG_VERSION" ]; then
  echo "Error: AndroidManifest.xml android:versionName ('$MANIFEST_VERSION') does not match tag version ('$TAG_VERSION')." >&2
  exit 1
fi

echo "==> 1. Building signed production release APKs..."
if [ "$INCLUDE_BRIDGE" = "1" ]; then
  "$SCRIPT_DIR/build_release_apk.sh" --flavor all
else
  "$SCRIPT_DIR/build_release_apk.sh" --flavor direct --skip-tests
  "$SCRIPT_DIR/build_release_apk.sh" --flavor fdroid --skip-tests
fi

DIRECT_APK="$PROJECT_ROOT/CoreDPC-v${MANIFEST_VERSION}-direct.apk"
FDROID_APK="$PROJECT_ROOT/CoreDPC-v${MANIFEST_VERSION}-fdroid.apk"
BRIDGE_APK="$PROJECT_ROOT/TestDPC-Policy-Release.apk"
BRIDGE_SHA256="${BRIDGE_APK}.sha256"
SHA256SUMS_FILE="$PROJECT_ROOT/SHA256SUMS.txt"

for req in "$DIRECT_APK" "$FDROID_APK" "$SHA256SUMS_FILE"; do
  if [ ! -f "$req" ]; then
    echo "Error: Required release artifact not found at $req" >&2
    exit 1
  fi
done
if [ "$INCLUDE_BRIDGE" = "1" ] && { [ ! -f "$BRIDGE_APK" ] || [ ! -f "$BRIDGE_SHA256" ]; }; then
  echo "Error: Bridge APK or .sha256 missing ($BRIDGE_APK / $BRIDGE_SHA256)" >&2
  exit 1
fi

# NOTE ON GITLAB ASSET ORDERING:
# GitLab returns release assets.links[] in id DESC order (FIRST attached = LAST in JSON).
# Legacy v9.0.17-v9.0.20 clients pick the LAST .apk link and FIRST .sha256 link.
# Therefore, TestDPC-Policy-Release.apk MUST be attached FIRST, TestDPC-Policy-Release.apk.sha256
# MUST be the ONLY .sha256 link, and CoreDPC-v*-direct.apk / -fdroid.apk / SHA256SUMS.txt follow.
ORDERED_ASSETS=()
if [ "$INCLUDE_BRIDGE" = "1" ]; then
  ORDERED_ASSETS+=("$BRIDGE_APK" "$BRIDGE_SHA256")
fi
ORDERED_ASSETS+=("$DIRECT_APK" "$FDROID_APK" "$SHA256SUMS_FILE")

echo "==> 2. Creating git tag: $TAG"
if git rev-parse "$TAG" >/dev/null 2>&1; then
  echo "Tag $TAG already exists locally. Skipping git tag creation."
else
  git tag -a "$TAG" -m "$TITLE"
  echo "Tag $TAG created."
fi

echo "==> 3. Pushing tag to remote (if remote is configured)..."
TARGET_REMOTE="origin"
if git remote get-url gitlab >/dev/null 2>&1; then
  TARGET_REMOTE="gitlab"
fi
REMOTE_URL="$(git remote get-url "$TARGET_REMOTE" 2>/dev/null || echo "")"
if [ -n "$REMOTE_URL" ]; then
  echo "Pushing tag $TAG to $TARGET_REMOTE ($REMOTE_URL)..."
  git push "$TARGET_REMOTE" "$TAG"
fi

verify_published_release() {
  echo "==> 5. Verifying live GitLab Release assets.links[] JSON ordering..."
  local api_url="https://gitlab.com/api/v4/projects/blockerlab%2Fcoredpc/releases/$TAG"
  curl -fsSL "$api_url" | python3 -c '
import json, sys
include_bridge = sys.argv[1] == "1"
expected_ver = sys.argv[2]
data = json.load(sys.stdin)
links = (data.get("assets") or {}).get("links") or []
names = [(l.get("name") or l.get("url") or "").split("/")[-1].split("?")[0] for l in links]
apks = [n for n in names if n.lower().endswith(".apk")]
sha_links = [n for n in names if n.lower().endswith(".sha256")]
print("Published asset links (API order):", names)
if f"CoreDPC-v{expected_ver}-direct.apk" not in apks:
    raise SystemExit("ERROR: missing CoreDPC direct APK in release links!")
if f"CoreDPC-v{expected_ver}-fdroid.apk" not in apks:
    raise SystemExit("ERROR: missing CoreDPC fdroid APK in release links!")
if "SHA256SUMS.txt" not in names:
    raise SystemExit("ERROR: missing SHA256SUMS.txt in release links!")
if include_bridge:
    if not apks or apks[-1] != "TestDPC-Policy-Release.apk":
        raise SystemExit(f"ERROR: Last .apk MUST be TestDPC-Policy-Release.apk for v9.0.17-v9.0.20 clients, got {apks}")
    if sha_links != ["TestDPC-Policy-Release.apk.sha256"]:
        raise SystemExit(f"ERROR: Expected ONLY TestDPC-Policy-Release.apk.sha256 among .sha256 links, got {sha_links}")
print("VERIFIED: GitLab assets.links[] order matches zero-wait Bridge requirements.")
' "$INCLUDE_BRIDGE" "$MANIFEST_VERSION"
}

resolve_gitlab_token() {
  if [ -n "${GITLAB_TOKEN:-}" ]; then
    return 0
  fi
  local cred_pw=""
  cred_pw="$(printf 'protocol=https\nhost=gitlab.com\n\n' | git credential fill 2>/dev/null | sed -n 's/^password=//p' | head -n 1 || true)"
  if [ -n "$cred_pw" ]; then
    GITLAB_TOKEN="$cred_pw"
    export GITLAB_TOKEN
    return 0
  fi
  return 1
}

echo "==> 4. Publishing release on GitLab..."
if command -v glab >/dev/null 2>&1 && glab auth status >/dev/null 2>&1; then
  echo "GitLab CLI detected and authenticated. Creating release on GitLab in deterministic order..."
  glab release create "$TAG" --name "$TITLE" --notes "$NOTES" "${ORDERED_ASSETS[@]}"
  verify_published_release
  echo "SUCCESS: Release $TAG published and verified on GitLab!"
elif resolve_gitlab_token; then
  echo "Using GitLab REST API token to upload Generic Packages and publish release $TAG in deterministic order..."
  python3 - "$TAG" "$TITLE" "$NOTES" "$MANIFEST_VERSION" "$INCLUDE_BRIDGE" "${ORDERED_ASSETS[@]}" <<'PYEOF'
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

tag, title, notes, ver, include_bridge_flag = sys.argv[1:6]
ordered_files = sys.argv[6:]
token = os.environ["GITLAB_TOKEN"]
api_base = "https://gitlab.com/api/v4"
proj_encoded = "blockerlab%2Fcoredpc"


def api_json(method, url, payload=None):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"PRIVATE-TOKEN": token, "User-Agent": "CoreDPC-Publisher/1.0"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, (json.loads(raw) if raw.strip() else {})
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        return e.code, raw


def upload_generic_package(project_id, filepath):
    fname = os.path.basename(filepath)
    encoded_fname = urllib.parse.quote(fname, safe="")
    upload_url = f"{api_base}/projects/{project_id}/packages/generic/coredpc/{ver}/{encoded_fname}"
    with open(filepath, "rb") as f:
        body = f.read()
    print(f"Uploading {fname} ({len(body)} bytes) to Generic Package Registry...")
    req = urllib.request.Request(
        upload_url,
        data=body,
        method="PUT",
        headers={
            "PRIVATE-TOKEN": token,
            "User-Agent": "CoreDPC-Publisher/1.0",
            "Content-Type": "application/octet-stream",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=300) as resp:
            resp.read()
            if resp.status not in (200, 201):
                raise SystemExit(f"Upload failed for {fname}: HTTP {resp.status}")
    except urllib.error.HTTPError as e:
        err_body = e.read().decode("utf-8", errors="replace")
        raise SystemExit(f"Upload failed for {fname}: HTTP {e.code} {err_body}")
    return upload_url


status, proj = api_json("GET", f"{api_base}/projects/{proj_encoded}")
if status != 200 or not isinstance(proj, dict) or "id" not in proj:
    raise SystemExit(f"Failed querying GitLab project metadata: HTTP {status} {proj}")
project_id = proj["id"]

link_specs = []
for fpath in ordered_files:
    fname = os.path.basename(fpath)
    pkg_url = upload_generic_package(project_id, fpath)
    ltype = "package" if fname.lower().endswith(".apk") else "other"
    link_specs.append({"name": fname, "url": pkg_url, "filepath": f"/{fname}", "link_type": ltype})

for script_name in ("install_coredpc.bat", "install_coredpc.sh", "install_coredpc.py"):
    if os.path.isfile(os.path.join("scripts", script_name)):
        link_specs.append(
            {
                "name": script_name,
                "url": f"https://gitlab.com/blockerlab/coredpc/-/raw/{tag}/scripts/{script_name}",
                "filepath": f"/{script_name}",
                "link_type": "other",
            }
        )

rel_url = f"{api_base}/projects/{project_id}/releases"
c_status, c_resp = api_json(
    "POST",
    rel_url,
    {"name": title, "tag_name": tag, "description": notes},
)
if c_status == 409:
    print(f"Release {tag} already exists; recreating links cleanly in order...")
    api_json("PUT", f"{rel_url}/{urllib.parse.quote(tag, safe='')}", {"name": title, "description": notes})
    _, existing = api_json("GET", f"{rel_url}/{urllib.parse.quote(tag, safe='')}/assets/links")
    if isinstance(existing, list):
        for old_link in existing:
            lid = old_link.get("id")
            if lid is not None:
                api_json("DELETE", f"{rel_url}/{urllib.parse.quote(tag, safe='')}/assets/links/{lid}")
elif c_status not in (200, 201):
    raise SystemExit(f"Failed creating GitLab release {tag}: HTTP {c_status} {c_resp}")

links_endpoint = f"{rel_url}/{urllib.parse.quote(tag, safe='')}/assets/links"
for spec in link_specs:
    l_status, l_resp = api_json("POST", links_endpoint, spec)
    if l_status not in (200, 201):
        raise SystemExit(f"Failed attaching link {spec['name']}: HTTP {l_status} {l_resp}")
    print(f"Attached release link: {spec['name']} ({spec['link_type']})")
PYEOF
  verify_published_release
  echo "SUCCESS: Release $TAG published and verified on GitLab!"
else
  echo ""
  echo "=========================================================="
  echo "APK BUILD READY FOR GITLAB RELEASE (ATTACH IN THIS ORDER!)"
  echo "=========================================================="
  echo "Tag:         $TAG"
  echo ""
  echo "CRITICAL — GitLab lists links newest-first (id DESC), so legacy v9.0.17–v9.0.20"
  echo "clients pick the LAST .apk link and FIRST .sha256 link."
  echo "Upload/attach files in THIS EXACT ORDER (or set GITLAB_TOKEN / authenticate glab):"
  idx=1
  for f in "${ORDERED_ASSETS[@]}"; do
    echo "  $idx. $f"
    idx=$((idx + 1))
  done
  echo ""
  echo "Then verify JSON order:"
  echo "  curl -s \"https://gitlab.com/api/v4/projects/blockerlab%2Fcoredpc/releases/$TAG\" | python3 -m json.tool"
  echo "=========================================================="
fi
