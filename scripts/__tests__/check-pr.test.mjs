/** The contributor check must work on forks, without any secrets or a write token. */
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { checkDescription, explainsNoEntry, hasNewEntry, isDependencyUpdate, needsApproval } from '../check-pr.mjs';

process.chdir(fileURLToPath(new URL('../..', import.meta.url)));
const template = readFileSync('.github/pull_request_template.md', 'utf8');
const workflow = readFileSync('.github/workflows/pr-quality.yml', 'utf8');
const filled = template
    .replace('## What and why', '## What and why\nExplain how to run tests locally.')
    .replace('## How I checked it', '## How I checked it\nRan the commands in a clean worktree.')
    .replace('## Visual review', '## Visual review\nN/A — documentation only.')
    .replace('## Review and risks', '## Review and risks\nA second reader checked the setup. No known risks.')
    .replaceAll('[ ]', '[x]');

test('the untouched template fails and the completed template works with GitHub line endings', () => {
    assert.ok(checkDescription(template).length >= 4);
    assert.deepEqual(checkDescription(filled.replaceAll('\n', '\r\n')), []);
});

test('missing answers, comments, placeholders and unchecked confirmations cannot pass', () => {
    for (const bad of [
        filled.replace('## What and why', '## Other'),
        filled.replace('Ran the commands in a clean worktree.', '<!-- I will test it -->'),
        filled.replace('N/A — documentation only.', 'N/A'),
        filled.replace('A second reader checked the setup. No known risks.', 'TODO'),
        filled.replace('[x]', '[ ]'),
        filled.split('## Checklist')[0],
    ])
        assert.ok(checkDescription(bad).length);
});

test('the changelog needs a new bullet in Unreleased, not a moved line or a change to an old release', () => {
    const before = '# Changelog\n\n## Unreleased\n\n- First\n- Second\n\n## Previous\n- Old';
    assert.ok(hasNewEntry(before, before.replace('- First', '- New fix\n- First')));
    assert.ok(!hasNewEntry(before, before));
    assert.ok(!hasNewEntry(before, before.replace('- First', '- First.')));
    assert.ok(!hasNewEntry(before, before.replace('- First', '- First\n- First')));
    assert.ok(hasNewEntry(before, before.replace('- First', '- First\n  with a new detail\n- First')));
    assert.ok(!hasNewEntry(before, before.replace('- Old', '- Different')));
    assert.ok(!hasNewEntry(before, before.replace('- First\n- Second', '- Second\n- First')));
    assert.ok(!hasNewEntry(before, before.replace('- First', '-    ')));
});

test('a change without a changelog line says why, where a reader can see it', () => {
    assert.ok(explainsNoEntry('Text\r\nNo changelog: this reverts #12, which was never released.\r\n'));
    for (const bad of [
        null,
        '',
        'No changelog',
        'No changelog:',
        'No changelog: \nText',
        'No changelog: n/a',
        template,
    ])
        assert.ok(!explainsNoEntry(bad), String(bad));
    assert.ok(!explainsNoEntry('<!-- No changelog: hidden from the reviewer -->'));
});

const owner = { id: 1 };
const outsider = { id: 2 };
const pull = { user: outsider, base: { repo: { owner, id: 3 } }, head: { sha: 'latest', repo: { id: 4 } } };
const approve = { user: owner, state: 'APPROVED', commit_id: 'latest' };

test('only the owner opening a branch in this repository can proceed without their own approval', () => {
    assert.ok(needsApproval(pull, []));
    assert.ok(needsApproval({ ...pull, user: owner }, []));
    const local = { ...pull, head: { ...pull.head, repo: pull.base.repo } };
    assert.ok(needsApproval(local, []));
    assert.ok(!needsApproval({ ...local, user: owner }, []));
});

test('Dependabot is spared the template, never the approval', () => {
    const user = { id: 3, login: 'dependabot[bot]', type: 'Bot' };
    const update = { ...pull, user, head: { ...pull.head, repo: pull.base.repo } };
    assert.ok(isDependencyUpdate(update));
    assert.ok(needsApproval(update, []));
    assert.ok(!isDependencyUpdate({ ...update, user: { ...user, type: 'User' } }));
    assert.ok(!isDependencyUpdate({ ...update, user: { ...user, login: 'renovate[bot]' } }));
});

test('a new push, dismissal or request for changes requires fresh maintainer approval', () => {
    assert.ok(needsApproval(pull, [{ ...approve, user: outsider }]));
    assert.ok(needsApproval(pull, [{ ...approve, commit_id: 'previous' }]));
    assert.ok(needsApproval(pull, [{ ...approve, state: 'DISMISSED' }]));
    assert.ok(needsApproval(pull, [approve, { ...approve, state: 'CHANGES_REQUESTED' }]));
    assert.ok(!needsApproval(pull, [approve, { ...approve, state: 'COMMENTED' }]));
});

