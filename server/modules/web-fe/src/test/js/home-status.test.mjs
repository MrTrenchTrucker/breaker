// The behaviour of the Home cards: what the status card, the Last transcript card, its Copy button and the notice line
// show for a signed-in person, before and after a dictation, and what is left on the page after a sign-out. The words
// and the time forms are the app's (HomeTexts.kt, HistoryTexts.kt, HomeTime.kt, ClockText.kt).
import test from 'node:test';
import assert from 'node:assert/strict';
import { createHomeStatus } from '../../main/resources/web/js/home-status.js';
import { fakeDocument } from './site-dom-fixtures.mjs';

const IDS = ['home-app', 'server-value', 'mic-card', 'speech-row', 'speech-dash', 'speech-value', 'last-dictation-row',
  'last-dictation-value', 'transcript-card', 'last-transcript', 'last-transcript-time', 'transcript-copy', 'home-notice'];
const EMPTY = 'Nothing here yet. What you dictate will show up here.';
// 12:35 and 09:05 on the clock of the machine that runs the test, so the zone does not matter.
const AT_NOON = new Date(2024, 0, 2, 12, 35).getTime();
const AT_NINE = new Date(2024, 0, 2, 9, 5).getTime();
const shortTime = (ms) => new Intl.DateTimeFormat(undefined, { timeStyle: 'short' }).format(new Date(ms));

function mount(extra = {}) {
  const document = fakeDocument(IDS);
  const copied = [];
  const home = createHomeStatus({
    document, host: 'example.test:8443', now: () => AT_NOON,
    copy: async (text) => { copied.push(text); return 'COPIED'; }, ...extra,
  });
  return { home, copied, el: document.elements };
}
const services = (...rows) => ({ status: 200, body: { services: rows.map(([name, up]) => ({ name, up })) } });
const settle = () => new Promise((resolve) => setImmediate(resolve));

test('before the first dictation the transcript card shows the empty line of the app, no time and no Copy', () => {
  const { home, el } = mount();
  home.setSignedIn(true);
  assert.equal(el['home-app'].hidden, false, 'the Home cards stay hidden for a signed-in person');
  assert.equal(el['transcript-card'].hidden, false, 'the Last transcript card is hidden before a dictation');
  assert.equal(el['last-transcript'].text, EMPTY);
  assert.equal(el['last-transcript'].className, 'transcript-text is-empty', 'the empty line is not marked for the muted colour');
  assert.equal(el['transcript-copy'].hidden, true, 'Copy shows with nothing to copy');
  assert.equal(el['last-transcript-time'].text, '');
  assert.equal(el['last-dictation-row'].hidden, false, 'the Last dictation row is hidden before a dictation');
  assert.equal(el['last-dictation-value'].text, 'None yet', 'the Last dictation row has no value');
});

test('a dictation fills the card with its words and time, and the Last dictation row with the time, not the words', () => {
  const { home, el } = mount();
  home.setSignedIn(true);
  home.showDictation('hello there');
  assert.equal(el['last-transcript'].text, 'hello there');
  assert.equal(el['last-transcript'].className, 'transcript-text', 'the words keep the muted colour of the empty line');
  assert.equal(el['last-transcript-time'].text, '12:35');
  assert.equal(el['last-dictation-value'].text, shortTime(AT_NOON));
  assert.equal(el['transcript-copy'].hidden, false, 'Copy is hidden with words to copy');
});

test('the card time has two digits for the hour, as the app writes it', () => {
  const { home, el } = mount({ now: () => AT_NINE });
  home.setSignedIn(true);
  home.showDictation('good morning');
  assert.equal(el['last-transcript-time'].text, '09:05');
  assert.equal(el['last-dictation-value'].text, shortTime(AT_NINE));
});

test('an empty result leaves the cards as they are', () => {
  const { home, el } = mount();
  home.setSignedIn(true);
  home.showDictation('kept words');
  home.showDictation('');
  home.showDictation(undefined);
  assert.equal(el['last-transcript'].text, 'kept words');
});

