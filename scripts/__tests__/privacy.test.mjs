/** Sensitive files stay local, including when a contributor stages an entire directory. */
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const localFiles = [
  '.env', '.env.example', 'scripts/firebase-distribution.env', 'app/.env.local', 'app/debug.env.example',
  'local.properties', 'keystore.properties', 'signing.properties', 'upload.jks', 'release.keystore',
  'private.p8', 'id_ed25519', '.claude/settings.local.json', '.codex/config.local.toml',
  'signing.p12', 'private.pem', 'private.key', 'upload.pfx', 'app/google-services.json', 'service-account.json',
];

test('Git ignores environment files, signing material and service credentials', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'ignore-test-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  execFileSync('git', ['init', '-q'], { cwd: dir });
  copyFileSync(join(root, '.gitignore'), join(dir, '.gitignore'));
  const ignored = execFileSync('git', ['-c', 'core.excludesFile=/dev/null', 'check-ignore', '--stdin'], {
    cwd: dir, input: localFiles.join('\n') + '\n', encoding: 'utf8',
  }).trim().split('\n');
  assert.deepEqual(ignored, localFiles);
});

test('the index contains no ignored files or private keys', (t) => {
  if (!existsSync(join(root, '.git'))) return t.skip('no index in a source archive');
  const files = execFileSync('git', ['ls-files', '-ci', '--exclude-per-directory=.gitignore'], {
    cwd: root, encoding: 'utf8',
  });
  assert.equal(files, '', 'Remove ignored files from the index');
  const scan = spawnSync('git', ['grep', '--cached', '-qI', '-E', '-e', '-----BEGIN ([A-Z0-9]+ )*PRIVATE KEY-----'], {
    cwd: root, stdio: 'ignore',
  });
  assert.equal(scan.status, 1, 'Expected a successful scan with no private keys');
});

test('uploads require external settings and never execute a local configuration file', (t) => {
  const home = mkdtempSync(join(tmpdir(), 'distribution-test-'));
  t.after(() => rmSync(home, { recursive: true, force: true }));
  const run = () => spawnSync('bash', ['scripts/dist-android.sh', '--skip-build', '--notes', 'test'], {
    cwd: root, encoding: 'utf8', env: { PATH: process.env.PATH, HOME: home, ANDROID_HOME: join(home, 'missing') },
  });
  assert.match(run().stderr, /Set FIREBASE_PROJECT and FIREBASE_ANDROID_APP_ID/);
  const dir = join(home, '.turlink-keys');
  mkdirSync(dir);
  writeFileSync(join(dir, 'firebase-distribution.env'),
    'FIREBASE_PROJECT=test\nFIREBASE_ANDROID_APP_ID=fake\ntouch "$HOME/executed"\n');
  assert.match(run().stderr, /no Android SDK/);
  assert.ok(!existsSync(join(home, 'executed')));
});

test('opening a share or map link never prints the address, even if adb fails', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'link-test-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const adb = join(dir, 'adb');
  writeFileSync(adb, `#!/bin/sh
if [ "$1" = devices ]; then echo "emulator-1 device"; exit 0; fi
case "$*" in *private*) exit 42 ;; esac
IFS= read -r url || exit 43
[ "$url" = "$EXPECTED" ] || exit 44
echo "$url" >&2
exit "$ADB_STATUS"
`, { mode: 0o700 });
  for (const status of [0, 1]) {
    for (const url of ['https://example.test/t/private-path', 'https://example.test/map#private-view']) {
      for (const arg of [url, '-']) {
        const run = spawnSync('bash', ['scripts/emu.sh', '-s', 'emulator-1', 'open', arg], {
          cwd: root, encoding: 'utf8', input: url + '\n',
          env: { ...process.env, ADB: adb, ADB_STATUS: String(status), EXPECTED: url },
        });
        assert.equal(run.status, status);
        assert.doesNotMatch(run.stdout + run.stderr, /example\.test|private-/);
      }
    }
  }
});

test('distribution rejects unsafe API addresses before building or printing them', () => {
  for (const api of ['https://user:private@example.test/api', 'https://example.test/api?private', 'https://example.test/#private']) {
    const run = spawnSync('bash', ['scripts/dist-android.sh', '--no-upload', '--api', api], {
      cwd: root, encoding: 'utf8', env: { PATH: process.env.PATH, HOME: root, ANDROID_HOME: '/missing' },
    });
    assert.equal(run.status, 1);
    assert.match(run.stderr, /--api/);
    assert.doesNotMatch(run.stdout + run.stderr, /private/);
  }
});

test('Maestro receives disposable test credentials without command-line passwords', () => {
  for (const flow of ['record', 'follow', 'sharing', 'stats', 'trim']) {
    const script = readFileSync(join(root, 'scripts', 'e2e-' + flow + '.sh'), 'utf8');
    assert.doesNotMatch(script, /-e\s+PASSWORD=/);
    assert.match(script, /MAESTRO_PASSWORD=/);
    assert.match(script, /\| \.\/gradlew --quiet :app:registerLocalFixture$/m);
    assert.doesNotMatch(script, /auth\/register/);
  }
  const start = readFileSync(join(root, '.maestro/record-start.yaml'), 'utf8');
  assert.match(start, /PASSWORD: \$\{MAESTRO_PASSWORD\}/);
});

test('the statistics flow keeps malformed server replies out of diagnostics', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'stats-test-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  mkdirSync(join(dir, 'scripts'));
  copyFileSync(join(root, 'scripts/e2e-stats.sh'), join(dir, 'scripts/e2e-stats.sh'));
  writeFileSync(join(dir, 'gradlew'), '#!/bin/sh\ncat >/dev/null\n', { mode: 0o700 });
  writeFileSync(join(dir, 'curl'), `#!/bin/sh
case "$*" in
  *http_code*) echo 401 ;;
  *) echo 'private-reply' ;;
esac
`, { mode: 0o700 });
  const result = spawnSync('bash', ['scripts/e2e-stats.sh'], {
    cwd: dir, encoding: 'utf8', env: { PATH: dir + ':' + process.env.PATH, ANDROID_HOME: dir },
  });
  assert.equal(result.status, 1);
  assert.doesNotMatch(result.stderr + result.stdout, /private-reply/);
  assert.match(result.stderr, /invalid API response/);
});
