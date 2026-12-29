#!/usr/bin/env bash
#
# Drive and inspect the TurLink Android emulator (or USB phone) from a non-interactive shell.
# Usage and workflow: `scripts/emu.sh help`, docs/agent-testing.md.
#
# Conventions
#   stdout  machine-usable result (a path, "x y", key=value lines, serial)
#   stderr  human-readable progress and errors
#   exit    0 ok | 1 failed | 2 usage | 3 no device / several devices
#           4 timeout | 5 nothing on screen matched
#
# Runs on macOS /bin/bash 3.2 (no associative arrays, mapfile, ${v,,}).
# Uses /usr/bin/python3 -I only for uiautomator XML parsing and detached setsid spawning.

set -u
set -o pipefail
LC_ALL=C
export LC_ALL

ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
ADB="${ADB:-$ANDROID_HOME/platform-tools/adb}"
EMULATOR="${EMULATOR:-$ANDROID_HOME/emulator/emulator}"
APP_ID="${APP_ID:-no.turlink.app}"
AVD="${AVD:-TurLink_Pixel_9_API36}"
# Local API port forwarded over USB.
API_PORT="${API_PORT:-8140}"
PY="${PYTHON:-/usr/bin/python3}"
SERIAL="${ANDROID_SERIAL:-}"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd -P)"
OUT_DIR="${EMU_OUT_DIR:-$PROJECT_DIR/.emu}"
DEBUG_APK="${DEBUG_APK:-$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk}"
UI_REMOTE=/data/local/tmp/turlink-emu-ui.xml
CHROME_PKG="com.android.chrome"
CHROME_FLAGS_FILE="/data/local/tmp/chrome-command-line"

log() { printf '%s\n' "$*" >&2; }
die() { local code="$1"; shift; log "emu: $*"; exit "$code"; }

usage() {
  cat >&2 <<'EOF'
usage: emu.sh [-s SERIAL] <command> [args]
       emu.sh phone [command] [args]   same command for a physical phone over USB;
                                       alone it runs "phone up" (adb reverse :8140, install if missing, launch).

daily workflow
  up [--cold] [--headless] [--build]
                             boot AVD if needed, forward ports, build/install debug APK if missing (or with --build),
                             and launch no.turlink.app. Safe to repeat.
  down                       force-stop no.turlink.app (leaves the emulator booted)
lifecycle
  start [avd] [--headless] [--cold]
                             start the AVD if no emulator is online, wait for sys.boot_completed=1
  quit                       shut the emulator down and wait until its process exits
  wait [seconds]             block until sys.boot_completed=1 (default 240s)
  status                     key=value lines: serial, booted, app, installed, versionName, versionCode,
                             debuggable, foreground, focus, reverse8140
app
  build                      compile debug APK (:app:assembleDebug) with JDK 17
  install [apk]              adb install -r -t (defaults to app-debug.apk)
  launch                     wake screen, start launcher activity, wait for window focus
  stop                       am force-stop no.turlink.app
  reverse                    adb reverse tcp:8140 tcp:8140 (for USB phone -> local API)
  open <url|->               open a deep link without logging (use - to read from stdin)
  hosts                      emulator only: map turlink.test -> 10.0.2.2 in emulator Chrome
look
  shot [file]                PNG screenshot; prints absolute path (default .emu/shot-<ts>.png)
  ui [--xml]                 compact list of visible nodes (x,y centre + id= testTags) or raw XML
act
  tap <text>|<x> <y>         tap first node matching text/content-desc, or pixel coordinates
  tap --id <testTag>         tap by Compose testTag / Android resource-id
  type <text>                input text (safe ASCII subset only)
  key <name|code>            back home enter tab menu recents delete space escape search up down left right ...
  swipe <up|down|left|right> finger direction ("up" scrolls content down)
  wait-for <text> [seconds]  poll UI until text appears (default 30s)
diagnose
  logs [--since SEC] [--lines N]
                             logcat for no.turlink.app pid + AndroidRuntime crashes
  crash                      last fatal exception or native tombstone for no.turlink.app
  keyboard [status|check]    verify Mac physical keyboard forwarding (ae, oe, aa)
  keyboard set [Name]        enable KeycodeForwarding and set Android physical keyboard layout (default: Mac layout)
environment
  perm grant|revoke <perm>   e.g. ACCESS_FINE_LOCATION or full android.permission.*
  location <lat> <lon> [alt] set emulator GPS fix
  route <file> [--every s] [--speed kmh] [--count n]
                             play synthetic "lat lon [alt]" route fixes through geo fix
  battery <0-100> [--unplug] | reset | (no args: show)
  anim <on|off>              toggle window/transition/animator scales (off helps uiautomator on animated screens)

env: ADB, APP_ID (no.turlink.app), ANDROID_SERIAL, ANDROID_HOME, AVD (TurLink_Pixel_9_API36),
     API_PORT (8140), EMU_OUT_DIR, DEBUG_APK, BOOT_TIMEOUT (240)
EOF
}

adbx() { "$ADB" -s "$SERIAL" "$@" </dev/null; }
shq() { printf "'%s'" "$(printf '%s' "$1" | sed "s/'/'\\\\''/g")"; }

need_adb() {
  [ -x "$ADB" ] || command -v "$ADB" >/dev/null 2>&1 \
    || die 1 "adb not found at $ADB (set ADB or ANDROID_HOME)"
}

devices_in_state() { "$ADB" devices </dev/null 2>/dev/null | tr -d '\r' | awk -v s="$1" '$2==s {print $1}'; }
is_emulator() { case "$1" in emulator-*) return 0 ;; *) return 1 ;; esac; }

phone_serial() {
  need_adb
  local phones count
  phones="$(devices_in_state device | grep -v '^emulator-' || true)"
  count="$(printf '%s\n' "$phones" | grep -c . || true)"
  [ "$count" -ge 1 ] || die 3 "no phone online: plug in over USB with USB debugging enabled ('adb devices' must show 'device')"
  [ "$count" -eq 1 ] || die 3 "several phones online ($(printf '%s' "$phones" | tr '\n' ' ')) - pass -s SERIAL"
  printf '%s\n' "$phones"
}

