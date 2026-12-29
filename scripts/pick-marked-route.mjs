// Picks a marked route to follow in the emulator checks (scripts/e2e-routes.sh): a line near Oslo, short, that may be followed and whose
// name can be typed. Prints its id and name, and writes its line, "lat lon" a place, to the file it is given. The catalogue is public
// data (Kartverket's Turrutebasen); no person's track is read.
//
// With `branches` as the last word it is a route that branches instead, and the file has a walk along one of its lines
// to where it meets another, and on along that. Leaves with 3 where the backend cannot answer with such lines yet.
import { writeFileSync } from 'node:fs';

const [, , api, file, kind] = process.argv;
const branches = kind === 'branches';
const headers = { 'Content-Type': 'application/json', Accept: 'application/json' };
const searched = await fetch(`${api}/api/routes/search`, {
  method: 'POST',
  headers,
  body: JSON.stringify({ box: [10.6, 59.9, 10.9, 60.05], activities: ['walking'], limit: 100 }),
});
const { revision, results: routes } = await searched.json();
const named = new Map();
for (const route of routes ?? []) named.set(route.name, (named.get(route.name) ?? 0) + 1);

if (branches && !(routes ?? []).some((route) => route.follow_lines)) {
  console.error('the backend has no lines for a route that branches');
  process.exit(3);
}

/** The metres of a line, near enough to choose by. */
const metres = (line) =>
  line.slice(1).reduce((sum, [lon, lat], i) => {
    const [fromLon, fromLat] = line[i];
    return sum + Math.hypot((lon - fromLon) * Math.cos((lat * Math.PI) / 180), lat - fromLat) * 111_195;
  }, 0);

/** Along one line to its end, and from there along another that meets it there: some hundred metres of each. Null where none do. */
function walkOf(lines) {
  const ways = lines.flatMap((line) => [line, [...line].reverse()]).filter((line) => metres(line) > 150 && metres(line) < 900);
  for (const first of ways) {
    const end = first.at(-1);
    const next = ways.find((way) => String(way[0]) === String(end) && String(way.at(-1)) !== String(first[0]));
    if (next) return [...first, ...next.slice(1)];
  }
  return null;
}

for (const route of routes ?? []) {
  if (branches ? !route.follow_lines || route.shape !== 'network' : !route.follow || route.shape !== 'line') continue;
  if (route.length_m < 700 || route.length_m > (branches ? 20_000 : 2500)) continue;
  if (!/^[A-Za-z0-9 -]{5,40}$/.test(route.name ?? '') || named.get(route.name) !== 1) continue;
  const answer = await fetch(`${api}/api/routes/${route.id}/geometry?revision=${revision}`, { headers });
  if (!answer.ok) continue;
  const { line: one, lines } = await answer.json();
  const line = branches ? walkOf(lines) : one;
  if (!line) continue;
  writeFileSync(file, line.map(([lon, lat]) => `${lat} ${lon}\n`).join(''));
  console.log(`${route.id}\t${route.name}`);
  process.exit(0);
}
console.error(`no ${branches ? 'marked route that branches' : 'short marked line'} that may be followed was found near Oslo`);
process.exit(1);
