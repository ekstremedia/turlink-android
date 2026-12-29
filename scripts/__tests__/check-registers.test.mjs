/** No function of the app needs more registers than the build tool can be trusted with (D91). */
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { functionsOf, MOST, tooLarge } from '../check-registers.mjs';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const read = (name) => fs.readFileSync(path.join(REPO_ROOT, name), 'utf8');

/** A dex file with one class, whose functions need as many registers as `functions` says; null is one without code. */
function dex(functions) {
  const file = Buffer.alloc(4096);
  const names = ['Lno/turlink/app/Made;', ...Object.keys(functions)];
  const [strings, types, methods, classes] = [0x70, 0x100, 0x140, 0x200];
  let at = 0x400;
  names.forEach((name, n) => {
    file.writeUInt32LE(at, strings + n * 4);
    file[at] = name.length;
    file.write(name, at + 1);
    at += name.length + 2;
  });
  file.writeUInt32LE(0, types);
  const codes = Object.values(functions).map((registers, n) => {
    file.writeUInt32LE(n + 1, methods + n * 8 + 4);
    if (registers === null) return 0;
    const code = 0x800 + n * 16;
    file.writeUInt16LE(registers, code);
    return code;
  });
  file.writeUInt32LE(0xc00, classes + 24);
  const uleb = (value) => (value < 0x80 ? [value] : [(value & 0x7f) | 0x80, ...uleb(value >> 7)]);
  // One static function, and the rest are virtual: the numbers of each list begin anew.
  const entries = codes.map((code, n) => [...uleb(n < 2 ? n : 1), ...uleb(0x19), ...uleb(code)]);
  Buffer.from([0, 0, 1, codes.length - 1, ...entries.flat()]).copy(file, 0xc00);
  for (const [where, value] of [[0x3c, strings], [0x44, types], [0x5c, methods], [0x60, 1], [0x64, classes]]) file.writeUInt32LE(value, where);
  return file;
}

test('every function with code is read with its name and its registers', () => {
  assert.deepEqual(functionsOf(dex({ small: 3, abstract: null, large: 300 })), [
    { name: 'no.turlink.app.Made.small', registers: 3 },
    { name: 'no.turlink.app.Made.large', registers: 300 },
  ]);
});

test('only what is over the limit is told of, the largest first', () => {
  const functions = [{ name: 'a', registers: MOST }, { name: 'b', registers: MOST + 1 }, { name: 'c', registers: 300 }];
  assert.deepEqual(tooLarge(functions).map((one) => one.name), ['c', 'b']);
  assert.ok(MOST < 255);
});

test('make verify checks the debug build, and a tester build is checked before it is sent out', () => {
  assert.match(read('Makefile'), /assembleDebug\n\tnode scripts\/check-registers\.mjs\n/);
  const dist = read('scripts/dist-android.sh');
  const check = dist.indexOf('node scripts/check-registers.mjs "$APK"');
  assert.ok(check > 0 && check < dist.indexOf('firebase appdistribution:distribute'));
});
