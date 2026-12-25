// What the pages How it works and About need from the server: the texts the website serves under js/info-pages/. The
// page modules are given their loaders; this file is the one of the two pages that makes a call. The texts and the
// question for the newest app are public, so no token and no cookie goes with them. The one call with a token asks for
// the server's version, for an admin.
import { parseSections } from './info-pages/info-pages.js';
import { mountHowPage as howPage } from './how-page.js';
import { mountAboutPage as aboutPage } from './about-page.js';
import { createDownloadNet, loadRelease as releaseOf } from './download.js';
import { withTimeout } from './fetch-timeout.js';
import { createAdminHealthNet } from './admin-health-net.js';

const HOW_SOURCE = 'js/info-pages/how-it-works.txt';
const ABOUT_SOURCE = 'js/info-pages/about.txt';
const NOTICES = 'js/info-pages/notices/';

// The text of one served file. A status that is not ok, or a call that fails or takes too long, rejects.
async function textOf(fetchFn, path) {
  const response = await fetchFn(path, withTimeout({ credentials: 'omit' }));
  if (!response.ok) throw new Error('info pages: a text is not served');
  return response.text();
}

export function mountHowPage({ root, document, fetchFn }) {
  const load = async () => parseSections(await textOf(fetchFn, HOW_SOURCE), 'web');
  return howPage({ root, document, load });
}

// The server's version tag, or null for every answer that holds none. A refusal signs nobody out.
async function versionOf(fetchFn, token) {
  const net = createAdminHealthNet({ baseUrl: '', fetchFn: (url, init) => fetchFn(url, withTimeout(init)) });
  const { status, body } = await net.getHealth(token);
  const good = status === 200 && body !== null && typeof body === 'object' && body.status === 'ok';
  return good && typeof body.git_tag === 'string' ? body.git_tag : null;
}

// The name a license file is served by, below the folder of the notices: one without an ending gets .txt.
export function servedNotice(file) {
  return file.slice(file.lastIndexOf('/') + 1).includes('.') ? file : `${file}.txt`;
}

export function mountAboutPage({ root, document, fetchFn, host, origin, getToken = () => null, isAdmin = false }) {
  const load = async () => parseSections(await textOf(fetchFn, ABOUT_SOURCE), 'web');
  const loadNotice = (file) => textOf(fetchFn, NOTICES + servedNotice(file));
  const releases = createDownloadNet({ baseUrl: '', fetchFn: (url, init) => fetchFn(url, withTimeout(init)) });
  const loadRelease = () => releaseOf(releases, origin);
  const token = isAdmin ? getToken() : null;
  const loadVersion = typeof token === 'string' && token !== '' ? () => versionOf(fetchFn, token) : null;
  return aboutPage({ root, document, host, load, loadNotice, loadVersion, loadRelease });
}