test('opening Home again while signed in keeps the last words', () => {
  const { home, el } = mount();
  home.setSignedIn(true);
  home.showDictation('kept words');
  home.setSignedIn(true);
  assert.equal(el['last-transcript'].text, 'kept words');
  assert.equal(el['last-transcript-time'].text, '12:35');
});

test('Copy puts the exact words on the clipboard and says so', async () => {
  const { home, copied, el } = mount();
  home.setSignedIn(true);
  home.showDictation('  the exact words  ');
  await el['transcript-copy'].fire('click');
  assert.deepEqual(copied, ['  the exact words  ']);
  assert.equal(el['home-notice'].text, 'Copied.');
  assert.equal(el['home-notice'].hidden, false);
});

test('a copy that fails says so', async () => {
  for (const copy of [async () => 'FAILED', async () => { throw new Error('refused'); }]) {
    const { home, el } = mount({ copy });
    home.setSignedIn(true);
    home.showDictation('words');
    await el['transcript-copy'].fire('click');
    assert.equal(el['home-notice'].text, 'Could not copy.');
  }
});

test('a copy answer that lands after a sign-out writes nothing', async () => {
  let answer;
  const { home, el } = mount({ copy: () => new Promise((resolve) => { answer = resolve; }) });
  home.setSignedIn(true);
  home.showDictation('words');
  const click = el['transcript-copy'].fire('click');
  home.setSignedIn(false);
  answer('COPIED');
  await click;
  assert.equal(el['home-notice'].text, '');
  assert.equal(el['home-notice'].hidden, true);
});

test('a sentence shows in the notice line, and an empty one hides the line', () => {
  const { home, el } = mount();
  home.setSignedIn(true);
  home.showSentence('Nothing was heard.');
  assert.equal(el['home-notice'].text, 'Nothing was heard.');
  assert.equal(el['home-notice'].hidden, false);
  home.showSentence('');
  assert.equal(el['home-notice'].hidden, true);
  assert.equal(el['home-notice'].text, '');
});

test('new words clear the sentence of the take before', () => {
  const { home, el } = mount();
  home.setSignedIn(true);
  home.showSentence('Nothing was heard.');
  home.showDictation('words');
  assert.equal(el['home-notice'].hidden, true);
});

test('a sign-out leaves no word, no time, no sentence and no speech state on the page', async () => {
  const net = { getStatus: async () => services(['sync-api', true], ['whisper-server', true]) };
  const { home, copied, el } = mount({ net, getToken: () => 'token one' });
  home.setSignedIn(true);
  await settle();
  home.showDictation('private words');
  home.showSentence('Nothing was heard.');
  home.setSignedIn(false);
  assert.equal(el['home-app'].hidden, true, 'the Home cards show while signed out');
  assert.equal(el['mic-card'].hidden, true);
  for (const id of ['last-transcript', 'last-transcript-time', 'last-dictation-value', 'home-notice', 'speech-value']) {
    assert.equal(el[id].text, '', id + ' keeps text after a sign-out');
  }
  await el['transcript-copy'].fire('click');
  assert.deepEqual(copied, [], 'Copy holds the words after a sign-out');
  home.setSignedIn(true);
  assert.equal(el['last-transcript'].text, EMPTY, 'the next session sees the words of the one before');
});

test('the Speech model row says Ready with the accent square when the speech service is up', async () => {
  const tokens = [];
  const net = { getStatus: async (token) => { tokens.push(token); return services(['sync-api', true], ['whisper-server', true]); } };
  const { home, el } = mount({ net, getToken: () => 'token one' });
  home.setSignedIn(true);
  await settle();
  assert.deepEqual(tokens, ['token one']);
  assert.equal(el['speech-row'].hidden, false);
  assert.equal(el['speech-value'].text, 'Ready');
  assert.equal(el['speech-dash'].className, 'status-dash');
});

