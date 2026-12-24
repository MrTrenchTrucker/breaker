import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { mountAdminPanel } from '../../main/resources/web/js/admin-panel.js';
import * as serviceView from '../../main/resources/web/js/admin-service-view.js';
import { createAdminServiceNet } from '../../main/resources/web/js/admin-service-net.js';
import { nextBanner, parseStatus } from '../../main/resources/web/js/status-banner.js';
import { createHomeStatus } from '../../main/resources/web/js/home-status.js';
import { allText, fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

// What the transcription service form says about the service in use, and the way back to the server's own setting.
// Every expected sentence stands here as a literal, so a changed word in the table turns a named test red.

globalThis.document = fakeDocument();

const TOKEN = 'admin session sample';
const SVC = '/v1/admin/transcription-service';
const TEST = '/v1/admin/test-service';
const KEY = 'SECRET-KEY-123';

const NOTES = {
  reading: 'Reading the saved settings.',
  read_failed: 'The saved settings could not be read.',
  own: "In use: the server's own setting. Nothing is saved here.",
  saved: 'In use: the service saved here.',
  saved_now: 'In use from now on: the service saved here. The change can take 10 seconds.',
  saved_no_answer: 'Saved, but the service did not pass the test. Dictations sent there can fail, and their audio is then deleted.',
  saved_key_refused: 'Saved, but the service refused the API key. Dictations sent there can fail, and their audio is then deleted.',
  saved_key_missing: 'Saved, but the service wants an API key. Dictations sent there can fail, and their audio is then deleted.',
  not_in_use: 'Saved earlier and not in use. Press Save to use it, or remove it below.',
  not_in_use_off: 'Switch it on first, or Save turns server dictations off.',
  off: 'Switched off. New server dictations are refused. Waiting ones go on when you switch it on again.',
  key_will_drop: 'The saved API key belongs to the old address. Saving removes it. Type a key if the new address needs one.',
  key_dropped: 'The old API key was removed.',
  save_refused: 'The server refused these settings. Check the name and the address.',
  test_off: 'Switched off. Switch it on and save, then test.',
  test_key_refused: 'Connection test: the service refused the API key.',
  test_key_missing: 'Connection test: the service wants an API key.',
  test_setting_unknown: 'Connection test: the server could not read the setting.',
  state_off: 'Transcription service: switched off.',
  remove: "Use the server's own setting",
  remove_ask: 'Remove the service saved here? The server then uses its own setting.',
  remove_ask_key: 'Remove the service saved here and its API key? The server then uses its own setting.',
  remove_ask_off: 'Server dictations are accepted again.',
  remove_yes: 'Remove',
  remove_no: 'Cancel',
  removed: "Removed. In use: the server's own setting. The change can take 10 seconds.",
  remove_failed: 'Could not remove the saved service.',
};
const HINT = 'Without /v1 at the end. A host name with an underscore (_) does not work.';
const SAVE_FIRST = 'Save first: the test checks the saved settings.';

const EMPTY = { name: '', base_url: '', api_key_set: false, enabled: false };
const ROW = { name: 'speech', base_url: 'http://a.example:8000', api_key_set: true, enabled: true };
const ROW_NO_KEY = { ...ROW, api_key_set: false };
const ROW_OFF = { ...ROW, enabled: false };
const ROW_UNUSED = { ...ROW, api_key_set: false, in_use: false };

const settle = () => new Promise((resolve) => setImmediate(resolve));
const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// A status answer: sync-api and whisper-server are up, and speech is the entry of the speech service when there is one.
function statusBody(speech, whisperUp = true) {
  const services = [{ name: 'sync-api', up: true }, { name: 'whisper-server', up: whisperUp }];
  if (speech !== undefined) services.push({ name: 'speech-service', ...speech });
  return { services };
}

// The panel with the real service view and the real net over a server that holds one row. Every call is recorded, and
// each answer can be replaced by a number (that status, no body), an Error (no answer) or a function.
async function page({ row = EMPTY, open = true } = {}) {
  const server = { row, status: statusBody({ up: true }), test: { reachable: true }, get: null, put: null, del: null };
  const calls = [];
  const answer = (value) => {
    if (value instanceof Error) throw value;
    if (typeof value === 'number') return { status: value, json: async () => { throw new Error('no body'); } };
    return { status: 200, json: async () => value };
  };
  const fetchFn = async (url, init = {}) => {
    const method = init.method ?? 'GET';
    calls.push({ method, url, body: init.body, headers: init.headers });
    const pick = async (value, usual) => answer(typeof value === 'function' ? await value() : value ?? usual());
    if (url === '/v1/status') return pick(server.status, () => null);
    if (url === TEST) return pick(server.test, () => null);
    if (url !== SVC) return answer({});
    if (method === 'GET') return pick(server.get, () => server.row);
    if (method === 'DELETE') return pick(server.del, () => { server.row = EMPTY; return server.row; });
    return pick(server.put, () => {
      const sent = JSON.parse(init.body);
      const same = server.row.base_url !== '' && new URL(server.row.base_url).origin === new URL(sent.base_url).origin;
      server.row = {
        name: sent.name, base_url: sent.base_url, enabled: sent.enabled,
        api_key_set: sent.api_key !== undefined || (same && server.row.api_key_set),
      };
      return server.row;
    });
  };
  const roots = {};
  for (const name of ['status', 'users', 'tokens', 'store', 'settings', 'gitTag', 'service', 'updates']) roots[name] = fakeElement('div');
  const session = { signedOut: 0 };
  const none = () => {};
  const panel = mountAdminPanel(roots, {
    getToken: () => TOKEN,
    onSignedOut: () => { session.signedOut += 1; },
    fetchFn,
    format: String,
    now: () => 0,
    mounts: { users: none, tokens: none, store: none, settings: none, service: serviceView.mountAdminService, updates: none },
  });
  if (open) await panel.refreshStatus();
  const root = roots.service;
  const all = () => walk(root);
  const button = (words) => all().find((element) => element.tag === 'button' && element.text === words);
  const field = (name) => root.querySelector('[name=' + name + ']');
  const page = {
    server, calls, roots, root, panel, session, button, field,
    line: () => root.children[0].text,
    note: () => root.children[1].text,
    sent: (method, url = SVC) => calls.filter((call) => call.method === method && call.url === url),
    // Types into a field. With quiet the field changes without an input event, as a password manager can do it.
    type: async (name, value, { quiet = false } = {}) => {
      field(name).value = value;
      if (!quiet) await field(name).fire('input');
    },
    flip: () => all().find((element) => element.attributes.role === 'switch').click(),
    save: () => root.querySelector('form').fire('submit'),
    test: () => button('Test connection').click(),
    keyShows: () => [...walk(root), ...walk(roots.status)].some((element) => [element.value, element.text, element.placeholder, ...element.writes, ...Object.values(element.attributes)]
      .some((text) => String(text ?? '').includes(KEY))),
  };
  return page;
}

test('SERVICE_NOTES holds the exact sentences and is frozen', () => {
  assert.deepEqual({ ...serviceView.SERVICE_NOTES }, NOTES);
  assert.equal(Object.isFrozen(serviceView.SERVICE_NOTES), true);
});

// The note line

test('the note is a live line of its own between the state line and the form, and is no field row', async () => {
  const p = await page({ open: false });
  const note = p.root.children[1];
  assert.equal(note.className, 'service-note');
  assert.equal(note.attributes.role, 'status');
  assert.equal(p.root.children[2].tag, 'form');
  assert.equal(note.text, NOTES.reading);
});

test('the note names the service in use for each saved state', async () => {
  const cases = [
    ['nothing saved', EMPTY, NOTES.own],
    ['saved and on', ROW, NOTES.saved],
    ['saved and off', ROW_OFF, NOTES.off],
    ['saved, on and not in use', ROW_UNUSED, NOTES.not_in_use],
    ['saved, off and not in use', { ...ROW_UNUSED, enabled: false }, NOTES.not_in_use + ' ' + NOTES.not_in_use_off],
  ];
  for (const [name, row, want] of cases) {
    const p = await page({ row });
    assert.equal(p.note(), want, name);
  }
});

test('saved settings that cannot be read are named, and Test then sends nothing', async () => {
  for (const get of [503, new Error('offline')]) {
    const p = await page({ open: false });
    p.server.get = get;
    await p.panel.refreshStatus();
    assert.equal(p.note(), NOTES.read_failed);
    await p.test();
    assert.equal(p.line(), NOTES.read_failed);
    assert.equal(p.sent('POST', TEST).length, 0);
  }
});

test('the saved settings are read also when the status answer cannot be understood', async () => {
  for (const status of [503, { services: [] }, new Error('offline')]) {
    const p = await page({ row: ROW, open: false });
    p.server.status = status;
    await p.panel.refreshStatus();
    assert.equal(p.note(), NOTES.saved);
    assert.equal(p.field('base_url').value, ROW.base_url);
    assert.equal(allText(p.roots.status), 'The service status could not be read.');
  }
});

test('the address field carries the hint about /v1 and the underscore, tied to it for a screen reader', async () => {
  const p = await page();
  const hint = walk(p.root).find((element) => element.className === 'service-hint');
  assert.ok(hint, 'no hint line');
  assert.equal(hint.text, HINT);
  assert.equal(p.field('base_url').attributes['aria-describedby'], hint.id);
});

// The saved key and a new address

test('sameServer compares scheme, host and port and leaves the path out', () => {
  const cases = [
    ['http://a.example:8000', 'http://a.example:8000/other', true],
    ['http://a.example', 'http://a.example:80', true],
    ['https://a.example:443/x', 'HTTPS://A.Example', true],
    ['http://a.example', 'https://a.example', false],
    ['http://a.example:8000', 'http://a.example:8001', false],
    ['http://a.example', 'http://b.example', false],
    ['http://a.example', 'not an address', true],
    ['http://a.example', '', true],
  ];
  for (const [saved, typed, want] of cases) assert.equal(serviceView.sameServer(saved, typed), want, saved + ' and ' + typed);
});

test('typing an address on another server says that saving removes the key, and takes it back when it does not apply', async () => {
  const p = await page({ row: ROW });
  assert.equal(p.field('api_key').placeholder, 'Leave blank to keep current');
  await p.type('base_url', 'http://b.example:8000');
  assert.equal(p.note(), NOTES.key_will_drop);
  assert.equal(p.field('api_key').placeholder, '', 'a blank key is not kept for another server');
  await p.type('api_key', KEY);
  assert.equal(p.note(), NOTES.saved, 'a typed key replaces the saved one, so nothing is lost unannounced');
  await p.type('api_key', '');
  assert.equal(p.note(), NOTES.key_will_drop);
  await p.type('base_url', ROW.base_url + '/path');
  assert.equal(p.note(), NOTES.saved);
  assert.equal(p.field('api_key').placeholder, 'Leave blank to keep current');
  assert.equal(p.sent('PUT').length, 0);
});

test('a Save whose warning is not on the screen shows it and sends nothing, the next Save sends', async () => {
  const p = await page({ row: ROW });
  await p.type('base_url', 'http://b.example:8000', { quiet: true });
  await p.save();
  assert.equal(p.sent('PUT').length, 0, 'the first Save sent the address before the warning');
  assert.equal(p.note(), NOTES.key_will_drop);
  await p.save();
  assert.equal(p.sent('PUT').length, 1);
  assert.equal(p.note(), NOTES.saved_now + ' ' + NOTES.key_dropped);
});

test('a Save with the warning on the screen sends at once', async () => {
  const p = await page({ row: ROW });
  await p.type('base_url', 'http://b.example:8000');
  await p.save();
  assert.equal(p.sent('PUT').length, 1);
  assert.equal(JSON.parse(p.sent('PUT')[0].body).api_key, undefined);
});

test('a warning that stands behind the open question is shown before the address is sent', async () => {
  const p = await page({ row: ROW });
  await p.type('base_url', 'http://b.example:8000');
  await p.button(NOTES.remove).click();
  await p.save();
  assert.equal(p.sent('PUT').length, 0);
  assert.equal(p.note(), NOTES.key_will_drop);
});

test('the same server under another path, or with no saved key, is saved without a warning', async () => {
  const cases = [
    [ROW, ROW.base_url + '/speech'],
    [{ ...ROW, base_url: 'http://a.example' }, 'http://a.example:80'],
    [ROW_NO_KEY, 'http://b.example:8000'],
  ];
  for (const [row, typed] of cases) {
    const p = await page({ row });
    await p.type('base_url', typed);
    assert.equal(p.note(), NOTES.saved, typed);
    await p.save();
    assert.equal(p.sent('PUT').length, 1, typed);
    assert.equal(p.note(), NOTES.saved_now, typed);
  }
});

test('a key the server dropped without a warning before is named after the Save', async () => {
  const p = await page({ row: ROW });
  p.server.put = { ...ROW, api_key_set: false };
  await p.save();
  assert.equal(p.note(), NOTES.saved_now + ' ' + NOTES.key_dropped);
});

test('a Save that fails with a typed key warns again before the next Save goes without it', async () => {
  const p = await page({ row: ROW });
  await p.type('base_url', 'http://b.example:8000');
  await p.type('api_key', KEY);
  p.server.put = 503;
  await p.save();
  assert.equal(p.line(), 'Save failed.');
  assert.equal(p.field('api_key').value, '');
  assert.equal(p.note(), NOTES.key_will_drop);
});

test('a key no header can carry is refused in the form and not sent', async () => {
  const p = await page({ row: ROW });
  for (const key of ['two words', 'schl\u00fcssel']) {
    await p.type('api_key', key);
    await p.save();
    assert.equal(p.root.querySelector('.field-error').text, 'API key must be plain letters, digits and signs without spaces');
  }
  assert.equal(p.sent('PUT').length, 0);
});

test('settings the server refuses are named at the address, and the next Save takes the sentence away', async () => {
  const p = await page({ row: ROW });
  p.server.put = 400;
  await p.save();
  assert.equal(p.line(), 'Save failed.');
  assert.equal(p.root.querySelector('.field-error').text, NOTES.save_refused);
  assert.equal(p.field('base_url').attributes['aria-invalid'], 'true');
  p.server.put = null;
  await p.save();
  assert.equal(p.root.querySelectorAll('.field-error').length, 0);
  assert.equal(p.line(), 'Saved.');
});

// The server took the Save and its answer is lost: the fake keeps the sent row and answers nothing, or a proxy's 504.
const lostSave = (p, answer) => () => {
  const sent = JSON.parse(p.sent('PUT').at(-1).body);
  p.server.row = { name: sent.name, base_url: sent.base_url, enabled: sent.enabled, api_key_set: sent.api_key !== undefined };
  if (answer instanceof Error) throw answer;
  return answer;
};

test('a Save whose answer is lost is read again and counts when the server holds it', async () => {
  for (const answer of [new Error('offline'), 504]) {
    const p = await page({ row: ROW });
    await p.type('base_url', 'http://b.example:8000');
    p.server.put = lostSave(p, answer);
    await p.save();
    assert.equal(p.line(), 'Saved.');
    assert.equal(p.note(), NOTES.saved_now + ' ' + NOTES.key_dropped);
    assert.equal(p.sent('PUT').length, 1);
    assert.equal(p.sent('POST', TEST).length, 1);
    assert.ok(p.button(NOTES.remove));
  }
});

test('a Save the server did not take fails, the note follows the row and the typing stays', async () => {
  const p = await page({ row: EMPTY });
  await p.type('name', 'mine');
  await p.type('base_url', 'http://b.example:8000');
  p.server.put = () => { p.server.row = ROW_OFF; throw new Error('offline'); };
  await p.save();
  assert.equal(p.line(), 'Save failed.');
  assert.equal(p.field('base_url').value, 'http://b.example:8000');
  assert.equal(p.note(), NOTES.key_will_drop, 'the row that is there holds a key of another server');
  await p.type('base_url', ROW.base_url);
  assert.equal(p.note(), NOTES.off);
  assert.equal(p.sent('POST', TEST).length, 0);
  assert.ok(p.button(NOTES.remove));
});

test('a lost Save that changed only the key counts as failed, because the row looks the same either way', async () => {
  const p = await page({ row: ROW });
  await p.type('api_key', KEY);
  p.server.put = lostSave(p, new Error('offline'));
  await p.save();
  assert.equal(p.line(), 'Save failed.');
  assert.equal(p.note(), NOTES.saved);
});

test('a lost Save whose row cannot be read again leaves no claim about the service in use', async () => {
  const p = await page({ row: ROW });
  p.server.put = new Error('offline');
  p.server.get = new Error('offline');
  await p.save();
  assert.equal(p.line(), 'Save failed.');
  assert.equal(p.note(), NOTES.read_failed);
  assert.equal(p.field('base_url').value, ROW.base_url);
});

test('a Save while the saved row could not be read reads it first and warns about its key', async () => {
  const p = await page({ row: ROW, open: false });
  p.server.get = 503;
  await p.panel.refreshStatus();
  await p.type('name', 'mine');
  await p.type('base_url', 'http://b.example:8000');
  await p.save();
  assert.equal(p.sent('PUT').length, 0, 'the address went out while nobody knew the saved row');
  assert.equal(p.line(), NOTES.read_failed);
  p.server.get = null;
  await p.save();
  assert.equal(p.sent('PUT').length, 0, 'the address went out before the warning');
  assert.equal(p.note(), NOTES.key_will_drop);
  assert.equal(p.field('base_url').value, 'http://b.example:8000', 'reading the row took the typing away');
  await p.save();
  assert.equal(p.sent('PUT').length, 1);
  assert.equal(JSON.parse(p.sent('PUT')[0].body).enabled, true);
  assert.equal(p.note(), NOTES.saved_now + ' ' + NOTES.key_dropped);
});

test('a switch nobody touched takes the state of the row that is read before a Save, and nothing is sent', async () => {
  const p = await page({ row: ROW_NO_KEY, open: false });
  p.server.get = 503;
  await p.panel.refreshStatus();
  await p.type('name', 'mine');
  await p.type('base_url', ROW.base_url);
  p.server.get = null;
  await p.save();
  assert.equal(p.sent('PUT').length, 0, 'the untouched switch switched the service off');
  assert.equal(p.line(), 'Save failed.');
  assert.equal(p.note(), NOTES.saved);
  assert.equal(p.field('name').value, 'mine');
  await p.save();
  assert.deepEqual(JSON.parse(p.sent('PUT')[0].body), { name: 'mine', base_url: ROW.base_url, enabled: true });
});

test('a switch a person set goes out as it shows, also when the row that is read before the Save differs', async () => {
  for (const [row, clicks, want] of [[ROW_NO_KEY, 2, false], [{ ...ROW_NO_KEY, enabled: false }, 1, true]]) {
    const p = await page({ row, open: false });
    p.server.get = 503;
    await p.panel.refreshStatus();
    await p.type('name', 'mine');
    await p.type('base_url', ROW.base_url);
    for (let i = 0; i < clicks; i += 1) await p.flip();
    p.server.get = null;
    await p.save();
    assert.equal(p.sent('PUT').length, 1);
    assert.equal(JSON.parse(p.sent('PUT')[0].body).enabled, want);
  }
});

test('a late read of an earlier question does not fill the form after a lost Save', async () => {
  const p = await page({ row: ROW });
  let answerRead;
  p.server.get = () => new Promise((resolve) => { answerRead = resolve; });
  const reading = p.panel.refreshStatus();
  await settle();
  await p.type('name', 'mine');
  p.server.put = new Error('offline');
  p.server.get = new Error('offline');
  await p.save();
  assert.equal(p.note(), NOTES.read_failed);
  answerRead(ROW);
  await reading;
  assert.equal(p.field('name').value, 'mine', 'the late read took the typing away');
  assert.equal(p.note(), NOTES.read_failed);
});

test('the way back is off while a Save runs', async () => {
  const p = await page({ row: ROW });
  let answer;
  p.server.put = () => new Promise((resolve) => { answer = resolve; });
  const saving = p.save();
  await settle();
  assert.equal(p.button(NOTES.remove).disabled, true, 'a DELETE can go out beside the PUT');
  assert.equal(p.button('Save').disabled, true);
  answer(ROW);
  await saving;
  assert.equal(p.button(NOTES.remove).disabled, false);
  assert.equal(p.button('Save').disabled, false);
});

// The test after a Save

test('a Save with the switch on tests once by itself, and a good answer leaves the note', async () => {
  const p = await page({ row: ROW });
  await p.save();
  assert.equal(p.sent('POST', TEST).length, 1);
  assert.equal(p.note(), NOTES.saved_now);
  assert.equal(p.line(), 'Saved.', 'the test of a Save does not replace the Saved sentence');
});

test('a Save with the switch off sends no test and says what off means', async () => {
  const p = await page({ row: ROW });
  await p.flip();
  await p.save();
  assert.equal(p.sent('PUT').length, 1);
  assert.equal(p.sent('POST', TEST).length, 0);
  assert.equal(p.note(), NOTES.off);
});

test('a bad answer to the test of a Save is told in the note with what happens to the dictations', async () => {
  const cases = [
    ['no answer', { reachable: false }, true, NOTES.saved_no_answer],
    ['a word the page does not know', { reachable: false, state: 'other' }, true, NOTES.saved_no_answer],
    ['key refused', { reachable: false, state: 'key_refused' }, true, NOTES.saved_key_refused],
    ['key missing', { reachable: false, state: 'key_refused' }, false, NOTES.saved_key_missing],
    ['setting unknown', { reachable: false, state: 'setting_unknown' }, true, NOTES.saved_now + ' ' + NOTES.test_setting_unknown],
    ['the test itself failed', 503, true, NOTES.saved_now + ' Connection test failed.'],
    ['the test got no answer', new Error('offline'), true, NOTES.saved_now + ' Connection test failed.'],
  ];
  for (const [name, answer, keySet, want] of cases) {
    const p = await page({ row: { ...ROW, api_key_set: keySet } });
    p.server.test = answer;
    await p.save();
    assert.equal(p.note(), want, name);
  }
});

test('a dropped key stays named beside a bad test answer', async () => {
  const p = await page({ row: ROW });
  await p.type('base_url', 'http://b.example:8000');
  p.server.test = { reachable: false };
  await p.save();
  assert.equal(p.note(), NOTES.saved_no_answer + ' ' + NOTES.key_dropped);
});

test('a late test answer of one Save says nothing about the next Save', async () => {
  const p = await page({ row: ROW });
  let answerFirst;
  p.server.test = () => new Promise((resolve) => { answerFirst = resolve; });
  const first = p.save();
  await settle();
  assert.equal(p.sent('POST', TEST).length, 1);
  p.server.test = { reachable: true };
  await p.save();
  answerFirst({ reachable: false });
  await first;
  assert.equal(p.note(), NOTES.saved_now);
});

test('a test of a Save on a dead session signs out', async () => {
  const p = await page({ row: ROW });
  p.server.test = 401;
  await p.save();
  assert.equal(p.session.signedOut, 1);
});

// Test connection

test('Test connection names the cause of a bad answer', async () => {
  const cases = [
    ['key refused', ROW, 'key_refused', NOTES.test_key_refused],
    ['key missing', ROW_NO_KEY, 'key_refused', NOTES.test_key_missing],
    ['the server own setting wants a key', EMPTY, 'key_refused', NOTES.test_key_missing],
    ['switched off elsewhere', ROW, 'switched_off', NOTES.test_off],
    ['setting unknown', ROW, 'setting_unknown', NOTES.test_setting_unknown],
    ['an unknown word', ROW, 'constructor', 'Connection test: not reachable.'],
    ['no word', ROW, undefined, 'Connection test: not reachable.'],
  ];
  for (const [name, row, state, want] of cases) {
    const p = await page({ row });
    p.server.test = { reachable: false, state };
    await p.test();
    assert.equal(p.line(), want, name);
    assert.equal(p.sent('POST', TEST).length, 1, name);
  }
});

test('Test connection with unsaved edits says Save first and sends nothing', async () => {
  const edits = {
    name: (p) => p.type('name', 'other'),
    base_url: (p) => p.type('base_url', ROW.base_url + '/x'),
    api_key: (p) => p.type('api_key', KEY),
    enabled: (p) => p.flip(),
  };
  for (const [name, edit] of Object.entries(edits)) {
    const p = await page({ row: ROW });
    await edit(p);
    await p.test();
    assert.equal(p.line(), SAVE_FIRST, name);
    assert.equal(p.sent('POST', TEST).length, 0, name);
  }
});

test('Test connection on a row that is not in use says Save first, because the server would test another service', async () => {
  const p = await page({ row: ROW_UNUSED });
  await p.test();
  assert.equal(p.line(), SAVE_FIRST);
  assert.equal(p.sent('POST', TEST).length, 0);
});

test('a late answer of Test connection says nothing about a service that is removed', async () => {
  const p = await page({ row: ROW });
  let answerTest;
  p.server.test = () => new Promise((resolve) => { answerTest = resolve; });
  const testing = p.test();
  await settle();
  await p.button(NOTES.remove).click();
  await p.button('Remove').click();
  await settle();
  const line = p.line();
  answerTest({ reachable: false, state: 'key_refused' });
  await testing;
  assert.equal(p.line(), line);
  assert.equal(p.note(), NOTES.removed);
});

test('a test whose service was replaced meanwhile gives the line and the buttons back', async () => {
  const p = await page({ row: ROW });
  let answerTest;
  p.server.test = () => new Promise((resolve) => { answerTest = resolve; });
  const testing = p.test();
  await settle();
  p.server.row = { ...ROW, base_url: 'http://c.example' };
  await p.panel.refreshStatus();
  assert.equal(p.field('base_url').value, 'http://c.example');
  answerTest({ reachable: false });
  await testing;
  assert.equal(p.line(), 'Transcription service: reachable.');
  assert.equal(p.button('Save').disabled, false);
  assert.equal(p.button('Test connection').disabled, false);
});

test('an answer of Test connection does not switch Save on while a DELETE runs', async () => {
  const p = await page({ row: ROW });
  let answerTest;
  let answerDelete;
  p.server.test = () => new Promise((resolve) => { answerTest = resolve; });
  p.server.del = () => new Promise((resolve) => { answerDelete = resolve; });
  const testing = p.test();
  await settle();
  await p.button(NOTES.remove).click();
  const removing = p.button('Remove').click();
  await settle();
  answerTest({ reachable: true });
  await testing;
  assert.equal(p.button('Save').disabled, true);
  answerDelete(EMPTY);
  await removing;
  assert.equal(p.button('Save').disabled, false);
});

// The way back

test('the button for the server own setting is there only while a row is saved', async () => {
  assert.equal((await page({ row: EMPTY })).button(NOTES.remove), undefined);
  for (const row of [ROW, ROW_OFF, ROW_UNUSED]) {
    const button = (await page({ row })).button(NOTES.remove);
    assert.ok(button);
    assert.equal(button.type, 'button');
    assert.equal(button.className, 'button button-outline');
  }
});

test('the button asks first and names what is lost', async () => {
  const cases = [
    [ROW, NOTES.remove_ask_key],
    [ROW_NO_KEY, NOTES.remove_ask],
    [ROW_OFF, NOTES.remove_ask_key + ' ' + NOTES.remove_ask_off],
    [{ ...ROW_UNUSED, enabled: false }, NOTES.remove_ask],
  ];
  for (const [row, want] of cases) {
    const p = await page({ row });
    await p.button(NOTES.remove).click();
    assert.equal(p.note(), want);
    assert.equal(p.sent('DELETE').length, 0, 'the click sent a DELETE before the answer to the question');
    assert.equal(p.button('Remove').className, 'button button-danger');
    assert.equal(p.button('Cancel').focused, true, 'the focus is on the answer that changes nothing');
  }
});

test('Cancel sends nothing and leaves the saved row as it is', async () => {
  const p = await page({ row: ROW });
  await p.button(NOTES.remove).click();
  await p.button('Cancel').click();
  assert.equal(p.sent('DELETE').length, 0);
  assert.equal(p.note(), NOTES.saved);
  assert.equal(p.button('Remove'), undefined);
  assert.equal(p.button(NOTES.remove).focused, true);
  assert.equal(p.field('base_url').value, ROW.base_url);
});

test('Remove sends one DELETE, empties the form and names the setting in use', async () => {
  const p = await page({ row: ROW });
  await p.button(NOTES.remove).click();
  await p.button('Remove').click();
  assert.equal(p.sent('DELETE').length, 1);
  assert.equal(p.sent('DELETE')[0].body, undefined);
  assert.equal(p.sent('DELETE')[0].headers.Authorization, 'Bearer ' + TOKEN);
  assert.equal(p.note(), NOTES.removed);
  assert.equal(p.field('name').value, '');
  assert.equal(p.field('base_url').value, '');
  assert.equal(p.button(NOTES.remove), undefined);
  assert.equal(p.button('Remove'), undefined);
  assert.equal(p.field('name').focused, true, 'the button is gone, so the focus needs a new place');
  assert.equal(p.button('Save').disabled, false);
});

test('a failed DELETE keeps the row on the page and reads it again', async () => {
  for (const del of [503, new Error('offline')]) {
    const p = await page({ row: ROW });
    const reads = p.sent('GET').length;
    p.server.del = del;
    await p.button(NOTES.remove).click();
    await p.button('Remove').click();
    assert.equal(p.note(), NOTES.remove_failed + ' ' + NOTES.saved);
    assert.equal(p.field('base_url').value, ROW.base_url);
    assert.ok(p.button(NOTES.remove));
    assert.equal(p.sent('GET').length, reads + 1);
    assert.equal(p.button('Save').disabled, false);
  }
});

test('a DELETE whose answer is lost shows what the server holds', async () => {
  const p = await page({ row: ROW });
  p.server.del = () => { p.server.row = EMPTY; throw new Error('offline'); };
  await p.button(NOTES.remove).click();
  await p.button('Remove').click();
  assert.equal(p.note(), NOTES.own);
  assert.equal(p.field('base_url').value, '');
});

test('a lost DELETE of a row that is gone says what is in use and nothing of a failure', async () => {
  const p = await page({ row: ROW });
  let failDelete;
  p.server.del = () => new Promise((resolve, reject) => { failDelete = reject; });
  await p.button(NOTES.remove).click();
  const removing = p.button('Remove').click();
  await settle();
  p.server.row = EMPTY;
  await p.panel.refreshStatus();
  failDelete(new Error('offline'));
  await removing;
  assert.equal(p.note(), NOTES.own);
  assert.equal(p.field('name').focused, true);
  assert.equal(p.button('Save').disabled, false);
});

test('a DELETE on a dead session signs out', async () => {
  for (const del of [401, 403]) {
    const p = await page({ row: ROW });
    p.server.del = del;
    await p.button(NOTES.remove).click();
    await p.button('Remove').click();
    assert.equal(p.session.signedOut, 1);
  }
});

test('Save closes the open question', async () => {
  const p = await page({ row: ROW });
  await p.button(NOTES.remove).click();
  await p.save();
  assert.equal(p.button('Remove'), undefined);
  assert.equal(p.note(), NOTES.saved_now);
});

test('removeService answers the status and the empty row, and no body for a refusal', async () => {
  const answers = [[200, EMPTY], [401, null], [403, null], [503, null], [500, null]];
  for (const [status, data] of answers) {
    const net = createAdminServiceNet({ fetchFn: async () => ({ status, json: async () => EMPTY }) });
    assert.deepEqual(await net.removeService(TOKEN), { status, data });
  }
});

// The key

test('the key is in no value, attribute or text along Save, Test, a refused Save, a warning and Remove', async () => {
  const p = await page({ row: EMPTY });
  const steps = [
    async () => { await p.type('name', 'speech'); await p.type('base_url', ROW.base_url); await p.type('api_key', KEY); await p.flip(); await p.save(); },
    () => p.test(),
    async () => { p.server.test = { reachable: false, state: 'key_refused' }; await p.type('api_key', KEY); await p.save(); },
    async () => { p.server.put = 400; await p.type('api_key', KEY); await p.save(); },
    async () => { p.server.put = null; await p.type('base_url', 'http://b.example'); await p.save(); },
    async () => { await p.button(NOTES.remove).click(); await p.button('Remove').click(); },
  ];
  for (const [index, step] of steps.entries()) {
    await step();
    assert.equal(p.keyShows(), false, 'the key is on the page after step ' + (index + 1));
  }
  assert.equal(p.sent('PUT').filter((call) => call.body.includes(KEY)).length, 3, 'the key is typed and sent, so the checks above can fail');
});

// The status answer

test('the state line follows the speech service, not only the part of the server that forwards to it', async () => {
  const cases = [
    ['up', statusBody({ up: true }), 'Transcription service: reachable.'],
    ['not listed', statusBody(undefined), 'Transcription service: reachable.'],
    ['down with no reason', statusBody({ up: false }), 'Transcription service: not reachable.'],
    ['down', statusBody({ up: false, reason: 'not_reachable' }), 'Transcription service: not reachable.'],
    ['key refused', statusBody({ up: false, reason: 'key_refused' }), 'Transcription service: not reachable.'],
    ['switched off', statusBody({ up: false, reason: 'switched_off' }), NOTES.state_off],
    ['whisper-server down', statusBody(undefined, false), 'Transcription service: not reachable.'],
  ];
  for (const [name, status, want] of cases) {
    const p = await page({ row: ROW, open: false });
    p.server.status = status;
    await p.panel.refreshStatus();
    assert.equal(p.line(), want, name);
  }
});

const known = (speech) => parseStatus({ status: 200, body: statusBody(speech) });
const clock = (ms) => 'T' + ms;

test('the status card says why the speech service is down', () => {
  const cases = [
    ['not_reachable', 'The speech service does not answer since T7.'],
    ['key_refused', 'The speech service refuses the API key since T7.'],
    ['switched_off', 'The speech service is switched off.'],
    ['setting_unknown', 'Dictations wait: the server cannot read which speech service to use.'],
    [undefined, 'The speech service does not answer since T7.'],
    ['constructor', 'The speech service does not answer since T7.'],
    [7, 'The speech service does not answer since T7.'],
  ];
  for (const [reason, want] of cases) {
    assert.deepEqual(nextBanner(new Map(), known({ up: false, reason }), 7, clock).lines, [want], String(reason));
  }
  assert.deepEqual(nextBanner(new Map(), known({ up: true }), 7, clock).lines, []);
});

test('a reason is read only on a speech service that is down, and only when the word is known', () => {
  const rowsOf = (services) => parseStatus({ status: 200, body: { services } }).services;
  assert.deepEqual(rowsOf([{ name: 'speech-service', up: false, reason: 'key_refused' }]), [{ name: 'speech-service', up: false, reason: 'key_refused' }]);
  assert.deepEqual(rowsOf([{ name: 'speech-service', up: false, reason: 'other' }]), [{ name: 'speech-service', up: false }]);
  assert.deepEqual(rowsOf([{ name: 'speech-service', up: true, reason: 'key_refused' }]), [{ name: 'speech-service', up: true }]);
  assert.deepEqual(rowsOf([{ name: 'db-1', up: false, reason: 'key_refused' }]), [{ name: 'db-1', up: false }]);
});

test('the time in the card starts again when the reason changes', () => {
  const off = nextBanner(new Map(), known({ up: false, reason: 'switched_off' }), 10, clock);
  const dead = nextBanner(off.memory, known({ up: false, reason: 'not_reachable' }), 20, clock);
  assert.deepEqual(dead.lines, ['The speech service does not answer since T20.']);
  const same = nextBanner(dead.memory, known({ up: false, reason: 'not_reachable' }), 30, clock);
  assert.deepEqual(same.lines, ['The speech service does not answer since T20.']);
  const up = nextBanner(same.memory, known({ up: true }), 40, clock);
  assert.equal(up.memory.size, 0);
});

test('after a Save the status is asked again, so the line speaks of the new service', async () => {
  const p = await page({ row: ROW });
  assert.equal(p.line(), 'Transcription service: reachable.');
  p.server.status = statusBody({ up: false, reason: 'not_reachable' });
  await p.save();
  assert.equal(p.line(), 'Saved.');
  await p.type('name', 'typed after the Save');
  await wait(1700);
  assert.equal(p.sent('GET', '/v1/status').length, 2);
  assert.equal(p.line(), 'Transcription service: not reachable.');
  assert.equal(p.field('name').value, 'typed after the Save', 'the new status answer took the unsaved typing away');
  assert.equal(p.note(), NOTES.saved_now, 'the new status answer took the note of the Save away');
});

test('a test answer stays on the line when the status of a Save arrives after it', async () => {
  const p = await page({ row: ROW });
  await p.save();
  await p.test();
  await wait(1700);
  assert.equal(p.sent('GET', '/v1/status').length, 2);
  assert.equal(p.line(), 'Connection test: reachable.');
});

test('a Save of a page that is closed asks for no status', async () => {
  const p = await page({ row: ROW });
  await p.save();
  p.root.removeChild(p.root.children[0]);
  await wait(1700);
  assert.equal(p.sent('GET', '/v1/status').length, 1);
});

test('after Remove the status is asked again', async () => {
  const p = await page({ row: ROW });
  await p.test();
  assert.equal(p.line(), 'Connection test: reachable.');
  p.server.status = statusBody({ up: false, reason: 'not_reachable' });
  await p.button(NOTES.remove).click();
  await p.button('Remove').click();
  await settle();
  assert.equal(p.line(), 'Transcription service: not reachable.', 'the line speaks of the removed service');
  assert.equal(p.sent('GET', '/v1/status').length, 2);
  assert.equal(p.note(), NOTES.removed, 'the new status answer took the note of the removal away');
});

// Home

test('Home says Ready only when the speech service is not down', async () => {
  const cases = [
    [statusBody({ up: true }), 'Ready'],
    [statusBody(undefined), 'Ready'],
    [statusBody({ up: false, reason: 'not_reachable' }), 'Not available'],
    [statusBody({ up: false, reason: 'switched_off' }), 'Not available'],
    [statusBody({ up: false }), 'Not available'],
    [statusBody({ up: true }, false), 'Not available'],
  ];
  for (const [body, want] of cases) {
    const ids = ['speech-row', 'speech-dash', 'speech-value'];
    const doc = fakeDocument(ids);
    const home = createHomeStatus({ document: doc, host: 'server.example', net: { getStatus: async () => ({ status: 200, body }) }, getToken: () => TOKEN });
    home.setSignedIn(true);
    await settle();
    assert.equal(doc.elements['speech-value'].text, want, JSON.stringify(body));
  }
});

// The look

test('the note and the hint take their colour from the tokens', () => {
  const css = readFileSync(new URL('../../main/resources/web/css/admin-service-look.css', import.meta.url), 'utf8');
  assert.match(css, /\.service-note\s*\{[^}]*color:\s*var\(--color-text\)/);
  assert.match(css, /\.service-hint\s*\{[^}]*color:\s*var\(--color-text-muted\)/);
});