pick_serial() {
  need_adb
  local online count other
  online="$(devices_in_state device)"
  if [ -n "$SERIAL" ]; then
    printf '%s\n' "$online" | grep -qx -- "$SERIAL" \
      || die 3 "device '$SERIAL' is not online (online: ${online:-none})"
    return 0
  fi
  count="$(printf '%s\n' "$online" | grep -c . || true)"
  if [ "$count" -eq 0 ]; then
    other="$("$ADB" devices </dev/null | tr -d '\r' | awk 'NR>1 && NF {print $1 " (" $2 ")"}' | tr '\n' ' ')"
    [ -n "$other" ] && die 3 "no device in state 'device'; seen: $other- try 'emu.sh wait'"
    die 3 "no device online - try 'emu.sh up'"
  fi
  if [ "$count" -gt 1 ]; then
    online="$(printf '%s\n' "$online" | grep '^emulator-' || true)"
    [ "$(printf '%s\n' "$online" | grep -c . || true)" -eq 1 ] \
      || die 3 "several devices online ($(devices_in_state device | tr '\n' ' ')) - pass -s SERIAL or use 'emu.sh phone ...'"
  fi
  SERIAL="$online"
}

prop() { adbx shell getprop "$1" | tr -d '\r'; }
contains() { [ "$(printf '%s\n' "$1" | grep -c -- "$2")" -gt 0 ]; }
now() { date +%s; }
is_int() { case "$1" in ''|*[!0-9]*) return 1 ;; *) return 0 ;; esac; }
is_coord() { printf '%s' "$1" | grep -Eq '^-?[0-9]+(\.[0-9]+)?$'; }

BOOT_WATCH_LOG=""
BOOT_WATCH_SINCE=0
emulator_process_alive() { pgrep -f 'qemu-system-[a-z0-9_-]* .*-avd ' >/dev/null 2>&1; }
emulator_serials() { "$ADB" devices </dev/null 2>/dev/null | tr -d '\r' | awk '$1 ~ /^emulator-/ {print $1}'; }

SPAWN_PID=""
spawn_detached() {
  local logfile="$1"; shift
  if [ -x "$PY" ]; then
    nohup "$PY" -I -c 'import os, sys
try:
    os.setsid()
except OSError:
    pass
os.execvp(sys.argv[1], sys.argv[1:])' "$@" </dev/null >"$logfile" 2>&1 &
  else
    nohup "$@" </dev/null >"$logfile" 2>&1 &
  fi
  SPAWN_PID=$!
  disown 2>/dev/null || true
}

wait_boot() {
  need_adb
  local timeout="$1" deadline last=0 online count s
  deadline=$(( $(now) + timeout ))
  while :; do
    online="$(devices_in_state device)"
    # A connected phone can finish booting before the emulator even appears.
    if [ "${2:-}" = emulator ]; then online="$(printf '%s\n' "$online" | grep '^emulator-' || true)"; fi
    count="$(printf '%s\n' "$online" | grep -c . || true)"
    s="$SERIAL"
    if [ -z "$s" ]; then
      [ "$count" -le 1 ] || online="$(printf '%s\n' "$online" | grep '^emulator-' || true)"
      [ "$(printf '%s\n' "$online" | grep -c . || true)" -le 1 ] || die 3 "several devices online - pass -s SERIAL"
      s="$online"
    fi
    if [ -n "$s" ] && [ "$("$ADB" -s "$s" shell getprop sys.boot_completed </dev/null 2>/dev/null | tr -d '\r')" = 1 ]; then
      SERIAL="$s"
      return 0
    fi
    [ "$(now)" -lt "$deadline" ] || die 4 "timed out after ${timeout}s waiting for boot (device: ${s:-none})"
    if [ -n "$BOOT_WATCH_LOG" ] && [ $(( $(now) - BOOT_WATCH_SINCE )) -ge 15 ] && ! emulator_process_alive; then
      log "emu: emulator process exited during startup. Last lines of $BOOT_WATCH_LOG:"
      tail -n 15 "$BOOT_WATCH_LOG" >&2
      die 1 "emulator failed to start"
    fi
    if [ $(( $(now) - last )) -ge 10 ]; then log "emu: waiting for boot... (device: ${s:-none})"; last="$(now)"; fi
    sleep 2
  done
}

# ------------------------------------------------------------- lifecycle ----

# Reusing or cold-booting an unrelated device can erase a developer's local walks.
check_avd() {
  local serial="$1" wanted="$2" name
  [ "$(printf '%s\n' "$serial" | grep -c .)" -eq 1 ] || die 3 "several emulators running - use only $wanted"
  name="$("$ADB" -s "$serial" emu avd name </dev/null 2>/dev/null | tr -d '\r' | sed -n '1p')"
  [ "$name" = "$wanted" ] || die 3 "running AVD '${name:-unknown}' differs from '$wanted'. Set AVD to the disposable emulator's name."
}

cmd_start() {
  local avd="$AVD" headless="" cold="" a running
  for a in "$@"; do
    case "$a" in
      --headless) headless=1 ;;
      --cold) cold=1 ;;
      -*) die 2 "start: unknown option $a" ;;
      *) avd="$a" ;;
    esac
  done
  need_adb
  if [ -n "$cold" ] && [ -n "$(emulator_serials)" ]; then
    cmd_quit "$avd"
  fi
  running="$(emulator_serials)"
  if [ -n "$running" ]; then
    check_avd "$running" "$avd"
    log "emu: $avd is already running - reusing it"
  else
    [ -x "$EMULATOR" ] || die 1 "emulator binary not found at $EMULATOR"
    "$EMULATOR" -list-avds 2>/dev/null | grep -qx -- "$avd" \
      || die 1 "no AVD named '$avd' (available: $("$EMULATOR" -list-avds 2>/dev/null | tr '\n' ' '))"
    local logfile="${TMPDIR:-/tmp}/emu-$avd.log"
    log "emu: starting $avd${cold:+ (cold boot)}${headless:+ (headless)}; log: $logfile"
    # No sound: a tap makes a click, and when the Mac's sound device does not answer, the emulator waits for it with its main lock held
    # and its own watchdog kills it after 15 s ("detected a hanging thread 'QEMU2 main loop'"; four times on 2026-12-22).
    set -- "$EMULATOR" -avd "$avd" -feature KeycodeForwarding -no-audio
    [ -z "$cold" ] || set -- "$@" -no-snapshot-load
    [ -z "$headless" ] || set -- "$@" -no-window
    spawn_detached "$logfile" "$@"
    BOOT_WATCH_LOG="$logfile"
    BOOT_WATCH_SINCE="$(now)"
  fi
  wait_boot "${BOOT_TIMEOUT:-240}" emulator
  check_avd "$SERIAL" "$avd"
  BOOT_WATCH_LOG=""
  log "emu: booted ($SERIAL)"
  printf '%s\n' "$SERIAL"
}

