import assert from 'node:assert/strict';
import test from 'node:test';
import {
  TOKEN_EXPIRED,
  fetchAllReleases,
  highestBuildVersion,
  projectNumberFromAppId,
  readAccessToken,
} from '../latest-release-version.mjs';

test('highestBuildVersion finds maximum numeric buildVersion and ignores malformed values', () => {
  assert.equal(highestBuildVersion([]), 0);
  assert.equal(highestBuildVersion(null), 0);
  assert.equal(
    highestBuildVersion([
      { buildVersion: '3' },
      { buildVersion: '12' },
      { buildVersion: 'not-a-number' },
      { buildVersion: '7' },
      {},
    ]),
    12,
  );
});

test('projectNumberFromAppId extracts numeric project number and rejects bad ids', () => {
  assert.equal(
    projectNumberFromAppId('1:12345:android:abc123'),
    '12345',
  );
  assert.throws(() => projectNumberFromAppId('bad-app-id'), /not a Firebase app id/);
});

test('fetchAllReleases paginates across pages and tags 401/403 with TOKEN_EXPIRED', async () => {
  const calls = [];
  const fakeFetch = async (url) => {
    calls.push(url);
    if (!url.includes('pageToken=')) {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          releases: [{ buildVersion: '4' }],
          nextPageToken: 'page-2',
        }),
      };
    }
    return {
      ok: true,
      status: 200,
      json: async () => ({
        releases: [{ buildVersion: '9' }],
      }),
    };
  };

  const releases = await fetchAllReleases(
    '1:12345:android:abc123',
    'fake-token',
    fakeFetch,
  );
  assert.equal(calls.length, 2);
  assert.equal(highestBuildVersion(releases), 9);

  await assert.rejects(
    () =>
      fetchAllReleases('1:12345:android:abc123', 'expired', async () => ({
        ok: false,
        status: 401,
        text: async () => 'Unauthorized',
      })),
    new RegExp(TOKEN_EXPIRED),
  );
});

test('failed requests keep app identifiers and response bodies out of diagnostics', async () => {
  for (const status of [403, 500]) {
    await assert.rejects(
      () => fetchAllReleases('1:12345:android:private', 'fake', async () => ({
        ok: false, status, text: async () => 'private response',
      })),
      (error) => error.message.includes(String(status)) && !error.message.includes('private'),
    );
  }
});

test('malformed Firebase replies and missing credentials keep private data out of errors', async () => {
  assert.throws(
    () => readAccessToken('/nonexistent/private-user/firebase-tools.json'),
    (error) => error.message.includes(TOKEN_EXPIRED) && !error.message.includes('private-user'),
  );
  await assert.rejects(
    () => fetchAllReleases('1:12345:android:fake', 'fake', async () => ({
      ok: true, status: 200, json: async () => { throw new SyntaxError('private response'); },
    })),
    /invalid release data$/,
  );
});
