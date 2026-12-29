import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { tmpdir } from 'node:os';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const SCRIPT = path.join(REPO_ROOT, 'scripts', 'sync-core-cases.sh');
const COPY = path.join(REPO_ROOT, 'app', 'src', 'test', 'core-cases');

const run = (...args) => spawnSync('bash', [SCRIPT, ...args], { encoding: 'utf8' });

test('the core cases are copied into the unit tests', () => {
  assert.ok(fs.existsSync(path.join(COPY, 'ascent.json')), 'run scripts/sync-core-cases.sh');
  const parsed = JSON.parse(fs.readFileSync(path.join(COPY, 'ascent.json'), 'utf8'));
  assert.ok(parsed.ascent.length >= 17, 'the ascent cases');
  assert.ok(parsed.profile.length >= 11, 'the profile cases');
});

test('the follow cases are copied into the unit tests', () => {
  assert.ok(fs.existsSync(path.join(COPY, 'follow.json')), 'run scripts/sync-core-cases.sh');
  const parsed = JSON.parse(fs.readFileSync(path.join(COPY, 'follow.json'), 'utf8'));
  assert.ok(parsed.follow.length >= 11, 'the follow cases of R27');
  for (const kase of parsed.follow) {
    assert.ok(kase.segments.length > 0 && kase.fixes.length > 0, kase.name);
  }
});

test('the cases of a route to look at are copied into the unit tests', () => {
  assert.ok(fs.existsSync(path.join(COPY, 'guide.json')), 'run scripts/sync-core-cases.sh');
  const parsed = JSON.parse(fs.readFileSync(path.join(COPY, 'guide.json'), 'utf8'));
  assert.ok(parsed.guide.length >= 15, 'the cases of guide.rs, R27');
});

test('the cases of a route that branches are copied into the unit tests', () => {
  assert.ok(fs.existsSync(path.join(COPY, 'ways.json')), 'run scripts/sync-core-cases.sh');
  const parsed = JSON.parse(fs.readFileSync(path.join(COPY, 'ways.json'), 'utf8'));
  assert.ok(parsed.ways.length >= 16, 'the cases of ways.rs, R27');
});

test("the drawings of the weather's symbols are copied into the unit tests", () => {
  assert.ok(fs.existsSync(path.join(COPY, 'weather-symbols.json')), 'run scripts/sync-core-cases.sh');
  const parsed = JSON.parse(fs.readFileSync(path.join(COPY, 'weather-symbols.json'), 'utf8'));
  assert.equal(Object.keys(parsed.symbols).length, 83, "every one of MET's codes (R46)");
  assert.ok(parsed.parts.length > 0);
});

test("the rain's cases are copied into the unit tests", () => {
  assert.ok(fs.existsSync(path.join(COPY, 'weather-rain-cases.json')), 'run scripts/sync-core-cases.sh');
  const parsed = JSON.parse(fs.readFileSync(path.join(COPY, 'weather-rain-cases.json'), 'utf8'));
  for (const group of ['outlook', 'bars', 'startWait', 'parseRain', 'sentences']) {
    assert.ok(parsed[group].length > 0, group);
  }
});

test("the danger warnings' cases are copied into the unit tests", () => {
  assert.ok(fs.existsSync(path.join(COPY, 'warnings-cases.json')), 'run scripts/sync-core-cases.sh');
  const parsed = JSON.parse(fs.readFileSync(path.join(COPY, 'warnings-cases.json'), 'utf8'));
  for (const group of ['parseList', 'warnedAt', 'crosses', 'warnedAlong']) {
    assert.ok(parsed[group].length >= 15, `the ${group} cases of R52`);
  }
});

test('the copy is still the web repo original (skipped without the web repo beside this one)', (t) => {
  const result = run('--check');
  // 2 is "the web repo was not found": a machine with only this repo has nothing to compare with. That is no pass: the warning is
  // printed on stderr (the runner shows it) and the test is reported as skipped, with the way to make it run.
  if (result.status === 2) {
    const why =
      'ANTI-DRIFT CHECK SKIPPED: the web repo was not found (set TURLINK_WEB or put turlink beside this repo), so the core cases ' +
      'in app/src/test/core-cases/ were NOT compared with the original. CI must check the web repo out for this gate to count (decision D18).';
    console.warn(`\n!!! ${why}\n`);
    return t.skip(why);
  }
  assert.equal(result.status, 0, result.stderr);
});

test('a mistyped check never refreshes fixtures or icons', (t) => {
  // Copy only the tools so even a regression cannot write to a developer's checkout.
  const dir = fs.mkdtempSync(path.join(tmpdir(), 'sync-test-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  for (const [command, file] of [['bash', 'sync-core-cases.sh'], [process.execPath, 'sync-web-icons.mjs']]) {
    fs.copyFileSync(path.join(REPO_ROOT, 'scripts', file), path.join(dir, file));
    for (const args of [['--chek'], ['--check', 'extra']]) {
      const result = spawnSync(command, [file, ...args], { cwd: dir, encoding: 'utf8', env: { PATH: process.env.PATH } });
      assert.equal(result.status, 2);
      assert.match(result.stderr, /^Usage:/);
    }
  }
});
