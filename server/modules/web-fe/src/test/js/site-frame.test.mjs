// The frame of the website: the header, the menu and the order of the Home page. The markup is read from index.html,
// the rules from the sheets, and the page runs on fakes, so a second logo, a control in the header or words that stay
// after a sign-out turn a named test red.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { bannerText, formatStamp, keyChangeText, PAGE_MESSAGES } from '../../main/resources/web/js/site-text.js';
import { createSeenDates } from '../../main/resources/web/js/seen-dates.js';
import { BOX_PUB, KEK, VERIFIER, loginAnswer, poisoned, saltAnswer, sessionText } from './signin-fixtures.mjs';
import { fakeDocument, fakeElement } from './site-dom-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');
const HTML = read('index.html');
const between = (start, end) => HTML.slice(HTML.indexOf(start), HTML.indexOf(end, HTML.indexOf(start)));
const HEADER = between('<header', '</header>');
const MENU = between('<nav id="site-nav"', '</nav>');
const HOME_VIEW = between('<section id="view-home"', '<section id="view-reset"');
const APP = HOME_VIEW.slice(0, HOME_VIEW.indexOf('<div class="paths">'));
const PATHS = HOME_VIEW.slice(HOME_VIEW.indexOf('<div class="paths">'));
const ids = (html) => [...html.matchAll(/\sid="([^"]+)"/g)].map((match) => match[1]);

// -- the header --

test('the header holds the menu button and the logo link and nothing else', () => {
  assert.deepEqual(ids(HEADER), ['nav-menu'], 'index.html: the header holds another control or line');
  assert.equal((HEADER.match(/<button/g) || []).length, 1, 'index.html: the header button count is not 1');
  assert.equal((HEADER.match(/<a /g) || []).length, 1, 'index.html: the header link count is not 1');
  const text = HEADER.replace(/<[^>]*>/g, '').trim();
  assert.equal(text, '', 'index.html: the header shows words');
});

test('the page carries the logo once for each colour scheme in the header and in the menu head', () => {
  const logos = [...HTML.matchAll(/<img[^>]*src="img\/breaker-logo-(light|dark)\.svg"[^>]*>/g)].map((match) => match[1]);
  assert.deepEqual(logos, ['light', 'dark', 'light', 'dark'], 'index.html: the page does not hold one logo pair in the header and one in the menu');
  assert.equal((HEADER.match(/<img/g) || []).length, 2, 'index.html: the logo pair is not in the header');
});

// -- the menu --

test('the menu head holds the logo of the header, the user name and the kept line', () => {
  const head = MENU.slice(MENU.indexOf('<div class="nav-head">'), MENU.indexOf('<div class="nav-rule"'));
  assert.match(head, /class="nav-logo"[\s\S]*brand-logo-light[\s\S]*brand-logo-dark[\s\S]*id="site-who"[\s\S]*id="site-kept"/,
    'index.html: the menu head is not logo, name, kept line');
});

test('the menu rows come in the settled order with one sign-out', () => {
  const items = MENU.slice(MENU.indexOf('<div class="nav-items">'));
  assert.deepEqual(ids(items),
    ['nav-home', 'nav-history', 'nav-settings', 'nav-how', 'nav-about', 'nav-signout', 'nav-devices', 'nav-download']);
  const divider = items.indexOf('class="nav-divider"');
  assert.ok(divider > items.indexOf('id="nav-signout"') && divider < items.indexOf('id="nav-devices"'),
    'index.html: the divider is not between Sign out and Devices');
  assert.equal(/id="nav-(logout|login)"/.test(HTML), false, 'index.html: a second sign-out or a Log In control is on the page');
});

// -- Home --

test('Home holds the parts of the app in the order of the app', () => {
  assert.deepEqual(ids(APP), ['view-home', 'home-app', 'status-title', 'speech-row', 'speech-dash', 'speech-value', 'server-value',
    'last-dictation-row', 'last-dictation-value', 'mic-card', 'mic-root', 'talk-line', 'transcript-card',
    'last-transcript-time', 'last-transcript', 'transcript-copy', 'home-notice']);
  assert.match(APP, /<h1 class="status-title" id="status-title">Breaker is on<\/h1>/);
  assert.match(APP, /<h2 class="talk-title">Tap to talk<\/h2>/);
  assert.match(APP, /<button id="transcript-copy" class="button button-primary" type="button">Copy<\/button>/);
  assert.match(APP, /<p id="home-notice" class="home-notice" role="status" aria-live="polite" hidden><\/p>/);
  assert.deepEqual([...APP.matchAll(/class="stripe (stripe-\d)"/g)].map((match) => match[1]), ['stripe-1', 'stripe-2', 'stripe-3']);
});

