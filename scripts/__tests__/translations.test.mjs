import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const RES_DIR = path.join(REPO_ROOT, 'app', 'src', 'main', 'res');
const LOCALES = ['nb', 'nn', 'en', 'es'];

// The plural categories (CLDR) each language must write, as Android's lint ("MissingQuantity") wants them. Spanish has a
// category for millions ("many") that is spelled out the same as "other".
const QUANTITIES = {
  nb: ['one', 'other'],
  nn: ['one', 'other'],
  en: ['one', 'other'],
  es: ['many', 'one', 'other'],
};

/** Reads the <string> and <plurals> elements of one strings.xml text. `label` names the file in a failure. */
function parseStringsText(xml, label) {
  const entries = new Map();
  const nonTranslatable = new Set();
  const plurals = new Map();
  const pattern = /<string\s+([^>]+)>([\s\S]*?)<\/string>/g;
  let match;
  while ((match = pattern.exec(xml)) !== null) {
    const attrs = match[1];
    const value = match[2].trim();
    const nameMatch = attrs.match(/\bname="([^"]+)"/);
    assert.ok(nameMatch, `Missing name attribute in ${label}: ${attrs}`);
    const name = nameMatch[1];
    assert.ok(!entries.has(name), `Duplicate string key "${name}" in ${label}`);
    const isNonTranslatable = /\btranslatable="false"/.test(attrs);
    if (isNonTranslatable) {
      nonTranslatable.add(name);
    } else {
      entries.set(name, value);
    }
  }
  const pluralPattern = /<plurals\s+([^>]+)>([\s\S]*?)<\/plurals>/g;
  while ((match = pluralPattern.exec(xml)) !== null) {
    const nameMatch = match[1].match(/\bname="([^"]+)"/);
    assert.ok(nameMatch, `Missing name attribute in ${label}: ${match[1]}`);
    const name = nameMatch[1];
    assert.ok(!entries.has(name) && !plurals.has(name), `Duplicate string key "${name}" in ${label}`);
    const items = new Map();
    for (const item of match[2].matchAll(/<item\s+quantity="([^"]+)"\s*>([\s\S]*?)<\/item>/g)) {
      assert.ok(!items.has(item[1]), `Duplicate quantity "${item[1]}" in plurals "${name}" in ${label}`);
      items.set(item[1], item[2].trim());
    }
    plurals.set(name, items);
  }
  return { entries, nonTranslatable, plurals };
}

function parseStringsXml(filePath) {
  return parseStringsText(fs.readFileSync(filePath, 'utf8'), filePath);
}

function placeholders(text) {
  return (text.match(/%\d+\$[a-zA-Z]/g) ?? []).sort().join(',');
}

test('locales_config.xml declares nb, nn, en, and es', () => {
  const localeConfig = fs.readFileSync(path.join(RES_DIR, 'xml', 'locales_config.xml'), 'utf8');
  const declared = [...localeConfig.matchAll(/android:name="([^"]+)"/g)].map((m) => m[1]);
  assert.deepEqual(declared, LOCALES);
});

test('every translatable string exists with matching placeholders in nb, nn, en, and es', () => {
  const base = parseStringsXml(path.join(RES_DIR, 'values', 'strings.xml'));
  assert.ok(base.entries.size > 0, 'Expected translatable strings in values/strings.xml');

  for (const locale of LOCALES) {
    const filePath = path.join(RES_DIR, `values-${locale}`, 'strings.xml');
    assert.ok(fs.existsSync(filePath), `Missing translation file: ${filePath}`);
    const parsed = parseStringsXml(filePath);

    for (const forbidden of base.nonTranslatable) {
      assert.ok(
        !parsed.entries.has(forbidden) && !parsed.nonTranslatable.has(forbidden),
        `values-${locale}/strings.xml must not repeat translatable="false" key "${forbidden}"`,
      );
    }

    for (const [key, baseValue] of base.entries) {
      assert.ok(
        parsed.entries.has(key),
        `Missing key "${key}" in values-${locale}/strings.xml`,
      );
      const translated = parsed.entries.get(key);
      assert.ok(
        translated.length > 0,
        `Empty translation for "${key}" in values-${locale}/strings.xml`,
      );
      assert.equal(
        placeholders(translated),
        placeholders(baseValue),
        `Placeholder mismatch for "${key}" in values-${locale}/strings.xml`,
      );
    }

    for (const extraKey of parsed.entries.keys()) {
      assert.ok(
        base.entries.has(extraKey),
        `Unexpected extra key "${extraKey}" in values-${locale}/strings.xml (missing from values/strings.xml)`,
      );
    }
  }
});