cmd_quit() {
  need_adb
  local serial deadline
  serial="$(emulator_serials)"
  if [ -z "$serial" ]; then log "emu: no emulator connected"; return 0; fi
  check_avd "$serial" "${1:-$AVD}"
  "$ADB" -s "$serial" emu kill </dev/null >/dev/null 2>&1 || die 1 "could not stop $serial"
  deadline=$(( $(now) + ${QUIT_TIMEOUT:-60} ))
  while [ -n "$(emulator_serials)" ] || emulator_process_alive; do
    [ "$(now)" -lt "$deadline" ] || die 4 "emulator did not exit within ${QUIT_TIMEOUT:-60}s"
    sleep 1
  done
  SERIAL="${ANDROID_SERIAL:-}"
  log "emu: emulator shut down"
}

cmd_wait() {
  local t="${1:-${BOOT_TIMEOUT:-240}}"
  is_int "$t" || die 2 "wait: timeout must be whole seconds"
  wait_boot "$t"
  printf '%s\n' "$SERIAL"
}

focus_window() { adbx shell dumpsys window | tr -d '\r' | sed -n 's/.*mCurrentFocus=Window{[^ ]* [^ ]* \([^}]*\)}.*/\1/p' | head -1; }
app_pid() { adbx shell pidof "$APP_ID" | tr -d '\r' | awk '{print $1}'; }