test('Home has no banner card, no app card and no switch', () => {
  assert.equal(/Your words, your rig|hero|download-card|Get the App/.test(HOME_VIEW), false, 'index.html: Home holds a card the app does not have');
  assert.equal(/role="switch"/.test(HOME_VIEW), false, 'index.html: Home holds a switch that switches nothing');
});

test('the parts of the app start hidden, so a signed-out page shows the sign-in card alone', () => {
  assert.match(APP, /<div id="home-app" class="home-app" hidden>/);
  assert.equal((PATHS.match(/<section/g) || []).length, 1, 'index.html: a second card sits beside the sign-in card');
  assert.match(PATHS, /<section id="login-card" class="card">/);
  assert.match(PATHS, /href="#reset"[\s\S]*href="#setup"/, 'index.html: the sign-in card lost one of its links');
});

test('every page holds one first heading, and Home one for each of its two faces', () => {
  const views = HTML.slice(HTML.indexOf('<main')).split(/<section id="view-/).slice(1);
  assert.equal(views.length, 9);
  // The scripts of How it works and About write the whole page, its heading too, so the markup holds an empty root.
  const written = views.filter((view) => /^(how|about)"/.test(view));
  assert.deepEqual(written.map((view) => view.slice(0, view.indexOf('</section>'))),
    ['how" class="view" hidden><div id="how-root"></div>', 'about" class="view" hidden><div id="about-root"></div>']);
  for (const view of views.slice(1).filter((one) => !written.includes(one))) assert.equal((view.match(/<h1[\s>]/g) || []).length, 1, 'index.html: heading count of view-' + view.slice(0, 12));
  for (const face of [APP, PATHS]) assert.equal((face.match(/<h1[\s>]/g) || []).length, 1, 'index.html: heading count of one face of Home');
});

test('the page links the microphone sheet and then the scale sheet, after every other sheet', () => {
  const sheets = [...HTML.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)].map((match) => match[1]);
  assert.deepEqual(sheets.slice(-2), ['css/mic-look.css', 'css/screen-scale.css']);
  assert.equal(new Set(sheets).size, sheets.length, 'index.html: a sheet is linked twice');
});

// -- the sizes of the header --

// The declarations of one selector over the frame sheets, outside media blocks; a later rule wins.
function look(selector) {
  const out = {};
  for (const path of ['css/site.css', 'css/chrome-look.css']) {
    const flat = read(path).replace(/\/\*[\s\S]*?\*\//g, '').replace(/@media[^{]*\{(?:[^{}]*\{[^{}]*\})*[^{}]*\}/g, '');
    for (const [, heads, body] of flat.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
      if (!heads.split(',').map((head) => head.trim()).includes(selector)) continue;
      for (const text of body.split(';')) {
        const colon = text.indexOf(':');
        if (colon > 0) out[text.slice(0, colon).trim()] = text.slice(colon + 1).replace(/\s+/g, ' ').trim();
      }
    }
  }
  return out;
}

test('the logo is 59.53 units high at every width and sits centred at the top of the bar row, as in the app', () => {
  assert.equal(look('.brand-logo').height, 'calc(48 * 640 / 516 * var(--u, 1px))');
  const brand = look('.brand');
  assert.equal(brand.left, '50%');
  assert.equal(brand.transform, 'translateX(-50%)');
  assert.equal(brand['align-items'], 'flex-start');
  assert.equal(brand.height, 'var(--touch-target-min)');
  for (const path of ['css/site.css', 'css/chrome-look.css']) {
    assert.equal((read(path).match(/\.brand-logo\s*\{[^}]*height/g) || []).length <= 1, true, path + ': the logo height changes with the width');
  }
});

test('the bar row and its rule keep the side gap of the app, and the rule has the stroke width', () => {
  const bar = look('.site-header');
  assert.equal(bar['border-bottom'], 'var(--stroke) solid var(--color-accent)');
  assert.equal(bar.padding, 'var(--space-l) 0 0');
  assert.equal(bar.width, 'calc(100% - 2 * var(--space-l))');
});

test('the menu sizes follow the screen unit', () => {
  assert.equal(look('.menu-bar').width, 'calc(22.67 * var(--u, 1px))');
  assert.equal(look('.menu-bar').height, 'calc(3.33 * var(--u, 1px))');
  assert.equal(look('.menu-button').gap, 'calc(4.67 * var(--u, 1px))');
  assert.equal(look('.nav-panel').width, 'min(266.667 * var(--u, 1px), 85vw)');
});

// -- the page --

const VIEWS = ['home', 'reset', 'setup', 'history', 'devices', 'settings', 'download', 'how', 'about'];

const STATUS_UP = { services: [{ name: 'sync-api', up: true }, { name: 'whisper-server', up: true }] };

async function openPage({ manifest = 404, loginBody = {}, statusBody = null, menu = false, seenDates, onCall = () => {} } = {}) {
  const doc = fakeDocument([...new Set(ids(HTML))]);
  const el = doc.elements;
  for (const [, id] of HTML.matchAll(/<[^>]*\sid="([^"]+)"[^>]*\shidden[^>]*>/g)) el[id].hidden = true;
  if (menu) {
    const classes = new Set();
    el['site-nav'].classList = { add: (name) => classes.add(name), remove: (name) => classes.delete(name), contains: (name) => classes.has(name) };
    doc.addEventListener = () => {};
  } else delete el['nav-menu'];
  doc.documentElement = { setAttribute() {}, getAttribute() { return null; }, removeAttribute() {} };
  globalThis.document = doc;
  globalThis.localStorage = poisoned('localStorage');
  globalThis.sessionStorage = poisoned('sessionStorage');
  const win = { isSecureContext: true, listeners: [], addEventListener(type, fn) { win.listeners.push({ type, fn }); } };
  const location = { hash: '', origin: 'http://page.test:8080', host: 'page.test:8080' };
  const history = { replaceState(state, unused, url) { location.hash = url; } };
  const reply = (status, body) => ({ status, headers: { get: () => null }, json: async () => body, text: async () => '' });
  const fetch = async (url, init) => {
    onCall(url, init);
    if (url === '/v1/status') return reply(200, statusBody);
    if (url === '/v1/auth/salt') return reply(200, saltAnswer().body);
    if (url === '/v1/auth/login') return reply(200, { ...loginAnswer().body, ...loginBody });
    if (url === '/v1/sync/pending-sealed') return reply(200, []);
    if (url === '/v1/updates/latest.json') return reply(manifest, null);
    return reply(204, null);
  };
  const crypto = {
    available: true,
    derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }),
    boxPublicKey: async () => new Uint8Array(BOX_PUB),
  };
  const mic = [];
  const fill = (root) => { root.appendChild(fakeElement('div')); return { load: async () => {} }; };
  const mounts = {
    register: fill, reset: fill, transcriptions: fill, devices: fill, download: fill, settings: fill, settingsSections: fill,
    admin: () => ({ refreshStatus: async () => {} }),
    mic: (root, deps) => { mic.push(deps); fill(root); return { dispose() {} }; },
  };
  initSitePage({ document: doc, window: win, location, history, fetch, crypto, clipboard: { writeText: async () => {} }, mounts, seenDates });
  const flush = () => new Promise((resolve) => setImmediate(resolve));
  await flush();
  return {
    el, mic, flush,
    fire: (type, event = {}) => { for (const l of win.listeners) if (l.type === type) l.fn(event); },
    goTo: async (hash) => { location.hash = hash; for (const l of win.listeners) if (l.type === 'hashchange') l.fn(); await flush(); },
    shown: () => VIEWS.filter((name) => !el['view-' + name].hidden),
    signIn: async () => {
      el['login-username'].value = 'account one';
      el['login-password'].value = 'typed sample text';
      await el['login-form'].fire('submit');
      await flush();
    },
  };
}

