#!/usr/bin/env bash
# Generates release notes in the fixed Solis template (Markdown, no emoji):
#
#   ## vX.Y.Z
#   <summary, 1-2 lines>
#
#   ### 詳細
#   - ...
#
# Usage: release-notes.sh <tag> <output-file>
# Also prepends the same entry to CHANGELOG.md when it is not there yet.
# Summary/details come from commit subjects since the previous tag,
# excluding bot release commits. RELEASE_FOOTER (optional) is appended
# to the output file only, not to CHANGELOG.md.
set -euo pipefail
TAG="${1:?tag required}"
OUT="${2:?output required}"

strip_emoji() {
  perl -CS -pe 's/[\x{1F000}-\x{1FAFF}\x{2600}-\x{27BF}\x{FE0F}\x{200D}]//g; s/  +/ /g'
}

PREV_TAG="$(git tag --list 'v*' --sort=-v:refname | grep -vx "$TAG" | head -n1 || true)"
if [ -n "$PREV_TAG" ]; then
  RANGE="${PREV_TAG}..HEAD"
else
  RANGE="HEAD"
fi
SUBJECTS="$(git log "$RANGE" --no-merges --format='%s'   | grep -v '\[skip ci\]'   | grep -v '^chore: release '   | grep -v '^chore: regenerate Room schema'   | strip_emoji || true)"
if [ -z "$SUBJECTS" ]; then
  SUBJECTS="maintenance release"
fi
SUMMARY="$(printf '%s\n' "$SUBJECTS" | head -n1 | sed -E 's/^(feat|fix|perf|refactor|docs|chore|test|ci)(\([^)]*\))?!?: //')"
DETAILS="$(printf '%s\n' "$SUBJECTS" | sed 's/^/- /')"

ENTRY="$(printf '## %s\n%s\n\n### 詳細\n%s\n' "$TAG" "$SUMMARY" "$DETAILS")"
printf '%s\n' "$ENTRY" > "$OUT"
if [ -n "${RELEASE_FOOTER:-}" ]; then
  printf '\n%s\n' "$RELEASE_FOOTER" >> "$OUT"
fi

if [ ! -f CHANGELOG.md ]; then
  printf '# Changelog\n\nリリースノートはMarkdown形式で、絵文字は使わない。\n\n' > CHANGELOG.md
fi
if ! grep -qx "## ${TAG}" CHANGELOG.md; then
  TMP="$(mktemp)"
  # Insert the new entry after the header block (first blank line pair).
  awk -v entry="$ENTRY" '
    !done && /^## / { print entry; print ""; done=1 }
    { print }
    END { if (!done) { print ""; print entry } }
  ' CHANGELOG.md > "$TMP"
  mv "$TMP" CHANGELOG.md
fi
