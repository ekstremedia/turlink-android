import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const FEATURE_LOG = 'docs/mobile-features.md';

// The fields every entry carries, in this order (docs/decisions.md D42). Each is a bold label at the start of a line.
const FIELDS = [
  'What a person sees and can do',
  'Rules it obeys',
  'Decisions behind it',
  'Shared across platforms',
  "Android's own mechanism",
  'Where the code is',
  'How it was checked',
];

function read(relativePath) {
  return fs.readFileSync(path.join(REPO_ROOT, relativePath), 'utf8');
}

/** The text without fenced code blocks, so the entry template is not read as an entry. */
function withoutFences(text) {
  return text.replace(/^```[\s\S]*?^```/gm, '');
}

/** Splits a document on the headings of one level: `[{ title, body }]`, in order. */
function sectionsOf(text, level) {
  const marker = '#'.repeat(level);
  const pattern = new RegExp(`^${marker} (?!#)(.+)$`, 'gm');
  const heads = [...text.matchAll(pattern)];
  return heads.map((head, i) => ({
    title: head[1].trim(),
    body: text.slice(head.index + head[0].length, i + 1 < heads.length ? heads[i + 1].index : undefined),
  }));
}

// Use the reader's navigation order and fail if a topic becomes unreachable.
function indexedPages(index, folder) {
  const links = [...read(index).matchAll(/\]\(([\w/-]+\.md)\)/g)].map((m) => 'docs/' + m[1]);
  const linked = links.filter((file) => file.startsWith(folder + '/'));
  const pages = fs.readdirSync(path.join(REPO_ROOT, folder))
    .filter((name) => name.endsWith('.md'))
    .map((name) => folder + '/' + name);
  assert.deepEqual([...linked].sort(), pages.sort(), index + ' must link each page once');
  return linked;
}

const topics = indexedPages(FEATURE_LOG, 'docs/features');
const entries = topics.flatMap((file) => sectionsOf(prose(file), 2));
const decisionPages = indexedPages('docs/decisions.md', 'docs/decisions');
const decisions = new Map();
for (const file of decisionPages) {
  const rows = [...read(file).matchAll(/^\| <a id="d(\d+)"><\/a>D\1 \| (.*)$/gm)];
  assert.ok(rows.length, file);
  for (const [, number, description] of rows) {
    const id = 'D' + number;
    assert.ok(!decisions.has(id), 'Duplicate ' + id);
    decisions.set(id, { file, description });
  }
}

test('each feature topic has entries', () => {
  for (const file of topics) assert.ok(sectionsOf(prose(file), 2).length, file);
});

test('the feature log exists and opens with why it exists and how to read it', () => {
  assert.ok(fs.existsSync(path.join(REPO_ROOT, FEATURE_LOG)), `${FEATURE_LOG} is missing`);
  const titles = sectionsOf(prose(FEATURE_LOG), 2).map((s) => s.title);
  for (const wanted of ['Why this file exists', 'How to read it', 'The entry template', 'Features', 'Log']) {
    assert.ok(titles.includes(wanted), `${FEATURE_LOG} has no "## ${wanted}" section (found: ${titles.join(', ')})`);
  }
});

test('the log is the last section, so a reader finds the newest line by going to the end', () => {
  const sections = sectionsOf(withoutFences(read(FEATURE_LOG)), 2);
  assert.equal(sections.at(-1).title, 'Log');
});

test('every log line is a date, a pull request and what changed for a person, newest first', () => {
  const log = sectionsOf(withoutFences(read(FEATURE_LOG)), 2).at(-1).body;
  const lines = log.split('\n').filter((line) => line.startsWith('- '));
  assert.ok(lines.length > 0, 'The log has no lines');
  const dates = lines.map((line) => {
    const match = line.match(/^- (\d{4}-\d{2}-\d{2}) \| ([^|]+) \| \S.*$/);
    assert.ok(match, `Log line is not "- YYYY-MM-DD | PR | what changed": ${line}`);
    return match[1];
  });
  assert.deepEqual([...dates].sort().reverse(), dates, 'Log lines are not newest first');
});

test('the entry template names every field, and every entry has every field', () => {
  const text = read(FEATURE_LOG);
  const template = text.match(/^```[^\n]*\n([\s\S]*?)^```/m);
  assert.ok(template, 'The entry template is not in a fenced block');
  for (const field of FIELDS) {
    assert.ok(template[1].includes(`**${field}`), `The template lacks the field "${field}"`);
  }

  assert.ok(entries.length > 0, 'There is no entry under "## Features"');
  for (const entry of entries) {
    for (const field of FIELDS) {
      assert.match(entry.body, new RegExp(`^- \\*\\*${field}`, 'm'), `Entry "${entry.title}" lacks the field "${field}"`);
    }
  }
});

test('the welcome after sign-in is a complete entry and has its log line', () => {
  const text = withoutFences(read(FEATURE_LOG));
  const welcome = entries.find((s) => /welcome/i.test(s.title));
  assert.ok(welcome, 'No entry about the welcome after sign-in');
  for (const needle of ['map-note-welcome', 'map.note.welcome', 'D41', 'D40']) {
    assert.ok(welcome.body.includes(needle), `The welcome entry does not name ${needle}`);
  }
  const log = sectionsOf(text, 2).at(-1).body;
  // Newer lines come above it, so it is looked for and not expected first.
  assert.match(log, /^- 2026-12-20 \| #14 \| .*welcome/im);
});

test('decision links resolve from the index and each topic', () => {
  for (const file of [FEATURE_LOG, ...topics]) {
    const links = [...prose(file).matchAll(/\[(D\d+)\]\(([^)]+)\)/g)];
    assert.ok(links.length, file);
    for (const [, id, target] of links) {
      assert.ok(decisions.has(id), id + ' is missing from docs/decisions.md');
      const relative = path.relative(path.dirname(file), decisions.get(id).file);
      assert.equal(target, relative + '#' + id.toLowerCase(), file);
    }
  }
});

