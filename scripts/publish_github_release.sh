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

echo "==> 4. Checking for GitLab CLI (glab)..."
if command -v glab >/dev/null 2>&1 && glab auth status >/dev/null 2>&1; then
  echo "GitLab CLI detected and authenticated. Creating release on GitLab in deterministic order..."
  glab release create "$TAG" --name "$TITLE" --notes "$NOTES" "${ORDERED_ASSETS[@]}"

  echo "==> 5. Verifying live GitLab Release assets.links[] JSON ordering..."
  API_URL="https://gitlab.com/api/v4/projects/blockerlab%2Fcoredpc/releases/$TAG"
  curl -fsSL "$API_URL" | python3 -c '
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
  echo "Upload/attach files in THIS EXACT ORDER (or run with authenticated glab):"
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
