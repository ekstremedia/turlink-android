#!/usr/bin/env bash
# Exercise friendship, sharing, revocation and blocking from two disposable accounts.
# The owner uploads a synthetic trip. Maestro drives one account while the API checks the other.
# Keep the local Maestro output private. It can include resolved input from these test accounts.
# Cleanup deletes the accounts, clears the app and restores animations.
set -euo pipefail
cd "$(dirname "$0")/.."

API="${API:-http://localhost:8140}"
MAESTRO="${MAESTRO:-maestro}"
EMU="./scripts/emu.sh"
ADB="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
ROUTE="scripts/routes/walk-jotunheimen-synthetic.txt"
STAMP="$(date +%s)"
# At most 24 characters of a-z, 0-9 and _ (the account's rule).
OWNER="mshare_a_$STAMP"
FRIEND="mshare_b_$STAMP"
OWNER_PASSWORD="$(openssl rand -hex 12)"
FRIEND_PASSWORD="$(openssl rand -hex 12)"
NAME="Maestro delt tur"
OWNER_TOKEN=""
FRIEND_TOKEN=""
TRIP="$(node -e 'console.log(require("crypto").randomUUID())')"

# The tokens never go on a command line (`ps` shows those): the bearer header is read from a file only this user can read.
SECRETS="$(mktemp -d)"
chmod 700 "$SECRETS"
AUTH_OWNER="$SECRETS/owner"
AUTH_FRIEND="$SECRETS/friend"
: >"$AUTH_OWNER"
: >"$AUTH_FRIEND"
chmod 600 "$AUTH_OWNER" "$AUTH_FRIEND"

say() { printf '\n== %s\n' "$*"; }
fail() { printf 'e2e-sharing: %s\n' "$*" >&2; exit 1; }

# api WHO METHOD PATH [JSON]: the answer's body, and the status on the last line (`-w`), so a refusal can be looked at too.
api() {
  local who="$1" method="$2" path="$3" body="${4:-}" auth
  if [ "$who" = owner ]; then auth="$AUTH_OWNER"; else auth="$AUTH_FRIEND"; fi
  if [ -n "$body" ]; then
    curl -sS -w '\n%{http_code}' -X "$method" "$API/api/$path" -H 'Accept: application/json' -H 'Content-Type: application/json' -H "@$auth" --data @- <<<"$body"
  else
    curl -sS -w '\n%{http_code}' -X "$method" "$API/api/$path" -H 'Accept: application/json' -H "@$auth"
  fi
}
body_of() { sed '$d'; }
status_of() { tail -n 1; }
# js EXPR: evaluates an expression over the JSON on stdin as `j`.
js() { node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const j=JSON.parse(s);console.log(eval(process.argv[1]))})' "$1"; }

cleanup() {
  # Only what this script made: both accounts. The status of each is ignored (an account already gone is the aim).
  if [ -n "$OWNER_TOKEN" ]; then api owner DELETE me "{\"password\":\"$OWNER_PASSWORD\"}" >/dev/null 2>&1 || true; fi
  if [ -n "$FRIEND_TOKEN" ]; then api friend DELETE me "{\"password\":\"$FRIEND_PASSWORD\"}" >/dev/null 2>&1 || true; fi
  # The emulator as it was found: the app signed out (its data is wiped, which drops the throwaway token) and the animations back on.
  "$ADB" shell pm clear no.turlink.app >/dev/null 2>&1 || true
  "$EMU" anim on >/dev/null 2>&1 || true
  rm -rf "$SECRETS"
}
trap cleanup EXIT

register() { # register USERNAME PASSWORD DISPLAYNAME -> token
  curl -sS -X POST "$API/api/auth/register" -H 'Accept: application/json' -H 'Content-Type: application/json' --data @- <<<"{\"name\":\"$3\",\"username\":\"$1\",\"email\":\"$1@example.test\",\"password\":\"$2\",\"device\":\"e2e\"}" |
    js 'j.token || (console.error("register refused: " + (j.message || "no token")), process.exit(1))'
}