test('signed out, Home shows the sign-in card alone; signed in, the parts of the app alone', async () => {
  const page = await openPage();
  assert.equal(page.el['home-app'].hidden, true, 'the parts of the app show while signed out');
  assert.equal(page.el['login-card'].hidden, false);
  await page.signIn();
  assert.equal(page.el['home-app'].hidden, false, 'the parts of the app stay hidden after a sign-in');
  assert.equal(page.el['login-card'].hidden, true);
  assert.equal(page.el['site-who'].text, 'account one', 'the menu does not name the person');
});

test('Get the App stays in the menu, signed out and signed in, when the server has no app to give', async () => {
  const page = await openPage({ manifest: 404 });
  assert.equal(page.el['nav-download'].hidden, false, 'Get the App is hidden while signed out');
  await page.signIn();
  assert.equal(page.el['nav-download'].hidden, false, 'Get the App is hidden for a signed-in person');
  await page.goTo('#download');
  assert.deepEqual(page.shown(), ['download'], 'Get the App does not open for a signed-in person');
});

test('the one sign-out in the menu ends the session and wipes the words, the time and the sentence', async () => {
  const page = await openPage();
  await page.signIn();
  const deps = page.mic.at(-1);
  deps.onResult('hello there');
  deps.onSentence('Nothing was heard.');
  assert.equal(page.el['last-transcript'].text, 'hello there');
  assert.equal(page.el['home-notice'].text, 'Nothing was heard.', 'the sentence of the microphone is not on the page');
  assert.equal(page.el['home-notice'].hidden, false);
  await page.el['nav-signout'].fire('click');
  assert.equal(page.el['home-app'].hidden, true);
  assert.equal(page.el['login-card'].hidden, false);
  assert.equal(page.el['login-status'].text, PAGE_MESSAGES.signed_out);
  assert.equal(page.el['site-who'].text, '');
  for (const id of ['last-transcript', 'last-transcript-time', 'last-dictation-value', 'home-notice']) {
    assert.equal(page.el[id].text, '', id + ' keeps the words of a past session');
  }
});