cmd_status() {
  pick_serial
  local booted=false installed=false fg=false ver vn vc focus rev=false dbg=false
  [ "$(prop sys.boot_completed)" = 1 ] && booted=true
  ver="$(adbx shell dumpsys package "$APP_ID" | tr -d '\r')"
  if contains "$ver" 'versionName='; then
    installed=true
    vn="$(printf '%s\n' "$ver" | sed -n 's/^ *versionName=//p' | head -1)"
    vc="$(printf '%s\n' "$ver" | sed -n 's/^ *versionCode=\([0-9]*\).*/\1/p' | head -1)"
    contains "$ver" 'flags=\[.*DEBUGGABLE' && dbg=true
  fi
  focus="$(focus_window)"
  case "$focus" in "$APP_ID"/*) fg=true ;; esac
  adbx reverse --list 2>/dev/null | grep -q "tcp:$API_PORT tcp:$API_PORT" && rev=true
  printf 'serial=%s\nbooted=%s\napp=%s\ninstalled=%s\n' "$SERIAL" "$booted" "$APP_ID" "$installed"
  if [ "$installed" = true ]; then
    printf 'versionName=%s\nversionCode=%s\ndebuggable=%s\n' "$vn" "$vc" "$dbg"
  fi
  printf 'foreground=%s\nfocus=%s\nreverse%s=%s\n' "$fg" "$focus" "$API_PORT" "$rev"
  if [ "$installed" != true ]; then
    log "emu: next: $APP_ID is not installed - run 'make dev' (or 'scripts/emu.sh up --build')"
  fi
  [ "$booted" = true ] || exit 1
}

# ------------------------------------------------------------------- app ----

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

cmd_build() {
  local jdk="${JAVA_HOME:-}"
  if [ -z "$jdk" ] || [ ! -x "$jdk/bin/java" ]; then
    jdk="$(find_jdk17)"
  fi
  [ -n "$jdk" ] || die 1 "build: JDK 17 not found (looked in ~/.jdks/jdk-17*)"
  log "emu: building debug APK (:app:assembleDebug)"
  ( cd "$PROJECT_DIR" && JAVA_HOME="$jdk" ANDROID_HOME="$ANDROID_HOME" ANDROID_SDK_ROOT="$ANDROID_HOME" ./gradlew :app:assembleDebug ) \
    || die 1 "build: Gradle :app:assembleDebug failed"
}

cmd_install() {
  local apk="${1:-$DEBUG_APK}"
  [ -f "$apk" ] || die 1 "install: no APK at $apk (run 'scripts/emu.sh build' or 'make build-debug')"
  pick_serial
  local out
  out="$(adbx install -r -t "$apk" 2>&1)"
  printf '%s\n' "$out" >&2
  printf '%s\n' "$out" | grep -q '^Success' || die 1 "install failed"
}

cmd_reverse() {
  pick_serial
  adbx reverse "tcp:$API_PORT" "tcp:$API_PORT" >/dev/null || die 1 "adb reverse tcp:$API_PORT failed"
  log "emu: reverse tcp:$API_PORT -> host:$API_PORT"
}

cmd_stop() {
  pick_serial
  adbx shell am force-stop "$APP_ID" || die 1 "force-stop failed"
  log "emu: stopped $APP_ID"
}

cmd_launch() {
  pick_serial
  local pkg comp out i
  pkg="$(adbx shell dumpsys package "$APP_ID" | tr -d '\r')"
  contains "$pkg" 'versionName=' \
    || die 1 "launch: $APP_ID is not installed on $SERIAL (run 'scripts/emu.sh up --build')"
  adbx shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1
  adbx shell wm dismiss-keyguard >/dev/null 2>&1
  comp="$(adbx shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "$APP_ID" 2>/dev/null | tr -d '\r' | tail -1)"
  case "$comp" in
    "$APP_ID"/*)
      out="$(adbx shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$comp" 2>&1)" ;;
    *)
      out="$(adbx shell monkey -p "$APP_ID" -c android.intent.category.LAUNCHER 1 2>&1)" ;;
  esac
  if printf '%s\n' "$out" | grep -qi 'No activities found\|monkey aborted\|^Error\|Exception'; then
    die 1 "launch: $APP_ID failed to start: $(printf '%s' "$out" | grep -i 'No activities\|Error\|Exception' | head -1)"
  fi
  for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25 26 27 28 29 30; do
    case "$(focus_window)" in "$APP_ID"/*) log "emu: $APP_ID has focus"; return 0 ;; esac
    sleep 1
  done
  die 4 "launch: $APP_ID did not gain window focus within 30s (focus: $(focus_window)); check 'scripts/emu.sh crash'"
}

cmd_open() {
  [ $# -eq 1 ] || die 2 "open: need one URL"
  local url="$1"
  if [ "$url" = - ]; then
    IFS= read -r url || [ -n "$url" ] || die 2 "open: no URL on stdin"
  fi
  [ -n "$url" ] || die 2 "open: empty URL"
  pick_serial
  # Share codes live in the path, map positions in the fragment. Send the URL as
  # data on stdin and suppress adb diagnostics that could echo it on failure.
  "$ADB" -s "$SERIAL" shell \
    'IFS= read -r url && am start -W -a android.intent.action.VIEW -d "$url" -p '"$(shq "$APP_ID")" \
    <<<"$url" >/dev/null 2>&1 || die 1 "could not open deep link"
  log "emu: opened deep link"
}

hosts_current() { adbx shell "cat $CHROME_FLAGS_FILE 2>/dev/null" | tr -d '\r'; }
hosts_write() { adbx shell "printf '%s\n' $(shq "$1") > $CHROME_FLAGS_FILE && chmod 644 $CHROME_FLAGS_FILE" >/dev/null 2>&1; }

hosts_apply() {
  local line='_ --host-resolver-rules="MAP turlink.test 10.0.2.2"'
  if [ "$(hosts_current)" = "$line" ]; then return 0; fi
  if ! hosts_write "$line" || [ "$(hosts_current)" != "$line" ]; then
    return 1
  fi
  adbx shell am force-stop "$CHROME_PKG" >/dev/null 2>&1
  log "emu: hosts: Chrome on $SERIAL maps turlink.test -> 10.0.2.2"
  return 0
}

cmd_hosts() {
  pick_serial
  is_emulator "$SERIAL" || die 2 "hosts: emulator only (USB phone uses adb reverse localhost:$API_PORT)"
  hosts_apply || die 1 "hosts: could not write $CHROME_FLAGS_FILE"
}

cmd_up() {
  local cold="" headless="" do_build="" a pkg what="emulator"
  for a in "$@"; do
    case "$a" in
      --cold) cold=1 ;;
      --headless) headless=1 ;;
      --build) do_build=1 ;;
      *) die 2 "up: unknown option $a" ;;
    esac
  done

  if [ -n "$SERIAL" ] && ! is_emulator "$SERIAL"; then
    [ -z "$cold$headless" ] || die 2 "up: --cold and --headless apply only to the emulator, not a USB phone"
    what="phone ($SERIAL)"
    pick_serial
  else
    set --
    [ -z "$cold" ] || set -- "$@" --cold
    [ -z "$headless" ] || set -- "$@" --headless
    cmd_start "$@" >/dev/null
  fi

  cmd_reverse
  if is_emulator "$SERIAL"; then
    hosts_apply || true
  fi

  pkg="$(adbx shell dumpsys package "$APP_ID" | tr -d '\r')"
  if [ -n "$do_build" ] || ! contains "$pkg" 'versionName='; then
    if [ -n "$do_build" ] || [ ! -f "$DEBUG_APK" ]; then
      cmd_build
    fi
    log "emu: installing $DEBUG_APK on $what"
    cmd_install "$DEBUG_APK"
  fi

  cmd_launch
  if is_emulator "$SERIAL"; then
    keyboard_hint
  fi
  log "emu: up - $what and $APP_ID are running"
}

cmd_down() {
  pick_serial
  cmd_stop
}

# ------------------------------------------------------------------ look ----

cmd_shot() {
  pick_serial
  local file="${1:-}"
  if [ -z "$file" ]; then
    mkdir -p "$OUT_DIR" || die 1 "cannot create $OUT_DIR"
    file="$(cd "$OUT_DIR" && pwd)/shot-$(date +%Y%m%d-%H%M%S).png"
  else
    mkdir -p "$(dirname "$file")" || die 1 "cannot create directory for $file"
    file="$(cd "$(dirname "$file")" && pwd)/$(basename "$file")"
  fi
  "$ADB" -s "$SERIAL" exec-out screencap -p </dev/null >"$file" 2>/dev/null
  if [ "$(head -c 4 "$file" | od -An -tx1 | tr -d ' \n')" != 89504e47 ]; then
    rm -f "$file"
    die 1 "screencap did not return a valid PNG"
  fi
  printf '%s\n' "$file"
}

dump_ui() {
  local dest="$1" i out
  for i in 1 2 3 4 5; do
    adbx shell rm -f "$UI_REMOTE" >/dev/null 2>&1
    out="$(adbx shell uiautomator dump "$UI_REMOTE" 2>&1)"
    case "$out" in
      *ERROR*) ;;
      *)
        if adbx exec-out cat "$UI_REMOTE" >"$dest" 2>/dev/null && grep -q '</hierarchy>' "$dest"; then
          return 0
        fi ;;
    esac
    sleep 1
  done
  return 1
}

need_python() { [ -x "$PY" ] || die 1 "$PY not found"; }

with_ui() {
  need_python; pick_serial
  local tmp rc
  tmp="$(mktemp "${TMPDIR:-/tmp}/turlink-ui.XXXXXX")" || die 1 "mktemp failed"
  if ! dump_ui "$tmp"; then
    rm -f "$tmp"
    die 1 "uiautomator dump failed 5 times (screen animating? try 'emu.sh anim off' or 'emu.sh shot')"
  fi
  "$PY" -I -c "$UI_PY" "$1" "$tmp" "${@:2}"
  rc=$?
  rm -f "$tmp"
  return $rc
}

cmd_ui() {
  case "${1:-}" in
    --xml)
      need_python; pick_serial
      local tmp; tmp="$(mktemp "${TMPDIR:-/tmp}/turlink-ui.XXXXXX")" || die 1 "mktemp failed"
      if dump_ui "$tmp"; then cat "$tmp"; echo; rm -f "$tmp"
      else rm -f "$tmp"; die 1 "uiautomator dump failed 5 times"; fi ;;
    '') with_ui list ;;
    *) die 2 "ui: unknown option $1" ;;
  esac
}

# ------------------------------------------------------------------- act ----

resolve_node() {
  local mode=text out
  if [ "${1:-}" = "--id" ]; then mode=id; shift; fi
  [ $# -ge 1 ] || die 2 "need text (or --id <testTag>)"
  out="$(with_ui find "$mode" "$*")" || return $?
  printf '%s\n' "$out"
}

cmd_tap() {
  local x y desc out rc
  if [ $# -eq 2 ] && is_int "$1" && is_int "$2"; then
    pick_serial
    x="$1"; y="$2"; desc=""
  else
    pick_serial
    out="$(resolve_node "$@")"; rc=$?
    [ "$rc" -eq 0 ] || exit "$rc"
    x="$(printf '%s' "${out%%$'\t'*}" | cut -d' ' -f1)"
    y="$(printf '%s' "${out%%$'\t'*}" | cut -d' ' -f2)"
    desc="${out#*$'\t'}"
  fi
  adbx shell input tap "$x" "$y" || die 1 "input tap failed"
  [ -z "$desc" ] || log "emu: tapped $desc"
  printf '%s %s\n' "$x" "$y"
}

cmd_type() {
  [ $# -ge 1 ] || die 2 "type: need text"
  local text="$*"
  case "$text" in
    *[!A-Za-z0-9\ @._+:,=/-]*) die 2 "type: only ASCII A-Za-z0-9 space @ . _ + : , = / - can be injected via adb input text" ;;
  esac
  pick_serial
  adbx shell input text "$(printf '%s' "$text" | sed 's/ /%s/g')" || die 1 "input text failed"
}

cmd_key() {
  [ $# -eq 1 ] || die 2 "key: need one key name or code"
  local code
  case "$1" in
    back) code=4 ;; home) code=3 ;; enter|return) code=66 ;; tab) code=61 ;;
    menu) code=82 ;; recents|app-switch) code=187 ;; delete|backspace) code=67 ;;
    space) code=62 ;; escape|esc) code=111 ;; search) code=84 ;;
    up) code=19 ;; down) code=20 ;; left) code=21 ;; right) code=22 ;;
    KEYCODE_[A-Z0-9_]*) code="$1" ;;
    *) if is_int "$1"; then code="$1"; else die 2 "key: unknown key '$1'"; fi ;;
  esac
  pick_serial
  adbx shell input keyevent "$code" || die 1 "input keyevent failed"
}

cmd_swipe() {
  [ $# -eq 1 ] || die 2 "swipe: need up|down|left|right"
  pick_serial
  local size w h
  size="$(adbx shell wm size | tr -d '\r' | sed -n 's/.*: *\([0-9]*x[0-9]*\).*/\1/p' | tail -1)"
  w="${size%x*}"; h="${size#*x}"
  is_int "$w" && is_int "$h" || die 1 "swipe: could not read screen size"
  local cx=$((w / 2)) cy=$((h / 2))
  case "$1" in
    up)    adbx shell input swipe "$cx" $((h * 7 / 10)) "$cx" $((h * 3 / 10)) 300 ;;
    down)  adbx shell input swipe "$cx" $((h * 3 / 10)) "$cx" $((h * 7 / 10)) 300 ;;
    left)  adbx shell input swipe $((w * 8 / 10)) "$cy" $((w * 2 / 10)) "$cy" 300 ;;
    right) adbx shell input swipe $((w * 2 / 10)) "$cy" $((w * 8 / 10)) "$cy" 300 ;;
    *) die 2 "swipe: direction must be up|down|left|right" ;;
  esac
}

