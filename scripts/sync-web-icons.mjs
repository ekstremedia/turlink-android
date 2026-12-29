#!/usr/bin/env node
/**
 * Convert the web project's Lucide icons to Android vector drawables. Only names in ICONS are generated.
 * Set TURLINK_WEB to override the sibling checkout. Run with --check to report differences without writing.
 * See app/src/main/assets/licences/Lucide-ISC.txt for attribution.
 */
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

/**
 * Drawn solid, as the web's walk bar draws them (`.map-pause svg { fill: currentColor }`) and the star of a favourite
 * (`.route-starred`).
 */
export const SOLID = ['pause', 'play', 'star-filled'];

/** A second drawing of one of the web's icons, under a name of the app's own: the web fills the same one by its style. */
export const VARIANTS = { 'star-filled': 'star' };

/** Where the web keeps the icons that are not in `resources/icons.json`, one `name: '<svg elements>',` a line. */
export const ICON_SOURCES = [
    'resources/js/map-icons.ts',
    'resources/js/camera-icons.ts',
    'resources/js/routes/favourites.ts',
    'resources/js/routes/panel-icons.ts',
];

export const ICONS = [
    'at-sign',
    'chart-spline',
    'chevron-down',
    'chevron-right',
    'cloud-rain',
    'contours',
    'download',
    'ellipsis',
    'eye',
    'eye-off',
    'flame',
    'footprints',
    'globe',
    'house',
    'info',
    'key-round',
    'layers',
    'list',
    'locate',
    'locate-fixed',
    'lock-keyhole',
    'log-in',
    'log-out',
    'mail',
    'maximize-2',
    'menu',
    'message-square',
    'minimize-2',
    'minus',
    'moon',
    'mountain',
    'mountain-snow',
    'pause',
    'pen-line',
    'pencil',
    'play',
    'plus',
    'power',
    'rockslide',
    'route',
    'scan',
    'scissors',
    'search',
    'share-2',
    'shield',
    'shield-check',
    'sliders-horizontal',
    'star',
    'star-filled',
    'sun',
    'trash-2',
    'triangle-alert',
    'user-plus',
    'user-round',
    'users',
    'waves',
    'x',
];

/** How many numbers each path command takes. In an arc the fourth and fifth are one-character flags. */
const TAKES = { m: 2, l: 2, h: 1, v: 1, c: 6, s: 4, q: 4, t: 2, a: 7, z: 0 };

/**
 * A path with every number apart. SVG lets them run together (`1-2`, `.5.5`, an arc's flags `01`), and Android's parser does
 * not read all of that, so the data is read the way SVG defines it and written out again.
 */
export function spaced(d) {
    const out = [];
    let at = 0;
    let command = '';
    const skip = () => {
        while (at < d.length && /[\s,]/.test(d[at])) at++;
    };
    const number = () => {
        skip();
        const found = /^[+-]?(\d+\.?\d*|\.\d+)(e[+-]?\d+)?/i.exec(d.slice(at));
        if (!found) throw new Error(`no number at ${at} of "${d}"`);
        at += found[0].length;
        return found[0];
    };
    const flag = () => {
        skip();
        if (d[at] !== '0' && d[at] !== '1') throw new Error(`no flag at ${at} of "${d}"`);
        return d[at++];
    };
    for (skip(); at < d.length; skip()) {
        if (/[a-z]/i.test(d[at])) command = d[at++];
        else if (command === 'm' || command === 'M') command = command === 'm' ? 'l' : 'L';
        const count = TAKES[command.toLowerCase()];
        if (count === undefined) throw new Error(`unknown command "${command}" in "${d}"`);
        const values = [];
        for (let i = 0; i < count; i++) values.push(command.toLowerCase() === 'a' && (i === 3 || i === 4) ? flag() : number());
        out.push(command + values.join(' '));
        if (count === 0) command = '';
    }
    return out.join('');
}

const round = (n) => Math.round(n * 1000) / 1000;

