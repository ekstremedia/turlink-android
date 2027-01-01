#!/usr/bin/env bash
# Finding a marked route and following it, on the emulator and the Docker backend. Run by `make e2e`.
#
# The catalogue is public data (Kartverket's Turrutebasen) that the backend has imported; without a published one there is nothing to
# find, and this says so instead of failing in the middle of the flow. The position is a made-up one in Oslo.
#
# Then a short marked route is picked (scripts/pick-marked-route.mjs) and followed from its start. **The process is killed and the way to
# the backend taken away**: Android starts the service again, which goes on from what is kept on the phone, and the route is walked to its
# end like that, with the goal that was chosen before.
set -euo pipefail

cd "$(dirname "$0")/.."

API_PORT="${API_PORT:-8140}"
API="${TURLINK_API:-http://localhost:$API_PORT}"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
SERIAL="${EMU_SERIAL:-${ANDROID_SERIAL:-$("$ADB" -e get-serialno)}}"
[[ "$SERIAL" = emulator-* ]] || { echo "Choose a disposable emulator for this flow." >&2; exit 1; }

route_flow() {
  maestro --device "$SERIAL" test "$@"
}

STATUS="$(curl -s -o /dev/null -w '%{http_code}' "$API/api/routes/map")"
if [ "$STATUS" != 200 ]; then
  printf 'e2e-routes: no route catalogue at %s (answered %s). See docs/route-catalogue.md in the web project.\n' "$API" "$STATUS" >&2
  exit 1
fi

"$ADB" -s "$SERIAL" emu geo fix 10.75 59.95 >/dev/null
route_flow .maestro/find-routes.yaml

printf '\n== the three list heights, map drag and name filter\n'
# This flow also runs on its own over a prepositioned fixture. Start from a fresh public list here.
route_flow .maestro/steps/centre-catalogue.yaml
route_flow .maestro/route-list-heights.yaml

printf '\n== the finder on a phone on its side\n'
# Turned by the window manager, which the emulator always obeys. Whatever happens, its rotation is put back as it was: "free" or
# "lock N", and the turn that setting is left with.
ROTATION="$("$ADB" -s "$SERIAL" shell cmd window user-rotation | tr -d '\r')"
TURN="$("$ADB" -s "$SERIAL" shell settings get system user_rotation | tr -d '\r')"
as_before() {
  # Two words where it was locked, so split on purpose.
  # shellcheck disable=SC2086
  "$ADB" -s "$SERIAL" shell cmd window user-rotation $ROTATION >/dev/null 2>&1 || true
  case "$TURN" in
    [0-3]) "$ADB" -s "$SERIAL" shell settings put system user_rotation "$TURN" >/dev/null 2>&1 || true ;;
  esac
}
trap as_before EXIT
"$ADB" -s "$SERIAL" shell cmd window user-rotation lock 1
route_flow .maestro/find-routes-wide.yaml
as_before

printf '\n== favourites: a guest'\''s, the account'\''s, and between them\n'
route_flow .maestro/favourites-account.yaml

TMP="$(mktemp -d)"
cleanup() {
  "$ADB" -s "$SERIAL" reverse "tcp:$API_PORT" "tcp:$API_PORT" >/dev/null 2>&1 || true
  rm -rf "$TMP"
}
trap cleanup EXIT

LINE="$TMP/line.txt"
PICKED="$(node scripts/pick-marked-route.mjs "$API" "$LINE")"
ID="${PICKED%%$'\t'*}"
NAME="${PICKED#*$'\t'}"
printf '\n== follow %s\n' "$NAME"
read -r LAT LON <"$LINE"
./scripts/emu.sh -s "$SERIAL" location "$LAT" "$LON"
route_flow -e ID="$ID" -e NAME="$NAME" .maestro/follow-route.yaml

printf '\n== the process is killed, and there is no way to the backend\n'
"$ADB" -s "$SERIAL" reverse --remove "tcp:$API_PORT" >/dev/null
BEFORE="$("$ADB" -s "$SERIAL" shell pidof no.turlink.app | tr -d '\r')"
"$ADB" -s "$SERIAL" shell run-as no.turlink.app kill -9 "$BEFORE"
AFTER=""
for _ in $(seq 1 30); do
  sleep 1
  AFTER="$("$ADB" -s "$SERIAL" shell pidof no.turlink.app | tr -d '\r' || true)"
  if [ -n "$AFTER" ] && [ "$AFTER" != "$BEFORE" ]; then break; fi
  AFTER=""
done
[ -n "$AFTER" ] || { echo "e2e-routes: Android did not start the follow service again" >&2; exit 1; }
route_flow .maestro/follow-route-again.yaml

printf '\n== walk it to its end\n'
./scripts/emu.sh -s "$SERIAL" route "$LINE" --speed 90 --every 1
route_flow .maestro/follow-route-end.yaml

# With the way to the backend open again: this route is looked up afresh.
"$ADB" -s "$SERIAL" reverse "tcp:$API_PORT" "tcp:$API_PORT" >/dev/null
STATUS=0
PICKED="$(node scripts/pick-marked-route.mjs "$API" "$LINE" branches)" || STATUS=$?
if [ "$STATUS" = 3 ]; then
  printf '\n== a route that branches: not checked, this backend has no lines for one\n'
  exit 0
fi
[ "$STATUS" = 0 ] || exit "$STATUS"
ID="${PICKED%%$'\t'*}"
NAME="${PICKED#*$'\t'}"
printf '\n== follow %s, which branches, from one line into another\n' "$NAME"
read -r LAT LON <"$LINE"
./scripts/emu.sh -s "$SERIAL" location "$LAT" "$LON"
route_flow -e ID="$ID" -e NAME="$NAME" .maestro/follow-route-branches.yaml
./scripts/emu.sh -s "$SERIAL" route "$LINE" --speed 60 --every 1
route_flow .maestro/follow-route-branches-on.yaml

printf '\n== and off it\n'
read -r LAT LON <<EOF
$(tail -1 "$LINE")
EOF
for STEP in 1 2 3; do
  ./scripts/emu.sh -s "$SERIAL" location "$(LC_ALL=C awk -v lat="$LAT" -v n="$STEP" 'BEGIN { printf "%.6f", lat + 0.02 + n * 0.00001 }')" "$LON"
  sleep 2
done
route_flow .maestro/follow-route-branches-off.yaml
