// App download: the one call to the public update manifest, GET /v1/updates/latest.json (no session, no cookies,
// no cache, no body), and the strict read of its answer. No DOM. The APK link is offered only when the manifest's
// apk_url resolves to this same site under /releases/; the SHA-256 is shown so a person can check the file.

import { withTimeout } from './fetch-timeout.js';

export const MESSAGES = Object.freeze({
  loading: 'Checking for the latest app release.',
  none: 'The app is not published on this server yet. Ask the server\'s owner.',
  failed: 'The release information could not be read, so try again later.',
  no_link: 'The release file is not hosted on this server, so no download link is shown.',
  check: 'Check the downloaded file against this SHA-256 before you install it.',
});

const RELEASES = '/releases/';
const SHA256_RE = /^[0-9a-fA-F]{64}$/;
const TEXT_CAP = 2000;

export function createDownloadNet({ baseUrl, fetchFn }) {
  async function latest() {
    const response = await fetchFn(`${baseUrl}/v1/updates/latest.json`, {
      method: 'GET',
      credentials: 'omit',
      cache: 'no-store',
    });
    let body = null;
    try {
      body = await response.json();
    } catch {
      body = null;
    }
    return { status: response.status, body };
  }
  return { latest };
}

function plainText(value) {
  return typeof value === 'string' && value.length <= TEXT_CAP ? value : null;
}

// The download link for an apk_url, or null. The address is resolved against the page's origin; it is kept only
// when it is on that same origin (so any other scheme is refused too), with no user part, and its path is under /releases/ with no dot
// segment (checked on the raw text too, because the URL parser folds them away).
export function releaseLink(apkUrl, origin) {
  if (typeof apkUrl !== 'string' || typeof origin !== 'string' || apkUrl.length > TEXT_CAP) return null;
  if (apkUrl.includes('\\') || /(^|\/)\.\.?(\/|$)/.test(apkUrl) || /%2e/i.test(apkUrl)) return null;
  let url;
  try {
    url = new URL(apkUrl, origin);
  } catch {
    return null;
  }
  if (url.origin !== origin || url.username !== '' || url.password !== '') return null;
  if (!url.pathname.startsWith(RELEASES) || url.pathname.length <= RELEASES.length) return null;
  return url.pathname + url.search;
}

// The manifest answer read for the page: { kind: 'release', version, notes, sha256, link } where link may be null,
// { kind: 'none' } for no release yet, or { kind: 'failed' } for anything else.
export function readManifest(answer, origin) {
  const status = answer !== null && typeof answer === 'object' ? answer.status : undefined;
  if (status === 404) return { kind: 'none' };
  const body = status === 200 && answer.body !== null && typeof answer.body === 'object' ? answer.body : null;
  if (body === null) return { kind: 'failed' };
  const version = plainText(body.version);
  const notes = plainText(body.notes);
  const sha256 = typeof body.sha256 === 'string' && SHA256_RE.test(body.sha256) ? body.sha256.toLowerCase() : null;
  if (version === null || version.trim() === '' || notes === null || sha256 === null) return { kind: 'failed' };
  return { kind: 'release', version, notes, sha256, link: releaseLink(body.apk_url, origin) };
}

// Loads and reads the manifest; a rejected call is the failed answer, never a throw.
export async function loadRelease(net, origin) {
  try {
    return readManifest(await net.latest(), origin);
  } catch {
    return { kind: 'failed' };
  }
}

// The page's one load-time check: a GET of the manifest with the timeout and no session header. Any answer but a
// good release (404, other status, a bad body, a throw, a timeout) hides the given elements; null entries are skipped.
export async function hideWithoutRelease(fetchFn, origin, elements) {
  const net = createDownloadNet({ baseUrl: '', fetchFn: (url, init) => fetchFn(url, withTimeout(init)) });
  const release = await loadRelease(net, origin);
  if (release.kind === 'release') return;
  for (const element of elements) if (element !== null) element.hidden = true;
}
