import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');

test('the emulator starts without sound, with a window and without', () => {
  const script = fs.readFileSync(path.join(REPO_ROOT, 'scripts', 'emu.sh'), 'utf8');
  const start = script.split('\n').find((line) => line.includes('"$EMULATOR" -avd "$avd"'));
  assert.ok(start, 'the line that starts the emulator is there');
  assert.match(start, /-no-audio/, 'a tap makes a click, and a sound device of the Mac that does not answer hangs the whole emulator');
});
