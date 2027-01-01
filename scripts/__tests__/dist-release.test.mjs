/** A tester build is recorded as a GitHub release after the upload, and a failed record never fails a build that is out (D77). */
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { spawnSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const script = fs.readFileSync(path.join(REPO_ROOT, 'scripts', 'dist-android.sh'), 'utf8');
const record = script.indexOf('gh release create "v$VERSION_NAME-$VERSION_CODE"');

test('the release is recorded after the build has reached the testers', () => {
  assert.ok(record > 0, 'the script records a release');
  assert.ok(record > script.indexOf('firebase appdistribution:distribute'), 'after the upload');
});

test('a release that cannot be recorded warns, and a build for another server records none', () => {
  assert.match(script.slice(record), /^gh release create [^|]+\|\| echo "warning:/);
  const guard = script.slice(0, record).trimEnd().split('\n').at(-1);
  assert.match(guard, /"\$DO_BUILD" -eq 1/);
  assert.match(guard, /"\$API_URL" = "https:\/\/turlink\.no\/api"/);
});

test('Firebase receives tester instructions but GitHub only records the build', () => {
  const upload = script.indexOf('firebase appdistribution:distribute');
  assert.match(script.slice(upload, record), /--release-notes "\$RELEASE_NOTES"/);
  assert.doesNotMatch(script.slice(record), /\$(?:\{)?(?:RELEASE_NOTES|NOTES)\b/);
});

test('Make cannot forward private tester instructions to build tools', (t) => {
  const dir = fs.mkdtempSync(path.join(tmpdir(), 'tester-env-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  // Stop at the URL check, before any build or upload can start.
  fs.writeFileSync(path.join(dir, 'node'), '#!/bin/sh\nenv > "$HOME/child-env"\nexit 1\n', { mode: 0o700 });
  const notes = 'synthetic-test-instructions';
  const result = spawnSync('bash', ['scripts/dist-android.sh', '--no-upload', '--notes', notes], {
    cwd: REPO_ROOT, encoding: 'utf8',
    env: {
      PATH: dir + ':' + process.env.PATH, HOME: dir, NOTES: notes, RELEASE_NOTES: notes,
      MAKEFLAGS: 'NOTES=' + notes, MFLAGS: 'NOTES=' + notes, MAKEOVERRIDES: 'NOTES=' + notes,
    },
  });
  assert.equal(result.status, 1);
  const child = fs.readFileSync(path.join(dir, 'child-env'), 'utf8');
  assert.ok(!(child + result.stderr + result.stdout).includes(notes), 'tester instructions escaped');
});

test('a tester build stops on main before it commits a version that cannot be pushed, and goes on from a branch', (t) => {
  const dir = fs.mkdtempSync(path.join(tmpdir(), 'tester-branch-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  fs.mkdirSync(path.join(dir, 'scripts'));
  fs.copyFileSync(path.join(REPO_ROOT, 'scripts/dist-android.sh'), path.join(dir, 'scripts/dist-android.sh'));
  // Without Firebase settings a build from a branch stops at the next check.
  const build = (branch, ...args) => {
    spawnSync('git', ['symbolic-ref', 'HEAD', 'refs/heads/' + branch], { cwd: dir });
    return spawnSync('bash', ['scripts/dist-android.sh', '--notes', 'Test', ...args], {
      cwd: dir, encoding: 'utf8', env: { PATH: process.env.PATH, HOME: dir },
    });
  };
  spawnSync('git', ['init', '-q'], { cwd: dir });
  const refused = build('main');
  assert.equal(refused.status, 1);
  assert.match(refused.stderr, /main only takes pull requests/);
  // An upload of the APK from before pushes nothing.
  for (const other of [build('release/test'), build('main', '--skip-build')]) {
    assert.equal(other.status, 1);
    assert.match(other.stderr, /Set FIREBASE_PROJECT/);
  }
});
