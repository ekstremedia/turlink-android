#!/usr/bin/env bash
# Following a route, end to end, on the emulator and the Docker backend (Phase 10a). Run by `make e2e`.
#
# A throwaway account is made over the API. The Maestro flows sign it in and record a synthetic walk (scripts/routes/walk-jotunheimen-
# synthetic.txt, never a real track) fed to the emulator's GPS, finished with a name. Then the trip is opened from the finder, reviewed
# and followed (.maestro/follow.yaml); the emulator stands where the hidden zone cut the route, so the person is off it, and they
# ask to be told if they leave it. The app's way to the backend is taken away (the port forward), the route is fed again, and **in the
# middle of the feed** the person is on the route (.maestro/follow-midway.yaml). After the last fix nothing says that they have arrived;
# they go away from the route, and **while they are off it** the script reads the notifications of the app (the ongoing one and the alert
# they asked for are there, and none holds a coordinate). Stop ends it (.maestro/follow-end.yaml), and the script checks that the follow
# service is gone. The account is deleted at the end. The password is made for each run and goes to Maestro in its environment, not on its command line.
set -euo pipefail
cd "$(dirname "$0")/.."

API_PORT="${API_PORT:-8140}"
API="${API:-http://localhost:$API_PORT}"
MAESTRO="${MAESTRO:-maestro}"
EMU="./scripts/emu.sh"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
ROUTE="scripts/routes/walk-jotunheimen-synthetic.txt"
# At most 24 characters of a-z, 0-9 and _ (the account's rule).
USERNAME="mfollow_$(date +%s)"
# Made for each run (a throwaway account on the local backend): never a constant that is on a command line or in a file.
PASSWORD="$(openssl rand -hex 12)"
# record-finish.yaml names the trip itself (its `env` default wins over `-e NAME`), so this is its name.
NAME="Maestro tur"
TOKEN=""
SERVICE="no.turlink.app/.follow.FollowService"

# As in e2e-record.sh: the token and the password never go on a command line; the bearer header is read from a private file.
SECRETS="$(mktemp -d)"
chmod 700 "$SECRETS"
AUTH="$SECRETS/auth"
: >"$AUTH"
chmod 600 "$AUTH"
FEED_PID=""

say() { printf '\n== %s\n' "$*"; }
fail() { printf 'e2e-follow: %s\n' "$*" >&2; exit 1; }

api() { # api METHOD PATH [JSON]
  local method="$1" path="$2" body="${3:-}"
  if [ -n "$body" ]; then
    curl -sS -X "$method" "$API/api/$path" -H 'Accept: application/json' -H 'Content-Type: application/json' -H "@$AUTH" --data @- <<<"$body"
  else
    curl -sS -X "$method" "$API/api/$path" -H 'Accept: application/json' -H "@$AUTH"
  fi
}

cleanup() {
  # The port forward the app reaches the backend through is put back, and only the feed this script started is stopped.
  "$ADB" reverse "tcp:$API_PORT" "tcp:$API_PORT" >/dev/null 2>&1 || true
  if [ -n "$FEED_PID" ]; then kill "$FEED_PID" 2>/dev/null || true; fi
  if [ -n "$TOKEN" ]; then
    api DELETE me "{\"password\":\"$PASSWORD\"}" >/dev/null 2>&1 || true
  fi
  rm -rf "$SECRETS"
}
trap cleanup EXIT

# Every text is read whole before it is searched: `grep -q` leaves at the first match, and `pipefail` would call that a failure.
follow_foreground() {
  local services
  services="$("$ADB" shell dumpsys activity services "$SERVICE" | tr -d '\r')"
  grep -q 'isForeground=true' <<<"$services"
}

# The notification records of the app as posted (`--noredact`), whole: from each `NotificationRecord` line of the app to the next record.
app_notifications() {
  "$ADB" shell dumpsys notification --noredact | tr -d '\r' |
    awk '/NotificationRecord\(/ { keep = ($0 ~ /pkg=no\.turlink\.app/) } keep'
}

