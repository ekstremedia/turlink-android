/** Exercise the contributor commands with a temporary SDK and no real device, API or account. */
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const makefile = fileURLToPath(new URL('../../Makefile', import.meta.url));

function workspace(t) {
  const cwd = fs.mkdtempSync(path.join(tmpdir(), 'turlink-setup-'));
  t.after(() => fs.rmSync(cwd, { recursive: true, force: true }));
  function tool(name, body) {
    const file = path.join(cwd, name);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, '#!/bin/sh\n' + body + '\n', { mode: 0o755 });
  }
  const build = 'echo "api=$ORG_GRADLE_PROJECT_TURLINK_API_BASE_URL"';
  tool('scripts/emu.sh', build);
  tool('gradlew', build);
  tool('bin/java', 'echo \'openjdk version "17.0.1"\'');
  tool('bin/node', 'echo "$NODE_VERSION"');
  tool('bin/firebase', 'touch "$HOME/firebase-ran"');
  tool('bin/curl', 'echo 200');
  tool('bin/maestro', 'echo 2');
  tool('platform-tools/adb', 'echo "List of devices attached"');
  tool('emulator/emulator', 'echo Setup_API36');
  for (const dir of ['platforms/android-37.1', 'build-tools/36.0.0', 'ndk/27.1.12297006']) {
    fs.mkdirSync(path.join(cwd, dir), { recursive: true });
  }
  return {
    cwd,
    run: (target, env = {}) => spawnSync('make', ['-f', makefile, target], {
      cwd, encoding: 'utf8',
      env: {
        HOME: cwd, ANDROID_HOME: cwd, JAVA_HOME: cwd, PATH: process.env.PATH,
        NODE_VERSION: 'v22.0.0', AVD: 'Setup_API36', ...env,
      },
    }),
  };
}

test('a second local site reaches the emulator, APK and USB phone on the chosen port', (t) => {
  const { run } = workspace(t);
  for (const target of ['dev', 'dev-cold', 'up', 'build-debug', 'phone']) {
    const host = target === 'phone' ? 'localhost' : '10.0.2.2';
    const result = run(target, { API_PORT: '18140' });
    assert.equal(result.status, 0, result.stderr);
    assert.ok(result.stdout.includes(`api=http://${host}:18140/api`), target + ' ' + result.stdout);
    const override = run(target, { API_PORT: '18140', ORG_GRADLE_PROJECT_TURLINK_API_BASE_URL: 'https://example.test/api' });
    assert.equal(override.status, 0, override.stderr);
    assert.ok(override.stdout.includes('api=https://example.test/api'), target);
  }
});

test('doctor checks local prerequisites without contacting Firebase', (t) => {
  const { run, cwd } = workspace(t);
  const result = run('doctor');
  assert.equal(result.status, 0, result.stderr + result.stdout);
  assert.equal(fs.existsSync(path.join(cwd, 'firebase-ran')), false);
});

test('doctor refuses a Node version below the documented minimum', (t) => {
  const { run } = workspace(t);
  const result = run('doctor', { NODE_VERSION: 'v20.19.1' });
  assert.notEqual(result.status, 0);
  assert.match(result.stdout, /MISS +[Nn]ode.*22/);
});

test('doctor identifies missing build tools and NDK versions', (t) => {
  const { run, cwd } = workspace(t);
  for (const dir of ['build-tools', 'ndk']) fs.rmSync(path.join(cwd, dir), { recursive: true });
  const result = run('doctor');
  assert.notEqual(result.status, 0);
  assert.match(result.stdout, /MISS +.*36\.0\.0/);
  assert.match(result.stdout, /MISS +.*27\.1\.12297006/);
});

test('offline flows reach the selected local site through a removable port forward', (t) => {
  const { run, cwd } = workspace(t);
  // Stop before Maestro or adb can run and inspect the environment the build receives.
  fs.writeFileSync(path.join(cwd, 'scripts/emu.sh'), [
    '#!/bin/sh', 'echo "$ORG_GRADLE_PROJECT_TURLINK_API_BASE_URL $API $TURLINK_API"', 'exit 17',
  ].join('\n'));
  const result = run('e2e', { API_PORT: '18140' });
  assert.notEqual(result.status, 0);
  assert.equal(result.stdout.trim(), 'http://localhost:18140/api http://localhost:18140 http://localhost:18140');
  for (const script of ['follow', 'routes']) {
    const source = fs.readFileSync(new URL(`../e2e-${script}.sh`, import.meta.url), 'utf8');
    assert.doesNotMatch(source, /reverse .*tcp:8140/);
  }
});

test('the route flow uses the selected emulator instead of guessing its serial', (t) => {
  const { cwd } = workspace(t);
  fs.writeFileSync(path.join(cwd, 'platform-tools/adb'), '#!/bin/sh\necho "$1 $2" > "$HOME/args"\nexit 17\n');
  const result = spawnSync('bash', ['scripts/e2e-routes.sh'], {
    cwd: path.dirname(makefile), encoding: 'utf8',
    env: { HOME: cwd, ANDROID_HOME: cwd, ANDROID_SERIAL: 'emulator-5570', PATH: cwd + '/bin:' + process.env.PATH },
  });
  assert.equal(result.status, 17, result.stderr);
  assert.equal(fs.readFileSync(path.join(cwd, 'args'), 'utf8').trim(), '-s emulator-5570');
});