test('AGENTS.md carries the rule, CONTRIBUTING.md and HANDOFF.md point at the log, and D42 records it', () => {
  const agents = read('AGENTS.md');
  assert.match(agents, /^## The feature log, for the iOS app$/m, 'AGENTS.md lacks the section "The feature log, for the iOS app"');
  assert.ok(agents.includes('docs/mobile-features.md'), 'AGENTS.md does not name the file');
  const bar = sectionsOf(agents, 2).find((s) => s.title === 'The bar for every change');
  assert.ok(bar.body.includes('docs/mobile-features.md'), '"The bar for every change" does not name the file');

  assert.ok(read('CONTRIBUTING.md').includes('docs/mobile-features.md'), 'CONTRIBUTING.md does not name the file');
  assert.ok(read('HANDOFF.md').includes('docs/mobile-features.md'), 'HANDOFF.md does not name the file');

  const d42 = decisions.get('D42');
  assert.ok(d42, 'docs/decisions.md has no D42');
  assert.ok(d42.description.includes('docs/mobile-features.md'), 'D42 does not name the file');
});

test('CLAUDE.md and GEMINI.md import AGENTS.md, so the rule reaches every agent', () => {
  for (const file of ['CLAUDE.md', 'GEMINI.md']) {
    assert.match(read(file), /^@AGENTS\.md$/m, `${file} does not import AGENTS.md`);
  }
});

/** The text of an entry or a section that is not a fenced block, so the template's example ("D12") is not counted as a mention. */
function prose(relativePath) {
  return withoutFences(read(relativePath));
}

/** The closing list of decisions that are Android's own (toolchain, keystore, emulator, Firebase, CI). */
const ANDROID_ONLY = 'Android only, nothing to copy';

test('the closing list "Android only, nothing to copy" sits between the entries and the log', () => {
  const titles = sectionsOf(prose(FEATURE_LOG), 2).map((s) => s.title);
  const features = titles.indexOf('Features');
  const androidOnly = titles.indexOf(ANDROID_ONLY);
  assert.ok(androidOnly > features, `"## ${ANDROID_ONLY}" must come after "## Features" (found: ${titles.join(', ')})`);
  assert.equal(titles.indexOf('Log'), androidOnly + 1, `"## ${ANDROID_ONLY}" must come just before "## Log"`);
});

test('every decision of docs/decisions.md is named in an entry or in the Android-only list', () => {
  const ids = [...decisions.keys()];
  assert.ok(ids.length >= 101, 'Keep all decisions from D1 through D101');
  assert.deepEqual(ids, ids.map((_, i) => 'D' + (i + 1)), 'Decision IDs must be consecutive');
  const android = sectionsOf(prose(FEATURE_LOG), 2).find((s) => s.title === ANDROID_ONLY);
  const named = [android.body, ...entries.map((entry) => entry.body)].join('\n');
  const linked = new Set([...named.matchAll(/\[(D\d+)\]\(/g)].map((m) => m[1]));
  assert.deepEqual(ids.filter((id) => !linked.has(id)), []);
});

test('every Screen of ui/TurLinkApp.kt has an entry that names it as Screen.<Name>', () => {
  const source = read('app/src/main/kotlin/no/turlink/app/ui/TurLinkApp.kt');
  const declared = source.match(/enum class Screen\s*\{([^}]*)\}/);
  assert.ok(declared, 'The Screen enum was not found in ui/TurLinkApp.kt');
  const screens = declared[1].split(',').map((name) => name.trim()).filter(Boolean);
  assert.ok(screens.length > 0, 'The Screen enum has no values');
  for (const screen of screens) {
    const entry = entries.find((e) => new RegExp(`\\bScreen\\.${screen}\\b`).test(e.body));
    assert.ok(entry, `No entry names Screen.${screen}`);
  }
});

test('the guide covers the main features in user journey order', () => {
  const titles = entries.map((s) => s.title);
  const order = [
    /first start/i,
    /map/i,
    /account/i,
    /settings/i,
    /record/i,
    /trips/i,
    /follow/i,
    /friends/i,
    /shar/i,
    /3d|flyover/i,
    /privacy/i,
    /not built/i,
  ];
  let from = 0;
  for (const wanted of order) {
    const at = titles.findIndex((title, i) => i >= from && wanted.test(title));
    assert.ok(at >= 0, `No entry matching ${wanted} after position ${from} (found: ${titles.join(' | ')})`);
    from = at + 1;
  }
});

test('the log file holds no real track, token, key material, keystore path or share code', () => {
  const text = [FEATURE_LOG, ...topics].map(read).join('\n');
  const forbidden = [
    [/\.jks\b|keystore\.properties|\.turlink-keys/, 'a keystore name or path'],
    [/\b1:\d{9,}:android:/, 'a Firebase app id'],
    // A text key such as `map.finish.gpx` is fine; a path to a GPX file or to the real-tracks folder is not.
    [/projects\/gpx|\/[^\s`]*\.gpx\b/, 'a path or file of real tracks'],
    [/\/t\/[A-Za-z0-9]{22}\b/, 'a share code in a link'],
    [/\bBearer\s+\S{12,}|\beyJ[A-Za-z0-9_-]{10,}/, 'a token'],
    [/-----BEGIN /, 'key material'],
  ];
  for (const [pattern, what] of forbidden) {
    assert.doesNotMatch(text, pattern, `${FEATURE_LOG} must not contain ${what}`);
  }
});
