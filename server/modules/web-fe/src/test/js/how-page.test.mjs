// The page How it works: the title, the sections that show the phone app, then the steps of this website. The words
// stand here in full, so a changed sentence turns a named test red; the page takes them from the shared source
// (js/info-pages/how-it-works.txt). A section with a picture holds a moving one, with its first frame for a person who
// asks for less motion. The look is read from css/how-look.css.
import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { fakeElement, walk, allText } from './site-dom-fixtures.mjs';
import { parseSections } from '../../main/resources/web/js/info-pages/info-pages.js';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const read = (path) => (existsSync(new URL(path, WEB)) ? readFileSync(new URL(path, WEB), 'utf8') : '');
const SOURCE = read('js/how-page.js');
const CSS = read('css/how-look.css').replace(/\/\*[\s\S]*?\*\//g, '');

// The sections in order: the name of the picture files (empty: no picture), the heading and the paragraphs.
const SECTIONS = [
  ['', 'Get the app', 'To download the app from your own server, open Get the App in the menu of this website. Android will ask you to allow installs from your browser the first time.'],
  ['', 'Permissions', 'Breaker needs a few things from your phone first. Only the microphone is needed to switch Breaker on.'],
  ['', 'Microphone', 'Breaker needs the microphone to hear you. It records only when you start it. If Android stops asking, allow it in the app info.'],
  ['', 'Display over other apps', 'Breaker puts a small tile on your screen. You tap the tile to start. Android calls this "Display over other apps".'],
  ['', 'Notifications (optional)', 'When notices are allowed, Breaker shows one while it is on. You can skip this step.'],
  ['', 'Accessibility access', 'This lets Breaker put your words into the field you are typing in.'],
  ['', 'Floating tile with your keyboard', 'When you open the keyboard to type in any app, Breaker can bring up its tile for you. It uses the same accessibility access.'],
  ['hiw-01-home', 'The start page', 'The start page shows whether Breaker is on, the microphone and your last transcript. The menu leads to History, Settings, How it works and About.'],
  ['hiw-02-talk', 'Talk and get your text', 'Tap the microphone and talk, then tap it again when you are done. Your words go straight to the clipboard.'],
  ['hiw-03-history', 'History', 'History shows what you dictated. Copy takes a text to the clipboard, and Delete removes it.'],
  ['hiw-04-appearance', 'Appearance', 'In Settings you choose System, Light or Dark. System matches your phone\'s light or dark setting.'],
  ['hiw-05-where', 'Where speech turns into text', 'In Settings you choose Automatic, Phone or Server. Automatic uses the server when it answers, and the phone when it does not.'],
  ['hiw-06-wake', 'Wake gesture and voice control', 'With Wake gesture you shake the phone to bring the tile back.',
    'Voice control is experimental, and it is off until you switch it on. While it is on, "Breaker Breaker" starts a recording and "And I\'m Gone" sends it. Breaker may hear a phrase you did not say. A higher Sensitivity hears the phrases more often.',
    'Voice control needs the voice phrases. On Wi-Fi they are downloaded by themselves. On mobile data, press Download phrases in Settings once.'],
  ['hiw-07-model', 'Speech model and server address', 'Under Speech model you download a model, or change to another one with Use this one. Under Server address you add the address of your own server.'],
  ['hiw-08-training', 'Train your voice', 'Record "Breaker Breaker" and "And I\'m Gone" in your own voice, and your server trains Breaker on your recordings. Sign in and set a server address first.'],
  ['hiw-09-tile', 'The floating tile', 'Breaker puts a small tile on your screen, over the app you are using. You tap the tile to start.'],
  ['hiw-10-move-tile', 'Move or remove the tile', 'Drag the tile to the place you want, and it stays there. To remove it, drag it onto the box near the bottom of the screen.'],
];
const PICTURED = SECTIONS.filter(([name]) => name !== '');
const STEPS = [
  ['h2', 'The microphone in your browser'],
  ['p', 'Breaker needs the microphone to hear you. It records only when you start it. If your browser blocks the microphone, allow it in the browser settings. The microphone works only when the address starts with https.'],
  ['h2', 'Tap to talk'],
  ['p', 'Log in and open Home. Tap the microphone to start. Tap the check mark when you are done, or the cross to cancel.'],
  ['h2', 'Your words'],
  ['p', 'Your words show up on Home, ready to copy, and are saved in your History.'],
  ['h2', 'On your phone'],
  ['p', 'The Breaker app can put your words into the field you are typing in. To install it, open Get the App in the menu.'],
];
const PAGE = [
  ['h1', 'How it works'],
  ['p', 'The pictures show the Breaker app on a phone.'],
  ...SECTIONS.flatMap(([, heading, ...texts]) => [['h2', heading], ...texts.map((text) => ['p', text])]),
  ['p', 'The next steps are for this website.'],
  ...STEPS,
];
const COUNT = PICTURED.length;
const PICTURES = 'js/info-pages/pictures/';
const FILES = PICTURED.flatMap(([name]) => [`${PICTURES}${name}.gif`, `${PICTURES}${name}.png`]);
const REDUCED = '(prefers-reduced-motion: reduce)';

// A document that builds elements and nothing else: any other use of it fails the test.
const strictDocument = () => new Proxy({ createElement: (tag) => fakeElement(tag) }, {
  get(target, name) {
    if (name in target) return target[name];
    throw new Error('the page asked the document for ' + String(name));
  },
});

const readSource = async () => parseSections(read('js/info-pages/how-it-works.txt'), 'web');
async function mounted(root = fakeElement('div', 'how-root'), load = readSource) {
  const { mountHowPage } = await import('../../main/resources/web/js/how-page.js');
  const page = mountHowPage({ root, document: strictDocument(), load });
  await page.ready;
  return { root, page, mountHowPage };
}
const linesOf = (root) => root.children.filter((element) => element.tag !== 'picture').map((element) => [element.tag, element.text]);
const picturesOf = (root) => root.children.filter((element) => element.tag === 'picture');
const imageOf = (picture) => picture.children.find((element) => element.tag === 'img');

// What a browser does with a picture element: the first source whose media fits, else the image itself.
const chosen = (picture, reduced) => {
  const source = picture.children.find((element) => element.tag === 'source' && (element.getAttribute('media') !== REDUCED || reduced));
  return source ? source.getAttribute('srcset') : imageOf(picture).getAttribute('src');
};

test('how-page: every heading and every text stands on the page, in order', async () => {
  const { root } = await mounted();
  assert.deepEqual(linesOf(root), PAGE);
});

test('how-page: one h1 stands first, then the sections of the phone app in order, then the steps of the website', async () => {
  const { root } = await mounted();
  const lines = linesOf(root);
  assert.equal(root.children[0].tag, 'h1');
  assert.equal(walk(root).filter((element) => element.tag === 'h1').length, 1);
  const headings = lines.filter(([tag]) => tag === 'h2').map(([, text]) => text);
  assert.deepEqual(headings.slice(0, SECTIONS.length), SECTIONS.map(([, heading]) => heading));
  assert.deepEqual(headings.slice(SECTIONS.length), STEPS.filter(([tag]) => tag === 'h2').map(([, text]) => text));
  assert.equal(new Set(headings).size, headings.length, 'two headings have the same words');
});

test('how-page: each section of the phone app is a heading, its text and its own picture, and the steps have none', async () => {
  const { root } = await mounted();
  let at = root.children.findIndex((element) => element.tag === 'h2');
  for (const [name, heading, ...texts] of SECTIONS) {
    const held = root.children.slice(at, at + 1 + texts.length + (name === '' ? 0 : 1));
    at += held.length;
    assert.equal(held[0].text, heading, heading);
    assert.deepEqual(held.map((element) => element.tag), ['h2', ...texts.map(() => 'p'), ...(name === '' ? [] : ['picture'])], heading);
    if (name !== '') assert.equal(imageOf(held.at(-1)).getAttribute('src'), `${PICTURES}${name}.gif`);
  }
  assert.equal(picturesOf(root).length, COUNT);
});

test('how-page: the page says before the first picture that the pictures show the phone app', async () => {
  const { root } = await mounted();
  const note = root.children.findIndex((element) => element.text === 'The pictures show the Breaker app on a phone.');
  assert.ok(note > 0 && note < root.children.findIndex((element) => element.tag === 'picture'));
});

test('how-page: the page holds its pictures, no logo, no link and no control', async () => {
  const { root } = await mounted();
  const inside = walk(root).slice(1);
  assert.deepEqual(inside.map((element) => element.tag).filter((tag) => !['h1', 'h2', 'p'].includes(tag)), PICTURED.flatMap(() => ['picture', 'source', 'img']));
  assert.deepEqual([...new Set(inside.flatMap((element) => element.listeners.map((listener) => listener.type)))].sort(), ['error', 'load']);
});

test('how-page: the steps of the website speak of nothing that only the phone can do', async () => {
  const { root } = await mounted();
  const lines = linesOf(root);
  const from = lines.findIndex(([, text]) => text === 'The next steps are for this website.');
  assert.ok(from > 0, 'the steps have no line of their own');
  const text = lines.slice(from).map(([, words]) => words).join('\n');
  assert.ok(text.includes('Breaker'), 'the steps have no words');
  assert.doesNotMatch(text, /android|app info|other apps|\btile\b|accessibility|notification|notices|keyboard|speech model/i);
});

test('how-page: these are the sentences that name History', async () => {
  const { root } = await mounted();
  const sentences = linesOf(root).flatMap(([, text]) => text.split(/(?<=\.)\s/)).filter((sentence) => sentence.includes('History'));
  assert.deepEqual(sentences, [
    'The menu leads to History, Settings, How it works and About.',
    'History',
    'History shows what you dictated.',
    'Your words show up on Home, ready to copy, and are saved in your History.',
  ]);
});

test('how-page: dispose empties the root, and a second dispose does nothing', async () => {
  const { root, page } = await mounted();
  assert.ok(root.children.length > 0, 'the page is empty before dispose');
  page.dispose();
  assert.equal(root.children.length, 0);
  page.dispose();
  assert.equal(root.children.length, 0);
});

test('how-page: mounting twice gives one page, and the first dispose leaves the second page alone', async () => {
  const { root, page, mountHowPage } = await mounted();
  const second = mountHowPage({ root, document: strictDocument(), load: readSource });
  await second.ready;
  assert.deepEqual(linesOf(root), PAGE);
  assert.equal(picturesOf(root).length, COUNT);
  page.dispose();
  assert.deepEqual(linesOf(root), PAGE);
  second.dispose();
  assert.equal(root.children.length, 0);
});

test('how-page: the page names its picture files on this site, and no others', async () => {
  const { root } = await mounted();
  const named = picturesOf(root).flatMap((picture) => [imageOf(picture).getAttribute('src'), picture.children[0].getAttribute('srcset')]);
  assert.deepEqual(named, FILES);
  assert.doesNotMatch(SOURCE, /https?:|\/\/[a-z]+\.[a-z]|data:/i);
});

test('how-page: one table gives each picture its size in whole pixels and an alt text of one sentence', async () => {
  const { root } = await mounted();
  const { HOW_PICTURE } = await import('../../main/resources/web/js/how-page.js');
  const named = (await readSource()).filter((section) => section.picture !== null);
  assert.deepEqual(named.map((section) => section.picture), PICTURED.map(([name]) => name));
  for (const [index, picture] of picturesOf(root).entries()) {
    const section = named[index];
    const image = imageOf(picture);
    assert.deepEqual(HOW_PICTURE, { width: 432, height: 828 });
    assert.deepEqual([image.getAttribute('width'), image.getAttribute('height')], ['432', '828']);
    assert.equal(image.getAttribute('alt'), section.alt);
    assert.match(section.alt, /^[A-Z][^.]+\.$/, section.picture);
  }
  assert.equal(new Set(named.map((section) => section.alt)).size, COUNT, 'two pictures have the same alt text');
});

test('how-page: with less motion asked for, each picture is its first frame, also when the setting changes on the open page', async () => {
  const { root } = await mounted();
  for (const [index, picture] of picturesOf(root).entries()) {
    const [name] = PICTURED[index];
    assert.deepEqual(picture.children.map((element) => element.tag), ['source', 'img'], name);
    assert.deepEqual(picture.children[0].attributes, { media: REDUCED, srcset: `${PICTURES}${name}.png` });
    assert.deepEqual([false, true, false].map((reduced) => chosen(picture, reduced)), [`${PICTURES}${name}.gif`, `${PICTURES}${name}.png`, `${PICTURES}${name}.gif`]);
  }
});

test('how-page: a picture is asked for only when it is near, and never before its size and its first frame are set', async () => {
  const { mountHowPage } = await import('../../main/resources/web/js/how-page.js');
  const root = fakeElement('div', 'how-root');
  let asked = 0;
  const createElement = (tag) => {
    const element = fakeElement(tag);
    const set = element.setAttribute;
    element.setAttribute = (name, value) => {
      if (tag === 'img' && name === 'src') {
        asked += 1;
        assert.equal(element.parent?.tag, 'picture', 'the moving picture is asked for outside its picture element');
        assert.equal(element.parent.children[0].getAttribute('srcset'), value.replace(/gif$/, 'png'));
        assert.equal(element.getAttribute('loading'), 'lazy');
        assert.ok(element.getAttribute('width') && element.getAttribute('height'), 'the size comes after the file');
        assert.deepEqual(element.listeners.map((listener) => listener.type).sort(), ['error', 'load']);
      }
      set(name, value);
    };
    return element;
  };
  await mountHowPage({ root, document: { createElement }, load: readSource }).ready;
  assert.equal(asked, COUNT);
});

test('how-page: a missing file hides its own picture and nothing else', async () => {
  const { root, page } = await mounted();
  const pictures = picturesOf(root);
  assert.equal(pictures.length, COUNT);
  await imageOf(pictures[3]).fire('error');
  assert.deepEqual(pictures.map((picture) => picture.hidden), pictures.map((_, index) => index === 3));
  assert.deepEqual(linesOf(root), PAGE);
  for (const picture of pictures) await imageOf(picture).fire('error');
  assert.ok(pictures.every((picture) => picture.hidden), 'a broken picture stays');
  assert.deepEqual(linesOf(root), PAGE);
  await imageOf(pictures[3]).fire('load');
  assert.equal(pictures[3].hidden, false, 'a picture that loads after all is shown');
  page.dispose();
  await imageOf(pictures[3]).fire('error');
  assert.equal(root.children.length, 0);
});

test('how-page: the script sets no style and no attribute but those of the pictures, and uses no network, session or storage', async () => {
  const { root } = await mounted();
  for (const element of walk(root).slice(1)) {
    if (!['source', 'img'].includes(element.tag)) assert.deepEqual(element.attributes, {}, `${element.tag} has attributes`);
    if (element.tag === 'img') assert.deepEqual(Object.keys(element.attributes).sort(), ['alt', 'height', 'loading', 'src', 'width']);
    assert.equal('style' in element, false, `${element.tag} has a style`);
  }
  assert.doesNotMatch(SOURCE, /\bfetch\b|XMLHttpRequest|localStorage|sessionStorage|indexedDB|\bwindow\b|globalThis|\bimport\b|\.style\b/);
});

// The declarations of the one rule with this selector.
function rule(selector) {
  const hits = [...CSS.matchAll(/([^{}]+)\{([^{}]*)\}/g)].filter((m) => m[1].trim() === selector);
  assert.equal(hits.length, 1, `css/how-look.css: ${hits.length} rules for ${selector}, not one`);
  return Object.fromEntries(hits[0][2].split(';').filter((line) => line.includes(':')).map((line) => {
    const colon = line.indexOf(':');
    return [line.slice(0, colon).trim(), line.slice(colon + 1).trim()];
  }));
}

test('how-look: the page is as wide as Home and stands in the middle', () => {
  assert.deepEqual(rule('#how-root'), { 'max-width': 'calc(480 * var(--u))', margin: '0 auto', 'line-height': '1.33' });
});

test('how-look: the title is the app\'s plain title, with no capitals, no italic and no space round it', () => {
  assert.deepEqual(rule('#how-root > h1'), {
    margin: '0', 'font-size': '1.375rem', 'font-weight': '400', 'letter-spacing': 'normal', 'text-transform': 'none',
  });
});

test('how-look: a heading of either rank is body type in the text colour, and its text is the same type in the muted colour', () => {
  assert.deepEqual(rule('#how-root > h2, #how-root > h3'), {
    margin: '0', 'font-family': 'var(--font-body)', 'font-size': '1.125rem', 'font-weight': '400', 'letter-spacing': 'normal', 'text-transform': 'none',
  });
  assert.deepEqual(rule('#how-root > p'), { margin: '0', color: 'var(--color-text-muted)', 'font-size': '1.125rem' });
});

test('how-look: a picture has a greatest width, never leaves the column, keeps its shape, and its space goes with it', () => {
  assert.deepEqual(rule('#how-root > picture'), {
    display: 'block', 'max-width': 'calc(288 * var(--u))', margin: 'var(--space-m) auto var(--space-xl)',
  });
  assert.deepEqual(rule('#how-root > picture > img'), { display: 'block', width: '100%', height: 'auto' });
  assert.match(read('css/site.css'), /^\[hidden\] \{ display: none !important; \}$/m);
});

test('how-look: the sheet holds no rule for one theme and moves nothing', () => {
  assert.ok(CSS.includes('#how-root'), 'css/how-look.css is missing');
  assert.doesNotMatch(CSS, /@media|data-theme|animation|transition|(?<!text-)transform:|!important/);
});
