import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');

test('the emulator starts without sound, with a window and without', () => {
  const script = fs.readFileSync(path.join(REPO_ROOT, 'scripts', 'emu.sh'), 'utf8');
  const start = script.split('\n').find((line) => line.includes('"$EMULATOR" -avd "$avd"'));
  assert.ok(start, 'the line that starts the emulator is there');
  assert.match(start, /-no-audio/, 'a tap makes a click, and a sound device of the Mac that does not answer hangs the whole emulator');
});

/** Refuse any command except listing, identifying and waiting for the fake devices. */
function emulator(t, devices, booted = '1') {
  const home = fs.mkdtempSync(path.join(tmpdir(), 'emulator-check-'));
  t.after(() => fs.rmSync(home, { recursive: true, force: true }));
  const adb = path.join(home, 'adb');
  fs.writeFileSync(adb, `#!/bin/sh
case "$*" in
  devices) echo "List of devices attached"; echo "$DEVICES" ;;
  "-s emulator-5554 emu avd name") echo Running_AVD; echo OK ;;
  "-s emulator-5554 shell getprop sys.boot_completed") echo "$BOOTED" ;;
  *) touch "$HOME/changed"; exit 1 ;;
esac
`, { mode: 0o755 });
  return (args, avd) => {
    const result = spawnSync('bash', ['scripts/emu.sh', ...args], {
      cwd: REPO_ROOT, encoding: 'utf8', timeout: 30_000,
      // The fake device never changes state. Check once, even on a busy runner.
      env: {
        HOME: home, PATH: process.env.PATH, ADB: adb, AVD: avd, DEVICES: devices,
        BOOTED: booted, BOOT_TIMEOUT: '0', QUIT_TIMEOUT: '0',
      },
    });
    if (result.error?.code === 'ETIMEDOUT') {
      assert.fail(`emu.sh ${args.join(' ')} hung for 30 seconds. ${result.stderr}`);
    }
    assert.ifError(result.error);
    assert.equal(fs.existsSync(path.join(home, 'changed')), false);
    return result;
  };
}

test('a different AVD is never reused or shut down for a test run', (t) => {
  const run = emulator(t, 'emulator-5554 device');
  for (const args of [['start'], ['start', '--cold'], ['quit']]) {
    const result = run(args, 'Setup_API36');
    assert.equal(result.status, 3, result.stderr);
    assert.match(result.stderr, /Running_AVD.*Setup_API36/);
  }
});

test('quitting refuses to choose between multiple emulators', (t) => {
  const run = emulator(t, 'emulator-5554 device\nemulator-5556 device');
  const result = run(['quit'], 'Running_AVD');
  assert.equal(result.status, 3, result.stderr);
  assert.match(result.stderr, /several emulators/);
});

test('the named emulator can be reused while a phone is plugged in', (t) => {
  const run = emulator(t, 'phone device\nemulator-5554 device');
  const result = run(['start'], 'Running_AVD');
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout.trim(), 'emulator-5554');
});

test('an unbooted fake device reports the emulator timeout on its first check', (t) => {
  const run = emulator(t, 'emulator-5554 device', '0');
  const result = run(['start'], 'Running_AVD');
  assert.equal(result.status, 4, result.stderr);
  assert.match(result.stderr, /timed out after 0s waiting for boot/);
});
