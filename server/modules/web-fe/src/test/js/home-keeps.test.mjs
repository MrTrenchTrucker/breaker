// What keeps working on Home, whatever Home looks like. The served index.html is read into a plain element tree and the
// whole page runs in it with its own views; only the network, the microphone and the storage are fakes. Each test acts
// as a person does: it finds a field, a button or a link by the name it shows or says, and reads what is on the screen.
// No test here names an element id, a class of a card or a place on the page.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { initSitePage } from '../../main/resources/web/js/site-page.js';
import { SENTENCES } from '../../main/resources/web/js/mic-flow.js';
import { BOX_PUB, KEK, KEYLESS_LOGIN, VERIFIER, loginAnswer, patterned, poisoned, saltAnswer, sessionText, toUrlSafe43 } from './signin-fixtures.mjs';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const HTML = readFileSync(new URL('index.html', WEB), 'utf8');
const VOID = new Set(['meta', 'link', 'img', 'input', 'br', 'hr']);
const squeeze = (text) => text.replace(/\s+/g, ' ').trim();

// -- the page as a plain element tree --

class El {
  constructor(tag) { Object.assign(this, { tag, attributes: {}, children: [], parent: null, listeners: [], data: '', value: '' }); }
  getAttribute(name) { return this.attributes[name] ?? null; }
  setAttribute(name, value) { this.attributes[name] = String(value); }
  removeAttribute(name) { delete this.attributes[name]; }
  appendChild(child) { child.remove(); child.parent = this; this.children.push(child); return child; }
  removeChild(child) { this.children = this.children.filter((one) => one !== child); child.parent = null; return child; }
  remove() { if (this.parent !== null) this.parent.removeChild(this); }
  get firstChild() { return this.children[0] ?? null; }
  get textContent() { return this.data + this.children.map((child) => child.textContent).join(''); }
  set textContent(text) { this.children = []; if (this.tag === '#text') this.data = text; else if (String(text) !== '') textNode(this, String(text)); }
  set innerHTML(markup) { throw new Error('markup is written'); }
  addEventListener(type, fn) { this.listeners.push({ type, fn }); }
  removeEventListener(type, fn) { this.listeners = this.listeners.filter((one) => one.type !== type || one.fn !== fn); }
  dispatch(type, event = {}) {
    const full = { type, target: this, prevented: false, preventDefault() { full.prevented = true; }, ...event };
    for (const node of path(this)) for (const one of [...node.listeners]) if (one.type === type) one.fn(full);
    return full;
  }
  focus() { this.focused = true; }
  contains(other) { return other instanceof El && path(other).includes(this); }
  closest(selector) { return path(this).find((node) => matches(node, selector)) ?? null; }
  querySelectorAll(selector) { return walk(this).slice(1).filter((node) => matches(node, selector)); }
  querySelector(selector) { return this.querySelectorAll(selector)[0] ?? null; }
  get classList() {
    const names = () => this.className.split(/\s+/).filter(Boolean);
    return {
      contains: (name) => names().includes(name),
      add: (name) => { this.className = [...new Set([...names(), name])].join(' '); },
      remove: (name) => { this.className = names().filter((one) => one !== name).join(' '); },
    };
  }
}
for (const [prop, name] of [['id', 'id'], ['className', 'class'], ['type', 'type'], ['name', 'name'], ['htmlFor', 'for'], ['href', 'href']]) {
  Object.defineProperty(El.prototype, prop, { get() { return this.attributes[name] ?? ''; }, set(value) { this.attributes[name] = String(value); } });
}
for (const name of ['hidden', 'disabled', 'checked', 'required']) {
  Object.defineProperty(El.prototype, name, {
    get() { return Object.hasOwn(this.attributes, name); },
    set(on) { if (on) this.attributes[name] = ''; else delete this.attributes[name]; },
  });
}
const path = (node) => (node === null ? [] : [node, ...path(node.parent)]);
const walk = (node) => [node, ...node.children.flatMap(walk)];
function textNode(parent, data) { const node = new El('#text'); node.data = data; parent.appendChild(node); }

