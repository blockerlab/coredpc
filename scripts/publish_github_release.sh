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
  echo "TestDPC GitHub Release Publisher"
  echo "=========================================================="
  echo "Usage: $0 <tag_name> [release_title] [release_notes]"
  echo ""
  echo "Example:"
  echo "  $0 v9.0.17 \"Release v9.0.17\" \"Search Engine access control and GitHub silent auto-updater\""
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
REMOTE_URL="$(git remote get-url origin 2>/dev/null || echo "")"
if [ -n "$REMOTE_URL" ]; then
  echo "Pushing tag $TAG to origin ($REMOTE_URL)..."
  git push origin "$TAG" || echo "Warning: Could not push tag to origin. Check your git push permissions."
fi

echo "==> 4. Checking for GitHub CLI (gh)..."
if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
  echo "GitHub CLI detected and authenticated. Creating release on GitHub..."
  gh release create "$TAG" "$OUTPUT_APK" --title "$TITLE" --notes "$NOTES"
  echo "SUCCESS: Release $TAG published to GitHub with TestDPC-Policy-Release.apk attached!"
else
  echo ""
  echo "=========================================================="
  echo "APK BUILD READY FOR GITHUB RELEASE"
  echo "=========================================================="
  echo "APK File: $OUTPUT_APK"
  echo "Tag:      $TAG"
  echo ""
  echo "To publish this release to your GitHub repository:"
  echo "1. Push your commits and tag:"
  echo "   git push origin $TAG"
  echo ""
  echo "2. Create a Release on GitHub:"
  echo "   - Open your repository on GitHub -> Releases -> 'Draft a new release'"
  echo "   - Choose tag: $TAG"
  echo "   - Title: $TITLE"
  echo "   - Drag & drop $OUTPUT_APK into the release assets"
  echo "   - Click 'Publish release'"
  echo "=========================================================="
fi
