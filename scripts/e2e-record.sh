#!/usr/bin/env bash
# The recording, end to end, on the emulator and the Docker backend (Phase 9b). Run by `make e2e`.
#
# A throwaway account is made over the API; the Maestro flows sign it in, place a hidden zone on the route's first point, record a
# synthetic walk (scripts/routes/walk-jotunheimen-synthetic.txt, never a real track) fed to the emulator's GPS, pause and continue, kill
# the app's process in the middle (the system must restart the recording service by itself, before anything starts the app again),
# finish with a name, and discard a second walk. Between the flows this script asks the server what it holds: the name, that no point
# lies inside the device's own zone (the drawn circle and the cut circle it was shifted into), that the discarded walk is gone.
# The account is deleted at the end, so the shared dev database stays as it was.
set -euo pipefail
cd "$(dirname "$0")/.."

API="${API:-http://localhost:8140}"
MAESTRO="${MAESTRO:-maestro}"
EMU="./scripts/emu.sh"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
ROUTE="scripts/routes/walk-jotunheimen-synthetic.txt"
USERNAME="maestro_rec_$(date +%s)"
PASSWORD="$(openssl rand -hex 12)"
NAME="Maestro tur"
TOKEN=""
SERVICE="no.turlink.app/.recording.service.RecordingService"

# Keep credentials out of process arguments. Pass request bodies on stdin, read
# the bearer header from a private file and pass Maestro its own environment.
SECRETS="$(mktemp -d)"
chmod 700 "$SECRETS"
AUTH="$SECRETS/auth"
: >"$AUTH"
chmod 600 "$AUTH"

say() { printf '\n== %s\n' "$*"; }
fail() { printf 'e2e-record: %s\n' "$*" >&2; exit 1; }

api() { # api METHOD PATH [JSON]
  local method="$1" path="$2" body="${3:-}"
  if [ -n "$body" ]; then
    curl -sS -X "$method" "$API/api/$path" -H 'Accept: application/json' -H 'Content-Type: application/json' -H "@$AUTH" --data @- <<<"$body"
  else
    curl -sS -X "$method" "$API/api/$path" -H 'Accept: application/json' -H "@$AUTH"
  fi
}

cleanup() {
  if [ -n "$TOKEN" ]; then
    api DELETE me "{\"password\":\"$PASSWORD\"}" >/dev/null 2>&1 || true
  fi
  rm -rf "$SECRETS"
}
trap cleanup EXIT

# The app's process id, or nothing when it is not running (pidof exits 1 then, which `pipefail` would turn into a silent exit).
app_pid() { { "$ADB" shell pidof no.turlink.app || true; } | tr -d '\r'; }

# Whether the recording service is running as a foreground service right now, from the system's own list of services.
service_foreground() {
  # Read whole before it is searched: `grep -q` leaves at the first match, and `pipefail` would call that a failure.
  local services
  services="$("$ADB" shell dumpsys activity services "$SERVICE" | tr -d '\r')"
  grep -q 'isForeground=true' <<<"$services"
}

START="$(awk '!/^[ \t]*(#|$)/ { print $1, $2; exit }' "$ROUTE")"
START_LAT="${START% *}"
START_LON="${START#* }"

say "account $USERNAME"
TOKEN="$(api POST auth/register "{\"name\":\"Maestro Rec\",\"username\":\"$USERNAME\",\"email\":\"$USERNAME@example.test\",\"password\":\"$PASSWORD\",\"device\":\"e2e\"}" |
  node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const j=JSON.parse(s);if(!j.token){console.error("register refused: "+(j.message||"no token"));process.exit(1)}console.log(j.token)})')"
printf 'Authorization: Bearer %s\n' "$TOKEN" >"$AUTH"

"$EMU" anim off >/dev/null
"$EMU" location "$START_LAT" "$START_LON"

say "record: sign in, zone, press Record"
MAESTRO_USERNAME="$USERNAME" MAESTRO_PASSWORD="$PASSWORD" "$MAESTRO" test .maestro/record-start.yaml

say "walk, the first part (through the zone and out of it)"
"$EMU" route "$ROUTE" --speed 54 --every 1 --count 45

say "the process is killed in the middle of the walk"
PID="$(app_pid)"
[ -n "$PID" ] || fail "the app is not running"
service_foreground || fail "the recording service was not in the foreground before the kill"
"$ADB" shell "run-as no.turlink.app kill -9 $PID"
# The system restarts the sticky service by itself (decision 15). Nothing has started the app again here: Maestro does that below,
# so a service that is a foreground service again, in a new process, is the system's doing and not the flow's.
RESTARTED=""
for _ in $(seq 1 30); do
  sleep 1
  NEW="$(app_pid)"
  if [ -n "$NEW" ] && [ "$NEW" != "$PID" ] && service_foreground; then
    RESTARTED=1
    break
  fi
done
[ -n "$RESTARTED" ] || fail "the system did not restart the recording service after the kill (D26 says it does; see the decision before weakening this)"
# Fixes that came while nobody recorded are nobody's; this one is the first of the new stretch.
"$EMU" location "$START_LAT" "$START_LON"

say "the app is started again (Maestro stops it first): the walk is still there"
"$MAESTRO" test .maestro/record-resume.yaml
"$EMU" route "$ROUTE" --speed 54 --every 1 --count 15

say "pause, continue, finish with a name"
"$MAESTRO" test -e NAME="$NAME" .maestro/record-finish.yaml

