/** The plan may only leave out the full suites when an earlier commit passed with exactly the same changes. */
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { chmodSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, dirname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { FULL_LABEL } from '../ci-plan.mjs';

const script = fileURLToPath(new URL('../ci-plan.mjs', import.meta.url));
const numbered = (from, to) => Array.from({ length: to - from + 1 }, (_, i) => `line ${from + i}\n`).join('');

/** A repository where `feature` passed the pipeline once and main has moved on since. */
function repository(t) {
    const cwd = mkdtempSync(join(tmpdir(), 'ci-plan-'));
    t.after(() => rmSync(cwd, { recursive: true, force: true }));
    const write = (name, text) => {
        mkdirSync(dirname(join(cwd, name)), { recursive: true });
        writeFileSync(join(cwd, name), text);
    };
    const settings = [
        'user.name=Test',
        'user.email=test@example.invalid',
        'commit.gpgsign=false',
        'core.autocrlf=false',
    ];
    const configured = settings.flatMap((setting) => ['-c', setting]);
    const git = (...args) =>
        execFileSync('git', [...configured, ...args], {
            cwd,
            encoding: 'utf8',
            stdio: ['ignore', 'pipe', 'ignore'],
        }).trim();
    const commit = (files, message = 'Change') => {
        for (const [name, text] of Object.entries(files)) write(name, text);
        git('add', '.');
        git('commit', '-qm', message);
        return git('rev-parse', 'HEAD');
    };

    git('init', '-q', '-b', 'main');
    commit({ 'app.ts': numbered(1, 20), 'CHANGELOG.md': '## Unreleased\n', 'ci.yml': 'a:\n    b: 1\n' });
    git('switch', '-qc', 'feature');
    const passed = commit({ 'app.ts': numbered(1, 20) + 'feature\n', 'CHANGELOG.md': '## Unreleased\n- Feature\n' });
    git('switch', '-q', 'main');
    commit({ 'app.ts': 'main\n' + numbered(1, 20), 'other.ts': 'main\n', 'CHANGELOG.md': '## Unreleased\n- Main\n' });
    git('switch', '-q', 'feature');

    /** Bring in main, with these files as the resolution. */
    const update = (files = {}, branch = 'main') => {
        // It stops on the changelog's conflict, so its exit code says nothing.
        spawnSync('git', [...configured, 'merge', '--no-commit', '--no-ff', branch], { cwd, stdio: 'ignore' });
        const merge = commit({ 'CHANGELOG.md': '## Unreleased\n- Main\n- Feature\n', ...files }, 'Merge');
        assert.equal(git('rev-parse', 'HEAD^2'), git('rev-parse', branch), 'the test needs a real merge');
        return merge;
    };

    /** Run the plan as GitHub does, on its test merge, with `gh` answering from a file. */
    const plan = ({
        event = 'pull_request',
        labels = [],
        runs = [passed],
        title = '#42 Change',
        gh = 'cat "$answer"',
    } = {}) => {
        const head = git('rev-parse', 'feature');
        const base = git('rev-parse', 'main');
        const merge = git('commit-tree', `${head}^{tree}`, '-p', base, '-p', head, '-m', 'Test merge');
        git('checkout', '-q', merge);
        const outside = mkdtempSync(join(tmpdir(), 'ci-plan-gh-'));
        t.after(() => rmSync(outside, { recursive: true, force: true }));
        const file = (name) => join(outside, name);
        writeFileSync(file('pull.json'), JSON.stringify({ labels, head: { ref: 'feature' } }));
        writeFileSync(
            file('runs.json'),
            JSON.stringify({ workflow_runs: runs.map((head_sha) => ({ head_sha, display_title: title })) }),
        );
        const answer = 'case "$*" in *workflows/ci.yml/runs*) answer=runs.json;; *) answer=pull.json;; esac';
        writeFileSync(
            file('gh'),
            `#!/bin/sh\necho "$*" >> "$0.log"\n${answer}\nanswer="$(dirname "$0")/$answer"\n${gh}\n`,
        );
        chmodSync(file('gh'), 0o755);
        const result = spawnSync(process.execPath, [script], {
            cwd,
            encoding: 'utf8',
            env: {
                ...process.env,
                PATH: outside + delimiter + process.env.PATH,
                GITHUB_EVENT_NAME: event,
                GITHUB_REPOSITORY: 'example/turlink',
                GITHUB_OUTPUT: file('output'),
                GITHUB_STEP_SUMMARY: file('summary'),
                NUMBER: '42',
            },
        });
        git('switch', '-q', 'feature');
        assert.equal(result.status, 0, result.stderr);
        const read = (name) => readFileSync(file(name), 'utf8');
        assert.equal(read('summary'), result.stdout);
        assert.match(read('output'), /^full=(true|false)\n$/);
        return {
            run: read('output').trim(),
            summary: read('summary'),
            log: event === 'pull_request' ? read('gh.log') : '',
        };
    };
    return { commit, git, passed, plan, update };
}

const FULL = 'full=true';
const SHORT = 'full=false';

test('an update from main with only a changelog conflict gets the short run', (t) => {
    const { passed, plan, update } = repository(t);
    update();
    const { run, summary, log } = plan();
    assert.equal(run, SHORT);
    assert.ok(summary.includes(passed.slice(0, 8)));
    assert.match(log, /branch=feature/);
    assert.match(log, /status=success/);
    assert.match(log, /event=pull_request/);
});

test('a conflict in code that keeps both sides gets the short run, and any other resolution the full one', (t) => {
    const both = 'main\n' + numbered(1, 20) + 'feature\n';
    for (const [resolution, expected] of [
        [both, SHORT],
        [both + 'more\n', FULL],
        [both.replace('feature\n', ''), FULL],
        [both.replace('main\n', ''), FULL],
        [both.replace('feature', '  feature'), FULL],
        [both.replace('feature', 'feature  '), FULL],
        [both.replace('feature\n', 'feature'), FULL],
    ]) {
        const { plan, update } = repository(t);
        update({ 'app.ts': resolution });
        assert.equal(plan().run, expected, JSON.stringify(resolution));
    }
});

test('any edit after the green run gets the full run, however small and also when it only moves a line', (t) => {
    for (const files of [
        { 'app.ts': numbered(1, 20) + 'feature!\n' },
        { 'app.ts': numbered(1, 10) + 'feature\n' + numbered(11, 20) },
        { 'ci.yml': 'a:\nb: 1\n' },
        { 'docs/guide.md': 'Text\n' },
    ]) {
        const { commit, plan } = repository(t);
        commit(files);
        assert.equal(plan().run, FULL, JSON.stringify(files));
    }
});

test('a later change to the changelog or the feature log alone gets the short run', (t) => {
    const { commit, plan, update } = repository(t);
    update();
    commit({ 'CHANGELOG.md': '## Unreleased\n- Main\n- A better line\n', 'docs/mobile-features.md': 'A line\n' });
    assert.equal(plan().run, SHORT);
});

test('a short run counts for the next update, and an edit in between does not', (t) => {
    const { commit, git, plan, update } = repository(t);
    const short = update();
    git('switch', '-q', 'main');
    commit({ 'third.ts': 'main again\n' });
    git('switch', '-q', 'feature');
    git('merge', '-q', '--no-edit', 'main');
    assert.equal(plan({ runs: [short] }).run, SHORT);
    commit({ 'app.ts': 'main\n' + numbered(1, 20) + 'changed\n' });
    assert.equal(plan({ runs: [short] }).run, FULL);
});

test('work merged in from another branch than main gets the full run', (t) => {
    const { commit, git, plan, update } = repository(t);
    git('switch', '-qc', 'other', 'main');
    commit({ 'unseen.ts': 'other\n' });
    git('switch', '-q', 'feature');
    update({}, 'other');
    assert.equal(plan().run, FULL);
});

test('without an earlier green run of this branch’s own history, everything runs', (t) => {
    const { git, plan, update } = repository(t);
    update();
    assert.equal(plan({ runs: [] }).run, FULL);
    assert.equal(plan({ runs: ['0'.repeat(40)] }).run, FULL, 'a commit that a force push removed');
    assert.equal(plan({ runs: [git('rev-parse', 'main')] }).run, FULL);
});

test('a green run of another pull request on the same branch does not count', (t) => {
    const { plan, update } = repository(t);
    update();
    for (const title of ['#41 Change', '#4 Change', '#420 Change', 'Change', 'After #42 Change', undefined]) {
        // An undefined option would take the default, and JSON leaves out a title that is not there.
        assert.equal(plan({ title: title ?? null }).run, FULL, String(title));
    }
    assert.equal(plan({ title: '#42 A title from before it was edited' }).run, SHORT);
});

test('main, the label and an unreachable GitHub get the full run', (t) => {
    const { plan, update } = repository(t);
    update();
    assert.equal(plan({ event: 'push' }).run, FULL);
    assert.equal(plan({ event: 'workflow_dispatch' }).run, FULL);
    assert.equal(plan({ labels: [{ name: 'bug' }] }).run, SHORT);
    assert.equal(plan({ labels: [{ name: FULL_LABEL }] }).run, FULL);
    assert.equal(plan({ gh: 'exit 1' }).run, FULL);
    assert.equal(plan({ gh: 'echo oops' }).run, FULL);
});