function parseHtml(html) {
  const root = new El('#document');
  let at = root;
  for (const [token, raw, tag, attributes] of html.matchAll(/<!--[\s\S]*?-->|<!doctype[^>]*>|<script[\s\S]*?<\/script>|(<\/?([a-z0-9]+)((?:\s+[^\s=>/]+(?:="[^"]*")?)*)\s*\/?>)|[^<]+/gi)) {
    if (raw === undefined) { if (token[0] !== '<') textNode(at, token); continue; }
    if (raw[1] === '/') { assert.equal(at.tag, tag, 'index.html: a tag is closed out of order'); at = at.parent; continue; }
    const node = at.appendChild(new El(tag));
    for (const [, name, value] of attributes.matchAll(/([^\s=]+)(?:="([^"]*)")?/g)) node.setAttribute(name, value ?? '');
    if (!VOID.has(tag) && !raw.endsWith('/>')) at = node;
  }
  assert.equal(at, root, 'index.html: a tag is left open');
  return root;
}

// -- style sheets: enough selectors and media for the rules of the page --

const splitTop = (text, sign) => text.split(new RegExp(sign + '(?![^(]*\\))')).map((part) => part.trim()).filter(Boolean);
const PART = /:not\(((?:[^()]|\([^()]*\))*)\)|::?[a-z-]+(?:\([^)]*\))?|\[([a-z-]+)(?:="([^"]*)")?\]|#[\w-]+|\.[\w-]+|\*|[\w-]+/gi;
function compound(node, text, states) {
  return [...text.matchAll(PART)].every(([part, not, name, value]) => {
    if (not !== undefined) return !splitTop(not, ',').some((one) => compound(node, one, states));
    if (part[0] === '[') return node.getAttribute(name) !== null && (value === undefined || node.getAttribute(name) === value);
    if (part[0] === '#') return node.id === part.slice(1);
    if (part[0] === '.') return node.classList.contains(part.slice(1));
    if (part[0] === ':') return part === ':root' ? node.tag === 'html' : part === ':disabled' ? node.disabled : states.includes(part);
    return part === '*' || node.tag === part;
  });
}
function matches(node, selector, states = []) {
  return splitTop(selector, ',').some((one) => {
    const steps = one.replace(/\s*([>+~])\s*/g, ' $1 ').split(/\s+(?![^([]*[\])])/);
    const from = (target, i) => {
      if (!compound(target, steps[i], states)) return false;
      if (i === 0) return true;
      const sign = /^[>+~]$/.test(steps[i - 1]) ? steps[i - 1] : ' ';
      const next = sign === ' ' ? i - 1 : i - 2;
      const beside = target.parent === null ? [] : target.parent.children.filter((child) => child.tag !== '#text');
      const before = beside.slice(0, beside.indexOf(target)).reverse();
      const near = { ' ': path(target.parent), '>': path(target.parent).slice(0, 1), '+': before.slice(0, 1), '~': before }[sign];
      return near.some((one2) => from(one2, next));
    };
    return from(node, steps.length - 1);
  });
}
function rulesOf(css, media = []) {
  const out = [];
  for (let at = 0; ;) {
    const open = css.indexOf('{', at);
    if (open < 0) return out;
    let end = open + 1;
    for (let depth = 1; depth > 0; end += 1) depth += { '{': 1, '}': -1 }[css[end]] ?? 0;
    const head = css.slice(at, open).trim(); const body = css.slice(open + 1, end - 1);
    if (head.startsWith('@media')) out.push(...rulesOf(body, [...media, head.slice(6).trim()]));
    else if (head[0] !== '@') {
      const set = body.split(';').filter((one) => one.includes(':')).map((one) => [one.slice(0, one.indexOf(':')).trim(), squeeze(one.slice(one.indexOf(':') + 1))]);
      for (const selector of splitTop(head, ',')) out.push({ media, selector, set });
    }
    at = end;
  }
}
const sheets = [...HTML.matchAll(/<link rel="stylesheet" href="([^"]+)">/g)].map((found) => found[1]).filter((href) => href !== 'css/tokens.css');
const RULES = sheets.flatMap((href) => rulesOf(readFileSync(new URL(href, WEB), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '')));
const weight = (selector) => [/#[\w-]+/g, /\.[\w-]+|\[[^\]]+\]|(?<!:):(?!not)[\w-]+/g, /(?<![\w.#:[="-])[a-z][\w-]*/g]
  .map((kind) => (selector.replace(/"[^"]*"/g, '').match(kind) ?? []).length).reduce((sum, count) => sum * 100 + count, 0);
// The value a property ends up with, or null. A phone held upright is the screen; asked names the settings that are on.
function styled(node, prop, asked = [], states = []) {
  const holds = (query) => query.split(/\s+and\s+/).every((one) => asked.includes(one) || ['(orientation: portrait)', '(pointer: coarse)'].includes(one));
  let best = null;
  RULES.forEach((rule, order) => {
    const found = rule.set.filter(([name]) => name === prop).pop();
    if (found === undefined || !rule.media.every(holds) || !matches(node, rule.selector, states)) return;
    const rank = weight(rule.selector) * 1e5 + order;
    if (best === null || rank > best.rank) best = { rank, value: found[1] };
  });
  return best === null ? null : best.value;
}

// -- one browser tab --

// The long timers of the page, such as the cap of a take, never hold the test run open.
const realTimer = globalThis.setTimeout;
globalThis.setTimeout = (fn, ms, ...rest) => { const timer = realTimer(fn, ms, ...rest); if (ms >= 1000) timer.unref(); return timer; };

const settle = async () => { for (let i = 0; i < 12; i += 1) await new Promise((resolve) => { setTimeout(resolve, 0); }); };
const reply = (status, body = null) => ({ status, headers: { get: () => null }, json: async () => body, text: async () => JSON.stringify(body) });
const JOB = { upload: reply(202, { job_id: 'job-1', status: 'queued' }), done: (text) => reply(200, { status: 'done', result: { text } }) };
class AudioContextFake { constructor() { this.sampleRate = 16000; } createMediaStreamSource() { return {}; } createScriptProcessor() { return {}; } }
const stream = () => ({ getTracks: () => [{ stop() {} }], getAudioTracks: () => [{}] });

// A store and a channel two tabs can share.
function browser() {
  const slot = { record: null, hold: null }; const channels = [];
  return {
    slot,
    store: {
      available: () => true, forgetMemory() {},
      persist: async (record) => { slot.record = { ...record, dek: new Uint8Array(record.dek) }; return true; },
      restore: async () => { await slot.hold; return slot.record === null ? null : { ...slot.record, dek: new Uint8Array(slot.record.dek) }; },
      wipe: async () => { slot.record = null; return true; },
    },
    channelFactory() {
      const one = { fns: [], addEventListener(type, fn) { one.fns.push(fn); }, postMessage(data) { for (const other of channels) if (other !== one) for (const fn of other.fns) fn({ data }); }, close() {} };
      channels.push(one);
      return one;
    },
  };
}

async function openTab({ answers = {}, secure = true, getUserMedia = async () => stream(), AudioContext = AudioContextFake, shared = browser() } = {}) {
  const root = parseHtml(HTML);
  const document = Object.assign(root, {
    documentElement: root.children.find((node) => node.tag === 'html'),
    createElement: (tag) => new El(tag), createElementNS: (space, tag) => new El(tag),
    getElementById: (id) => walk(root).find((node) => node.id === id) ?? null,
  });
  globalThis.document = document;
  globalThis.localStorage = poisoned('localStorage'); globalThis.sessionStorage = poisoned('sessionStorage');
  globalThis.getComputedStyle = () => ({ getPropertyValue: () => '6' });
  const listeners = []; const sent = []; const copied = [];
  const fire = async (type, event = {}) => { for (const one of listeners) if (one.type === type) one.fn(event); await settle(); };
  const window = { isSecureContext: secure, AudioContext, navigator: { mediaDevices: { getUserMedia } }, addEventListener: (type, fn) => listeners.push({ type, fn }) };
  const location = { hash: '', origin: 'https://page.test', host: 'page.test' };
  const table = {
    '/v1/auth/salt': reply(200, saltAnswer().body), '/v1/auth/login': reply(200, loginAnswer().body), '/v1/sync/pending-sealed': reply(200, []),
    '/v1/auth/devices': reply(200, { devices: [] }), '/v1/audio/transcriptions': JOB.upload, '/v1/jobs/job-1': JOB.done('hello out there'), ...answers,
  };
  initSitePage({
    document, window, location, history: { replaceState(state, title, url) { location.hash = url; } },
    fetch: async (url, init = {}) => { sent.push({ url, init }); return table[url] ?? reply(204); },
    crypto: { available: true, derive: async () => ({ kek: new Uint8Array(KEK), verifier: new Uint8Array(VERIFIER) }), boxPublicKey: async () => new Uint8Array(BOX_PUB) },
    clipboard: { writeText: async (text) => { copied.push(text); } }, store: shared.store, channelFactory: shared.channelFactory,
  });
  await settle();

  const shown = (node) => path(node).every((one) => !one.hidden && one.tag !== 'head' && (!one.classList.contains('site-nav') || styled(one, 'display') !== 'none'));
  const all = () => walk(document).filter(shown);
  const screen = () => squeeze(all().filter((node) => node.tag === '#text').map((node) => node.data).join(' '));
  const nameOf = (node) => {
    const label = node.tag === 'input' ? walk(document).find((one) => one.tag === 'label' && one.htmlFor === node.id) : node;
    const alt = walk(node).filter((one) => one.tag === 'img').map((one) => one.getAttribute('alt'))[0] ?? '';
    return squeeze(node.getAttribute('aria-label') ?? ((label?.textContent ?? '').trim() || alt));
  };
  const controls = () => all().filter((node) => ['button', 'input'].includes(node.tag) ? !node.disabled : node.tag === 'a' && node.href !== '');
  const names = () => controls().map(nameOf);
  const find = (name) => controls().filter((node) => nameOf(node).toLowerCase() === name.toLowerCase());
  const tab = {
    location, sent, copied, shared, fire, all, screen, controls, names, nameOf, answer: (url, next) => { table[url] = next; },
    has: (name) => find(name).length > 0, // The form's own button stands before a link of the same name.
    get: (name) => find(name).find((node) => node.type === 'submit') ?? find(name)[0],
    async type(name, text) { assert.ok(tab.has(name), `no field "${name}" is in reach`); tab.get(name).value = text; },
    async press(name) {
      assert.ok(tab.has(name), `nothing named "${name}" is in reach; in reach: ${names().join(', ')}`);
      globalThis.document = document;
      const node = tab.get(name);
      if (node.type === 'checkbox') node.checked = !node.checked;
      node.dispatch('click');
      if (node.tag === 'button' && node.type === 'submit') node.closest('form').dispatch('submit');
      if (node.tag === 'a') { location.hash = node.href; await fire('hashchange'); }
      await settle();
    },
    async signIn({ keep = false } = {}) {
      await tab.type('Username', 'account one'); await tab.type('Password', 'typed sample text');
      if (keep) await tab.press('Keep me signed in');
      await tab.press('Log In');
    },
    async signOut() { await tab.press('Menu'); await tab.press('Sign out'); },
    async dictate() { await tab.press('Tap to talk'); await tab.press('Done'); },
    // The words of the live regions on the screen, which a screen reader speaks when they change.
    spoken: () => squeeze(all().filter((node) => node.getAttribute('aria-live') !== null).map((node) => node.textContent).join(' ')),
  };
  return tab;
}
const signedOutHome = (tab) => tab.has('Password') && tab.has('Log In') && !tab.has('Tap to talk');
const signedInHome = (tab) => tab.has('Tap to talk') && !tab.has('Password') && !tab.has('Log In');

// -- signing in and out --

test('Home signs a person in and out again, and keeps no word of the session', async () => {
  const tab = await openTab();
  assert.ok(signedOutHome(tab), 'a signed-out Home does not offer the sign-in');
  await tab.signIn();
  assert.ok(signedInHome(tab), 'a signed-in Home does not offer the microphone alone');
  await tab.dictate();
  assert.match(tab.screen(), /hello out there/, 'the words of a dictation do not show on Home');
  await tab.signOut();
  assert.ok(signedOutHome(tab), 'after a sign-out Home does not offer the sign-in');
  assert.match(tab.spoken(), /You are signed out\./, 'a sign-out is not said');
  assert.doesNotMatch(tab.screen(), /hello out there/, 'words of the ended session show');
  const outs = tab.sent.filter((call) => call.url === '/v1/auth/logout');
  assert.deepEqual(outs.map((call) => call.init.headers.Authorization), ['Bearer ' + sessionText], 'the server is not told once about the sign-out');
  await tab.signIn();
  assert.doesNotMatch(tab.screen(), /hello out there/, 'the next person sees words of the session before');
});

test('a wrong password says so on Home and the form can be used again', async () => {
  const answers = { '/v1/auth/login': reply(401) };
  const tab = await openTab({ answers });
  await tab.signIn();
  assert.match(tab.spoken(), /The username or the password is not right\./);
  assert.ok(signedOutHome(tab), 'the form is out of reach after a wrong password');
  assert.equal(tab.get('Password').value, '', 'the typed password stays in the field');
});

test('Keep me signed in starts unticked, shows its notice, and a new page opens signed in', async () => {
  const shared = browser();
  const tab = await openTab({ shared });
  assert.equal(tab.get('Keep me signed in').checked, false, 'the box is ticked for the person');
  await tab.signIn({ keep: true });
  await tab.press('Menu');
  assert.match(tab.screen(), /Signed in on this browser/, 'the notice of a kept sign-in is not to be found');
  const next = await openTab({ shared });
  assert.ok(signedInHome(next), 'a kept sign-in does not open signed in');
  assert.equal(next.sent.some((call) => call.url === '/v1/auth/login'), false, 'a kept sign-in signs in again');
  const plain = await openTab();
  await plain.signIn();
  await plain.press('Menu');
  assert.doesNotMatch(plain.screen(), /Signed in on this browser/, 'the notice shows for a sign-in that is not kept');
});

test('a sign-in with nothing wrong shows no line, and results that could not be saved show one', async () => {
  const line = (tab) => squeeze(tab.all().filter((node) => node.getAttribute('role') === 'status').map((node) => node.textContent).join(' '));
  const good = await openTab();
  await good.signIn();
  assert.equal(line(good), '', 'a plain sign-in shows a line');
  const bad = await openTab({ answers: { '/v1/sync/pending-sealed': reply(500) } });
  await bad.signIn();
  assert.ok(signedInHome(bad), 'results that could not be saved stop the sign-in');
  assert.match(line(bad), /may be missing from History/, 'results that could not be saved are not named');
});

test('a session the server has ended says so and offers the sign-in, with no logout call', async () => {
  const tab = await openTab({ answers: { '/v1/audio/transcriptions': reply(401) } });
  await tab.signIn();
  await tab.dictate();
  assert.match(tab.spoken(), /Your session ended, so sign in again\./);
  assert.ok(signedOutHome(tab), 'the sign-in is not offered after the session ended');
  assert.equal(tab.sent.some((call) => call.url === '/v1/auth/logout'), false);
});

test('a first visit reaches the setup from Home, and the install code goes to the server and lands signed in', async () => {
  const code = toUrlSafe43(patterned(0x21, 32));
  const answers = {
    '/v1/auth/register': reply(400, { error: 'invalid_field', message: 'invalid field' }),
    '/v1/auth/login': reply(200, { ...loginAnswer().body, ...KEYLESS_LOGIN }), '/v1/auth/keys': reply(200, { key_version: 1 }),
  };
  const tab = await openTab({ answers });
  await tab.press('First time on this server? Set up the admin account');
  assert.equal(tab.location.hash, '#setup');
  const codeBox = tab.names().find((name) => /^Install code/.test(name));
  assert.ok(codeBox, 'the setup has no field for the install code');
  const fill = async () => { await tab.type('Username', 'owner'); await tab.type('Password', 'typed sample text'); };
  await fill();
  await tab.press('Create account');
  assert.match(tab.spoken(), /install code/i, 'a missing install code is not named');
  await fill();
  await tab.type(codeBox, code);
  tab.answer('/v1/auth/register', reply(201, { username: 'owner', role: 'admin' }));
  await tab.press('Create account');
  const calls = tab.sent.filter((call) => call.url === '/v1/auth/register').map((call) => JSON.parse(call.init.body).install_code);
  assert.deepEqual(calls, [undefined, code], 'the install code does not reach the server as typed');
  assert.ok(signedInHome(tab), 'the new account does not land on Home signed in');
  assert.match(tab.spoken(), /owner/, 'the new account is not named');
});

// -- the microphone --
const gone = async () => { throw new Error('refused'); };
const REFUSALS = [
  ['insecure', { secure: false }], ['refused', { getUserMedia: gone }], ['no-stream', { getUserMedia: async () => null }],
  ['no-audio', { getUserMedia: async () => ({ getTracks: () => [], getAudioTracks: () => [] }) }],
  ['no-context', { AudioContext: class { constructor() { throw new Error('no context'); } } }], ['no-source', { AudioContext: class {} }],
  ['failed', { answers: { '/v1/audio/transcriptions': reply(500) } }], ['failed-job', { answers: { '/v1/jobs/job-1': reply(200, { status: 'failed', error: 'x' }) } }],
  ['expired', { answers: { '/v1/jobs/job-1': reply(404) } }], ['bad-format', { answers: { '/v1/jobs/job-1': reply(400) } }],
];
for (const [reason, options] of REFUSALS) {
  test(`the microphone shows its sentence on Home and can be tapped again: ${reason}`, async () => {
    const tab = await openTab(options);
    await tab.signIn();
    assert.equal(tab.screen().includes(SENTENCES[reason]), false, 'the sentence shows before a tap');
    await tab.press('Tap to talk');
    if (tab.has('Done')) await tab.press('Done');
    assert.equal(tab.screen().split(SENTENCES[reason]).length, 2, `the sentence does not show once; on the screen: ${tab.screen()}`);
    assert.ok(tab.has('Tap to talk'), 'the microphone cannot be tapped again');
    assert.equal(tab.has('Cancel') || tab.has('Done') || tab.has('Copy'), false, 'a control of a take is left in reach');
  });
}

test('the microphone, Cancel, Done and Copy have their names, their order and their state for a screen reader', async () => {
  const tab = await openTab();
  const order = (...names) => {
    let at = -1;
    for (const name of names) { at = tab.names().indexOf(name, at + 1); assert.ok(at >= 0, `${names.join(', ')} are not reached in this order: ${tab.names().join(', ')}`); }
  };
  order('Menu', 'Breaker', 'Username', 'Password', 'Keep me signed in', 'Log In', 'Have a reset code?', 'First time on this server? Set up the admin account');
  await tab.signIn();
  order('Menu', 'Breaker', 'Tap to talk');
  assert.equal(tab.has('Cancel') || tab.has('Done') || tab.has('Copy'), false, 'a control of a take is in reach before a take');
  assert.equal(tab.get('Tap to talk').getAttribute('aria-pressed'), 'false');
  await tab.press('Tap to talk');
  order('Menu', 'Breaker', 'Tap to talk', 'Cancel', 'Done');
  assert.equal(tab.get('Tap to talk').getAttribute('aria-pressed'), 'true', 'a running take is not said as pressed');
  assert.match(tab.spoken(), /Recording/, 'a running take is not said');
  await tab.press('Cancel');
  assert.equal(tab.sent.some((call) => call.url === '/v1/audio/transcriptions'), false, 'Cancel sends the take');
  assert.doesNotMatch(tab.spoken(), /Recording/, 'a dropped take is said as running');
  await tab.dictate();
  order('Menu', 'Breaker', 'Tap to talk', 'Copy');
  await tab.press('Copy');
  assert.deepEqual(tab.copied, ['hello out there'], 'Copy does not copy the words once');
});

// The states of Home a person can be in, each with what is on the screen.
async function everyState(look) {
  const tab = await openTab();
  look('signed out', tab);
  await tab.signIn(); look('idle', tab);
  await tab.press('Tap to talk'); look('recording', tab);
  await tab.press('Done'); look('with words', tab);
}

test('every control of Home is a native one with a name, in the page order, with a focus ring', async () => {
  await everyState((state, tab) => {
    for (const node of tab.controls()) {
      const what = `${state}: ${node.tag} "${tab.nameOf(node)}"`;
      assert.notEqual(tab.nameOf(node), '', `${what} has no name`);
      assert.equal(node.getAttribute('tabindex'), null, `${what} is taken out of the page order`);
      const ring = styled(node, 'outline', [], [':focus', ':focus-visible']);
      assert.match(ring ?? 'none', /^(calc\(.*\)|[1-9][\d.]*(px|rem|em)) solid /, `${what} has no focus ring: ${ring}`);
    }
    const loose = tab.all().filter((node) => !['button', 'a', 'input', 'form', '#document'].includes(node.tag) && node.listeners.some((one) => one.type === 'click') && node.tag !== 'nav');
    assert.deepEqual(loose.map((node) => node.tag), [], `${state}: something that is no control takes a tap`);
  });
});

// The contrast gate of the colour tokens measures these colours on the page and on the surface ground, light and dark.
const MEASURED = ['text', 'text-muted', 'primary', 'primary-hover', 'danger', 'warning', 'accent', 'sent'];
test('every word on Home stands in a pair of colours the contrast gate of the tokens measures', async () => {
  const own = (node, ...props) => { for (const one of path(node)) for (const prop of props) { const value = styled(one, prop); if (value !== null && !/^(none|transparent|inherit|0)/.test(value)) return value; } return 'nothing'; };
  const token = (value) => /^var\(--color-([a-z-]+)\)$/.exec(value)?.[1] ?? value;
  let words = 0;
  await everyState((state, tab) => {
    for (const node of tab.all().filter((one) => one.tag === '#text' && one.data.trim() !== '')) {
      const pair = [token(own(node.parent, 'color')), token(own(node.parent, 'background-color', 'background'))];
      const measured = (ink, ground) => MEASURED.includes(ink) && ['bg', 'surface'].includes(ground);
      words += 1;
      assert.ok(measured(...pair) || measured(pair[1], pair[0]), `${state}: "${node.data.trim()}" is ${pair.join(' on ')}, a pair nobody measures`);
    }
  });
  assert.ok(words > 20, 'too few words are read');
});

const REDUCED = ['(prefers-reduced-motion: reduce)'];
const FORCED = ['(forced-colors: active)'];
const drawn = (tab, asked) => tab.all().filter((node) => node.tag !== '#text' && path(node).every((one) => styled(one, 'display', asked) !== 'none'));

test('with reduced motion nothing on Home moves', async () => {
  const moving = (node, asked) => ['animation', 'transition'].map((prop) => styled(node, prop, asked)).filter((value) => value !== null && !/^(none|0s)/.test(value));
  let seen = 0;
  await everyState((state, tab) => {
    for (const node of drawn(tab, REDUCED)) {
      seen += moving(node, []).length;
      assert.deepEqual(moving(node, REDUCED), [], `${state}: ${node.tag} "${node.className}" moves`);
    }
  });
  assert.ok(seen > 0, 'nothing on Home moves without the setting, so this test holds nothing');
});

test('with forced colours the microphone, the cross and the check are drawn in system colours', async () => {
  const paint = (node, prop) => { for (const one of path(node)) { const value = styled(one, prop, FORCED) ?? one.getAttribute(prop); if (value !== null) return value; } return prop === 'fill' ? 'black' : 'none'; };
  const tab = await openTab();
  await tab.signIn();
  await tab.press('Tap to talk');
  for (const name of ['Tap to talk', 'Cancel', 'Done']) {
    const shapes = drawn(tab, FORCED).filter((node) => ['path', 'rect', 'circle', 'ellipse', 'polygon'].includes(node.tag) && tab.get(name).contains(node));
    const paints = shapes.flatMap((node) => [paint(node, 'fill'), paint(node, 'stroke')]);
    assert.ok(paints.some((value) => /^(CanvasText|ButtonText)$/.test(value)), `"${name}" is drawn with no system colour`);
    assert.deepEqual(paints.filter((value) => !/^(CanvasText|ButtonText|Canvas|ButtonFace|Highlight|none)$/.test(value)), [], `"${name}" keeps a colour of its own`);
  }
});

// -- other tabs and the back button --

test('a sign-out in a second tab signs this Home out and takes its words away', async () => {
  const shared = browser();
  const first = await openTab({ shared });
  await first.signIn({ keep: true });
  await first.dictate();
  const second = await openTab({ shared });
  assert.ok(signedInHome(second), 'the second tab does not share the kept sign-in');
  await second.signOut();
  assert.ok(signedOutHome(first), 'the first tab stays signed in');
  assert.match(first.spoken(), /You are signed out\./);
  assert.doesNotMatch(first.screen(), /hello out there/, 'the first tab keeps the words');
  assert.equal(shared.slot.record, null, 'the kept sign-in stays in the storage');
});

test('back to a page the browser held: signed out until the kept sign-in is read, then signed in', async () => {
  let released = 0;
  const tab = await openTab({ getUserMedia: async () => ({ getTracks: () => [{ stop() { released += 1; } }], getAudioTracks: () => [{}] }) });
  await tab.signIn({ keep: true });
  await tab.press('Tap to talk');
  assert.equal(released, 0, 'the microphone is let go while a take runs');
  await tab.fire('pagehide');
  assert.equal(released, 1, 'a page that goes away keeps the microphone open');
  let release;
  tab.shared.slot.hold = new Promise((resolve) => { release = resolve; });
  await tab.fire('pageshow', { persisted: true });
  assert.ok(signedOutHome(tab), 'the held page shows a signed-in Home before the sign-in is read');
  release();
  await settle();
  assert.ok(signedInHome(tab), 'the kept sign-in does not come back');
  assert.equal(tab.has('Done'), false, 'the take of the page that went away goes on');
  assert.equal(tab.sent.some((call) => call.url === '/v1/audio/transcriptions'), false, 'the take of the page that went away is sent');
  const plain = await openTab();
  await plain.signIn();
  await plain.fire('pagehide');
  await plain.fire('pageshow', { persisted: true });
  assert.ok(signedOutHome(plain), 'a sign-in that is not kept comes back');
});

// -- what the next person sees --

// Makes the first account on the setup screen, as a person does, and signs it in.
async function makeAccount(tab) {
  tab.answer('/v1/auth/register', reply(201, { username: 'owner', role: 'admin' }));
  tab.answer('/v1/auth/login', reply(200, { ...loginAnswer().body, ...KEYLESS_LOGIN }));
  tab.answer('/v1/auth/keys', reply(200, { key_version: 1 }));
  tab.location.hash = '#setup'; await tab.fire('hashchange');
  await tab.type('Username', 'owner'); await tab.type('Password', 'typed sample text');
  await tab.press('Create account');
  assert.match(tab.screen(), /signed in as owner/, 'the new account is not signed in');
}

test('an account made while another person is signed in does not show the words of that person', async () => {
  const tab = await openTab();
  await tab.signIn(); await tab.dictate();
  assert.match(tab.screen(), /hello out there/);
  await makeAccount(tab);
  assert.doesNotMatch(tab.screen(), /hello out there/, 'the second person reads the words of the first');
  assert.equal(tab.has('Copy'), false, 'the second person can copy the words of the first');
  assert.ok(signedInHome(tab), 'Home does not open for the new account');
});

test('a page that comes back signed out does not say who is signed in', async () => {
  const tab = await openTab();
  await makeAccount(tab);
  await tab.fire('pagehide'); await tab.fire('pageshow', { persisted: true });
  assert.ok(signedOutHome(tab), 'the page is not signed out');
  assert.doesNotMatch(tab.screen(), /owner/, 'the signed-out page names the person');
});

test('while a take is sent the word is on the screen, and one live region says it', async () => {
  let answer; const upload = new Promise((resolve) => { answer = resolve; });
  const tab = await openTab({ answers: { '/v1/audio/transcriptions': upload } });
  await tab.signIn();
  await tab.press('Tap to talk'); await tab.press('Done');
  const lines = tab.all().filter((node) => squeeze(node.textContent) === 'Sending' && node.getAttribute('aria-live') !== null);
  assert.equal(lines.length, 2, 'the line under the card or the line of the microphone is empty');
  assert.equal(lines.filter((node) => node.getAttribute('aria-live') === 'polite').length, 1, 'the word is said twice or not at all');
  answer(reply(500)); await settle();
  assert.ok(!/Sending/.test(tab.screen()), 'the word stays after the take');
  assert.ok(tab.all().some((node) => node.getAttribute('role') === 'status' && node.getAttribute('aria-live') === 'polite' && node.textContent !== ''),
    'the sentence that follows is not said');
});
