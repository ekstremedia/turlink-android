#!/usr/bin/env bash
#
# Build a signed release APK for TurLink (no.turlink.app) and upload it to
# Firebase App Distribution so it appears in "Firebase App Tester" on the phone.
#
#   ./MakeBuild.sh --notes "Hva som er nytt og hva som bør prøves"
#   ./MakeBuild.sh --api http://192.168.1.20:8140/api --cleartext --notes "..."
#   ./MakeBuild.sh --no-upload --skip-bump
#   ./MakeBuild.sh --skip-build --notes "..."
#   ./MakeBuild.sh --abi all --notes "..."
#
# Compatible with macOS /bin/bash 3.2 (no associative arrays, no ${var,,}, no
# empty-array expansion under `set -u`, and no reserved shell variable names).
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

API_URL="${TURLINK_DIST_API_URL:-https://turlink.no/api}"
# Make exports its command-line variables. Only Firebase needs the --notes value.
unset NOTES RELEASE_NOTES MAKEFLAGS MFLAGS MAKEOVERRIDES
RELEASE_NOTES=""
# Never name this `GROUPS`: bash treats GROUPS as a special read-only uid/gid array.
TESTER_GROUPS=""
ALLOW_CLEARTEXT=0
DO_UPLOAD=1
DO_BUMP=1
DO_BUILD=1
ABI="${TURLINK_DIST_ABI:-arm64-v8a}"

die() { echo "error: $*" >&2; exit 1; }
note() { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }

while [ $# -gt 0 ]; do
  case "$1" in
    --api)        API_URL="${2:?--api needs a URL}"; shift 2 ;;
    --notes)      RELEASE_NOTES="${2:?--notes needs text}"; shift 2 ;;
    --groups)     TESTER_GROUPS="${2:?--groups needs a group alias}"; shift 2 ;;
    --cleartext)  ALLOW_CLEARTEXT=1; shift ;;
    --abi)        ABI="${2:?--abi needs an ABI list, or \"all\"}"; shift 2 ;;
    --no-upload)  DO_UPLOAD=0; DO_BUMP=0; shift ;;
    --skip-bump)  DO_BUMP=0; shift ;;
    --skip-build) DO_BUILD=0; DO_BUMP=0; shift ;;
    -h|--help)    awk 'NR>1 && /^#/ { sub(/^# ?/, ""); print; next } NR>1 { exit }' \
                    "${BASH_SOURCE[0]}"; exit 0 ;;
    *)            die "unknown option: $1 (try --help)" ;;
  esac
done

if [ "$DO_UPLOAD" -eq 1 ] && [ -z "$RELEASE_NOTES" ]; then
  die "--notes is required for an upload (Norwegian, a few lines: what changed and what to try)."
fi

# GitHub takes changes to main through pull requests alone. Stop before the bump is committed, not at the push.
if [ "$DO_UPLOAD" -eq 1 ] && [ "$DO_BUMP" -eq 1 ] && [ "$(git symbolic-ref --short -q HEAD)" = "main" ]; then
  die "main only takes pull requests, so the new versionCode cannot be pushed there.
       Check out a branch first, for example: git switch -c release/tester-build"
fi

# Read only these settings, as data. Never execute a checkout's environment file.
if [ "$DO_UPLOAD" -eq 1 ]; then
  settings="$HOME/.turlink-keys/firebase-distribution.env"
  if [ -f "$settings" ]; then
    while IFS='=' read -r name value || [ -n "$name" ]; do
      case "$name" in
        FIREBASE_PROJECT) FIREBASE_PROJECT="${FIREBASE_PROJECT:-$value}" ;;
        FIREBASE_ANDROID_APP_ID) FIREBASE_ANDROID_APP_ID="${FIREBASE_ANDROID_APP_ID:-$value}" ;;
        FIREBASE_TESTER_GROUPS) FIREBASE_TESTER_GROUPS="${FIREBASE_TESTER_GROUPS:-$value}" ;;
      esac
    done < "$settings"
  fi
  TESTER_GROUPS="${TESTER_GROUPS:-${FIREBASE_TESTER_GROUPS:-testers}}"
  if [ -z "${FIREBASE_PROJECT:-}" ] || [ -z "${FIREBASE_ANDROID_APP_ID:-}" ]; then
    die "Set FIREBASE_PROJECT and FIREBASE_ANDROID_APP_ID for uploads (docs/dev-environment.md)."
  fi
