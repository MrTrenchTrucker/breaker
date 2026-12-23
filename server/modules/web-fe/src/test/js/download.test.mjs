import test from 'node:test';
import assert from 'node:assert/strict';
import {
  MESSAGES, createDownloadNet, loadRelease, readManifest, releaseLink,
} from '../../main/resources/web/js/download.js';

const ORIGIN = 'http://breaker.lan:8080';
const SHA = 'ab'.repeat(32);

function manifest(body = {}) {
  return {
    status: 200,
    body: {
      version: '0.1.0',
      version_code: 2,
      apk_url: ORIGIN + '/releases/0.1.0-2/breaker.apk',
      sha256: SHA,
      signature: 'sig',
      notes: 'First release',
      ...body,
    },
  };
}

test('latest makes the one GET with no cookies, no cache, no token and no body', async () => {
  const calls = [];
  const fetchFn = function (url, init) {
    calls.push({ url, init, self: this });
    return Promise.resolve({ status: 200, json: async () => ({ version: 'x' }) });
  };
  const answer = await createDownloadNet({ baseUrl: '', fetchFn }).latest();
  assert.deepEqual(answer, { status: 200, body: { version: 'x' } });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].self, undefined);
  assert.equal(calls[0].url, '/v1/updates/latest.json');
  assert.deepEqual(calls[0].init, { method: 'GET', credentials: 'omit', cache: 'no-store' });
});

test('latest answers a null body when the text is not JSON', async () => {
  const fetchFn = async () => ({ status: 503, json: async () => { throw new SyntaxError('x'); } });
  assert.deepEqual(await createDownloadNet({ baseUrl: '', fetchFn }).latest(), { status: 503, body: null });
});

test('the release scripts form of apk_url, absolute on this site, becomes a same-site path', () => {
  assert.equal(releaseLink(ORIGIN + '/releases/0.1.0-2/breaker.apk', ORIGIN), '/releases/0.1.0-2/breaker.apk');
});

test('a root-relative apk_url under /releases/ is kept, whatever the file name', () => {
  assert.equal(releaseLink('/releases/0.1.0/Breaker.apk', ORIGIN), '/releases/0.1.0/Breaker.apk');
  assert.equal(releaseLink('/releases/x', ORIGIN), '/releases/x');
});

test('an apk_url on another site, another scheme or outside /releases/ gives no link', () => {
  for (const url of [
    'http://elsewhere.example/releases/a/breaker.apk',
    'https://breaker.lan:8080/releases/a/breaker.apk',
    'http://breaker.lan:9090/releases/a/breaker.apk',
    '//elsewhere.example/releases/a/breaker.apk',
    'javascript:alert(1)',
    'data:text/html,hi',
    '/v1/updates/latest.json',
    '/releases/',
    '/releasesx/a.apk',
    '/releases/../signin.html',
    '/releases/%2e%2e/signin.html',
    '/releases/a\\..\\b',
    'http://user:pw@breaker.lan:8080/releases/a/breaker.apk',
    'x'.repeat(3000),
    '',
    null,
    42,
  ]) {
    assert.equal(releaseLink(url, ORIGIN), null, String(url));
  }
});

test('a good manifest reads as a release with its version, notes, lowercase SHA-256 and link', () => {
  const read = readManifest(manifest({ sha256: SHA.toUpperCase() }), ORIGIN);
  assert.deepEqual(read, {
    kind: 'release', version: '0.1.0', notes: 'First release', sha256: SHA, link: '/releases/0.1.0-2/breaker.apk',
  });
});

test('a manifest whose apk_url is refused still shows the release, with no link', () => {
  const read = readManifest(manifest({ apk_url: 'http://elsewhere.example/a.apk' }), ORIGIN);
  assert.equal(read.kind, 'release');
  assert.equal(read.link, null);
});

test('a 404 is no release yet', () => {
  assert.deepEqual(readManifest({ status: 404, body: null }, ORIGIN), { kind: 'none' });
});

test('any other status, or a bad field, is failed', () => {
  for (const answer of [
    { status: 503, body: null },
    { status: 200, body: null },
    { status: 200, body: 'text' },
    manifest({ sha256: 'ab' }),
    manifest({ sha256: 'zz'.repeat(32) }),
    manifest({ version: '' }),
    manifest({ version: 3 }),
    manifest({ notes: null }),
    manifest({ notes: 'n'.repeat(2001) }),
    null,
  ]) {
    assert.deepEqual(readManifest(answer, ORIGIN), { kind: 'failed' }, JSON.stringify(answer));
  }
});

test('loadRelease turns a rejected call into failed, never a throw', async () => {
  assert.deepEqual(await loadRelease({ latest: async () => { throw new Error('offline'); } }, ORIGIN), { kind: 'failed' });
  assert.equal((await loadRelease({ latest: async () => manifest() }, ORIGIN)).kind, 'release');
});

test('every message is one plain sentence', () => {
  for (const text of Object.values(MESSAGES)) assert.match(text, /^[A-Z][^<>]*\.$/);
});

test('a fetch answer of 404 reads as no release, and the none sentence is the exact text', async () => {
  const fetchFn = async () => ({ status: 404, json: async () => { throw new SyntaxError('x'); } });
  const answer = await createDownloadNet({ baseUrl: '', fetchFn }).latest();
  assert.deepEqual(readManifest(answer, ORIGIN), { kind: 'none' }, 'download.js: a 404 answer is not read as kind none');
  assert.equal(
    MESSAGES.none,
    'The app is not published on this server yet. Ask the server\'s owner.',
    'download.js: MESSAGES.none is not the exact none sentence',
  );
});

test('a fetch answer of 200 with a manifest reads as a release with its link and lowercase SHA-256', async () => {
  const fetchFn = async () => ({ status: 200, json: async () => manifest().body });
  const answer = await createDownloadNet({ baseUrl: '', fetchFn }).latest();
  assert.deepEqual(readManifest(answer, ORIGIN), {
    kind: 'release', version: '0.1.0', notes: 'First release', sha256: SHA, link: '/releases/0.1.0-2/breaker.apk',
  }, 'download.js: a 200 manifest answer is not read as a release with its link');
});

test('an https page origin keeps a same-origin https link that has no port', () => {
  const HTTPS_ORIGIN = 'https://breaker.example';
  assert.equal(releaseLink(HTTPS_ORIGIN + '/releases/1.0.0-100/breaker.apk', HTTPS_ORIGIN), '/releases/1.0.0-100/breaker.apk');
  assert.equal(
    readManifest(manifest({ apk_url: HTTPS_ORIGIN + '/releases/1.0.0-100/breaker.apk' }), HTTPS_ORIGIN).link,
    '/releases/1.0.0-100/breaker.apk',
  );
});

test('an https page origin refuses a link on the bind address over http', () => {
  const HTTPS_ORIGIN = 'https://breaker.example';
  for (const url of [
    'http://bind-host.example:8080/releases/1.0.0-100/breaker.apk',
    'http://bind-host.example/releases/1.0.0-100/breaker.apk',
    'https://breaker.example:8443/releases/1.0.0-100/breaker.apk',
  ]) {
    assert.equal(releaseLink(url, HTTPS_ORIGIN), null, url);
  }
  assert.equal(
    readManifest(manifest({ apk_url: 'http://bind-host.example:8080/releases/1.0.0-100/breaker.apk' }), HTTPS_ORIGIN).link,
    null,
  );
});
