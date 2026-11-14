#!/usr/bin/env bash
set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(dirname "$SCRIPT_DIR")"
cd "$PROJECT_ROOT"

TAG="${1:-}"
TITLE="${2:-TestDPC Release $TAG}"
NOTES="${3:-Automated production build of TestDPC with hardened Self-Control policies.}"

if [ -z "$TAG" ]; then
  echo "=========================================================="
  echo "CoreDPC GitLab Release Publisher"
  echo "=========================================================="
  echo "Usage: $0 <tag_name> [release_title] [release_notes]"
  echo ""
  echo "Example:"
  echo "  $0 v9.0.18 \"Release v9.0.18\" \"UI Element Blocker improvements & GitLab auto-updater\""
  echo "=========================================================="
  exit 1
fi

echo "==> 1. Building signed production release APK..."
"$SCRIPT_DIR/build_release_apk.sh"

OUTPUT_APK="$PROJECT_ROOT/TestDPC-Policy-Release.apk"
if [ ! -f "$OUTPUT_APK" ]; then
  echo "Error: Output APK not found at $OUTPUT_APK"
  exit 1
fi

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
  git push "$TARGET_REMOTE" "$TAG" || echo "Warning: Could not push tag to $TARGET_REMOTE. Check your git push permissions."
fi

echo "==> 4. Checking for GitLab CLI (glab)..."
if command -v glab >/dev/null 2>&1 && glab auth status >/dev/null 2>&1; then
  echo "GitLab CLI detected and authenticated. Creating release on GitLab..."
  glab release create "$TAG" "$OUTPUT_APK" --name "$TITLE" --notes "$NOTES"
  echo "SUCCESS: Release $TAG published to GitLab with TestDPC-Policy-Release.apk attached!"
else
  echo ""
  echo "=========================================================="
  echo "APK BUILD READY FOR GITLAB RELEASE"
  echo "=========================================================="
  echo "APK File: $OUTPUT_APK"
  echo "Tag:      $TAG"
  echo ""
  echo "To publish this release to your GitLab repository:"
  echo "1. Push your commits and tag:"
  echo "   git push $TARGET_REMOTE $TAG"
  echo ""
  echo "2. Create a Release on GitLab:"
  echo "   - Open https://gitlab.com/blockerguy/coredpc/-/releases -> 'New release'"
  echo "   - Choose tag: $TAG"
  echo "   - Title: $TITLE"
  echo "   - Drag & drop $OUTPUT_APK into the Release notes or attach it via Release assets"
  echo "   - Click 'Create release'"
  echo "=========================================================="
fi
