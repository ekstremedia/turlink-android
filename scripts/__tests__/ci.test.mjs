import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');

test('Dependabot groups small security fixes separately from monthly Gradle and Actions updates', () => {
  const config = fs.readFileSync(path.join(REPO_ROOT, '.github', 'dependabot.yml'), 'utf8');
  const updates = config.split(/^\s*- package-ecosystem:\s*/m).slice(1);
  for (const ecosystem of ['gradle', 'github-actions']) {
    const update = updates.find((entry) => entry.startsWith(`"${ecosystem}"`));
    assert.ok(update, `Missing ${ecosystem} updates`);
    assert.match(update, /interval: "monthly"/);
    assert.match(update, /open-pull-requests-limit: [1-3]\s*$/m);
    assert.doesNotMatch(update, /\bci\b/);
    assert.match(update, /applies-to: "security-updates"\s+update-types: \["minor", "patch"\]/);
    if (ecosystem === 'gradle') {
      const [routine, security] = update.split('gradle-security:');
      assert.match(routine, /exclude-patterns: \["com\.squareup\.okhttp3:okhttp", "org\.altcha:altcha"\]/);
      assert.doesNotMatch(security, /exclude-patterns:/);
      // An ignored version without update types would hold back security fixes too.
      assert.match(security, /- dependency-name: "org\.altcha:altcha"\s+update-types: \["version-update:/);
    }
  }
});

const workflow = fs.readFileSync(path.join(REPO_ROOT, '.github', 'workflows', 'ci.yml'), 'utf8');
/** The text of each job, by its key. */
const jobs = Object.fromEntries(
  workflow.split(/^jobs:\n/m)[1].split(/^ {2}(?=[a-z][a-z-]*:\n)/m).slice(1)
    .map((text) => [text.slice(0, text.indexOf(':')), text]),
);
const conditionOf = (job) => jobs[job].match(/^ {4}if: (.+)$/m)?.[1];
const needsOf = (job) => jobs[job].match(/^ {4}needs: \[?([^\]\n]+)\]?$/m)?.[1].split(', ') ?? [];

// What a short run leaves out: CONTRIBUTING.md names the same suites.
const SUITES = ['unit-tests', 'debug-apk'];

test('every pull request, also from a fork, and every push to main starts the jobs, and only the plan leaves suites out', () => {
  assert.match(workflow, /^on:\n {2}pull_request:\n {2}push:\n {4}branches: \[main\]\n {2}workflow_dispatch:\n\n/m);
  assert.deepEqual(Object.keys(jobs), ['plan', 'style', 'lint', ...SUITES, 'all-checks']);
  for (const [name, text] of Object.entries(jobs)) {
    const full = SUITES.includes(name);
    assert.equal(conditionOf(name), name === 'all-checks' ? 'always()' : full ? "needs.plan.outputs.full == 'true'" : undefined, name);
    if (name !== 'all-checks') assert.deepEqual(needsOf(name), full ? ['plan'] : [], name);
    assert.ok(Number(text.match(/^ {4}timeout-minutes: (\d+)$/m)?.[1]) <= 60, `${name} needs a time limit`);
    // A failure must fail the job, or “All checks” is green on a broken change.
    assert.doesNotMatch(text, /continue-on-error|\|\| *(true|:)|set \+/, name);
  }
  // The steps of a job run always, but for the report of a failed test.
  assert.deepEqual(workflow.match(/^ {8}if: .+$/gm), ['        if: failure()']);
});

test('the plan reads the whole history and the runs, and nothing gets a right to write', () => {
  assert.match(jobs.plan, /fetch-depth: 0/);
  assert.match(jobs.plan, /run: node scripts\/ci-plan\.mjs/);
  assert.match(jobs.plan, /permissions:\n {6}contents: read\n {6}actions: read\n {6}pull-requests: read\n/);
  assert.match(workflow, /^permissions:\n {2}contents: read\n\n/m);
  assert.equal(workflow.match(/permissions:/g).length, 2);
});

test('a run is named after its pull request, and a new push stops only the run before it', () => {
  // scripts/ci-plan.mjs looks for the number at the start of the name.
  assert.match(workflow, /^run-name: \$\{\{ github\.event_name == 'pull_request' && format\('#\{0\} \{1\}', github\.event\.number, github\.event\.pull_request\.title\) \|\| '' \}\}$/m);
  // The ref has the number of the pull request in it: two forks can give their branches the same name.
  assert.match(workflow, /group: \$\{\{ github\.workflow \}\}-\$\{\{ github\.ref \}\}\n/);
  // On main a run may be the first to test two pull requests together.
  assert.match(workflow, /cancel-in-progress: \$\{\{ github\.event_name == 'pull_request' \}\}/);
});

test('“All checks” waits for every job, and passes only when all the planned ones did', () => {
  const needs = needsOf('all-checks');
  assert.deepEqual(needs.toSorted(), Object.keys(jobs).filter((name) => name !== 'all-checks').toSorted());
  assert.match(jobs['all-checks'], /NEEDS: \$\{\{ toJSON\(needs\) \}\}/);
  const command = jobs['all-checks'].split('run: |\n')[1];

  // GitHub counts a skipped job as passed, and a cancelled one says nothing about the change. Try the command itself.
  const passes = (full, results = {}) => {
    const input = Object.fromEntries(needs.map((name) => [name, { result: results[name] ?? 'success', outputs: {} }]));
    input.plan.outputs = full === undefined ? {} : { full };
    const { status, stderr } = spawnSync('bash', ['-e', '-c', command], {
      encoding: 'utf8', env: { ...process.env, NEEDS: JSON.stringify(input) },
    });
    assert.equal(stderr, '');
    return status === 0;
  };
  const left = Object.fromEntries(SUITES.map((name) => [name, 'skipped']));
  assert.ok(passes('true'));
  assert.ok(passes('false', left));
  assert.ok(!passes('true', left));
  assert.ok(!passes(undefined, left));
  assert.ok(!passes(undefined, { ...left, plan: 'failure' }));
  for (const name of needs) {
    for (const result of ['failure', 'cancelled', 'skipped']) {
      assert.ok(!passes('true', { [name]: result }), `${name} ${result} in a full run`);
      const expected = SUITES.includes(name) && result === 'skipped';
      assert.equal(passes('false', { ...left, [name]: result }), expected, `${name} ${result} in a short run`);
    }
  }
});

test('only the label of auto-merge runs with rights on a fork’s pull request, and it runs nothing from it', () => {
  const folder = path.join(REPO_ROOT, '.github', 'workflows');
  const withRights = fs.readdirSync(folder).filter((name) => /^\s*pull_request_target:/m.test(fs.readFileSync(path.join(folder, name), 'utf8')));
  assert.deepEqual(withRights, ['auto-merge-label.yml']);
  const label = fs.readFileSync(path.join(folder, 'auto-merge-label.yml'), 'utf8');
  assert.match(label, /^permissions: \{\}$/m);
  assert.doesNotMatch(label, /uses:/);
  assert.doesNotMatch(label.split('run: |')[1], /\$\{\{/);
});

test('CI workflow and Makefile verify target run the same core checks', () => {
  const makefile = fs.readFileSync(path.join(REPO_ROOT, 'Makefile'), 'utf8');

  for (const required of [
    'node --test scripts/__tests__/*.test.mjs',
    'ktlintCheck',
    'lintDebug',
    'testDebugUnitTest',
    'assembleDebug',
    'node scripts/check-registers.mjs',
  ]) {
    assert.ok(workflow.includes(required), `CI workflow missing "${required}"`);
    assert.ok(makefile.includes(required), `Makefile missing "${required}"`);
  }
});

test('CI uses pinned actions without retaining checkout credentials', () => {
  for (const name of ['ci.yml', 'pr-quality.yml']) {
    const text = fs.readFileSync(path.join(REPO_ROOT, '.github/workflows', name), 'utf8');
    const actions = [...text.matchAll(/uses:\s+(\S+)/g)];
    assert.ok(actions.length > 0);
    for (const [, action] of actions) assert.match(action, /@[0-9a-f]{40}$/);
    assert.equal(text.match(/persist-credentials: false/g).length, text.match(/actions\/checkout@/g).length, name);
  }
});

test('the wrapper requires a SHA-256 checksum for its Gradle distribution', () => {
  const config = fs.readFileSync(path.join(REPO_ROOT, 'gradle/wrapper/gradle-wrapper.properties'), 'utf8');
  const checksums = config.split(/\r?\n/).filter(line => line.startsWith('distributionSha256Sum='));
  assert.equal(checksums.length, 1);
  assert.match(checksums[0], /^distributionSha256Sum=[a-f0-9]{64}$/);
});