test('every plurals element exists in nb, nn, en, and es with the quantities the language needs and the same placeholders', () => {
  const base = parseStringsXml(path.join(RES_DIR, 'values', 'strings.xml'));
  assert.ok(base.plurals.size > 0, 'Expected <plurals> in values/strings.xml');
  const files = [
    ['nb', 'values', base],
    ...LOCALES.map((l) => [l, `values-${l}`, parseStringsXml(path.join(RES_DIR, `values-${l}`, 'strings.xml'))]),
  ];

  for (const [locale, dir, parsed] of files) {
    assert.deepEqual(
      [...parsed.plurals.keys()].sort(),
      [...base.plurals.keys()].sort(),
      `The plurals of ${dir}/strings.xml differ from values/strings.xml`,
    );
    for (const [name, items] of parsed.plurals) {
      assert.deepEqual([...items.keys()].sort(), QUANTITIES[locale], `Quantities of plurals "${name}" in ${dir}`);
      const wanted = placeholders(base.plurals.get(name).get('other'));
      for (const [quantity, text] of items) {
        assert.ok(text.length > 0, `Empty "${quantity}" in plurals "${name}" in ${dir}`);
        // Every form writes the number: the call site passes it as the format argument whichever form is picked.
        assert.equal(placeholders(text), wanted, `Placeholder mismatch in "${quantity}" of plurals "${name}" in ${dir}`);
      }
    }
  }
});

test('the plural parser sees the quantities and refuses a duplicate name or quantity', () => {
  const xml = `<resources>
    <string name="a">x %1$d</string>
    <plurals name="p"><item quantity="one">%1$d one</item><item quantity="other">%1$d other</item></plurals>
  </resources>`;
  const parsed = parseStringsText(xml, 'inline');
  assert.deepEqual([...parsed.plurals.get('p').entries()], [['one', '%1$d one'], ['other', '%1$d other']]);
  assert.deepEqual([...parsed.entries.keys()], ['a']);
  assert.throws(
    () => parseStringsText(xml.replace('<string name="a"', '<string name="p"'), 'inline'),
    /Duplicate string key "p"/,
  );
  assert.throws(
    () => parseStringsText('<plurals name="q"><item quantity="one">a</item><item quantity="one">b</item></plurals>', 'inline'),
    /Duplicate quantity "one"/,
  );
});

test('values/strings.xml default matches values-nb/strings.xml', () => {
  const base = parseStringsXml(path.join(RES_DIR, 'values', 'strings.xml'));
  const nb = parseStringsXml(path.join(RES_DIR, 'values-nb', 'strings.xml'));
  assert.deepEqual([...base.entries.entries()], [...nb.entries.entries()]);
  const flat = (parsed) => [...parsed.plurals.entries()].map(([name, items]) => [name, [...items.entries()]]);
  assert.deepEqual(flat(base), flat(nb));
});

test('the link introduction explains who can see the name and forward the link in every language', () => {
  const wording = {
    nb: ['Alle med lenken', 'navnet ditt', 'sende lenken videre'],
    nn: ['Alle med lenka', 'namnet ditt', 'sende lenka vidare'],
    en: ['Anyone with the link', 'your name', 'forward the link'],
    es: ['Cualquiera con el enlace', 'tu nombre', 'reenviar el enlace'],
  };
  for (const locale of LOCALES) {
    const file = path.join(RES_DIR, `values-${locale}`, 'strings.xml');
    const text = parseStringsXml(file).entries.get('share_sheet_link_lead');
    for (const phrase of wording[locale]) assert.ok(text.includes(phrase), locale + ' ' + phrase);
  }
});
