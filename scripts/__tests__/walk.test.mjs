import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const WALK = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', 'walk.py');

/** What `scripts/walk.py --measure` says of one screen of 400 x 800 dp, a pixel a dp. */
function measured(...nodes) {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'walk-'));
  const whole = { box: [0, 0, 400, 800] };
  const kept = [whole, ...nodes].map((node) => ({ id: '', text: '', says: '', press: false, field: false, ...node }));
  fs.writeFileSync(path.join(folder, 'screen-phone.json'), JSON.stringify({ density: 160, nodes: kept }));
  const done = spawnSync('python3', ['-I', WALK, '--measure', folder], { encoding: 'utf8' });
  fs.rmSync(folder, { recursive: true });
  assert.equal(done.stderr, '');
  return { exit: done.status, lines: done.stdout.split('\n').filter(Boolean) };
}

const word = (text, box, more) => ({ text, box, ...more });

test('a tidy screen has nothing to say', () => {
  const said = measured(
    word('Precipitation', [16, 100, 120, 120]),
    word('Dry', [350, 100, 384, 120]),
    { id: 'map-record', press: true, box: [140, 700, 290, 748] },
    word('Record a trip', [165, 714, 265, 734]),
  );
  assert.deepEqual(said, { exit: 0, lines: [] });
});

test('words over each other and words that run into the edge of the screen are faults', () => {
  // The phone tells only the part of a word that is on the screen.
  const said = measured(word('Near the lake', [16, 100, 200, 120]), word('09:20', [180, 104, 230, 124]), word('Dry', [380, 300, 400, 320]));
  assert.equal(said.exit, 1);
  assert.match(said.lines[0], /^screen-phone: OVER {3}"Near the lake" and "09:20", 20\.0 x 16\.0 dp$/);
  assert.match(said.lines[1], /CUT {4}"Dry" reaches from 380\.0 to 400\.0 of 400\.0 dp/);
});

test('a field holds its own label', () => {
  assert.deepEqual(measured(word('Kari', [16, 100, 384, 180], { field: true }), word('Name', [16, 100, 60, 120])).lines, []);
});

test('words at a border, words that touch, edges that nearly meet and a low button are places to look, and no faults', () => {
  const said = measured(
    { id: 'route-follow', press: true, box: [100, 200, 300, 248] },
    word('Follow the route', [104, 214, 296, 234]),
    word('Total', [16, 300, 80, 320]),
    word('Mapped', [81, 300, 150, 320]),
    word('Routes', [28, 400, 90, 420]),
    word('Search', [32, 430, 90, 450]),
    { id: 'map-credits-button', press: true, box: [200, 600, 390, 630] },
  );
  assert.equal(said.exit, 0);
  const kinds = said.lines.map((line) => line.split(/\s+/)[1]);
  assert.deepEqual(kinds, ['EDGE', 'TIGHT', 'LINE', 'SMALL']);
});