fi

# --- 1. Validate API target ---------------------------------------------------
if [ "$DO_BUILD" -eq 1 ]; then
  case "$API_URL" in
    prod|production) API_URL="https://turlink.no/api" ;;
  esac

  case "$API_URL" in
    http://*|https://*) ;;
    *) die "--api needs an http(s):// URL or 'prod'." ;;
  esac

  case "$API_URL" in
    *10.0.2.2*)
      die "10.0.2.2 is the Android emulator's loopback alias and never works on a physical phone." ;;
    *localhost*|*127.0.0.1*)
      die "localhost on a physical phone points to the phone itself, not your Mac." ;;
  esac

  if [ "${API_URL#http://}" != "$API_URL" ] && [ "$ALLOW_CLEARTEXT" -eq 0 ]; then
    die "refusing plaintext http:// API in a release build without --cleartext (LAN testing only)."
  fi

  API_HOST="$(node -e '
    try {
      const url = new URL(process.argv[1]);
      if (url.username || url.password || /[?#]/.test(url.href)) process.exit(1);
      process.stdout.write(url.hostname.toLowerCase().replace(/\.$/, ""));
    }
    catch { process.exit(1); }
  ' "$API_URL")" || die "--api must be a valid base URL without credentials, query or fragment."

  case "$API_HOST" in
    turlink.no|*.turlink.no)
      if [ "$ALLOW_CLEARTEXT" -eq 1 ]; then
        die "--cleartext is forbidden with production host ($API_HOST)."
      fi ;;
  esac
fi

# --- 2. Toolchain & credentials -----------------------------------------------
java_major() {
  "$1/bin/java" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -1
}

find_jdk17() {
  local cand
  for cand in \
    "$HOME"/.jdks/jdk-17*/Contents/Home \
    "$HOME"/.jdks/jdk-17* \
    /Library/Java/JavaVirtualMachines/*17*/Contents/Home \
    /usr/lib/jvm/*17*; do
    if [ -x "$cand/bin/java" ]; then echo "$cand"; fi
  done | sort -V | tail -1
}

if [ "$DO_BUILD" -eq 1 ]; then
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ] && [ "$(java_major "$JAVA_HOME")" = "17" ]; then
    :
  else
    JAVA_HOME="$(find_jdk17)"
    if [ -z "$JAVA_HOME" ] && [ -x /usr/libexec/java_home ]; then
      JAVA_HOME="$(/usr/libexec/java_home -v 17 2>/dev/null || true)"
    fi
    [ -n "$JAVA_HOME" ] || die "no JDK 17 found in ~/.jdks/jdk-17* or system JVMs (see docs/dev-environment.md)."
  fi
  export JAVA_HOME
  export PATH="$JAVA_HOME/bin:$PATH"
fi

export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
[ -d "$ANDROID_HOME" ] || die "no Android SDK at $ANDROID_HOME (see docs/dev-environment.md)."

if [ "$DO_BUILD" -eq 1 ]; then
  KEYSTORE_PROPS="${TURLINK_KEYSTORE_PROPERTIES:-$HOME/.turlink-keys/keystore.properties}"
  [ -f "$KEYSTORE_PROPS" ] || die "no upload keystore properties at $KEYSTORE_PROPS
       Restore TurLink's upload key from your password manager; do NOT sign tester builds with debug."
fi

if [ "$DO_UPLOAD" -eq 1 ]; then
  command -v firebase >/dev/null || die "firebase CLI not found (brew install firebase-cli or npm i -g firebase-tools)"
  firebase projects:list >/dev/null 2>&1 || die "not logged in to Firebase: run 'firebase login'"
fi

# --- 2a. Pre-build repository checks ------------------------------------------
if [ "$DO_BUILD" -eq 1 ]; then
  note "Running translation, CI gate, and release-floor checks"
  node --test scripts/__tests__/*.test.mjs
fi

# --- 2b. Read versionCode floor from Firebase ---------------------------------
VERSION_FLOOR=0
if [ "$DO_UPLOAD" -eq 1 ] && [ "$DO_BUMP" -eq 1 ]; then
  note "Checking highest versionCode already released in Firebase App Distribution"
  FLOOR_ERR="$(mktemp)"
  if ! VERSION_FLOOR="$(node scripts/latest-release-version.mjs "$FIREBASE_ANDROID_APP_ID" 2>"$FLOOR_ERR")"; then
    if grep -q TOKEN_EXPIRED "$FLOOR_ERR"; then
      note "Refreshing Firebase OAuth token and retrying"
      firebase projects:list >/dev/null 2>&1 || true
      VERSION_FLOOR="$(node scripts/latest-release-version.mjs "$FIREBASE_ANDROID_APP_ID" 2>"$FLOOR_ERR")" \
        || die "could not read released versionCode from Firebase:
       $(cat "$FLOOR_ERR")"
    else
      ERR_MSG="$(cat "$FLOOR_ERR")"
      rm -f "$FLOOR_ERR"
      die "could not read released versionCode from Firebase:
       $ERR_MSG
       For a new project, check that App Distribution is enabled."
    fi
  fi
  rm -f "$FLOOR_ERR"
  case "$VERSION_FLOOR" in
    ''|*[!0-9]*) die "expected integer version floor from latest-release-version.mjs, got '$VERSION_FLOOR'" ;;
  esac
  note "Highest versionCode released so far: $VERSION_FLOOR"
fi

# --- 3. Read & optionally bump version.properties -----------------------------
read_version_prop() {
  sed -n "s/^$1=//p" version.properties | tr -d '\r ' | head -1
}

if [ "$DO_BUMP" -eq 1 ]; then
  CUR_CODE="$(read_version_prop VERSION_CODE)"
  case "$CUR_CODE" in ''|*[!0-9]*) die "VERSION_CODE in version.properties is invalid: '$CUR_CODE'" ;; esac
  if [ "$VERSION_FLOOR" -gt "$CUR_CODE" ]; then
    NEXT_CODE=$((VERSION_FLOOR + 1))
    echo "WARNING: version.properties had $CUR_CODE, Firebase already has $VERSION_FLOOR; bumping to $NEXT_CODE" >&2
  else
    NEXT_CODE=$((CUR_CODE + 1))
    echo "versionCode $CUR_CODE -> $NEXT_CODE" >&2
  fi

  /usr/bin/python3 -I -c "
import pathlib, re
p = pathlib.Path('version.properties')
s = p.read_text()
s = re.sub(r'^VERSION_CODE=.*$', 'VERSION_CODE=$NEXT_CODE', s, flags=re.M)
p.write_text(s)
"

  note "Committing and pushing version.properties (versionCode $NEXT_CODE)"
  CURRENT_BRANCH="$(git symbolic-ref --short -q HEAD)" \
    || die "HEAD is detached - check out a branch before running a tester build."
  git add version.properties
  git commit -m "Bump versionCode to $NEXT_CODE (tester build)" -- version.properties
  git push origin "$CURRENT_BRANCH" \
    || die "'git push origin $CURRENT_BRANCH' failed. Resolve push/divergence before building so git stays in sync with Firebase."
fi

VERSION_NAME="$(read_version_prop VERSION_NAME)"
VERSION_CODE="$(read_version_prop VERSION_CODE)"

# --- 4. Assemble signed release APK -------------------------------------------
if [ "$DO_BUILD" -eq 1 ]; then
  note "Building TurLink $VERSION_NAME ($VERSION_CODE) -> $API_URL (ABI: $ABI)"
  CLEARTEXT_PROP="false"
  if [ "$ALLOW_CLEARTEXT" -eq 1 ]; then
    CLEARTEXT_PROP="true"
  fi
  ./gradlew :app:assembleRelease --no-daemon \
    "-PturlinkAbis=$ABI" \
    "-PTURLINK_API_BASE_URL=$API_URL" \
    "-PTURLINK_ALLOW_CLEARTEXT=$CLEARTEXT_PROP"
fi

APK="app/build/outputs/apk/release/app-release.apk"
if [ ! -f "$APK" ]; then
  die "expected release APK at $APK, but it does not exist."
fi

# --- 5. Verify artifact before distribution -----------------------------------
note "Verifying $APK"

node scripts/check-registers.mjs "$APK" || die "a function is too large for the phone's code to be trusted (docs/decisions.md, D91)."

ABIS="$(unzip -l "$APK" | sed -n 's#.*lib/\([^/]*\)/.*#\1#p' | sort -u | tr '\n' ' ')"
echo "    ABIs: ${ABIS:-<pure-dex>}"
if [ -n "$ABIS" ]; then
  case "$ABIS" in
    *arm64-v8a*) ;;
    *)
      if [ "$DO_UPLOAD" -eq 1 ]; then
        die "APK has native libs ($ABIS) without arm64-v8a; it will crash on physical phones."
      fi
      echo "    warning: no arm64-v8a native libs (emulator-only artifact)"
      ;;
  esac
fi

APKSIGNER="$(ls "$ANDROID_HOME"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -1 || true)"
[ -n "$APKSIGNER" ] || die "apksigner not found in $ANDROID_HOME/build-tools/*"
SIGNER_DN="$("$APKSIGNER" verify --print-certs "$APK" 2>/dev/null | sed -n 's/^Signer #1 certificate DN: //p' || true)"
case "$SIGNER_DN" in
  *Android\ Debug*)
    die "APK is signed with Android Debug keystore! Refusing to distribute." ;;
  '')
    die "apksigner found no valid signature on $APK." ;;
esac

AAPT2="$(ls "$ANDROID_HOME"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -1 || true)"
if [ -n "$AAPT2" ]; then
  # Read whole before it is searched: piped into `grep -q`, a match ended aapt2 early and `pipefail` made it "not debuggable".
  BADGING="$("$AAPT2" dump badging "$APK" 2>/dev/null)" || die "aapt2 could not read $APK."
  if grep -q "application-debuggable" <<<"$BADGING"; then
    die "APK has application-debuggable set! Refusing to distribute a debuggable artifact."
  fi
fi

echo "    Size: $(du -h "$APK" | cut -f1)"

if [ "$DO_UPLOAD" -eq 0 ]; then
  note "Verified $APK locally (--no-upload)"
  exit 0
fi

# --- 6. Upload to Firebase App Distribution -----------------------------------
if [ "$DO_BUILD" -eq 1 ]; then
  RELEASE_NOTES="$RELEASE_NOTES

$VERSION_NAME ($VERSION_CODE) · $API_URL"
fi

note "Uploading to Firebase App Distribution"
firebase appdistribution:distribute "$APK" \
  --app "$FIREBASE_ANDROID_APP_ID" \
  --project "$FIREBASE_PROJECT" \
  --groups "$TESTER_GROUPS" \
  --release-notes "$RELEASE_NOTES"

note "Done - TurLink $VERSION_NAME ($VERSION_CODE) is available in Firebase App Tester"

# --- 7. Record what testers have now ------------------------------------------
# An upload is final even if recording its GitHub release fails (D77).
# A build for another server, or an APK built earlier, is not what this commit gives testers.
if [ "$DO_BUILD" -eq 1 ] && [ "$API_URL" = "https://turlink.no/api" ]; then
  gh release create "v$VERSION_NAME-$VERSION_CODE" --target "$(git rev-parse HEAD)" --latest \
    --title "$VERSION_NAME ($VERSION_CODE)" --notes '' \
    || echo "warning: the build is out, but its GitHub release was not recorded. Run:
         gh release create v$VERSION_NAME-$VERSION_CODE --target $(git rev-parse HEAD) --latest --title '$VERSION_NAME ($VERSION_CODE)' --notes ''" >&2
fi