say "two accounts: $OWNER and $FRIEND"
OWNER_TOKEN="$(register "$OWNER" "$OWNER_PASSWORD" "Maestro Eier")"
printf 'Authorization: Bearer %s\n' "$OWNER_TOKEN" >"$AUTH_OWNER"
FRIEND_TOKEN="$(register "$FRIEND" "$FRIEND_PASSWORD" "Maestro Venn")"
printf 'Authorization: Bearer %s\n' "$FRIEND_TOKEN" >"$AUTH_FRIEND"

say "the owner's finished trip, over the API (a synthetic walk, 5 s between fixes)"
NOW_MS="$(node -e 'console.log(Date.now())')"
START_MS=$((NOW_MS - 2 * 3600 * 1000))
END_MS=$((START_MS + 600 * 1000))
POINTS="$(node -e '
const fs = require("fs");
const rows = fs.readFileSync(process.argv[1], "utf8").split("\n").filter(l => l.trim() && !l.startsWith("#")).map(l => l.trim().split(/\s+/).map(Number));
const start = Number(process.argv[2]);
const out = [];
// Eight steps between every two fixes of the route, so the trip is long enough for a share to cut its ends and still show a line.
for (let i = 0; i + 1 < rows.length; i++) for (let k = 0; k < 8; k++) {
  const f = k / 8, a = rows[i], b = rows[i + 1];
  out.push({ seq: out.length, t: start + out.length * 5000, lat: a[0] + (b[0] - a[0]) * f, lon: a[1] + (b[1] - a[1]) * f, ele: a[2] + (b[2] - a[2]) * f });
}
const last = rows[rows.length - 1];
out.push({ seq: out.length, t: start + out.length * 5000, lat: last[0], lon: last[1], ele: last[2] });
console.log(JSON.stringify({ points: out }));
' "$ROUTE" "$START_MS")"
# The bodies are made first: bash 3.2 (the Mac's) mishandles escaped quotes inside a command substitution inside double quotes.
CREATE_BODY="{\"started_at_ms\":$START_MS,\"activity\":\"walking\",\"utc_offset_s\":3600}"
END_BODY="{\"ended_at_ms\":$END_MS,\"lang\":\"nb\",\"name\":\"$NAME\"}"
STATUS="$(api owner PUT "trips/$TRIP" "$CREATE_BODY" | status_of)"
[ "$STATUS" = 201 ] || fail "the trip was not created ($STATUS)"
STATUS="$(api owner POST "trips/$TRIP/points" "$POINTS" | status_of)"
[ "$STATUS" = 200 ] || fail "the points were not stored ($STATUS)"
STATUS="$(api owner PATCH "trips/$TRIP" "$END_BODY" | status_of)"
[ "$STATUS" = 200 ] || fail "the trip was not ended ($STATUS)"

"$EMU" anim off >/dev/null

say "1. the owner asks the friend in the app; one refusal for a name that is nobody's"
MAESTRO_USERNAME="$OWNER" MAESTRO_PASSWORD="$OWNER_PASSWORD" MAESTRO_OTHER="$FRIEND" "$MAESTRO" test .maestro/friends-add.yaml
REQUESTS="$(api friend GET friends | body_of)"
FRIENDSHIP="$(printf '%s' "$REQUESTS" | js 'j.friendships.find(f => f.state === "pending" && f.direction === "incoming").id')"
[ -n "$FRIENDSHIP" ] || fail "the friend has no request waiting"
[ "$(api friend GET me | body_of | js 'j.badges.friend_requests')" = 1 ] || fail "the friend's badge does not count the request"
[ "$(api friend POST "friends/$FRIENDSHIP/accept" | status_of)" = 200 ] || fail "the request was not accepted"