test('a signed-in Home asks the status route with the session and shows that the speech model is ready', async () => {
  const asked = [];
  const page = await openPage({
    statusBody: STATUS_UP, onCall: (url, init) => { if (url === '/v1/status') asked.push(init.headers.Authorization); },
  });
  assert.deepEqual(asked, [], 'the page asks for the status while signed out');
  await page.signIn();
  assert.ok(asked.length > 0 && asked.every((value) => value === 'Bearer ' + sessionText), 'the status is not asked with the session');
  assert.equal(page.el['speech-value'].text, 'Ready');
  assert.equal(page.el['speech-row'].hidden, false);
});

test('an empty sentence takes the line away', async () => {
  const page = await openPage();
  await page.signIn();
  const deps = page.mic.at(-1);
  deps.onSentence('Nothing was heard.');
  deps.onSentence('');
  assert.equal(page.el['home-notice'].hidden, true);
  assert.equal(page.el['home-notice'].text, '');
});

test('leaving the page wipes the words, so a page kept by the browser holds none', async () => {
  const page = await openPage();
  await page.signIn();
  page.mic.at(-1).onResult('hello there');
  page.fire('pagehide');
  assert.equal(page.el['last-transcript'].text, '', 'the words stay in a page the browser keeps');
  assert.equal(page.el['home-app'].hidden, true);
});

// -- the line after a sign-in --

const info = (more = {}) => ({ resetAt: null, rekeyedAt: null, conversion: { converted: 0, skipped: 0, failed: 0 }, ...more });
const counts = (converted, skipped, failed) => info({ conversion: { converted, skipped, failed } });

test('the line after a sign-in is empty when nothing is wrong', () => {
  assert.equal(bannerText(info()), '');
  assert.equal(bannerText(info({ rekeyedAt: '2030-01-20T11:00:00.000Z' }), String), '', 'a change of the keys is named as a warning');
  assert.equal(bannerText(counts(4, 0, 0)), '', 'words that arrived in History are announced');
  assert.equal(bannerText(counts(0, 3, 0)), '', 'rows that nobody can act on are announced');
});

test('words that could not be saved to History are named once, in plain words, with what to do', () => {
  const line = bannerText(counts(0, 3, 2));
  assert.equal(line, PAGE_MESSAGES.not_saved);
  assert.equal(/\d|converted|skipped|failed|pending/i.test(line), false, 'the line counts or uses a word of the code');
});