# Looks at what the app says while it follows: the ongoing notification (id 4201) and, since the person has left the route, the alert
# they asked for (4202) are there, and the texts they show hold no coordinate. A coordinate is a decimal number with four places or more; a distance
# (1.00 km) has two.
check_notifications() {
  local all texts
  all="$(app_notifications)"
  grep -Eq 'id=4201 ' <<<"$all" || fail "the ongoing notification of following is not posted"
  grep -Eq 'id=4202 ' <<<"$all" || fail "the alert is not posted though the person asked for it and has left the route"
  texts="$(printf '%s\n' "$all" | grep -E 'android\.(title|text|subText|bigText)=')"
  [ -n "$texts" ] || fail "no text of the app's notifications was found: the check would be empty"
  if grep -Eq '[0-9]+[.,][0-9]{4,}' <<<"$texts"; then
    fail "a notification of the app carries something that looks like a coordinate"
  fi
}

START="$(awk '!/^[ \t]*(#|$)/ { print $1, $2; exit }' "$ROUTE")"
START_LAT="${START% *}"
START_LON="${START#* }"

say "account $USERNAME"
TOKEN="$(api POST auth/register "{\"name\":\"Maestro Follow\",\"username\":\"$USERNAME\",\"email\":\"$USERNAME@example.test\",\"password\":\"$PASSWORD\",\"device\":\"e2e\"}" |
  node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const j=JSON.parse(s);if(!j.token){console.error("register refused: "+(j.message||"no token"));process.exit(1)}console.log(j.token)})')"
printf 'Authorization: Bearer %s\n' "$TOKEN" >"$AUTH"

"$EMU" anim off >/dev/null
"$EMU" location "$START_LAT" "$START_LON"

say "record a synthetic trip and finish it with a name"
MAESTRO_USERNAME="$USERNAME" MAESTRO_PASSWORD="$PASSWORD" "$MAESTRO" test .maestro/record-start.yaml
"$EMU" route "$ROUTE" --speed 54 --every 1 --count 60
"$MAESTRO" test -e NAME="$NAME" .maestro/record-finish.yaml

say "back at the start: open the trip, review it, follow it"
"$EMU" location "$START_LAT" "$START_LON"
"$MAESTRO" test -e NAME="$NAME" .maestro/follow.yaml
follow_foreground || fail "the follow service is not in the foreground after Follow"

say "no way to the backend: walk the route again, on it in the middle"
# The app reaches the backend through this port forward (the emulator has no other way to localhost): without it every request of
# the app fails, and a followed route must go on, since it reads the copy kept on the device.
"$ADB" reverse --remove "tcp:$API_PORT" >/dev/null
"$EMU" route "$ROUTE" --speed 54 --every 1 --count 60 &
FEED_PID=$!
sleep 25
kill -0 "$FEED_PID" 2>/dev/null || fail "the feed ended before the middle of the walk was looked at: the check would prove nothing"
"$MAESTRO" test .maestro/follow-midway.yaml
kill -0 "$FEED_PID" 2>/dev/null || fail "the middle was looked at after the last fix was fed: the check would prove nothing"
follow_foreground || fail "the follow service left the foreground in the middle of the walk"
wait "$FEED_PID" || true
FEED_PID=""

say "at the end nobody has arrived; away from the route the alert is there, and it names no place"
ON_ROUTE="$(app_notifications)"
if grep -Eq 'id=4202 ' <<<"$ON_ROUTE"; then fail "the alert is posted while the person is on the route"; fi
# The C locale: a Mac set to Norwegian has a comma in its numbers, and awk would read and write them so.
END="$(LC_ALL=C awk '!/^[ \t]*(#|$)/ { lat = $1; lon = $2 } END { printf "%.6f %s\n", lat + 0.003, lon }' "$ROUTE")"
"$EMU" location "${END% *}" "${END#* }"
sleep 12
check_notifications
"$MAESTRO" test .maestro/follow-end.yaml
"$ADB" reverse "tcp:$API_PORT" "tcp:$API_PORT" >/dev/null

say "the service has ended, and what notifications are left name no place either"
sleep 3
if follow_foreground; then fail "the follow service is still in the foreground after Stop"; fi
LAST_TEXTS="$(app_notifications | grep -E 'android\.(title|text|subText|bigText)=' || true)"
if grep -Eq '[0-9]+[.,][0-9]{4,}' <<<"$LAST_TEXTS"; then
  fail "a notification of the app carries something that looks like a coordinate"
fi

say "done"
