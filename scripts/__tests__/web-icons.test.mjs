/**
 * The web's icons as the app's drawables (`scripts/sync-web-icons.mjs`): the conversion, and that every drawable the script
 * answers for is there and is one of its own. Whether they match the web's files today is `--check`, which needs that repo.
 */
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { drawable, fileOf, ICON_SOURCES, ICONS, pathOf, spaced, webIcons } from '../sync-web-icons.mjs';

const folder = fileURLToPath(new URL('../../app/src/main/res/drawable/', import.meta.url));

test('numbers that SVG lets run together are set apart, arc flags too', () => {
    assert.equal(spaced('M20 6 9 17l-5-5'), 'M20 6L9 17l-5 -5');
    assert.equal(spaced('m.5.5 1.5.5'), 'm.5 .5l1.5 .5');
    assert.equal(spaced('a1 1 0 011-1z'), 'a1 1 0 0 1 1 -1z');
});

test('a circle, a line and a rounded rectangle become paths', () => {
    assert.equal(pathOf('circle', { cx: '12', cy: '12', r: '7' }), 'M5 12a7 7 0 1 0 14 0a7 7 0 1 0 -14 0z');
    assert.equal(pathOf('line', { x1: '2', x2: '5', y1: '12', y2: '12' }), 'M2 12L5 12');
    assert.equal(
        pathOf('rect', { x: '14', y: '3', width: '5', height: '18', rx: '1' }),
        'M15 3h3a1 1 0 0 1 1 1v16a1 1 0 0 1 -1 1h-3a1 1 0 0 1 -1 -1v-16a1 1 0 0 1 1 -1z',
    );
});

test('an icon is drawn with the line the web draws, and filled only where it says so', () => {
    const xml = drawable('x', '<path d="M18 6 6 18"/><circle cx="1" cy="1" r=".5" fill="currentColor"/>');
    assert.equal(xml.match(/android:strokeWidth="1.8"/g).length, 2);
    assert.equal(xml.match(/android:fillColor="#FF000000"/g).length, 1);
});

test('the star comes with the favourites of the web, and the app also draws it filled', (t) => {
    const web = mkdtempSync(join(tmpdir(), 'web-icons-'));
    t.after(() => rmSync(web, { recursive: true, force: true }));
    mkdirSync(join(web, 'resources/js/routes'), { recursive: true });
    writeFileSync(join(web, 'resources/icons.json'), '{"x":"<path d=\\"M1 1\\"/>"}');
    for (const source of ICON_SOURCES) writeFileSync(join(web, source), 'const icons = {};\n');
    writeFileSync(join(web, 'resources/js/map-icons.ts'), "const icons = {\n    'eye-off': '<path d=\"M2 2\"/>',\n};\n");
    writeFileSync(join(web, 'resources/js/routes/favourites.ts'), "const icons = {\n    star: '<path d=\"M3 3\"/>',\n};\n");
    const all = webIcons(web);
    assert.equal(all.star, '<path d="M3 3"/>');
    assert.equal(all['star-filled'], all.star);
    assert.equal(all['eye-off'], '<path d="M2 2"/>');
    assert.match(drawable('star', all.star), /fillColor="#00000000"/);
    assert.match(drawable('star-filled', all['star-filled']), /The web's "star" [\s\S]*fillColor="#FF000000"/);
});

test('each icon of the list has its drawable, and no drawable of the web is left behind', () => {
    const there = readdirSync(folder).filter((name) => name.startsWith('ic_web_'));
    assert.deepEqual(there.sort(), ICONS.map(fileOf).sort());
    for (const name of there) assert.match(readFileSync(folder + name, 'utf8'), /Written by scripts\/sync-web-icons\.mjs/);
});