test('a reset is named however long ago it is, because it empties History', () => {
  const line = PAGE_MESSAGES.reset + 'DATE.' + PAGE_MESSAGES.reset_history;
  for (const resetAt of [new Date().toISOString(), new Date(Date.now() - 8 * 86400000).toISOString(), '2020-01-01T00:00:00.000Z']) {
    assert.equal(bannerText(info({ resetAt }), () => 'DATE'), line, 'a reset is left out for its age: ' + resetAt);
  }
});

// The plain storage of a browser, as the module of the seen dates asks for it.
function browser() {
  const held = {};
  return { held, localStorage: { getItem: (name) => held[name] ?? null, setItem: (name, value) => { held[name] = String(value); } } };
}
const CHANGED = '2030-01-20T11:00:00.000Z';
const KEYS_LINE = PAGE_MESSAGES.rekeyed + formatStamp(CHANGED) + '.';

test('a change of the keys that this browser has not named shows once, as a quiet line that goes with the page', async () => {
  const scope = browser();
  const page = await openPage({ loginBody: { rekeyed_at: CHANGED }, seenDates: createSeenDates(scope) });
  await page.signIn();
  assert.equal(page.el['site-banner'].text, KEYS_LINE);
  assert.equal(page.el['site-banner'].hidden, false, 'the sign that the keys changed does not show');
  assert.equal(page.el['site-banner'].className, 'banner is-notice', 'the sign has the colour of a warning');
  await page.goTo('#history');
  assert.equal(page.el['site-banner'].hidden, true, 'the sign stays after it is seen');
  const again = await openPage({ loginBody: { rekeyed_at: CHANGED }, seenDates: createSeenDates(scope) });
  await again.signIn();
  assert.equal(again.el['site-banner'].hidden, true, 'the same date is named again in this browser');
  const later = await openPage({ loginBody: { rekeyed_at: '2030-02-20T11:00:00.000Z' }, seenDates: createSeenDates(scope) });
  await later.signIn();
  assert.ok(later.el['site-banner'].text.startsWith(PAGE_MESSAGES.rekeyed), 'a newer change is not named');
});

test('a reset that this browser has not named shows once, as a warning, at whatever age', async () => {
  const scope = browser();
  const RESET = '2020-01-01T00:00:00.000Z';
  const line = PAGE_MESSAGES.reset + formatStamp(RESET) + '.' + PAGE_MESSAGES.reset_history;
  const page = await openPage({ loginBody: { reset_at: RESET }, seenDates: createSeenDates(scope) });
  await page.signIn();
  assert.equal(page.el['site-banner'].text, line, 'a reset that is new to this browser is not named');
  assert.equal(page.el['site-banner'].hidden, false);
  assert.equal(page.el['site-banner'].className, 'banner', 'a reset is as quiet as a notice');
  await page.goTo('#history');
  assert.equal(page.el['site-banner'].text, line, 'the warning goes with the page');
  const again = await openPage({ loginBody: { reset_at: RESET }, seenDates: createSeenDates(scope) });
  await again.signIn();
  assert.equal(again.el['site-banner'].hidden, true, 'the same reset is named again in this browser');
  const other = await openPage({ loginBody: { reset_at: RESET }, seenDates: createSeenDates(browser()) });
  await other.signIn();
  assert.equal(other.el['site-banner'].text, line, 'another browser does not name the reset');
  const later = await openPage({ loginBody: { reset_at: '2020-02-01T00:00:00.000Z' }, seenDates: createSeenDates(scope) });
  await later.signIn();
  assert.ok(later.el['site-banner'].text.startsWith(PAGE_MESSAGES.reset), 'a newer reset is not named');
});

test('a reset and a change of the keys with the same date are both named', async () => {
  const page = await openPage({ loginBody: { reset_at: CHANGED, rekeyed_at: CHANGED }, seenDates: createSeenDates(browser()) });
  await page.signIn();
  assert.equal(page.el['site-banner'].text, PAGE_MESSAGES.reset + formatStamp(CHANGED) + '.' + PAGE_MESSAGES.reset_history + ' ' + KEYS_LINE);
});

