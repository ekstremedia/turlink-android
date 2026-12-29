import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const SCRIPTS = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

// `grep -q` leaves at the first match. A command that is still writing to it then dies, and `pipefail` makes a match look like no match:
// the release script let every debuggable APK through, and the follow run said that a notification on the screen was not there.
test('no check of a long text is piped into grep -q under pipefail', () => {
  const names = fs.readdirSync(SCRIPTS).filter((name) => /^(e2e-.*|dist-android)\.sh$/.test(name));
  assert.ok(names.includes('dist-android.sh') && names.includes('e2e-follow.sh'), 'the scripts are where this test looks');
  const piped = names.flatMap((name) =>
    fs
      .readFileSync(path.join(SCRIPTS, name), 'utf8')
      .split('\n')
      .flatMap((line, index) => (/^[^#]*\|\s*grep\s+-[a-zA-Z]*q/.test(line) ? [`${name}:${index + 1}`] : [])),
  );
  assert.deepEqual(piped, [], 'keep the text in a variable and read it with grep -q ... <<<"$text"');
});
