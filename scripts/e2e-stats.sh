#!/usr/bin/env bash
# Use a disposable local account and synthetic coordinates only.
set -euo pipefail
cd "$(dirname "$0")/.."

API="http://localhost:${API_PORT:-8140}"
[[ "${API_PORT:-8140}" =~ ^[0-9]+$ ]] || exit 2
[ "$(curl -s -o /dev/null -w '%{http_code}' -H 'Accept: application/json' "$API/api/stats")" = 401 ] || { echo "Expected the local statistics API to require sign-in." >&2; exit 1; }
MAESTRO="${MAESTRO:-maestro}"
EMU="./scripts/emu.sh"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
USERNAME="mstats_$(date +%s)"
PASSWORD="$(openssl rand -hex 12)"
TOKEN=""

# The token never goes on a command line (`ps` shows those): the bearer header is read from a file only this user can read.
SECRETS="$(mktemp -d)"
chmod 700 "$SECRETS"
AUTH="$SECRETS/auth"
: >"$AUTH"
chmod 600 "$AUTH"

say() { printf '\n== %s\n' "$*"; }
fail() { printf 'e2e-stats: %s\n' "$*" >&2; exit 1; }
api() { # api METHOD PATH [JSON]
  local method="$1" path="$2" body="${3:-}"
  if [ -n "$body" ]; then
    curl -sS --fail -X "$method" "$API/api/$path" -H 'Accept: application/json' -H 'Content-Type: application/json' -H "@$AUTH" --data @- <<<"$body"
  else
    curl -sS --fail -X "$method" "$API/api/$path" -H 'Accept: application/json' -H "@$AUTH"
  fi
}
# JSON parser diagnostics can include a fragment of the token or private statistics.
read_response() {
  node -e '
    try {
      const data = JSON.parse(require("fs").readFileSync(0, "utf8"));
      if (process.argv[1] === "token" && typeof data.token === "string" && data.token) {
        console.log(data.token);
      } else if (process.argv[1] === "dates" && Array.isArray(data.days)) {
        console.log(data.days.length);
      } else {
        throw new Error();
      }
    } catch {
      console.error("e2e-stats: invalid API response");
      process.exit(1);
    }
  ' "$1"
}

cleanup() {
  if [ -n "$TOKEN" ]; then api DELETE me "{\"password\":\"$PASSWORD\"}" >/dev/null 2>&1 || true; fi
  "$ADB" shell pm clear no.turlink.app >/dev/null 2>&1 || true
  "$EMU" anim on >/dev/null 2>&1 || true
  rm -rf "$SECRETS"
}
trap cleanup EXIT

say "a private calendar with two active years and several walks in the latest month"
REGISTER="{\"name\":\"Maestro Statistics\",\"username\":\"$USERNAME\",\"email\":\"$USERNAME@example.test\",\"password\":\"$PASSWORD\",\"device\":\"e2e\"}"
TOKEN="$(api POST auth/register "$REGISTER" | read_response token)"
printf 'Authorization: Bearer %s\n' "$TOKEN" >"$AUTH"
# Keep each walk well away from a day boundary, even when the test runs at midnight.
NOON="$(node -e 'console.log(new Date().setUTCHours(12, 0, 0, 0))')"
for days in 405 58 47 38 31 26 19 13 8 3 2 1; do
  TRIP="$(node -e 'console.log(require("crypto").randomUUID())')"
  START_MS="$((NOON - days * 86400000))"
  api PUT "trips/$TRIP" "{\"started_at_ms\":$START_MS,\"activity\":\"walking\",\"utc_offset_s\":3600}" >/dev/null
  POINTS="$(node -e '
const start = Number(process.argv[1]);
const step = 0.00006 + (Number(process.argv[2]) % 7) * 0.00002;
console.log(JSON.stringify({ points: Array.from({ length: 40 }, (_, i) => ({ seq: i, t: start + i * 12000, lat: 61.6215 + i * step, lon: 8.281 + i * step, ele: 1100 + i })) }))' "$START_MS" "$days")"
  api POST "trips/$TRIP/points" "$POINTS" >/dev/null
  api PATCH "trips/$TRIP" "{\"ended_at_ms\":$((START_MS + 468000)),\"lang\":\"nb\",\"name\":\"Maestro $days\"}" >/dev/null
done
[ "$(api GET stats | read_response dates)" = 12 ] || fail "expected twelve walking dates"
"$EMU" anim off >/dev/null
if [ -n "${ANDROID_SERIAL:-}" ]; then
  set -- --device "$ANDROID_SERIAL"
else
  set --
fi
MAESTRO_USERNAME="$USERNAME" MAESTRO_PASSWORD="$PASSWORD" "$MAESTRO" "$@" test .maestro/statistics.yaml
[ "$(api GET stats | read_response dates)" = 11 ] || fail "excluding one walk must remove its date"
if [ -n "${STATS_WALK_SIZES:-}" ]; then
  api PATCH me '{"settings":{"weight_kg":70.5,"height_cm":175}}' >/dev/null
  /usr/bin/python3 -I scripts/walk.py --part stats --size "$STATS_WALK_SIZES"
fi
