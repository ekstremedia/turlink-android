#!/usr/bin/env bash
# "Trim turen" end to end, on the emulator and the Docker backend (map-screen R44 and R45). Run by `make e2e`.
#
# A throwaway account is made over the API, with a finished trip of forty made-up points. The app trims three off its start and five off
# its end, and the server is asked what is left. Then a walk is recorded in the app that ends in a drive (made-up positions on a straight
# line): the app offers to trim it, with the end's handle where the drive begins. Afterwards the server has no point of the drive, and this
# phone still has every fix it recorded, with the cut marked on the walk. At last the script cuts the start over the API, as another device
# would, and the app follows when it comes in front.
# The account is deleted at the end, and the app's data on the emulator is wiped.
set -euo pipefail
cd "$(dirname "$0")/.."

API="${API:-http://localhost:8140}"
MAESTRO="${MAESTRO:-maestro}"
EMU="./scripts/emu.sh"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
USERNAME="mtrim_$(date +%s)"
PASSWORD="$(openssl rand -hex 12)"
TRIP="$(node -e 'console.log(require("crypto").randomUUID())')"

# The token never goes on a command line (`ps` shows those): the bearer header is read from a file only this user can read.
SECRETS="$(mktemp -d)"
chmod 700 "$SECRETS"
AUTH="$SECRETS/auth"
: >"$AUTH"
chmod 600 "$AUTH"

say() { printf '\n== %s\n' "$*"; }
fail() { printf 'e2e-trim: %s\n' "$*" >&2; exit 1; }
api() { # api METHOD PATH [JSON]
  local method="$1" path="$2" body="${3:-}"
  if [ -n "$body" ]; then
    curl -sS --fail-with-body -X "$method" "$API/api/$path" -H 'Accept: application/json' -H 'Content-Type: application/json' -H "@$AUTH" --data @- <<<"$body"
  else
    curl -sS --fail-with-body -X "$method" "$API/api/$path" -H 'Accept: application/json' -H "@$AUTH"
  fi
}
js() { node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const j=JSON.parse(s);console.log(eval(process.argv[1]))})' "$1"; }
db() { "$ADB" shell "run-as no.turlink.app sqlite3 databases/turlink.db \"$1\"" | tr -d '\r'; }

cleanup() {
  if [ -s "$AUTH" ]; then api DELETE me "{\"password\":\"$PASSWORD\"}" >/dev/null 2>&1 || true; fi
  "$ADB" shell pm clear no.turlink.app >/dev/null 2>&1 || true
  "$EMU" anim on >/dev/null 2>&1 || true
  rm -rf "$SECRETS"
}
trap cleanup EXIT

say "account $USERNAME, and a finished trip over the API"
printf '%s\n' "$API" "$USERNAME" "$PASSWORD" "Maestro Trim" "$AUTH" | ./gradlew --quiet :app:registerLocalFixture
START_MS="$(node -e 'console.log(Date.now() - 7200000)')"
api PUT "trips/$TRIP" "{\"started_at_ms\":$START_MS,\"activity\":\"walking\",\"utc_offset_s\":3600}" >/dev/null
POINTS="$(node -e '
const start = Number(process.argv[1]);
console.log(JSON.stringify({ points: Array.from({ length: 40 }, (_, i) => ({ seq: i, t: start + i * 10000, lat: 61.6215 + i * 0.0001, lon: 8.281 + i * 0.0002, ele: 1100 + i })) }))' "$START_MS")"
api POST "trips/$TRIP/points" "$POINTS" >/dev/null
api PATCH "trips/$TRIP" "{\"ended_at_ms\":$((START_MS + 390000)),\"lang\":\"nb\",\"name\":\"Maestro kutt\"}" >/dev/null

"$EMU" anim off >/dev/null
"$EMU" location 61.6215 8.2810

