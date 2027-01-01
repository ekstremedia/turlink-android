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

/** Exercise the emulator controls with a completely synthetic shell. */
function simulated(code) {
  const script = `
import runpy, subprocess, sys
def blocked(*args, **kwargs):
    raise AssertionError("A simulated walk must never run a subprocess")
subprocess.run = blocked
walk = runpy.run_path(sys.argv[1])['main'].__globals__
walk['time'].sleep = lambda seconds: None
commands = []
def shell(*args):
    request = ' '.join(args)
    commands.append(request)
    return {
        'wm size': 'Physical size: 1080x2424\\nOverride size: 960x2160',
        'wm density': 'Physical density: 420\\nOverride density: 440',
        'settings get system font_scale': '1.25',
        'settings get system user_rotation': '3',
        'cmd uimode night': 'Night mode: auto',
        'cmd window user-rotation': 'free',
    }.get(request, '')
walk['shell'] = shell
${code}
`;
  const done = spawnSync('python3', ['-I', '-c', script, WALK], { encoding: 'utf8' });
  assert.equal(done.status, 0, done.stderr);
}

test('the visual walk covers 200% type, narrow and wide tablets and both themes', () => {
  simulated(`
sizes = walk['SIZES']
assert sizes['letters']['letters'] == 2
for name in ('small', 'side', 'letters', 'tablet', 'wide'):
    assert sizes[name + '-dark'] == dict(sizes[name], dark=True)
assert not sizes['tablet'].get('side') and sizes['wide']['side']
for name, extent in [('tablet', 744), ('wide', 1112)]:
    pixels = sizes[name]['size'].split('x')
    assert int(pixels[int(bool(sizes[name].get('side')))]) * 160 / sizes[name]['density'] >= extent
`);
});

test('a failed walk restores the exact display overrides and automatic theme and rotation', () => {
  simulated(`
walk['SERIAL'] = 'emulator-5570'
def fail(hand):
    assert 'cmd window user-rotation lock 1' in commands
    commands.clear()
    raise RuntimeError('simulated failure')
walk['Walk'].finder = fail
sys.argv = ['walk.py', '--part', 'finder', '--size', 'wide-dark', '--out', '.']
try:
    walk['main']()
except RuntimeError as error:
    assert str(error) == 'simulated failure'
else:
    raise AssertionError('walk unexpectedly succeeded')
for expected in ('wm size 960x2160', 'wm density 440', 'settings put system font_scale 1.25',
                 'cmd uimode night auto', 'cmd window user-rotation lock 3', 'cmd window user-rotation free'):
    assert expected in commands, commands
`);
});

test('a swipe stays inside a visible side panel, clear of the map next to it', () => {
  simulated(`
walk['find'] = lambda tag: [30, 240, 330, 840] if tag == 'route-preview' else None
walk['Walk']('', 'side-dark').scroll('route-preview')
x1, y1, x2, y2, duration = map(int, commands[-1].split()[2:])
assert 30 < x1 == x2 < 330 and 240 < y2 < y1 < 840
`);
});

test('private screens are excluded from both normal and failure captures', () => {
  simulated(`
for node in ({'password': 'true'}, {'resource-id': 'account-field-password'}, {'resource-id': 'share-link'}):
    walk['screen'] = lambda: [node]
    hand = walk['Walk']('', 'phone')
    hand.picture = lambda path: blocked()
    assert not hand.look('map') and hand.missed == 1
`);
});

test('the map walk rejects a physical device before changing display settings', () => {
  simulated(`
walk['SERIAL'] = 'usb-test'
sys.argv = ['walk.py', '--part', 'map', '--size', 'phone']
try:
    walk['main']()
except SystemExit as result:
    assert result.code == 2
else:
    raise AssertionError('device was accepted')
assert commands == []
`);
});

test('Escape must leave both the opened route and its card before inspecting details again', () => {
  simulated(`
hand = walk['Walk']('', 'phone')
walk['find'] = lambda tag: tag in ('map-find', 'route-card')
seen = []
hand.look = lambda name, **opts: seen.append(name) or True
hand.tap = lambda tag: None
hand.miss = lambda name, why: seen.append('miss-' + name)
hand.card()
assert commands.count('input keyevent KEYCODE_ESCAPE') == 2
assert seen[-3:] == ['card-return', 'card-map', 'miss-card-map']
`);
});

test('a single route opens directly and Escape goes straight to the pre-press map', () => {
  simulated(`
hand = walk['Walk']('', 'phone')
walk['find'] = lambda tag: tag == 'map-find' or (tag == 'route-preview' and 'input keyevent KEYCODE_ESCAPE' not in commands)
seen = []
hand.look = lambda name, **opts: seen.append(name) or True
hand.tap = lambda tag: seen.append(tag)
hand.details = lambda name: seen.append('details-' + name)
hand.card()
assert commands.count('input keyevent KEYCODE_ESCAPE') == 1
assert seen == ['direct-open', 'direct-map', 'details-direct-open', 'map-finder-close']
`);
});

test('a personal walk chosen from a comparison list needs no second tap on a title', () => {
  simulated(`
hand = walk['Walk']('', 'phone')
seen = []
walk['find'] = lambda tag: tag in ('map-find', 'route-pages') or (tag == 'map-review-title' and 'route-choice-1' in seen)
hand.look = lambda name, *args, **opts: seen.append(name) or True
hand.tap = lambda tag: seen.append(tag)
hand.card()
assert 'route-preview-title' not in seen
assert seen[-3:] == ['route-choice-1', 'card-review', 'map-review-close']
`);
});
