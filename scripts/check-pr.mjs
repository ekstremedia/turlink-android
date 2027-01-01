/**
 * Check the contribution locally or against the current pull request on GitHub. No dependencies or credentials.
 * The server project has the same file as bin/check-pr.mjs.
 */
import { execFileSync } from 'node:child_process';
import { readFileSync, realpathSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const read = (path) => readFileSync(path, 'utf8');
const git = (...args) => execFileSync('git', args, { encoding: 'utf8' }).trimEnd();

const templatePath = '.github/pull_request_template.md';

/** What a reader sees: GitHub hides comments, also one that is never closed. */
const visible = (body) => (body ?? '').replaceAll('\r', '').replace(/<!--[\s\S]*?(?:-->|$)/g, '');

/** An answer that says nothing. */
const isBlank = (answer) => !answer || /^(?:n\/?a|none|todo|tbd|not applicable|[-.]+)[.!]?$/i.test(answer);

/** Derive the required headings and confirmations from the repository template. */
export function checkDescription(body, template = read(templatePath)) {
    const text = visible(body);
    const errors = [];
    const sections = new Map();
    for (const section of text.split(/^## +/m).slice(1)) {
        const [title, ...lines] = section.split('\n');
        sections.set(title.trim(), lines.join('\n').trim());
    }
    for (const [, name] of template.matchAll(/^## (.+)$/gm)) {
        if (isBlank(sections.get(name))) {
            errors.push(`Fill in “${name}”. Explain anything that does not apply.`);
        }
    }
    const checks = sections.get('Checklist') ?? '';
    for (const [, item] of template.matchAll(/^- \[ \] (.+)$/gm)) {
        if (!checks.split('\n').some((line) => line.replace(/^- \[X\] /, '- [x] ').trim() === '- [x] ' + item)) {
            errors.push(`Confirm in the checklist: ${item}`);
        }
    }
    return errors;
}

function entries(changelog) {
    const section = changelog
        .replaceAll('\r', '')
        .split(/^## /m)
        .find((part) => part.startsWith('Unreleased\n'));
    return (section ?? '')
        .split(/^- +/m)
        .slice(1)
        .map((entry) => entry.trim().replace(/\s+/g, ' '))
        .filter(Boolean);
}

/** Look only at developer notes. Published release notes are a separate list. */
export function hasNewEntry(before, after) {
    const previous = entries(before);
    const current = entries(after);
    return current.length > previous.length && current.some((entry) => !previous.includes(entry));
}

/** A revert or a corrected note has nothing new to tell. The description then says why, where a reviewer sees it. */
export function explainsNoEntry(body) {
    const reason = visible(body)
        .match(/^No changelog:(.*)$/im)?.[1]
        .trim();
    return !isBlank(reason);
}

/** Dependabot cannot fill in a template, and stops rebasing a branch that somebody else pushes to. */
export const isDependencyUpdate = (pull) => pull.user.login === 'dependabot[bot]' && pull.user.type === 'Bot';

/** GitHub returns reviews oldest first. A comment alone does not change the last decision. */
export function needsApproval(pull, reviews) {
    const { id: owner } = pull.base.repo.owner;
    if (pull.user.id === owner && pull.head.repo?.id === pull.base.repo.id) return false;
    const decision = reviews.findLast((review) => review.user?.id === owner && review.state !== 'COMMENTED');
    return decision?.state !== 'APPROVED' || decision.commit_id !== pull.head.sha;
}

function checkChange(body, base, template) {
    const errors = checkDescription(body, template);
    if (!explainsNoEntry(body) && !hasNewEntry(git('show', base + ':CHANGELOG.md'), read('CHANGELOG.md'))) {
        errors.push('Add a bullet under ## Unreleased in CHANGELOG.md, or write “No changelog: ” and the reason.');
    }
    return errors;
}

function checkGitHub() {
    const metadata = (name) => JSON.parse(read(process.env.RUNNER_TEMP + '/' + name + '.json'));
    const pull = metadata('pull');
    // GitHub's test merge has the base as its first parent and the submitted revision as its second.
    if (git('rev-parse', 'HEAD^2') !== pull.head.sha)
        return ['The branch changed. Check the run on the latest commit.'];
    const template = git('show', process.env.RULES + ':' + templatePath);
    const errors = isDependencyUpdate(pull) ? [] : checkChange(pull.body, 'HEAD^1', template);
    if (needsApproval(pull, metadata('reviews').flat())) {
        errors.push('Waiting for the repository owner to approve the latest commit on GitHub.');
    }
    return errors;
}

// The contribution workflow uses the runner's Node. Older versions lack import.meta.main and resolve symlinks
// in the module URL but leave them in argv, including macOS temporary directories.
const isMain =
    import.meta.main ?? (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href);
if (isMain) {
    const [, , file, base = 'origin/main'] = process.argv;
    const errors = file === '--github' ? checkGitHub() : checkChange(read(file), git('merge-base', 'HEAD', base));
    for (const error of errors) console.error(error);
    if (errors.length) process.exitCode = 1;
}