say "the device's own record: the zone is where the person stood, and fixes inside it were kept as hidden originals"
db() { "$ADB" shell "run-as no.turlink.app sqlite3 databases/turlink.db \"$1\"" | tr -d '\r'; }
ZONE="$(db 'select lat, lon, radius, shiftBearing, shiftFraction from zones')"
[ "$(printf '%s\n' "$ZONE" | grep -c .)" = 1 ] || fail "the device should hold exactly one zone, it holds: $ZONE"
IFS='|' read -r ZONE_LAT ZONE_LON ZONE_RADIUS ZONE_BEARING ZONE_FRACTION <<<"$ZONE"
ZONE_OFF="$(node -e '
const [a,b,c,d]=process.argv.slice(1).map(Number),R=6371000,r=x=>x*Math.PI/180;
const h=Math.sin(r(c-a)/2)**2+Math.cos(r(a))*Math.cos(r(c))*Math.sin(r(d-b)/2)**2;
console.log(Math.round(2*R*Math.asin(Math.sqrt(h))))' "$START_LAT" "$START_LON" "$ZONE_LAT" "$ZONE_LON")"
[ "$ZONE_OFF" -le 150 ] || fail "the zone was placed $ZONE_OFF m from the person (the map was not on the position)"
ORIGINALS="$(db 'select count(*) from fixes')"
HIDDEN="$(db 'select count(*) from fixes where hidden = 1')"
VISIBLE=$((ORIGINALS - HIDDEN))
printf 'zone %s m from the start; originals %s, hidden %s, outside the zone %s\n' "$ZONE_OFF" "$ORIGINALS" "$HIDDEN" "$VISIBLE"
[ "$HIDDEN" -gt 0 ] && [ "$VISIBLE" -gt 0 ] || fail "the walk should have fixes both inside and outside the zone"

say "the server holds the trip, and nothing inside the zone"
# The upload goes by the system's job scheduler after the walk ends: wait until the trip is ended and its count has stopped changing.
UUID=""
LAST=-1
for _ in $(seq 1 24); do
  sleep 5
  TRIPS="$(api GET trips)"
  UUID="$(printf '%s' "$TRIPS" | node -e '
let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{
  const j=JSON.parse(s);const list=j.trips||j.data||j;
  const t=(Array.isArray(list)?list:[]).find(x=>x.name===process.argv[1]);
  console.log(t?t.uuid:"")})' "$NAME")"
  [ -n "$UUID" ] || continue
  COUNT="$(api GET "trips/$UUID" | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const j=JSON.parse(s);console.log(j.trip.ended_at_ms?j.trip.totals.point_count:-1)})')"
  [ "$COUNT" != "-1" ] && [ "$COUNT" = "$LAST" ] && break
  LAST="$COUNT"
done
[ -n "$UUID" ] || fail "no trip named $NAME on the server: $TRIPS"
api GET "trips/$UUID" | node -e '
let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{
  const t=JSON.parse(s).track;
  // The device'"'"'s own zone: the circle that was drawn, and the cut circle the recorder really uses (R20): the centre moved by
  // `fraction * radius` towards `bearing`, `radius * (1 + fraction)` wide (1.3 to 1.6 times the drawn radius).
  const [lat0,lon0,radius,bearing,fraction,outside]=process.argv.slice(1).map(Number);
  const R=6371000,rad=x=>x*Math.PI/180,M=111195;
  const shift=fraction*radius;
  const cutLat=lat0+shift*Math.cos(rad(bearing))/M, cutLon=lon0+shift*Math.sin(rad(bearing))/(M*Math.cos(rad(lat0)));
  const cutRadius=radius+shift;
  const dist=(la,lo,a,b)=>{const h=Math.sin(rad(a-la)/2)**2+Math.cos(rad(la))*Math.cos(rad(a))*Math.sin(rad(b-lo)/2)**2;return 2*R*Math.asin(Math.sqrt(h))};
  if(!t||!t.lat||t.lat.length<2){console.error("the trip has no track: "+s.slice(0,400));process.exit(1)}
  const fromDrawn=Math.min(...t.lat.map((a,i)=>dist(lat0,lon0,a,t.lon[i])));
  const fromCut=Math.min(...t.lat.map((a,i)=>dist(cutLat,cutLon,a,t.lon[i])));
  console.log("points on the server: "+t.lat.length+"; nearest to the drawn centre "+Math.round(fromDrawn)+" m (radius "+radius+"), to the cut circle'"'"'s centre "+Math.round(fromCut)+" m (cut radius "+Math.round(cutRadius)+")");
  if(fromDrawn<radius||fromCut<cutRadius){console.error("a point lies inside the zone");process.exit(1)}
  // Every original outside the cut reached the server, and no hidden one did (the count is read from the device above).
  if(t.lat.length!==outside){console.error("the server holds "+t.lat.length+" points, the device has "+outside+" outside the zone");process.exit(1)}})' \
  "$ZONE_LAT" "$ZONE_LON" "$ZONE_RADIUS" "$ZONE_BEARING" "$ZONE_FRACTION" "$VISIBLE"

say "discard a second walk"
trip_count() {
  api GET trips | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const j=JSON.parse(s);const l=j.trips||j.data||j;console.log((Array.isArray(l)?l:[]).length)})'
}
wait_for_trips() { # wait_for_trips N SECONDS: the server's count reaches N
  local want="$1" waited=0
  while [ "$waited" -lt "$2" ]; do
    [ "$(trip_count)" = "$want" ] && return 0
    sleep 5
    waited=$((waited + 5))
  done
  return 1
}
"$MAESTRO" test .maestro/record-discard-start.yaml
# Two fixes well outside the zone (about 4 km away), twenty seconds apart: the live upload makes the trip on the server meanwhile.
"$EMU" location 61.6850 8.3600
sleep 20
"$EMU" location 61.6855 8.3605
wait_for_trips 2 90 || fail "the walk being recorded did not reach the server (live upload)"
"$MAESTRO" test .maestro/record-discard.yaml
wait_for_trips 1 120 || fail "the discarded walk is still on the server"

say "done"