cmd_wait_for() {
  [ $# -ge 1 ] || die 2 "wait-for: need text"
  local text="$1" timeout="${2:-30}" deadline out rc
  is_int "$timeout" || die 2 "wait-for: timeout must be whole seconds"
  pick_serial
  deadline=$(( $(now) + timeout ))
  while :; do
    out="$(with_ui find text "$text" quiet 2>/dev/null)"; rc=$?
    if [ "$rc" -eq 0 ]; then printf '%s\n' "${out#*$'\t'}"; return 0; fi
    [ "$rc" -eq 3 ] && exit 3
    [ "$(now)" -lt "$deadline" ] || die 4 "wait-for: '$text' did not appear within ${timeout}s"
    sleep 1
  done
}

# -------------------------------------------------------------- diagnose ----

cmd_logs() {
  local since="" lines=200
  while [ $# -gt 0 ]; do
    case "$1" in
      --since) since="${2:-}"; is_int "$since" || die 2 "logs: --since needs whole seconds"; shift 2 ;;
      --lines) lines="${2:-}"; is_int "$lines" || die 2 "logs: --lines needs a number"; shift 2 ;;
      *) die 2 "logs: unknown option $1" ;;
    esac
  done
  pick_serial
  local pid ts dev_now cmd="logcat -d -v threadtime"
  pid="$(app_pid)"
  if [ -n "$since" ]; then
    dev_now="$(adbx shell date +%s | tr -d '\r')"
    ts="$(adbx shell "date -d @$((dev_now - since)) '+%m-%d %H:%M:%S.000'" | tr -d '\r')"
    cmd="$cmd -T $(shq "$ts")"
  fi
  if [ -n "$pid" ]; then log "emu: $APP_ID pid $pid (plus AndroidRuntime)"
  else log "emu: $APP_ID is not running; showing AndroidRuntime lines"; fi
  adbx shell "$cmd" | tr -d '\r' \
    | awk -v pid="$pid" '
        pid != "" && $3 == pid { print; next }
        / AndroidRuntime *: (>>>>>> START|Using default boot image|Leaving lock profiling|Calling main entry|Shutting down VM|VM exiting)/ { next }
        / AndroidRuntime *: / { print }' \
    | tail -n "$lines"
}

cmd_crash() {
  pick_serial
  local out
  out="$(adbx shell logcat -d -b crash -v threadtime | tr -d '\r' | awk -v app="$APP_ID" '
    { pid = $3; tag = $6; sub(/:$/, "", tag) }
    tag == "AndroidRuntime" || tag == "DEBUG" {
      if ((tag == "AndroidRuntime" && index($0, "FATAL EXCEPTION")) || (tag == "DEBUG" && index($0, "*** *** ***"))) {
        buf[pid] = $0; delete hit[pid]
      } else buf[pid] = buf[pid] "\n" $0
      m = "Process: " app ","
      c = "Cmdline: " app
      i = index($0, c)
      if (index($0, m) || (i && length($0) == i + length(c) - 1)) hit[pid] = NR
    }
    END {
      for (p in hit) if (hit[p] > best) { best = hit[p]; bp = p }
      if (bp != "") print buf[bp]
    }' | head -n "${CRASH_LINES:-80}")"
  if [ -z "$out" ]; then log "emu: no crash for $APP_ID in the crash buffer"; return 1; fi
  printf '%s\n' "$out"
}

# -------------------------------------------------------------- keyboard ----
ADV_FEATURES_FILE="${ANDROID_EMULATOR_HOME:-$HOME/.android}/advancedFeatures.ini"
KEYBOARD_DEVICE="${KEYBOARD_DEVICE:-qwerty2}"

host_keyboard_layout() {
  defaults read com.apple.HIToolbox AppleSelectedInputSources 2>/dev/null \
    | sed -n 's/.*"KeyboardLayout Name" = "\{0,1\}\([^";]*\)"\{0,1\};.*/\1/p' | head -1
}

guest_keyboard_layout() {
  local out
  out="$(adbx shell su 0 cat /data/system/input-manager-state.xml 2>/dev/null | LC_ALL=C tr -c 'a-z_\n' '\n' | grep '^keyboard_layout_' | tail -1)"
  if [ -n "$out" ]; then printf '%s\n' "$out"
  elif adbx shell su 0 true >/dev/null 2>&1; then printf 'default\n'
  else printf 'unknown\n'; fi
}

