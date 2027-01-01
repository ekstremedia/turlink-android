/**
 * Decide whether a run of the pipeline needs the full suites. They run once for what a pull request changes. A later
 * push that only brings the branch up to date with main leaves those lines as they were, and gets the short run.
 * CONTRIBUTING.md#the-full-run-and-the-short-run explains it to people. The server project has the same file as bin/ci-plan.mjs.
 */
import { execFileSync, spawnSync } from 'node:child_process';
import { appendFileSync, realpathSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

/** Put this label on a pull request to run everything all the same. */
export const FULL_LABEL = 'full-ci';

/** Files that nearly every pull request touches and no code of the app reads. The short run checks the feature log. */
const UNTESTED = ['CHANGELOG.md', 'docs/mobile-features.md'];
const TESTED = ['--', '.', ...UNTESTED.map((path) => ':(exclude)' + path)];

const run = (command, args) => execFileSync(command, args, { encoding: 'utf8', maxBuffer: 1024 ** 3 });
const git = (...args) => run('git', args).trimEnd();

/** Also false for a commit that a force push left out of the clone. */
const isAncestor = (commit, head) =>
    spawnSync('git', ['merge-base', '--is-ancestor', commit, head], { stdio: 'ignore' }).status === 0;

/**
 * The lines a branch adds and removes, without where in the file they are: that moves when main changes the lines above.
 * Unlike `git patch-id` this counts indentation, which means something in YAML, and the bytes of binary files.
 */
function ownLines(head, base) {
    const options = ['-U0', '--binary', '--no-renames', '--no-color', '--no-ext-diff', '--no-textconv'];
    // Not through `git`, which would take a change of blanks off the last line.
    return run('git', ['diff', ...options, git('merge-base', head, base), head, ...TESTED])
        .split('\n')
        .filter((line) => !/^(?:@@|index) /.test(line))
        .join('\n');
}

/** Moving a line leaves the same lines, so a commit of the branch's own counts as an edit whatever is in it. */
const hasEdits = (tested, head, base) =>
    git('rev-list', '--no-merges', '--full-history', head, '^' + tested, '^' + base, ...TESTED) !== '';

/** The newest commit that passed with the same lines as `head`, or undefined when the full suites have to run. */
export function testedCommit(passed, head, base) {
    const lines = ownLines(head, base);
    return passed.find(
        (commit) => isAncestor(commit, head) && !hasEdits(commit, head, base) && ownLines(commit, base) === lines,
    );
}

const api = (...args) => JSON.parse(run('gh', ['api', '--method', 'GET', ...args]));

function plan({ GITHUB_EVENT_NAME: event, GITHUB_REPOSITORY: repository, NUMBER: number }) {
    if (event !== 'pull_request') return { full: true, reason: 'only a pull request can have a short run.' };
    // Read the labels now, not from the event, so that a rerun sees a label added since.
    const pull = api(`repos/${repository}/pulls/${number}`);
    if (pull.labels.some(({ name }) => name === FULL_LABEL)) {
        return { full: true, reason: `the label ${FULL_LABEL} asks for it.` };
    }
    const query = { event, branch: pull.head.ref, status: 'success', per_page: '100' };
    const { workflow_runs: runs } = api(
        `repos/${repository}/actions/workflows/ci.yml/runs`,
        ...Object.entries(query).flatMap(([name, value]) => ['--raw-field', `${name}=${value}`]),
    );
    // GitHub's test merge has the base as its first parent and the submitted commit as its second.
    const [base, head] = [git('rev-parse', 'HEAD^1'), git('rev-parse', 'HEAD^2')];
    // A branch can have had another pull request. GitHub’s own list on a run is no help: it changes as they close and
    // open. So the workflow starts the name of a run with the number.
    const own = runs.filter((run) => run.display_title?.startsWith(`#${number} `));
    const tested = testedCommit(
        own.map((run) => run.head_sha),
        head,
        base,
    );
    return tested
        ? { full: false, reason: `${tested.slice(0, 8)} passed with the same changes.` }
        : { full: true, reason: 'no earlier commit passed with exactly these changes.' };
}

/** Anything unexpected runs everything. */
function safePlan(env) {
    try {
        return plan(env);
    } catch (error) {
        console.error(error);
        return { full: true, reason: 'the earlier runs could not be compared.' };
    }
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) {
    const { full, reason } = safePlan(process.env);
    const summary = `${full ? 'Full' : 'Short'} run: ${reason}`;
    console.log(summary);
    appendFileSync(process.env.GITHUB_OUTPUT, `full=${full}\n`);
    appendFileSync(process.env.GITHUB_STEP_SUMMARY, summary + '\n');
}