say "2. the owner makes a link and shares with all friends in the share sheet"
MAESTRO_NAME="$NAME" "$MAESTRO" test .maestro/sharing.yaml
SHARES="$(api owner GET "trips/$TRIP/shares" | body_of)"
CODE="$(printf '%s' "$SHARES" | js 'j.shares.find(s => s.kind === "link").code')"
ALL_ID="$(printf '%s' "$SHARES" | js 'j.shares.find(s => s.kind === "all_friends").id')"
LINK_ID="$(printf '%s' "$SHARES" | js 'j.shares.find(s => s.kind === "link").id')"
[ "${#CODE}" = 22 ] || fail "the link's code is not 22 characters"
[ "$(printf '%s' "$SHARES" | js 'j.shares.find(s => s.kind === "link").gpx')" = false ] || fail "the link allows the GPX: the flow asked for none"

say "3. the friend's API: the trip is shared, the badge says 1"
[ "$(api friend GET me | body_of | js 'j.badges.shared_trips')" = 1 ] || fail "the friend's badge is not 1"
[ "$(api friend GET trips/shared | body_of | js "j.trips.some(t => t.uuid === '$TRIP')")" = true ] || fail "the trip is not in the friend's list"

say "3b. the link opens the app with NO account (the app's state is cleared first): the site's own address, the cut trip"
"$MAESTRO" test .maestro/signed-out.yaml
"$EMU" open - <<<"https://turlink.no/t/$CODE"
"$MAESTRO" test .maestro/shared-link.yaml

say "4. the friend signs in in the app: the badge, Shared with me, Shared by, no Share or rename or delete or pencil"
MAESTRO_USERNAME="$FRIEND" MAESTRO_PASSWORD="$FRIEND_PASSWORD" MAESTRO_NAME="$NAME" "$MAESTRO" test .maestro/friend-sees.yaml

say "5. the link is withdrawn: the same words for it and for a code that never was; a code of the wrong shape opens no page"
[ "$(api owner DELETE "trips/$TRIP/shares/$LINK_ID" | status_of)" = 204 ] || fail "the link was not withdrawn"
"$EMU" open - <<<"https://turlink.no/t/$CODE"
"$MAESTRO" test .maestro/shared-link-dead.yaml
"$EMU" open - <<<"https://turlink.no/t/aaaaaaaaaaaaaaaaaaaaaa"
"$MAESTRO" test .maestro/shared-link-dead.yaml
"$MAESTRO" test .maestro/shared-link-arm.yaml
"$EMU" open - <<<"https://turlink.no/t/short"
"$MAESTRO" test .maestro/shared-link-ignored.yaml

say "5a. a link of the map opens the map as it says (#321): a made-up place, with the finder"
"$EMU" open - <<<"https://turlink.no/map#12/61.62/8.28&find"
"$MAESTRO" test .maestro/map-link.yaml

say "5b. the friends' share is withdrawn: the trip is gone from the friend's finder"
[ "$(api owner DELETE "trips/$TRIP/shares/$ALL_ID" | status_of)" = 204 ] || fail "the share with friends was not withdrawn"
[ "$(api friend GET trips/shared | body_of | js "j.trips.some(t => t.uuid === '$TRIP')")" = false ] || fail "the trip is still in the friend's list"
MAESTRO_NAME="$NAME" "$MAESTRO" test .maestro/friend-gone.yaml

say "6. the friend blocks the owner (asked first); the owner is then refused like for a name that is nobody's"
"$MAESTRO" test .maestro/friends-block.yaml
NOBODY_BODY='{"username":"ingen_slik_bruker_xyz"}'
BLOCKED_BODY="{\"username\":\"$FRIEND\"}"
NOBODY="$(api owner POST friends "$NOBODY_BODY")"
BLOCKED="$(api owner POST friends "$BLOCKED_BODY")"
[ "$(printf '%s' "$BLOCKED" | status_of)" = 422 ] || fail "asking a friend who blocked this account was not refused"
[ "$(printf '%s' "$BLOCKED" | body_of)" = "$(printf '%s' "$NOBODY" | body_of)" ] || fail "the refusal for a blocked name differs from the one for a name nobody has"

say "done"
