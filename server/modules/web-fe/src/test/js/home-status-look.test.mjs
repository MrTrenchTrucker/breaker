// The Home look pins. The status card rows, the mic card and the speed lines are read from the page
// source and the sheet, in the shape of the other look tests: a deleted row, a restored "Not set", a constant speech
// state, a band placed out of the page flow or a nav-bar copy of the band turns a named test red.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHomeStatus } from '../../main/resources/web/js/home-status.js';
import { mountMic } from '../../main/resources/web/js/mic-view.js';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => readFileSync(new URL(path, WEB), 'utf8');

const HTML = read('index.html');
const CSS = read('css/home-shell-look.css');
const PAGE = read('js/site-page.js');
const HOME = read('js/home-status.js');
const MIC = read('js/mic-view.js');

// The text of the Home view section: from its open tag to the open tag of the next view.
function homeView() {
  const start = HTML.indexOf('<section id="view-home"');
  const end = HTML.indexOf('<section id="view-reset"');
  assert.ok(start >= 0 && end > start, 'index.html: the Home view section is missing');
  return HTML.slice(start, end);
}

// The body of the first rule whose selector list is exactly this selector.
function ruleBody(css, selector) {
  const flat = css.replace(/\/\*[\s\S]*?\*\//g, '');
  for (const chunk of flat.split('}')) {
    const brace = chunk.lastIndexOf('{');
    if (brace < 0) continue;
    const selectors = chunk.slice(0, brace).split(',').map((part) => part.trim());
    if (selectors.includes(selector)) return chunk.slice(brace + 1);
  }
  return undefined;
}

test('the Server row is wired to the page origin host and port and never says "Not set"', () => {
  assert.ok(HTML.includes('<span class="status-label">Server</span>'), 'index.html: the Server row is gone');
  assert.ok(HTML.includes('<span class="status-value" id="server-value"></span>'),
    'index.html: the Server row does not carry an empty value span with id server-value');
  assert.equal(HTML.includes('Not set'), false, 'index.html: the Server row says "Not set" again');
  assert.ok(PAGE.includes('host: location.host'), 'site-page.js: the page does not hand the origin host to the home wiring');
  assert.ok(HOME.includes("write($('server-value'), host)"), 'home-status.js: the Server value is not written with textContent from the host');
});

test('the Speech model row starts hidden with no value, so the page states nothing the server did not answer', () => {
  assert.ok(HTML.includes('<div class="status-row" id="speech-row" hidden><span class="status-label">Speech model</span>'),
    'index.html: the Speech model row is missing or is not hidden until the server answers');
  assert.ok(HTML.includes('<span class="status-value" id="speech-value"></span>'), 'index.html: the Speech model row has a value in the page source');
  assert.equal(HTML.includes('>Ready<'), false, 'index.html: the hardcoded "Ready" value is back');
  assert.ok(PAGE.includes('net: createStatusNet('), 'site-page.js: the page does not hand the status net to the home wiring');
});

test('the Last dictation row and the Last transcript card start hidden and take the real dictation text', () => {
  assert.ok(HTML.includes('<div class="status-row" id="last-dictation-row" hidden>'),
    'index.html: the Last dictation row is not hidden until a person is signed in');
  assert.ok(HTML.includes('<span class="status-value" id="last-dictation-value"></span>'),
    'index.html: the Last dictation row has no value span with id last-dictation-value');
  assert.ok(HTML.includes('<section class="transcript-card" id="transcript-card" hidden>'),
    'index.html: the Last transcript card is not hidden until a person is signed in');
  assert.ok(HTML.includes('id="last-transcript"'), 'index.html: the last transcript element is gone');
  assert.equal(HTML.includes('Nothing here'), false, 'index.html: the empty-state line is back');
  assert.ok(HOME.includes('node.textContent = text'), 'home-status.js: the cards are not written with textContent');
  assert.equal(/innerHTML|outerHTML|insertAdjacentHTML/.test(HOME), false, 'home-status.js: the cards are written as markup');
  assert.ok(MIC.includes('onResult'), 'mic-view.js: the mic view does not hand its result text to the page');
});

// The mic root on a fake DOM: the mic view mounts its talk button into the root, as the page does.
function mountedMicRoot() {
  const fakeElement = (tag) => {
    const element = { tag, children: [], attributes: {}, listeners: [], className: '', textContent: '', hidden: false, disabled: false };
    element.setAttribute = (name, value) => {
      element.attributes[name] = String(value);
      if (name === 'class') element.className = String(value);
    };
    element.appendChild = (child) => { element.children.push(child); return child; };
    element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
    element.focus = () => {};
    return element;
  };
  const previous = { document: globalThis.document, getComputedStyle: globalThis.getComputedStyle };
  globalThis.document = { documentElement: {}, createElement: fakeElement, createElementNS: (ns, tag) => fakeElement(tag) };
  globalThis.getComputedStyle = () => ({ getPropertyValue: (name) => (name === '--mic-meter-segments' ? '6' : '') });
  try {
    const root = fakeElement('div');
    mountMic(root, {
      capture: { start: async () => null, stop: () => Int16Array.of(), level: () => 0 },
      net: { upload: async () => Object.freeze({ outcome: 'FAILED' }) },
      getToken: () => 'token',
      isSecureContext: true,
      setTimeout: () => 1,
      clearTimeout: () => {},
      wait: async () => {},
      requestAnimationFrame: () => 1,
      cancelAnimationFrame: () => {},
    });
    return root;
  } finally {
    globalThis.document = previous.document;
    globalThis.getComputedStyle = previous.getComputedStyle;
  }
}

test('the mic card is hidden until the visitor signs in, so no art shows with no control', () => {
  assert.ok(HTML.includes('<div id="home-app" class="home-app" hidden>'), 'index.html: the Home cards are not hidden while signed out');
  const card = HTML.slice(HTML.indexOf('<section class="mic-card"'), HTML.indexOf('</section>', HTML.indexOf('<section class="mic-card"')));
  // The art is a child of the talk button, and the talk button is a direct child of the mic root.
  const root = mountedMicRoot();
  const talk = root.children.find((child) => child.attributes['data-mic'] === 'talk');
  assert.ok(talk, 'mic-view.js: the talk button is not mounted in the mic root');
  assert.ok(talk.children.some((child) => child.tag === 'svg' && child.className === 'cb-mic-art'),
    'mic-view.js: the mic art is not a child of the talk button');
  assert.equal(root.children.some((child) => child.className === 'cb-mic-art'), false,
    'mic-view.js: the mic art sits in the mic root, outside the talk button');
  assert.ok(card.includes('mic-root'), 'index.html: the mic root is not inside the mic card');
  assert.ok(HOME.includes('[el.app, el.mic, el.card, el.dictationRow]) show(node, signedIn)'), 'home-status.js: the mic card is not toggled with the signed-in state');
  assert.ok(PAGE.includes('home.setSignedIn('), 'site-page.js: the page does not toggle the mic card with the signed-in state');
});

test('the speed lines sit in the page flow at the foot of the Home view', () => {
  const view = homeView();
  const at = view.indexOf('<div class="stripes"');
  assert.ok(at >= 0, 'index.html: the speed-line band is not inside the Home view');
  assert.ok(view.indexOf('id="home-notice"') < at, 'index.html: the speed-line band is not under the notice line');
  assert.match(view.slice(at), /^<div class="stripes" aria-hidden="true">(?:<span class="stripe stripe-\d+"><\/span>){3}<\/div>\s*<\/div>\s*<div class="paths">/,
    'index.html: the speed-line band is not the last element of the Home cards');
  assert.equal((HTML.match(/class="stripes"/g) || []).length, 1, 'index.html: the page carries more than one speed-line band');
  assert.equal(HTML.includes('nav-stripes'), false, 'index.html: the nav-bar copy of the speed lines is back');
});

test('the speed-line band stays in the page flow and the sheet keeps its bar rules', () => {
  const body = ruleBody(CSS, '.stripes');
  assert.ok(body !== undefined, 'css/home-shell-look.css: the .stripes rule is gone');
  assert.equal(body.includes('position: fixed'), false, 'css/home-shell-look.css: the band is back out of the page flow and could cover text');
  assert.ok(CSS.includes('.stripes .stripe'), 'css/home-shell-look.css: the stripe bar rules are gone');
  assert.equal(CSS.includes('nav-stripes'), false, 'css/home-shell-look.css: the nav-bar copy of the speed lines is back');
});

// A document of plain objects: each id answers one element with the fields the wiring touches.
function homeDocument() {
  const ids = ['server-value', 'mic-card', 'last-dictation-row', 'last-dictation-value', 'transcript-card', 'last-transcript'];
  const elements = {};
  for (const id of ids) elements[id] = { hidden: true, textContent: '' };
  return { elements, getElementById: (id) => elements[id] || null };
}

test('signing out hides the last dictation and the transcript and empties their words', () => {
  const document = homeDocument();
  const home = createHomeStatus({ document, host: 'example.test:8443' });
  home.setSignedIn(true);
  home.showDictation('the words I said');
  assert.equal(document.elements['last-transcript'].textContent, 'the words I said');
  assert.equal(document.elements['transcript-card'].hidden, false);
  home.setSignedIn(false);
  assert.equal(document.elements['transcript-card'].hidden, true);
  assert.equal(document.elements['last-dictation-row'].hidden, true);
  assert.equal(document.elements['last-transcript'].textContent, '');
  assert.equal(document.elements['last-dictation-value'].textContent, '');
});
