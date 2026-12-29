#!/usr/bin/env node
// Fails when a function of the app needs more of the phone's registers than the build tool can be trusted with.
//
// D8, which turns Kotlin's code into the phone's, mixes values up in a debug build's function that needs more than 255 of them: a condition
// then reads another value than the one that is written, and nothing says so but, with luck, a VerifyError when the screen opens. It happened to
// `MapPaneLayer` (docs/decisions.md, D91). A function that comes near is split: what is inside an inlined `Box`, `Row` or `Column`
// counts as the function's own.
//
//   node scripts/check-registers.mjs app/build/outputs/apk/debug/app-debug.apk
import { execFileSync } from 'node:child_process';
import { existsSync, realpathSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

/** Some way under 255, so that a small change does not turn the build red. */
export const MOST = 240;

/** Every function with code in a dex file, with the registers it needs (the "Dalvik executable format" of source.android.com). */
export function functionsOf(dex) {
  const u32 = (at) => dex.readUInt32LE(at);
  let at = 0;
  const uleb = () => {
    let value = 0;
    for (let shift = 0; ; shift += 7) {
      const byte = dex[at++];
      value += (byte & 0x7f) * 2 ** shift;
      if (byte < 0x80) return value;
    }
  };
  const [strings, types, methods, classes, classesAt] = [u32(0x3c), u32(0x44), u32(0x5c), u32(0x60), u32(0x64)];
  const text = (n) => {
    at = u32(strings + n * 4);
    uleb();
    return dex.toString('utf8', at, dex.indexOf(0, at));
  };
  const found = [];
  for (let n = 0; n < classes; n++) {
    const data = u32(classesAt + n * 32 + 24);
    if (data === 0) continue;
    at = data;
    const [statics, fields, direct, virtual] = [uleb(), uleb(), uleb(), uleb()];
    for (let i = 0; i < (statics + fields) * 2; i++) uleb();
    for (const many of [direct, virtual]) {
      for (let i = 0, method = 0; i < many; i++) {
        method += uleb();
        uleb();
        const code = uleb();
        if (code === 0) continue;
        const next = at;
        const id = methods + method * 8;
        const owner = text(u32(types + dex.readUInt16LE(id) * 4)).slice(1, -1).replaceAll('/', '.');
        found.push({ name: `${owner}.${text(u32(id + 4))}`, registers: dex.readUInt16LE(code) });
        at = next;
      }
    }
  }
  return found;
}

/** The functions of an app's APK that need more than `most`, the largest first. */
export function tooLarge(functions, most = MOST) {
  return functions.filter((one) => one.registers > most).sort((a, b) => b.registers - a.registers);
}

function functionsIn(apk) {
  const names = execFileSync('unzip', ['-Z1', apk], { encoding: 'utf8', maxBuffer: 1 << 26 }).split('\n');
  const parts = names.filter((name) => /^classes\d*\.dex$/.test(name));
  if (parts.length === 0) throw new Error(`${apk} holds no code`);
  return parts.flatMap((name) => functionsOf(execFileSync('unzip', ['-p', apk, name], { maxBuffer: 1 << 28 })));
}

if (process.argv[1] && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const apk = process.argv[2] ?? 'app/build/outputs/apk/debug/app-debug.apk';
  if (!existsSync(apk)) {
    console.error(`check-registers: there is no ${apk}. Build it first (./gradlew assembleDebug).`);
    process.exit(2);
  }
  const functions = functionsIn(apk);
  const large = tooLarge(functions);
  for (const { name, registers } of large) console.error(`check-registers: ${name} needs ${registers} registers, and ${MOST} is the most. Split it.`);
  if (large.length > 0) process.exit(1);
  const most = functions.reduce((a, b) => (b.registers > a.registers ? b : a));
  console.log(`check-registers: ${functions.length} functions, the largest ${most.name} with ${most.registers} of ${MOST} registers`);
}
