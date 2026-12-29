#!/usr/bin/env node
/**
 * Print the highest versionCode ever RELEASED to Firebase App Distribution for
 * the given Android app ID(s).
 *
 *   node scripts/latest-release-version.mjs <appId> [<appId> ...]   -> e.g. "7"
 *
 * Why this exists: Android silently refuses to install an APK whose versionCode is
 * lower than the one already on the phone. Git is not the authority on what shipped;
 * Firebase App Distribution is. Reading the floor from Firebase before bumping
 * version.properties guarantees monotonic versionCode progression across machines.
 */
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const CONFIGSTORE = path.join(os.homedir(), '.config', 'configstore', 'firebase-tools.json');

export const TOKEN_EXPIRED = 'TOKEN_EXPIRED';

export function highestBuildVersion(releases) {
  let max = 0;
  for (const release of releases ?? []) {
    const value = Number.parseInt(release?.buildVersion, 10);
    if (Number.isFinite(value) && value > max) max = value;
  }
  return max;
}

/** Extract the numeric project identifier without echoing the app registration. */
export function projectNumberFromAppId(appId) {
  const parts = String(appId).split(':');
  if (parts.length < 3 || !/^\d+$/.test(parts[1])) {
    throw new Error('not a Firebase app id');
  }
  return parts[1];
}

export function readAccessToken(configPath = CONFIGSTORE) {
  let raw;
  try {
    raw = fs.readFileSync(configPath, 'utf8');
  } catch {
    throw new Error(`${TOKEN_EXPIRED}: missing Firebase credentials - run: firebase login`);
  }
  let token;
  try {
    token = JSON.parse(raw)?.tokens?.access_token;
  } catch {
    // JSON parser errors can include a snippet of the credentials file.
    throw new Error(`${TOKEN_EXPIRED}: unreadable Firebase credentials - run: firebase login`);
  }
  if (!token) {
    throw new Error(`${TOKEN_EXPIRED}: no Firebase access token - run: firebase login`);
  }
  return token;
}

export async function fetchAllReleases(appId, token, fetchImpl = globalThis.fetch) {
  const projectNumber = projectNumberFromAppId(appId);
  const base =
    `https://firebaseappdistribution.googleapis.com/v1/projects/${projectNumber}` +
    `/apps/${encodeURIComponent(appId)}/releases`;

  const releases = [];
  let pageToken = '';
  for (let page = 0; page < 100; page += 1) {
    const url = `${base}?pageSize=100${pageToken ? `&pageToken=${encodeURIComponent(pageToken)}` : ''}`;
    const response = await fetchImpl(url, { headers: { Authorization: `Bearer ${token}` } });
    if (response.status === 401 || response.status === 403) {
      throw new Error(`${TOKEN_EXPIRED}: Firebase returned ${response.status}`);
    }
    if (!response.ok) throw new Error(`Firebase App Distribution returned ${response.status}`);
    let body;
    try {
      body = await response.json();
    } catch {
      throw new Error('Firebase App Distribution returned invalid release data');
    }
    releases.push(...(body.releases ?? []));
    pageToken = body.nextPageToken ?? '';
    if (!pageToken) break;
  }
  return releases;
}

async function main(appIds) {
  if (appIds.length === 0) {
    throw new Error('usage: latest-release-version.mjs <appId> [<appId> ...]');
  }
  const token = readAccessToken();
  let max = 0;
  for (const appId of appIds) {
    max = Math.max(max, highestBuildVersion(await fetchAllReleases(appId, token)));
  }
  process.stdout.write(`${max}\n`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main(process.argv.slice(2)).catch((error) => {
    process.stderr.write(`${error.message}\n`);
    process.exit(1);
  });
}