test('the sign of the keys stands beside a warning, and the warning stays when the sign goes', async () => {
  const page = await openPage({ loginBody: { rekeyed_at: CHANGED, reset_at: 'not a date' }, seenDates: createSeenDates(browser()) });
  await page.signIn();
  const warning = PAGE_MESSAGES.reset + 'not a date.' + PAGE_MESSAGES.reset_history;
  assert.equal(page.el['site-banner'].text, warning + ' ' + KEYS_LINE);
  assert.equal(page.el['site-banner'].className, 'banner', 'a warning is as quiet as a notice');
  await page.goTo('#history');
  assert.equal(page.el['site-banner'].text, warning);
  assert.equal(page.el['site-banner'].hidden, false);
});

test('the browser keeps the dates alone, a few of them, and a blocked storage names a date again', () => {
  const scope = browser();
  const seen = createSeenDates(scope);
  const kept = ['date-4 date-5 date-6 date-7 date-8 date-9 date-10 date-11'];
  for (let day = 0; day < 12; day += 1) seen.add('date-' + day);
  assert.deepEqual(Object.values(scope.held), kept);
  seen.add('date-11');
  assert.deepEqual(Object.values(scope.held), kept, 'a date that is named again is kept twice');
  assert.equal(seen.has('date-11'), true);
  assert.equal(createSeenDates(scope).has('date-3'), false);
  const blocked = createSeenDates({ get localStorage() { throw new Error('blocked'); } });
  assert.equal(blocked.has('date-1'), false);
  blocked.add('date-1');
  assert.equal(blocked.has('date-1'), true, 'a page without a storage forgets the date at once');
  assert.equal(keyChangeText(info(), blocked), '');
  assert.equal(keyChangeText(info({ rekeyedAt: 'date-1' }), blocked), '');
  assert.equal(keyChangeText(info({ rekeyedAt: 'date-2' }), blocked, () => 'DATE'), PAGE_MESSAGES.rekeyed + 'DATE.');
});

// -- the line over How it works and About --

// The address of a menu row, read from the markup.
const hrefOf = (id) => new RegExp('<a id="' + id + '" href="([^"]+)">').exec(MENU)?.[1] ?? '';

test('How it works and About open with no line over them, and a quiet line goes when they open', async () => {
  for (const [row, name] of [['nav-about', 'about'], ['nav-how', 'how']]) {
    const page = await openPage({ menu: true, loginBody: { rekeyed_at: CHANGED }, seenDates: createSeenDates(browser()) });
    await page.signIn();
    assert.equal(page.el['site-banner'].text, KEYS_LINE);
    assert.equal(page.el['site-banner'].className, 'banner is-notice', 'the notice has the colour of a warning');
    await page.el[row].fire('click');
    await page.goTo(hrefOf(row));
    assert.deepEqual(page.shown(), [name], 'the tap on ' + row + ' gets no answer');
    assert.equal(page.el['site-banner'].hidden, true, 'the notice stays over the next page');
    assert.equal(page.el['site-banner'].text, '');
  }
  assert.doesNotMatch(HTML + read('js/site-page.js'), /Not available yet/i, 'the notice stands in for a page');
});

test('a warning keeps its line on every page', async () => {
  const page = await openPage({ menu: true, loginBody: { reset_at: 'not a date' } });
  await page.signIn();
  const line = page.el['site-banner'].text;
  assert.ok(line.startsWith(PAGE_MESSAGES.reset), 'the warning does not show after the sign-in');
  const stands = (where) => {
    assert.equal(page.el['site-banner'].text, line, 'the warning is gone ' + where);
    assert.equal(page.el['site-banner'].hidden, false, 'the warning is hidden ' + where);
  };
  stands('on Home');
  const written = page.el['site-banner'].writes.length;
  await page.goTo('#history');
  stands('on History');
  assert.equal(page.el['site-banner'].writes.length, written, 'a page change writes the same warning again, so a reader hears it twice');
  for (const row of ['nav-about', 'nav-how']) {
    await page.el[row].fire('click');
    await page.goTo(hrefOf(row));
    stands('after a tap on ' + row);
  }
  assert.equal(page.el['site-banner'].writes.length, written, 'the warning is written again over How it works or About');
  await page.goTo('#settings');
  stands('on Settings');
  await page.el['nav-signout'].fire('click');
  assert.equal(page.el['site-banner'].hidden, true, 'a sign-out keeps the line of the session');
  await page.goTo('#home');
  assert.equal(page.el['site-banner'].hidden, true, 'the line of an ended session comes back');
});
