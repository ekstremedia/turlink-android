#!/usr/bin/env bash
#
# MakeBuild.sh - ship a TurLink Android release build to Firebase App Distribution.
# Run with no arguments to print this help; it never builds by itself. Any arguments
# are forwarded to scripts/dist-android.sh, which performs the checks, build, and upload.
#
#   ./MakeBuild.sh --notes "Kart og språk: bytt mellom bokmål, nynorsk, engelsk og spansk."
#
# A maintainer request to "build the app" includes distribution to Firebase testers.
# Use --no-upload when the maintainer explicitly requests a local signed APK.
# Local emulator/USB iteration uses `make dev` / `make phone` (`assembleDebug`) and
# never touches version.properties or Firebase.
#
# Useful flags (full list: ./MakeBuild.sh --help):
#
#   --api <url> --cleartext    LAN backend over plain http (never turlink.no)
#   --no-upload                build & verify signed release APK locally, no bump/upload
#   --skip-build --notes "..." upload the release APK already on disk after a failed upload
#   --abi all                  package armeabi-v7a, arm64-v8a, and x86_64 (default: arm64-v8a)
#
# IMPORTANT RULES
#
# 1. Default API target is PRODUCTION (https://turlink.no/api), baked into BuildConfig.API_BASE_URL.
#
# 2. Never edit VERSION_CODE in version.properties by hand. For uploads, dist-android.sh
#    queries Firebase App Distribution for the highest released versionCode, sets
#    VERSION_CODE = max(version.properties, firebaseFloor) + 1, commits ONLY
#    version.properties, and pushes the current branch BEFORE building.
#
# 3. --notes is mandatory for any upload. Write a few short lines in Norwegian for the
#    person holding the phone: what changed and what to test. Version and API URL are
#    appended automatically.
#
# 4. Signing and Firebase configuration stay outside the checkout. See docs/dev-environment.md.
#
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$REPO_ROOT"

print_help() {
  awk 'NR>1 && /^#/ { sub(/^# ?/, ""); print; next } NR>1 { exit }' "${BASH_SOURCE[0]}"
}

if [ $# -eq 0 ]; then
  print_help
  exit 0
fi

case "$1" in
  help) print_help; exit 0 ;;
  -h|--help)
    print_help
    echo
    echo "---- scripts/dist-android.sh --help ----"
    exec bash scripts/dist-android.sh --help
    ;;
esac

exec bash scripts/dist-android.sh "$@"
