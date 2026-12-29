import assert from 'node:assert/strict';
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
    }
  }
});

test('CI workflow requires a pull request with the ci label', () => {
  const workflow = fs.readFileSync(path.join(REPO_ROOT, '.github', 'workflows', 'ci.yml'), 'utf8');

  assert.doesNotMatch(workflow, /^\s*push:/m, 'CI must not trigger automatically on push');
  assert.match(workflow, /pull_request:\s*\n\s*types:\s*\[labeled,\s*synchronize\]/);
  assert.doesNotMatch(workflow, /^\s*workflow_dispatch:/m);
  assert.match(workflow, /github\.event_name == 'pull_request' &&/);
  assert.doesNotMatch(workflow, /github\.event_name != 'pull_request' \|\|/);
  assert.match(workflow, /github\.event\.label\.name == 'ci'/);
  assert.match(workflow, /contains\(github\.event\.pull_request\.labels\.\*\.name, 'ci'\)/);
});

test('a labelled pull request cancels its previous run without using the skipped-event group', () => {
  const workflow = fs.readFileSync(path.join(REPO_ROOT, '.github', 'workflows', 'ci.yml'), 'utf8');
  assert.match(workflow, /cancel-in-progress: true/);
  assert.match(workflow, /group:.*github\.event\.pull_request\.number/);
  assert.match(workflow, /group:.*github\.run_id \|\| 'test'/);
});

test('CI workflow and Makefile verify target run the same core checks', () => {
  const workflow = fs.readFileSync(path.join(REPO_ROOT, '.github', 'workflows', 'ci.yml'), 'utf8');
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
  const workflow = fs.readFileSync(path.join(REPO_ROOT, '.github/workflows/ci.yml'), 'utf8');
  const actions = [...workflow.matchAll(/uses:\s+(\S+)/g)];
  assert.ok(actions.length > 0);
  for (const [, action] of actions) assert.match(action, /@[0-9a-f]{40}$/);
  assert.match(workflow, /persist-credentials: false/);
  assert.doesNotMatch(workflow, /^\s*pull_request_target:/m);
});

test('the wrapper requires a SHA-256 checksum for its Gradle distribution', () => {
  const config = fs.readFileSync(path.join(REPO_ROOT, 'gradle/wrapper/gradle-wrapper.properties'), 'utf8');
  const checksums = config.split(/\r?\n/).filter(line => line.startsWith('distributionSha256Sum='));
  assert.equal(checksums.length, 1);
  assert.match(checksums[0], /^distributionSha256Sum=[a-f0-9]{64}$/);
});
