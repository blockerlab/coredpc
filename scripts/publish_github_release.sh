#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"
cd "$PROJECT_ROOT"

ALLOW_DIRTY=0
POSITIONAL=()
for arg in "$@"; do
  case "$arg" in
    --allow-dirty)
      ALLOW_DIRTY=1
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
TITLE="${POSITIONAL[1]:-TestDPC Release $TAG}"
NOTES="${POSITIONAL[2]:-Automated production build of TestDPC with hardened Self-Control policies.}"

if [ -z "$TAG" ]; then
  echo "=========================================================="
  echo "CoreDPC GitLab Release Publisher"
  echo "=========================================================="
  echo "Usage: $0 [--allow-dirty] <tag_name> [release_title] [release_notes]"
  echo ""
  echo "Example:"
  echo "  $0 v9.0.19 \"Release v9.0.19\" \"UI Element Blocker improvements & GitLab auto-updater\""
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

echo "==> 1. Building signed production release APK..."
"$SCRIPT_DIR/build_release_apk.sh"

OUTPUT_APK="$PROJECT_ROOT/TestDPC-Policy-Release.apk"
if [ ! -f "$OUTPUT_APK" ]; then
  echo "Error: Output APK not found at $OUTPUT_APK"
  exit 1
fi

SHA256_FILE="${OUTPUT_APK}.sha256"
if command -v sha256sum >/dev/null 2>&1; then
  (cd "$(dirname "$OUTPUT_APK")" && sha256sum "$(basename "$OUTPUT_APK")") > "$SHA256_FILE"
else
  (cd "$(dirname "$OUTPUT_APK")" && shasum -a 256 "$(basename "$OUTPUT_APK")") > "$SHA256_FILE"
fi
echo "==> Generated SHA-256 checksum: $SHA256_FILE"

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
  echo "GitLab CLI detected and authenticated. Creating release on GitLab..."
  glab release create "$TAG" "$OUTPUT_APK" "$SHA256_FILE" --name "$TITLE" --notes "$NOTES"
  echo "SUCCESS: Release $TAG published to GitLab with TestDPC-Policy-Release.apk and .sha256 attached!"
else
  echo ""
  echo "=========================================================="
  echo "APK BUILD READY FOR GITLAB RELEASE"
  echo "=========================================================="
  echo "APK File:    $OUTPUT_APK"
  echo "SHA256 File: $SHA256_FILE"
  echo "Tag:         $TAG"
  echo ""
  echo "To publish this release to your GitLab repository:"
  echo "1. Push your commits and tag:"
  echo "   git push $TARGET_REMOTE $TAG"
  echo ""
  echo "2. Create a Release on GitLab:"
  echo "   - Open https://gitlab.com/blockerguy/coredpc/-/releases -> 'New release'"
  echo "   - Choose tag: $TAG"
  echo "   - Title: $TITLE"
  echo "   - Drag & drop $OUTPUT_APK and $SHA256_FILE into Release assets"
  echo "   - Click 'Create release'"
  echo "=========================================================="
fi