forwarding_everywhere() { grep -Eqi '^[[:space:]]*KeycodeForwarding[[:space:]]*=[[:space:]]*on' "$ADV_FEATURES_FILE" 2>/dev/null; }
forwarding_now() {
  pgrep -f 'qemu-system-[a-z0-9_-]* .*KeycodeForwarding' >/dev/null 2>&1 && return 0
  forwarding_everywhere
}

wanted_keyboard_layout() {
  local host
  host="$(host_keyboard_layout)"
  case "$host" in ''|U.S.|US|ABC|"U.S. International"*|Australian|Canadian) return 0 ;; esac
  printf '%s\n' "$host"
}

KEYBOARD_NOTE=""
keyboard_check() {
  local want have fwd=off
  want="$(wanted_keyboard_layout)"
  if [ -z "$want" ]; then KEYBOARD_NOTE="Mac keyboard is US/default: nothing to configure"; return 0; fi
  have="$(guest_keyboard_layout)"
  if [ "$have" = unknown ]; then KEYBOARD_NOTE="cannot read emulator keyboard layout (no su on image)"; return 2; fi
  forwarding_now && fwd=on
  case "$have" in
    *"$(printf '%s' "$want" | tr 'A-Z' 'a-z' | tr -c 'a-z\n' '_')"*)
      if [ "$fwd" = on ]; then KEYBOARD_NOTE="Mac keyboard ($want) ready: key forwarding on, Android layout $have"; return 0; fi ;;
  esac
  KEYBOARD_NOTE="Mac keyboard is $want but AVD has layout=$have, forwarding=$fwd: run 'make keyboard' once"
  return 1
}

keyboard_hint() {
  keyboard_check
  [ $? -eq 1 ] && log "emu: note: $KEYBOARD_NOTE"
  return 0
}

keyboard_status() {
  pick_serial
  local fwd=false
  forwarding_now && fwd=true
  printf 'forwarding=%s\nforwarding_for_every_start=%s\nlayout=%s\nhost_layout=%s\n' \
    "$fwd" "$(forwarding_everywhere && echo true || echo false)" "$(guest_keyboard_layout)" "$(host_keyboard_layout)"
}

keyboard_set() {
  local name="${1:-}" i found=""
  [ -n "$name" ] || name="$(host_keyboard_layout)"
  [ -n "$name" ] || die 2 "keyboard set: could not detect Mac keyboard layout - pass one: emu.sh keyboard set Norwegian"
  pick_serial

  if forwarding_everywhere; then
    log "emu: key forwarding is on in $ADV_FEATURES_FILE"
  elif grep -qi '^[[:space:]]*KeycodeForwarding' "$ADV_FEATURES_FILE" 2>/dev/null; then
    die 1 "keyboard set: $ADV_FEATURES_FILE disables KeycodeForwarding; set 'KeycodeForwarding = on'"
  else
    mkdir -p "$(dirname "$ADV_FEATURES_FILE")" || die 1 "cannot create $(dirname "$ADV_FEATURES_FILE")"
    printf '%s\n' '# Forward key positions so Mac keyboard types Norwegian letters (ae, oe, aa)' \
      'KeycodeForwarding = on' >>"$ADV_FEATURES_FILE" || die 1 "cannot write $ADV_FEATURES_FILE"
    log "emu: enabled KeycodeForwarding in $ADV_FEATURES_FILE"
  fi

  adbx shell am force-stop com.android.settings >/dev/null 2>&1
  adbx shell am start -a android.settings.HARD_KEYBOARD_SETTINGS >/dev/null 2>&1 || die 1 "keyboard set: cannot open keyboard settings"
  ( cmd_wait_for "$KEYBOARD_DEVICE" 15 ) >/dev/null 2>&1 || die 1 "keyboard set: '$KEYBOARD_DEVICE' not found in Physical keyboard settings"
  ( cmd_tap "$KEYBOARD_DEVICE" ) >/dev/null 2>&1 || die 1 "keyboard set: cannot open '$KEYBOARD_DEVICE'"
  sleep 1
  ( cmd_tap "Automatic:" ) >/dev/null 2>&1 || ( cmd_tap "User selected:" ) >/dev/null 2>&1 \
    || die 1 "keyboard set: unexpected layout picker screen (inspect with 'emu.sh shot')"
  sleep 1
  for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15; do
    if ( with_ui find text "$name" quiet ) >/dev/null 2>&1; then found=1; break; fi
    cmd_swipe up; sleep 1
  done
  [ -n "$found" ] || die 5 "keyboard set: layout '$name' not found in Android list"
  ( cmd_tap "$name" ) >/dev/null 2>&1 || die 1 "keyboard set: cannot select '$name'"
  sleep 1
  if ! keyboard_check; then
    adbx shell input keyevent 4; sleep 1
    keyboard_check || die 1 "keyboard set: '$name' did not stick as selected ($KEYBOARD_NOTE)"
  fi
  adbx shell am force-stop com.android.settings >/dev/null 2>&1
  log "emu: Android physical keyboard layout set to $name"
}

cmd_keyboard() {
  local sub="${1:-status}" rc
  [ $# -eq 0 ] || shift
  case "$sub" in
    status) keyboard_status ;;
    check) pick_serial; keyboard_check; rc=$?; printf '%s\n' "$KEYBOARD_NOTE"; return $rc ;;
    set) keyboard_set "$@" ;;
    *) die 2 "keyboard: need status, check, or set [Name]" ;;
  esac
}

# --------------------------------------------------------- environment ----

cmd_perm() {
  [ $# -eq 2 ] || die 2 "perm: need grant|revoke <permission>"
  local verb="$1" perm="$2" out
  case "$verb" in grant|revoke) ;; *) die 2 "perm: first argument must be grant or revoke" ;; esac
  case "$perm" in *[!A-Za-z0-9._]*|'') die 2 "perm: invalid permission name" ;; esac
  case "$perm" in *.*) ;; *) perm="android.permission.$perm" ;; esac
  pick_serial
  out="$(adbx shell pm "$verb" "$APP_ID" "$perm" 2>&1)"
  if [ $? -ne 0 ] || printf '%s\n' "$out" | grep -q 'Exception\|Error\|Unknown'; then
    printf '%s\n' "$out" | head -3 >&2
    die 1 "perm: pm $verb $perm failed"
  fi
  log "emu: ${verb}ed $perm"
}