/** One SVG element of an icon as path data. */
export function pathOf(tag, a) {
    const n = (key, fallback = 0) => (a[key] === undefined ? fallback : Number(a[key]));
    if (tag === 'path') return spaced(a.d);
    if (tag === 'line') return spaced(`M${n('x1')} ${n('y1')}L${n('x2')} ${n('y2')}`);
    if (tag === 'circle') {
        const [cx, cy, r] = [n('cx'), n('cy'), n('r')];
        return spaced(`M${round(cx - r)} ${cy}a${r} ${r} 0 1 0 ${round(2 * r)} 0a${r} ${r} 0 1 0 ${round(-2 * r)} 0z`);
    }
    if (tag === 'rect') {
        const [x, y, w, h] = [n('x'), n('y'), n('width'), n('height')];
        const r = Math.min(n('rx', n('ry')), w / 2, h / 2);
        if (!r) return spaced(`M${x} ${y}h${w}v${h}h${-w}z`);
        const corner = (dx, dy) => `a${r} ${r} 0 0 1 ${dx} ${dy}`;
        const [flatW, flatH] = [round(w - 2 * r), round(h - 2 * r)];
        return spaced(
            `M${round(x + r)} ${y}h${flatW}${corner(r, r)}v${flatH}${corner(-r, r)}h${-flatW}${corner(-r, -r)}v${-flatH}${corner(r, -r)}z`,
        );
    }
    throw new Error(`an icon with a <${tag}> is not drawn by this script`);
}

/** The inner SVG of an icon as the drawable's `<path>` elements. An icon is drawn with a line; some parts are filled too. */
export function paths(svg, solid = false) {
    const elements = [...svg.matchAll(/<([a-z]+)\s([^>]*?)\/>/g)];
    if (elements.length === 0) throw new Error(`no element in "${svg}"`);
    return elements.map(([, tag, rest]) => {
        const attributes = Object.fromEntries([...rest.matchAll(/([\w-]+)="([^"]*)"/g)].map((m) => [m[1], m[2]]));
        const fill = solid || attributes.fill === 'currentColor' ? '#FF000000' : '#00000000';
        return [
            '    <path',
            `        android:pathData="${pathOf(tag, attributes)}"`,
            `        android:fillColor="${fill}"`,
            '        android:strokeColor="#FF000000"',
            '        android:strokeWidth="1.8"',
            '        android:strokeLineCap="round"',
            '        android:strokeLineJoin="round" />',
        ].join('\n');
    });
}

export const fileOf = (name) => `ic_web_${name.replaceAll('-', '_')}.xml`;

export function drawable(name, svg) {
    return `<?xml version="1.0" encoding="utf-8"?>
<!-- The web's "${VARIANTS[name] ?? name}" (Lucide, ISC). Written by scripts/sync-web-icons.mjs: do not edit. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
${paths(svg, SOLID.includes(name)).join('\n')}
</vector>
`;
}

/** The web's icons by name: the JSON every page ships, the sets of `ICON_SOURCES`, and the app's `VARIANTS` of them. */
export function webIcons(web) {
    const all = JSON.parse(readFileSync(join(web, 'resources/icons.json'), 'utf8'));
    for (const source of ICON_SOURCES) {
        const text = readFileSync(join(web, source), 'utf8');
        for (const [, quoted, bare, svg] of text.matchAll(/^ {4}(?:'([\w-]+)'|(\w+)):\s*'(<[^']*)',$/gm)) all[quoted ?? bare] = svg;
    }
    for (const [name, of] of Object.entries(VARIANTS)) all[name] = all[of];
    return all;
}

function main(check) {
    const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
    const checkouts = [root];
    if (statSync(join(root, '.git'), { throwIfNoEntry: false })?.isFile()) {
        const list = execFileSync('git', ['worktree', 'list', '--porcelain'], { cwd: root, encoding: 'utf8' });
        checkouts.push(list.split('\n')[0].slice('worktree '.length));
    }
    const siblings = checkouts.flatMap((dir) => [resolve(dir, '../turlink'), resolve(dir, '../turlink-web')]);
    const web = [process.env.TURLINK_WEB, ...siblings].find(
        (candidate) => candidate && existsSync(join(candidate, 'resources/icons.json')),
    );
    if (!web) {
        console.error('sync-web-icons: the web repo was not found (set TURLINK_WEB)');
        process.exit(2);
    }
    const all = webIcons(web);
    let stale = 0;
    for (const name of ICONS) {
        if (!all[name]) throw new Error(`sync-web-icons: the web has no icon "${name}"`);
        const file = join(root, 'app/src/main/res/drawable', fileOf(name));
        const text = drawable(name, all[name]);
        if (!check) writeFileSync(file, text);
        else if (!existsSync(file) || readFileSync(file, 'utf8') !== text) {
            console.error(`sync-web-icons: ${fileOf(name)} differs from the web's "${name}"; run scripts/sync-web-icons.mjs`);
            stale++;
        }
    }
    console.log(check ? `${ICONS.length - stale} of ${ICONS.length} icons as the web draws them` : `wrote ${ICONS.length} icons`);
    process.exit(stale ? 1 : 0);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    const args = process.argv.slice(2);
    if (args.length > 1 || (args.length === 1 && args[0] !== '--check')) {
        console.error('Usage: node scripts/sync-web-icons.mjs [--check]');
        process.exit(2);
    }
    main(args.length === 1);
}
