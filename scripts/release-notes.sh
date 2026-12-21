#!/usr/bin/env bash
# release-notes.sh - extracts release notes from CHANGELOG for the current version
#                    and appends a grouped summary of recent commits
# Usage: ./scripts/release-notes.sh <version>
# Output: prints release notes to stdout

set -euo pipefail

VERSION=${1:-}

if [[ -z "$VERSION" ]]; then
  VERSION=$(grep '^android.versionName=' version.properties | cut -d= -f2)
fi

CHANGELOG_FILE="CHANGELOG.md"

echo "## What's New in v${VERSION}"
echo ""

# Extract the section for this version from CHANGELOG
BODY=$(awk -v ver="$VERSION" '
  index($0, "## [" ver "]") == 1 { found=1; next }
  found && /^## \[/ { exit }
  found { print }
' "$CHANGELOG_FILE")

# Drop the placeholder line and empty lines, keep the real summary
BODY_CLEAN=$(printf '%s\n' "$BODY" \
  | grep -v '^- See commit log for details[[:space:]]*$' \
  | sed '/^[[:space:]]*$/d' \
  | head -60 || true)

if [[ -n "$BODY_CLEAN" ]]; then
  echo "$BODY_CLEAN"
else
  echo "_No changelog entry for this version - the commits below are the changes._"
fi

echo ""
echo "---"
echo ""
echo "### Commits since last release"
echo ""

PREV_TAG=$(git tag --sort=-version:refname | grep '^v' | sed -n '2p' || true)
if [[ -n "$PREV_TAG" ]]; then
  RANGE=("${PREV_TAG}..HEAD")
else
  RANGE=()
fi

# One line per commit, newest first, without the noise (version bumps, merges, CI-only docs)
LOG=$(
  { git log "${RANGE[@]}" --no-merges --pretty=format:'%s' 2>/dev/null || git log --no-merges --pretty=format:'%s'; } \
    | grep -viE '^(chore: bump version|chore\(release\)|Merge |Revert )' \
    | grep -v '\[skip ci\]' || true
)

FEATURES=(); FIXES=(); IMPROVEMENTS=(); DOCS=(); OTHER=()
while IFS= read -r line; do
  [[ -z "$line" ]] && continue
  lower=$(printf '%s' "$line" | tr '[:upper:]' '[:lower:]')
  case "$lower" in
    feat:*|feat\(*\):*|feature:*|add:*|added:*) FEATURES+=("$(printf '%s' "$line" | sed -E 's/^(feat|feature|add|added)(\([^)]*\))?: *//')") ;;
    fix:*|fix\(*\):*|fixed:*|bugfix:*)        FIXES+=("$(printf '%s' "$line" | sed -E 's/^(fix|fixed|bugfix)(\([^)]*\))?: *//')") ;;
    improve:*|improve\(*\):*|perf:*|refactor:*|update:*|style:*) IMPROVEMENTS+=("$(printf '%s' "$line" | sed -E 's/^(improve|perf|refactor|update|style)(\([^)]*\))?: *//')") ;;
    docs:*|doc:*|documentation:*)            DOCS+=("$(printf '%s' "$line" | sed -E 's/^(docs|doc|documentation)(\([^)]*\))?: *//')") ;;
    chore:*|ci:*|build:*|test:*)              OTHER+=("$(printf '%s' "$line" | sed -E 's/^(chore|ci|build|test)(\([^)]*\))?: *//')") ;;
    *)                                       OTHER+=("$line") ;;
  esac
done <<< "$LOG"

print_group() {
  local title=$1; shift
  if (( $# == 0 )); then return 0; fi
  echo "#### $title"
  local seen=""
  local item
  for item in "$@"; do
    if [[ -n "$seen" && "$seen" == *"|$item|"* ]]; then continue; fi
    seen="${seen}|${item}|"
    echo "- ${item}"
  done
  echo ""
}

print_group "Features" "${FEATURES[@]}"
print_group "Fixes" "${FIXES[@]}"
print_group "Improvements" "${IMPROVEMENTS[@]}"
print_group "Documentation" "${DOCS[@]}"
print_group "Other" "${OTHER[@]}"