cmd_location() {
  [ $# -eq 2 ] || [ $# -eq 3 ] || die 2 "location: need <lat> <lon> [altitude]"
  is_coord "$1" && is_coord "$2" || die 2 "location: lat and lon must be decimal numbers"
  [ $# -lt 3 ] || is_coord "$3" || die 2 "location: altitude must be decimal metres"
  awk -v a="$1" -v o="$2" 'BEGIN { exit !(a >= -90 && a <= 90 && o >= -180 && o <= 180) }' \
    || die 2 "location: lat must be in -90..90 and lon in -180..180"
  pick_serial
  is_emulator "$SERIAL" || die 1 "location: $SERIAL is not an emulator"
  if [ $# -ge 3 ]; then
    adbx emu geo fix "$2" "$1" "$3" | tr -d '\r' | grep -q '^OK' || die 1 "geo fix failed"
    log "emu: GPS fix with altitude"
  else
    adbx emu geo fix "$2" "$1" | tr -d '\r' | grep -q '^OK' || die 1 "geo fix failed"
    log "emu: GPS fix"
  fi
}

cmd_route() {
  local file="" every=2 speed="" count="" total i lat lon alt sent=0 plan velocity=""
  while [ $# -gt 0 ]; do
    case "$1" in
      --every) [ $# -ge 2 ] || die 2 "route: --every needs seconds"; every="$2"; shift 2 ;;
      --speed) [ $# -ge 2 ] || die 2 "route: --speed needs km/h"; speed="$2"; shift 2 ;;
      --count) [ $# -ge 2 ] || die 2 "route: --count needs a number"; count="$2"; shift 2 ;;
      -*) die 2 "route: unknown option $1" ;;
      *) [ -z "$file" ] || die 2 "route: one file only"; file="$1"; shift ;;
    esac
  done
  [ -n "$file" ] || die 2 "route: need a file"
  [ -r "$file" ] || die 2 "route: cannot read $file"
  is_coord "$every" && awk -v e="$every" 'BEGIN { exit !(e > 0) }' || die 2 "route: --every must be > 0"
  if [ -n "$speed" ]; then
    is_coord "$speed" && awk -v v="$speed" 'BEGIN { exit !(v > 0) }' || die 2 "route: --speed must be > 0"
  fi
  if [ -n "$count" ]; then
    is_int "$count" && [ "$count" -gt 0 ] || die 2 "route: --count must be a positive integer"
  fi
  pick_serial
  is_emulator "$SERIAL" || die 1 "route: $SERIAL is not an emulator"
  [ -z "$speed" ] || velocity="$(awk -v v="$speed" 'BEGIN { printf "%.2f", v / 1.852 }')"

  plan="$(awk -v speed="$speed" -v every="$every" '
    function rad(d) { return d * 3.14159265358979 / 180 }
    function dist(a1, o1, a2, o2,   dla, dlo, h) {
      dla = rad(a2 - a1); dlo = rad(o2 - o1)
      h = sin(dla / 2) ^ 2 + cos(rad(a1)) * cos(rad(a2)) * sin(dlo / 2) ^ 2
      return 6371000 * 2 * atan2(sqrt(h), sqrt(1 - h))
    }
    { sub(/\r$/, "") }
    /^[ \t]*(#|$)/ { next }
    {
      if (NF < 2 || $1 !~ /^-?[0-9]+(\.[0-9]+)?$/ || $2 !~ /^-?[0-9]+(\.[0-9]+)?$/ || (NF >= 3 && $3 !~ /^-?[0-9]+(\.[0-9]+)?$/)) {
        printf "bad line %d: %s\n", NR, $0 > "/dev/stderr"; bad = 1; exit 1
      }
      if ($1 + 0 < -90 || $1 + 0 > 90 || $2 + 0 < -180 || $2 + 0 > 180) {
        printf "bad line %d: out-of-range coordinates: %s\n", NR, $0 > "/dev/stderr"; bad = 1; exit 1
      }
      n++; la[n] = $1; lo[n] = $2; al[n] = (NF >= 3) ? $3 : "-"
    }
    END {
      if (bad) exit 1
      if (n == 0) { print "no fixes in file" > "/dev/stderr"; exit 1 }
      if (speed == "") { for (i = 1; i <= n; i++) print la[i], lo[i], al[i]; exit 0 }
      step = speed * 1000 / 3600 * every
      print la[1], lo[1], al[1]
      carry = 0
      for (i = 2; i <= n; i++) {
        d = dist(la[i-1], lo[i-1], la[i], lo[i])
        if (d == 0) continue
        pos = step - carry
        while (pos <= d) {
          f = pos / d
          a = (al[i-1] == "-" || al[i] == "-") ? "-" : sprintf("%.1f", al[i-1] + (al[i] - al[i-1]) * f)
          printf "%.6f %.6f %s\n", la[i-1] + (la[i] - la[i-1]) * f, lo[i-1] + (lo[i-1]) * 0 + (lo[i] - lo[i-1]) * f, a
          pos += step
        }
        carry = d - (pos - step)
      }
      print la[n], lo[n], al[n]
    }' "$file")" || die 2 "route: invalid route file $file"
  [ -n "$plan" ] || die 2 "route: nothing to play"
  total="$(printf '%s\n' "$plan" | grep -c .)"
  if [ -n "$count" ] && [ "$count" -lt "$total" ]; then total="$count"; fi
  log "emu: playing $total fixes from $(basename "$file"), every ${every}s${speed:+ at ${speed} km/h}"
  i=0
  while read -r lat lon alt; do
    i=$((i + 1))
    [ "$i" -le "$total" ] || break
    if [ "$alt" = "-" ]; then
      adbx emu geo fix "$lon" "$lat" | tr -d '\r' | grep -q '^OK' || die 1 "geo fix failed at fix $i"
    elif [ -n "$speed" ]; then
      adbx emu geo fix "$lon" "$lat" "$alt" 8 "$velocity" | tr -d '\r' | grep -q '^OK' || die 1 "geo fix failed at fix $i"
    else
      adbx emu geo fix "$lon" "$lat" "$alt" | tr -d '\r' | grep -q '^OK' || die 1 "geo fix failed at fix $i"
    fi
    sent=$i
    log "emu: fix $i/$total"
    if [ "$i" -lt "$total" ]; then sleep "$every"; fi
  done <<ROUTE_PLAN
$plan
ROUTE_PLAN
  printf '%s\n' "$sent"
}

cmd_battery() {
  pick_serial
  case "${1:-}" in
    '') adbx shell dumpsys battery | tr -d '\r' | grep -E '^ *(AC powered|USB powered|status|level|present):' ;;
    reset) adbx shell dumpsys battery reset && log "emu: battery reset" ;;
    *)
      is_int "$1" && [ "$1" -le 100 ] || die 2 "battery: level must be 0-100, 'reset', or empty"
      adbx shell dumpsys battery set level "$1" || die 1 "dumpsys battery failed"
      if [ "${2:-}" = "--unplug" ]; then adbx shell dumpsys battery unplug; fi
      log "emu: battery forced to $1% (undo with 'emu.sh battery reset')" ;;
  esac
}

