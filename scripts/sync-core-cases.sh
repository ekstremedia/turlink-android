#!/usr/bin/env bash
# Copies the core's shared test cases into the app's unit tests, or checks that the copy is still the original.
#
#   scripts/sync-core-cases.sh          copy the cases (after the web repo changed them on purpose)
#   scripts/sync-core-cases.sh --check  fail when a copy differs from the web repo's file (no copying)
#
# Use the core's reference outputs to catch drift in the Kotlin ports. The web tests
# also supply shared weather, warning and radar cases, answers that the server really gives
# (tests/fixtures/api) and the addresses in its mails. Copy only these named fixtures.
# Set TURLINK_WEB to override the sibling checkout.
set -euo pipefail

if [[ $# -gt 1 || ( $# -eq 1 && ${1:-} != --check ) ]]; then
  echo "Usage: scripts/sync-core-cases.sh [--check]" >&2
  exit 2
fi

CASES=(
  crates/turlink-core/tests/cases/ascent.json
  crates/turlink-core/tests/cases/follow.json
  crates/turlink-core/tests/cases/guide.json
  crates/turlink-core/tests/cases/trim.json
  crates/turlink-core/tests/cases/ways.json
  tests/unit/weather-symbols.json
  tests/unit/weather-rain-cases.json
  tests/unit/warnings-cases.json
  tests/unit/radar-cases.json
  tests/fixtures/warnings/forecast-nb.json
  tests/fixtures/warnings/forecast-en.json
  tests/fixtures/warnings/flood-nb.json
  tests/fixtures/warnings/landslide-nb.json
  tests/fixtures/api/heat-lines.json
  tests/fixtures/api/register-terms.json
  tests/fixtures/api/shared-link-empty.json
  tests/fixtures/api/shared-list-empty.json
  tests/fixtures/api/upload-conflict.json
  tests/fixtures/api/walker-preview.json
  tests/fixtures/api/walker-search.json
  tests/fixtures/map-links.json
)

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
dest="$root/app/src/test/core-cases"

# A linked worktree may sit elsewhere. Prefer its siblings, then those of the main checkout.
primary="$root"
if [ -f "$root/.git" ]; then
  primary=$(git -C "$root" worktree list --porcelain | sed -n '1s/^worktree //p')
fi
web=""
for candidate in "${TURLINK_WEB:-}" "$root/../turlink" "$root/../turlink-web" "$primary/../turlink" "$primary/../turlink-web"; do
  if [ -n "$candidate" ] && [ -d "$candidate/crates/turlink-core/tests/cases" ]; then
    web="$candidate"
    break
  fi
done
if [ -z "$web" ]; then
  echo "sync-core-cases: the web repo was not found (set TURLINK_WEB)" >&2
  exit 2
fi

status=0
for path in "${CASES[@]}"; do
  name="${path##*/}"
  if [ "${1:-}" = "--check" ]; then
    if ! cmp -s "$web/$path" "$dest/$name"; then
      echo "sync-core-cases: $name differs from $web/$path; run scripts/sync-core-cases.sh" >&2
      status=1
    fi
  else
    mkdir -p "$dest"
    cp "$web/$path" "$dest/$name"
    echo "copied $name"
  fi
done
exit "$status"