# Reuse the disposable walk. Optionally exercise both kinds of photos against the paired site.
if [ "${WALK_EDITOR_ONLY:-}" = "1" ]; then
  say "places on a saved walk"
  EXPECTED=0
  if [ "${WALK_EDITOR_PHOTOS:-}" = "1" ]; then
    EXPECTED=1
    PLACE="$(node -e 'console.log(require("crypto").randomUUID())')"
    # Use the middle of the synthetic walk, outside both hidden ends. The viewpoint is beside the line.
    LOCATION="$(api GET "trips/$TRIP?fields=seq" | js 'JSON.stringify({lat:j.track.lat[20]+0.0002,lon:j.track.lon[20]}).slice(1,-1)')"
    api PUT "trips/$TRIP/places/$PLACE" "$(printf '{"kind":"view","name":"Test","only_for_me":false,%s}' "$LOCATION")" >/dev/null
    REVISION="$(api GET "trips/$TRIP/corrections" | js 'JSON.stringify(j.revision)')"
    # A 48 × 32 two-colour PNG, without metadata.
    PNG="iVBORw0KGgoAAAANSUhEUgAAADAAAAAgCAIAAADbtmxLAAAAOElEQVR4nO3OMQ0AMAgAMO6pQArSZnCawATZ1aQCGv3Oiry1IoSEhISEhISEhISEhISEhISEfoYG0R4ieekdfUQAAAAASUVORK5CYII="
    PHOTO="$(printf '"image":"%s","revision":%s,"method":"manual"' "$PNG" "$REVISION")"
    LINE="$(api GET "trips/$TRIP?fields=seq" | js 'JSON.stringify({lat:j.track.lat[20],lon:j.track.lon[20]}).slice(1,-1)')"
    api POST "route-photos/for/trip/$TRIP" "{$PHOTO,$LINE}" >/dev/null
    api POST "route-photos/for/trip/$TRIP" "$(printf '{%s,%s,"place_id":"%s"}' "$PHOTO" "$LOCATION" "$PLACE")" >/dev/null
  fi
  MAESTRO_USERNAME="$USERNAME" MAESTRO_PASSWORD="$PASSWORD" MAESTRO_NAME="Maestro kutt" \
    MAESTRO_EDITOR_PHOTOS="${WALK_EDITOR_PHOTOS:-0}" "$MAESTRO" test .maestro/walk-editor.yaml
  RESULT="$(api GET "trips/$TRIP?fields=seq" | js '[j.track.count, j.places?.length ?? 0].join(" ")')"
  [ "$RESULT" = "40 $EXPECTED" ] || fail "expected the original forty points and the original places"
  if [ "$EXPECTED" = "1" ]; then
    ROUTE="$(api GET contributed-routes | js 'j.routes[0].id')"
    [ "$(api GET "route-photos/for/trip/$TRIP" | js 'j.photos.length')" = "1" ] || fail "expected one remaining private photo"
    [ "$(api GET "route-photos/for/route/$ROUTE" | js 'j.photos.map(p=>p.place_kind).join()')" = "view" ] || fail "expected one viewpoint photo in review"
  fi
  "$MAESTRO" test .maestro/steps/walk-withdraw.yaml
  [ "$(api GET contributed-routes | js 'j.routes[0].status')" = "withdrawn" ] || fail "expected the suggestion to be withdrawn"
  exit 0
fi

say "the trip is trimmed in the app"
MAESTRO_USERNAME="$USERNAME" MAESTRO_PASSWORD="$PASSWORD" MAESTRO_NAME="Maestro kutt" "$MAESTRO" test .maestro/trim.yaml
LEFT="$(api GET "trips/$TRIP?fields=seq" | js '[j.track.seq[0], j.track.seq.at(-1), j.trip.started_at_ms - '"$START_MS"', j.trip.ended_at_ms - '"$START_MS"'].join(" ")')"
[ "$LEFT" = "3 34 30000 340000" ] || fail "the server should have points 3 to 34 left, it says: $LEFT"

say "a walk that ends in a drive"
"$MAESTRO" test .maestro/trim-record.yaml
# About 60 m on foot and 850 m by car, straight east.
printf '61.6215 8.2810 1100\n61.6215 8.2821 1100\n' >"$SECRETS/walk.txt"
printf '61.6215 8.2822 1100\n61.6215 8.2982 1100\n' >"$SECRETS/drive.txt"
"$EMU" route "$SECRETS/walk.txt" --speed 6 --every 1
"$EMU" route "$SECRETS/drive.txt" --speed 65 --every 1
MAESTRO_NAME="Maestro kjøretur" "$MAESTRO" test .maestro/trim-offer.yaml

WALK="$(db "select uuid from trips where cut is not null")"
[ -n "$WALK" ] || fail "the walk on this phone is not marked as cut"
KEPT="$(api GET "trips/$WALK?fields=seq" | js '[j.track.lon.length, j.track.lon.at(-1)].join(" ")')"
ORIGINALS="$(db "select count(*) from fixes where tripUuid = '$WALK'")"
printf 'points left on the server and the last longitude: %s; fixes on this phone: %s\n' "$KEPT" "$ORIGINALS"
[ "${KEPT% *}" -lt "$ORIGINALS" ] || fail "nothing was cut"
node -e 'process.exit(Number(process.argv[1]) < 8.2835 ? 0 : 1)' "${KEPT#* }" || fail "the drive is still on the server: $KEPT"

say "another device cuts the start; the app follows when it comes in front"
SECOND="$(api GET "trips/$WALK?fields=seq" | js 'j.track.seq[2]')"
api POST "trips/$WALK/trim" "{\"from_seq\":$SECOND,\"to_seq\":null}" >/dev/null
"$ADB" shell am force-stop no.turlink.app
"$ADB" shell am start -W -n no.turlink.app/.MainActivity >/dev/null
CUT=""
for _ in $(seq 1 20); do
  sleep 1
  CUT="$(db "select cut from trips where uuid = '$WALK'")"
  case "$CUT" in *'"from"'*) break ;; esac
done
case "$CUT" in *'"from"'*'"to"'* | *'"to"'*'"from"'*) ;; *) fail "the phone's copy does not have both cuts: $CUT" ;; esac
[ "$(db "select count(*) from fixes where tripUuid = '$WALK'")" = "$ORIGINALS" ] || fail "fixes of the recording are gone from the phone"

say "done"