cmd_anim() {
  [ $# -eq 1 ] || die 2 "anim: need on|off"
  local scale
  case "$1" in
    off) scale=0.0 ;;
    on)  scale=1.0 ;;
    *)   die 2 "anim: need on|off" ;;
  esac
  pick_serial
  adbx shell settings put global window_animation_scale "$scale" &&
    adbx shell settings put global transition_animation_scale "$scale" &&
    adbx shell settings put global animator_duration_scale "$scale" \
    || die 1 "anim: failed to update global animation scales"
  log "emu: animations $1 (scale=$scale)"
}

IFS= read -r -d '' UI_PY <<'PY' || true
import re, sys
import xml.etree.ElementTree as ET

mode, path = sys.argv[1], sys.argv[2]
raw = open(path, 'rb').read()
raw = re.sub(rb'[\x00-\x08\x0b\x0c\x0e-\x1f]', b'', raw)
raw = re.sub(rb'&#(?:[0-8]|1[1-2]|1[4-9]|2[0-9]|3[01]);', b'', raw)
try:
    root = ET.fromstring(raw)
except ET.ParseError as e:
    sys.exit("ui: cannot parse uiautomator dump: %s" % e)

nodes = []
for n in root.iter('node'):
    a = n.attrib
    m = re.match(r'\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]', a.get('bounds', ''))
    if not m:
        continue
    x1, y1, x2, y2 = map(int, m.groups())
    if x2 <= x1 or y2 <= y1:
        continue
    rid = a.get('resource-id', '')
    nodes.append({
        'text': a.get('text', '').strip(),
        'desc': a.get('content-desc', '').strip(),
        'rid': rid.split(':id/', 1)[1] if ':id/' in rid else rid,
        'cls': a.get('class', '').rsplit('.', 1)[-1],
        'click': a.get('clickable') == 'true',
        'enabled': a.get('enabled') != 'false',
        'checked': a.get('checked') == 'true',
        'x': (x1 + x2) // 2, 'y': (y1 + y2) // 2,
    })

def q(s):
    return '"' + s.replace('\\', '\\\\').replace('"', '\\"').replace('\n', ' ') + '"'

def line(n):
    parts = ['%d,%d' % (n['x'], n['y']), n['cls'] or '?']
    if n['text']: parts.append('text=' + q(n['text']))
    if n['desc']: parts.append('desc=' + q(n['desc']))
    if n['rid']: parts.append('id=' + n['rid'])
    if n['click']: parts.append('clickable')
    if not n['enabled']: parts.append('disabled')
    if n['checked']: parts.append('checked')
    return '  '.join(parts)

if mode == 'list':
    for n in nodes:
        if n['text'] or n['desc'] or n['rid'] or n['click']:
            print(line(n))
    sys.exit(0)

if mode == 'find':
    kind, query = sys.argv[3], sys.argv[4]
    quiet = len(sys.argv) > 5
    keys = (lambda n: [n['rid']]) if kind == 'id' else (lambda n: [n['text'], n['desc']])
    pool = [n for n in nodes if any(keys(n))]
    ql = query.strip().lower()
    hits = [n for n in pool if any(k.lower() == ql for k in keys(n) if k)]
    if not hits:
        hits = [n for n in pool if any(ql in k.lower() for k in keys(n) if k)]
    if hits:
        if len(hits) > 1 and not quiet:
            sys.stderr.write("emu: %d nodes match %s, using the first (%s)\n" % (len(hits), q(query), line(hits[0])))
        print('%d %d\t%s' % (hits[0]['x'], hits[0]['y'], line(hits[0])))
        sys.exit(0)
    if not quiet:
        seen = []
        for n in pool:
            for k in keys(n):
                if k and k not in seen:
                    seen.append(k)
        sys.stderr.write("emu: nothing on screen matches %s %s\n" % ('id' if kind == 'id' else 'text', q(query)))
        short = [q(s if len(s) <= 50 else s[:47] + '...') for s in seen[:30]]
        sys.stderr.write("emu: candidates: %s\n" % (', '.join(short) if short else '(none)'))
    sys.exit(5)

sys.exit("ui: unknown mode " + mode)
PY

# -------------------------------------------------------------- dispatch ----

while [ $# -gt 0 ]; do
  case "$1" in
    -s|--serial) [ $# -ge 2 ] || die 2 "$1 needs a serial"; SERIAL="$2"; shift 2 ;;
    -h|--help|help) usage; exit 0 ;;
    *) break ;;
  esac
done
[ $# -ge 1 ] || { usage; exit 2; }
cmd="$1"; shift

if [ "$cmd" = phone ]; then
  [ -n "$SERIAL" ] || SERIAL="$(phone_serial)" || exit $?
  if [ $# -ge 1 ]; then cmd="$1"; shift; else cmd=up; fi
fi

if [ -z "$SERIAL" ] && [ "$(devices_in_state device | grep -c . || true)" -gt 1 ] \
  && [ "$(emulator_serials | grep -c . || true)" -eq 1 ]; then
  SERIAL="$(emulator_serials)"
fi

case "$cmd" in
  up) cmd_up "$@" ;;
  down) cmd_down "$@" ;;
  start) cmd_start "$@" ;;
  quit) cmd_quit "$@" ;;
  wait) cmd_wait "$@" ;;
  status) cmd_status "$@" ;;
  build) cmd_build "$@" ;;
  install) cmd_install "$@" ;;
  launch) cmd_launch "$@" ;;
  stop) cmd_stop "$@" ;;
  reverse) cmd_reverse "$@" ;;
  open) cmd_open "$@" ;;
  hosts) cmd_hosts "$@" ;;
  shot) cmd_shot "$@" ;;
  ui) cmd_ui "$@" ;;
  tap) cmd_tap "$@" ;;
  type) cmd_type "$@" ;;
  key) cmd_key "$@" ;;
  swipe) cmd_swipe "$@" ;;
  wait-for) cmd_wait_for "$@" ;;
  logs) cmd_logs "$@" ;;
  crash) cmd_crash "$@" ;;
  perm) cmd_perm "$@" ;;
  location) cmd_location "$@" ;;
  route) cmd_route "$@" ;;
  battery) cmd_battery "$@" ;;
  anim) cmd_anim "$@" ;;
  keyboard) cmd_keyboard "$@" ;;
  *) usage; die 2 "unknown command '$cmd'" ;;
esac