test('the Speech model row says Not available with the muted square when the speech service is down', async () => {
  const net = { getStatus: async () => services(['sync-api', true], ['whisper-server', false]) };
  const { home, el } = mount({ net, getToken: () => 'token one' });
  home.setSignedIn(true);
  await settle();
  assert.equal(el['speech-row'].hidden, false);
  assert.equal(el['speech-value'].text, 'Not available');
  assert.equal(el['speech-dash'].className, 'status-dash is-off');
});

test('with no answer about the speech service the row is hidden, so no state is invented', async () => {
  const answers = [
    async () => services(['sync-api', true]),
    async () => ({ status: 503, body: null }),
    async () => ({ status: 401, body: null }),
    async () => ({ status: 200, body: null }),
    async () => { throw new Error('no network'); },
  ];
  for (const getStatus of answers) {
    const { home, el } = mount({ net: { getStatus }, getToken: () => 'token one' });
    home.setSignedIn(true);
    await settle();
    assert.equal(el['speech-row'].hidden, true);
    assert.equal(el['speech-value'].text, '');
  }
  const { home, el } = mount();
  home.setSignedIn(true);
  assert.equal(el['speech-row'].hidden, true, 'the row shows on a page that cannot ask');
});

test('the Speech model row holds its place while the answer is awaited, so the mic does not move under a finger', async () => {
  let answer;
  const net = { getStatus: () => new Promise((resolve) => { answer = resolve; }) };
  const { home, el } = mount({ net, getToken: () => 'token one' });
  el['speech-row'].hidden = true;
  home.setSignedIn(true);
  assert.equal(el['speech-row'].hidden, false, 'the row takes no room before the answer');
  assert.equal(el['speech-row'].className, 'status-row is-waiting', 'an empty row shows before the answer');
  answer(services(['whisper-server', true]));
  await settle();
  assert.equal(el['speech-row'].className, 'status-row');
  home.setSignedIn(true);
  assert.equal(el['speech-value'].text, 'Ready', 'the row loses its word each time Home opens');
  assert.equal(el['speech-row'].className, 'status-row');
});

test('a speech answer of a session that ended is dropped', async () => {
  const waiting = [];
  let token = 'token one';
  const net = { getStatus: () => new Promise((resolve) => { waiting.push(resolve); }) };
  const { home, el } = mount({ net, getToken: () => token });
  home.setSignedIn(true);
  home.setSignedIn(false);
  token = 'token two';
  home.setSignedIn(true);
  waiting[1](services(['whisper-server', false]));
  await settle();
  waiting[0](services(['whisper-server', true]));
  await settle();
  assert.equal(el['speech-value'].text, 'Not available', 'the answer of the first session replaced the one of the second');
});

test('a page without the status elements runs', () => {
  const document = fakeDocument(['server-value']);
  const home = createHomeStatus({ document: { getElementById: (id) => document.elements[id] || null }, host: 'example.test' });
  home.setSignedIn(true);
  home.showDictation('words');
  home.showSentence('Nothing was heard.');
  home.setSignedIn(false);
  assert.equal(document.elements['server-value'].text, 'example.test');
});

test('the server address may break after its colon, so the port stays in one piece, and its text stays the same', () => {
  const document = fakeDocument(IDS);
  const nodes = [];
  const value = {
    set textContent(text) {
      nodes.length = 0;
      nodes.push({ data: text, splitText(at) { const tail = { data: this.data.slice(at) }; this.data = this.data.slice(0, at); nodes.push(tail); return tail; } });
    },
    get firstChild() { return nodes[0]; },
    insertBefore(node, next) { nodes.splice(nodes.indexOf(next), 0, node); },
  };
  const page = { getElementById: (id) => (id === 'server-value' ? value : document.elements[id]), createElement: (tag) => ({ tag, data: '' }) };
  const parts = (host) => { createHomeStatus({ document: page, host }); return nodes.map((node) => node.tag ?? node.data); };
  assert.deepEqual(parts('example.test:8443'), ['example.test:', 'wbr', '8443']);
  assert.deepEqual(parts('example.test'), ['example.test']);
});