test('editing the body or review reruns only the read-only contribution check', () => {
    assert.match(workflow, /^permissions:\n +contents: read\n +pull-requests: read\n\n/m);
    assert.equal(workflow.match(/permissions:/g).length, 1);
    assert.match(workflow, /pull_request:\n +types: \[opened, edited, synchronize, reopened, ready_for_review\]\n/);
    assert.match(workflow, /pull_request_review:\n +types: \[submitted, dismissed, edited\]\n/);
    assert.doesNotMatch(workflow, /pull_request_target|^ +if:/m);
    assert.match(workflow, /^ +name: Contribution$/m);
    assert.match(workflow, /uses: actions\/checkout@[0-9a-f]{40} .*\n +with:\n +persist-credentials: false\n +fetch-depth: 2\n/);
    // Text from a contributor may only reach the shell through the environment.
    for (const script of workflow.split(/^ +run: \|\n/m).slice(1)) assert.doesNotMatch(script.split(/^ +- /m)[0], /\$\{\{/);
});

/** A repository of its own, with what a test needs to write files, commit and run a command in it. */
function repository(t) {
    const cwd = mkdtempSync(join(tmpdir(), 'contribution-'));
    t.after(() => rmSync(cwd, { recursive: true, force: true }));
    const write = (name, text) => writeFileSync(join(cwd, name), text);
    const git = (...args) =>
        execFileSync(
            'git',
            ['-c', 'user.name=Test', '-c', 'user.email=test@example.invalid', '-c', 'commit.gpgsign=false', ...args],
            { cwd, encoding: 'utf8' },
        ).trim();
    const options = { cwd, encoding: 'utf8', env: { ...process.env, RUNNER_TEMP: cwd } };
    // Two helpers, so that no path from this machine can reach the shell.
    const node = (args, env) => spawnSync(process.execPath, args, { ...options, env: { ...options.env, ...env } });
    const bash = (script) => spawnSync('bash', ['-e', '-c', script], options);
    git('init', '-q', '-b', 'main');
    mkdirSync(join(cwd, '.github'));
    mkdirSync(join(cwd, 'scripts'));
    copyFileSync('.github/pull_request_template.md', join(cwd, '.github/pull_request_template.md'));
    write('CHANGELOG.md', '## Unreleased\n');
    return { cwd, write, git, node, bash };
}

test('the rules on main judge a pull request that loosens them, also when the owner opened it', (t) => {
    const { cwd, write, git, bash } = repository(t);
    const last = workflow.split(/^ +run: \|\n/m).at(-1);
    const check = () => bash(last.replace(/^ {18}/gm, ''));
    const submit = (body) => {
        const repo = { owner, id: 3 };
        const head = { sha: git('rev-parse', 'HEAD^2'), repo };
        write('pull.json', JSON.stringify({ user: owner, base: { repo }, head, body }));
        write('reviews.json', '[[]]');
    };
    git('add', '.');
    git('commit', '-qm', 'Before the rules');
    git('switch', '-qc', 'rules');
    copyFileSync('scripts/check-pr.mjs', join(cwd, 'scripts/check-pr.mjs'));
    write('CHANGELOG.md', '## Unreleased\n- Check pull requests\n');
    git('add', 'scripts', 'CHANGELOG.md');
    git('commit', '-qm', 'Add the rules');
    git('switch', '-q', 'main');
    git('merge', '--no-ff', '-qm', 'Test merge', 'rules');
    submit('');
    assert.match(check().stderr, /Fill in/, 'the pull request that adds the rules follows them');
    submit(filled);
    assert.equal(check().status, 0);

    git('switch', '-qc', 'loosen');
    write('scripts/check-pr.mjs', '');
    write('.github/pull_request_template.md', '');
    git('commit', '-qam', 'Loosen the rules');
    git('switch', '-q', 'main');
    git('merge', '--no-ff', '-qm', 'Test merge', 'loosen');
    submit('');
    const refused = check();
    assert.equal(refused.status, 1);
    assert.match(refused.stderr, /Fill in “What and why”/);
    assert.match(refused.stderr, /Add a bullet/);
    submit(filled + '\nNo changelog: only the rules change.');
    assert.equal(check().status, 0);
});

test('the checker still rejects an empty description through a symlinked directory', (t) => {
    const { cwd, git, node, write } = repository(t);
    git('add', '.');
    git('commit', '-qm', 'Base');
    symlinkSync(resolve('scripts'), join(cwd, 'linked-scripts'), 'dir');
    write('pr.md', '');
    const result = node([join(cwd, 'linked-scripts', 'check-pr.mjs'), 'pr.md', 'main']);
    assert.equal(result.status, 1);
    assert.match(result.stderr, /Fill in “What and why”/);
});

test('the CLI checks the working tree locally and both parents of the test merge on Actions', (t) => {
    const { write, git, node } = repository(t);
    const run = (...args) => node([resolve('scripts/check-pr.mjs'), ...args], { RULES: 'HEAD^1' });
    git('add', '.');
    git('commit', '-qm', 'Base');
    git('switch', '-qc', 'topic');
    write('pr.md', filled);
    assert.match(run('pr.md', 'main').stderr, /CHANGELOG/);
    write('CHANGELOG.md', '## Unreleased\n- A new feature\n');
    assert.equal(run('pr.md', 'main').status, 0);
    git('commit', '-qam', 'Add a feature');
    const sha = git('rev-parse', 'HEAD');
    git('switch', '-q', 'main');
    git('merge', '--no-ff', '-qm', 'Test merge', 'topic');
    write('pull.json', JSON.stringify({ ...pull, body: filled, head: { ...pull.head, sha } }));
    write('reviews.json', JSON.stringify([[approve]]));
    assert.match(run('--github').stderr, /approve/);
    write('reviews.json', JSON.stringify([[approve], [{ ...approve, commit_id: sha }]]));
    assert.equal(run('--github').status, 0);
    write('pull.json', JSON.stringify({ ...pull, body: filled }));
    assert.match(run('--github').stderr, /branch changed/);
});
