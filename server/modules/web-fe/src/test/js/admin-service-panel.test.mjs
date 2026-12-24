import test from 'node:test';
import assert from 'node:assert/strict';
import { mountAdminPanel } from '../../main/resources/web/js/admin-panel.js';
import { SERVICE_NOTES, SERVICE_TEXTS, mountAdminService } from '../../main/resources/web/js/admin-service-view.js';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

globalThis.document = fakeDocument();

const TOKEN = 'admin session sample';
const SVC = '/v1/admin/transcription-service';
const KEY = 'SECRET-KEY-123';
const SAVE_FIRST = 'Save first: the test checks the saved settings.';
const HOSTILE = '<img src=x onerror=alert(1)>';

function reply(status, body) {
  return { status, json: async () => body };
}

const UP_ANSWER = reply(200, { services: [{ name: 'sync-api', up: true }, { name: 'whisper-server', up: true }] });
const DOWN_ANSWER = reply(200, { services: [{ name: 'sync-api', up: true }, { name: 'whisper-server', up: false }] });
const ABSENT_ANSWER = reply(200, { services: [{ name: 'sync-api', up: true }] });
const SERVICE_GET_CONFIGURED = { status: 200, data: { name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true } };
const SERVICE_GET_EMPTY = { status: 200, data: { name: '', base_url: '', api_key_set: false, enabled: false } };
const SERVICE_GET_DISABLED = { status: 200, data: { name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: false } };
// A GET answer that wrongly echoes the key; the view must keep every trace of it out of the rendered DOM.
const SERVICE_GET_ECHOES_KEY = { status: 200, data: { name: 'whisper-server', base_url: 'https://example.com', api_key: KEY, api_key_set: true, enabled: true } };
const SERVICE_SAVE_OK = { status: 200, data: { name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true } };
const TEST_REACHABLE = { status: 200, data: { reachable: true } };
const TEST_NOT_REACHABLE = { status: 200, data: { reachable: false } };

// The service view on its own, mounted into a fake root with a net that answers the three calls.
function mountView(net = {}) {
  const root = fakeElement('div');
  const defaultNet = {
    getService: async () => SERVICE_GET_EMPTY,
    saveService: async () => SERVICE_SAVE_OK,
    testService: async () => TEST_REACHABLE,
  };
  const view = mountAdminService(root, { getToken: () => TOKEN, onSignedOut: () => {}, net: { ...defaultNet, ...net } }, document);
  return { root, view };
}

// The panel with the real service mount. The status answer and the saved row can be changed.
function panelWithService(serviceAnswer = SERVICE_GET_EMPTY, statusAnswer = UP_ANSWER) {
  const roots = {
    status: fakeElement('div'), users: fakeElement('div'), tokens: fakeElement('div'), store: fakeElement('div'),
    settings: fakeElement('div'), gitTag: fakeElement('div'), service: fakeElement('div'), updates: fakeElement('div'),
  };
  const served = { answer: statusAnswer };
  const fetchFn = async (url, opts) => {
    if (url === '/v1/status') {
      if (served.answer instanceof Error) throw served.answer;
      return served.answer;
    }
    if (url === SVC && opts?.method === 'GET') return reply(serviceAnswer.status, serviceAnswer.data);
    return reply(200, {});
  };
  const view = mountAdminPanel(roots, {
    getToken: () => TOKEN,
    onSignedOut: () => {},
    fetchFn,
    format: (x) => String(x),
    now: () => 0,
    mounts: {
      users: () => {}, tokens: () => {}, store: () => {}, settings: () => {}, service: mountAdminService, updates: () => {},
    },
  });
  return { roots, view, served };
}

// The whole panel with the real service mount and the real service net. Every call the page makes is recorded.
function panelFixture({ status = UP_ANSWER, saved = SERVICE_GET_EMPTY, save = SERVICE_SAVE_OK, test = TEST_REACHABLE } = {}) {
  const calls = [];
  const fetchFn = async (url, opts = {}) => {
    const method = opts.method ?? 'GET';
    calls.push({ method, url, body: opts.body });
    if (url === '/v1/status') return status;
    if (url === SVC && method === 'GET') return reply(saved.status, saved.data);
    if (url === SVC && method === 'PUT') return reply(save.status, save.data);
    if (url === '/v1/admin/test-service' && method === 'POST') return reply(test.status, test.data);
    return reply(200, {});
  };
  const roots = {
    status: fakeElement('div'), users: fakeElement('div'), tokens: fakeElement('div'), store: fakeElement('div'),
    settings: fakeElement('div'), gitTag: fakeElement('div'), service: fakeElement('div'), updates: fakeElement('div'),
  };
  const view = mountAdminPanel(roots, {
    getToken: () => TOKEN,
    onSignedOut: () => {},
    fetchFn,
    format: (x) => String(x),
    now: () => 0,
    mounts: {
      users: () => {}, tokens: () => {}, store: () => {}, settings: () => {}, service: mountAdminService, updates: () => {},
    },
  });
  return { roots, view, calls };
}

function stateLineOf(roots) {
  return roots.service.children[0].textContent;
}

function formOf(roots) {
  return roots.service.querySelector('form');
}

function testButtonOf(roots) {
  return walk(formOf(roots)).find((e) => e.tag === 'button' && e.textContent === 'Test connection');
}

// The enabled control: the switch button in the form, found by its role attribute.
function switchOf(form) {
  return walk(form).find((e) => e.attributes.role === 'switch');
}

// Drive the switch through its DOM: click until the drawn state is the one asked for.
function setSwitch(sw, on) {
  const want = on === true ? 'true' : 'false';
  let guard = 0;
  while (sw.getAttribute('aria-checked') !== want) {
    if (guard++ > 2) throw new Error('the switch does not answer a click');
    sw.click();
  }
}

function typeInto(form, { name, base_url, api_key, enabled }) {
  form.querySelector('[name=name]').value = name;
  form.querySelector('[name=base_url]').value = base_url;
  form.querySelector('[name=api_key]').value = api_key;
  setSwitch(switchOf(form), enabled);
}

// True when the text sits in an input value, an attribute or the text of any element under the panel's cards.
function keyVisible(roots, text) {
  return [...walk(roots.service), ...walk(roots.status)].some((e) => (
    String(e.value ?? '').includes(text)
    || String(e.text ?? '').includes(text)
    || Object.values(e.attributes ?? {}).some((v) => String(v).includes(text))
  ));
}

function wait(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

test('SERVICE_TEXTS holds the exact sentences and is frozen', () => {
  assert.deepEqual({ ...SERVICE_TEXTS }, {
    checking: 'Transcription service: checking.',
    up: 'Transcription service: reachable.',
    down: 'Transcription service: not reachable.',
    absent: 'Transcription service: not configured.',
    saving: 'Saving.',
    saved: 'Saved.',
    save_failed: 'Save failed.',
    testing: 'Testing connection.',
    save_first: SAVE_FIRST,
    test_reachable: 'Connection test: reachable.',
    test_not_reachable: 'Connection test: not reachable.',
    test_failed: 'Connection test failed.',
  });
  assert.equal(Object.isFrozen(SERVICE_TEXTS), true);
});

test('the mounted view shows a form with name, base_url, api_key, an Enabled switch, Save, Test connection', async () => {
  const { root } = mountView();
  const form = root.querySelector('form');
  assert.ok(form);
  const inputs = [...form.querySelectorAll('input')];
  assert.equal(inputs.length, 3, 'three inputs: name, base_url, api_key');
  const names = inputs.map((i) => i.name).sort();
  assert.deepEqual(names, ['api_key', 'base_url', 'name']);
  const sw = switchOf(form);
  assert.ok(sw, 'the enabled control is a switch');
  assert.equal(sw.tag, 'button');
  assert.equal(sw.attributes['aria-label'], 'Enabled');
  assert.equal(sw.attributes['aria-checked'], 'false');
  assert.equal(sw.disabled, false, 'the switch starts off and is not disabled');
  const buttons = root.querySelectorAll('button');
  assert.equal(buttons.length, 3, 'three buttons: the switch, Save, Test connection');
  assert.equal(buttons[0], sw, 'the switch is a button in the form');
  assert.equal(buttons[1].textContent, 'Save');
  assert.equal(buttons[2].textContent, 'Test connection');
});

test('the mounted view shows the checking sentence initially', () => {
  const { root } = mountView();
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.checking);
});

test('fillForm populates the fields and leaves the reachability line to the status answer', () => {
  const { root, view } = mountView();
  view.fillForm({ name: '', base_url: '', api_key_set: false, enabled: false });
  const form = root.querySelector('form');
  assert.equal(form.querySelector('[name=name]').value, '');
  assert.equal(form.querySelector('[name=base_url]').value, '');
  assert.equal(form.querySelector('[name=api_key]').value, '');
  const sw = switchOf(form);
  assert.equal(sw.attributes['aria-checked'], 'false');
  assert.equal(sw.textContent, 'Off');
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.checking);
});

test('fillForm with an enabled saved row leaves the reachability line to the status answer', () => {
  const { root, view } = mountView();
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true });
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.checking);
});

test('write-only key never echoed in GET response', async () => {
  const { roots, view } = panelFixture({ saved: SERVICE_GET_ECHOES_KEY });
  await view.refreshStatus();
  const form = roots.service.querySelector('form');
  const keyInput = form.querySelector('[name=api_key]');
  assert.equal(keyInput.value, '');
  assert.equal(keyInput.placeholder, 'Leave blank to keep current');
  assert.equal(keyVisible(roots, KEY), false, 'the key text is in a value, an attribute or a text after the GET answer');
});

test('the echoed key from a GET answer that wrongly carries api_key is in no value, attribute or text', async () => {
  const { roots, view } = panelFixture({ saved: SERVICE_GET_ECHOES_KEY });
  await view.refreshStatus();
  assert.equal(keyVisible(roots, KEY), false, 'the key text is in a value, an attribute or a text of the service card');
});

test('after Test the key is in no value, attribute or text', async () => {
  const { roots, view, calls } = panelFixture({ saved: SERVICE_GET_ECHOES_KEY });
  await view.refreshStatus();
  await testButtonOf(roots).click();
  const post = calls.find((c) => c.method === 'POST' && c.url === '/v1/admin/test-service');
  assert.ok(post, 'Test sends a POST (calls: ' + calls.map((c) => c.method + ' ' + c.url).join(' | ') + ')');
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.test_reachable);
  assert.equal(keyVisible(roots, KEY), false, 'the key text is in a value, an attribute or a text after Test');
});

test('Save sends wrong field is rejected by server (400)', async () => {
  const { root, view } = mountView({ saveService: async () => ({ status: 400, data: null }) });
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true });
  await view.doSave();
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.save_failed);
});

test('Save on 401 signs out', async () => {
  let signedOut = false;
  const root = fakeElement('div');
  const net = {
    getService: async () => SERVICE_GET_EMPTY,
    saveService: async () => ({ status: 401, data: null }),
    testService: async () => TEST_REACHABLE,
  };
  const view = mountAdminService(root, { getToken: () => TOKEN, onSignedOut: () => { signedOut = true; }, net }, document);
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true });
  await view.doSave();
  assert.equal(signedOut, true);
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.checking);
});

test('Test connection shows reachable', async () => {
  const { root, view } = mountView({ testService: async () => TEST_REACHABLE });
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true });
  await view.doTest();
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.test_reachable);
});

test('Test connection shows not reachable', async () => {
  const { root, view } = mountView({ testService: async () => TEST_NOT_REACHABLE });
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true });
  await view.doTest();
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.test_not_reachable);
});

test('the test answer stays on the line until the next action', async () => {
  const { root, view } = mountView({ testService: async () => TEST_REACHABLE });
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true });
  await view.doTest();
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.test_reachable);
  await wait(2100);
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.test_reachable, 'the test answer does not time out');
  await view.doSave();
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.saved, 'the next action replaces the test answer');
});

test('the test on a dead session signs out and shows the test sentence', async () => {
  let signedOut = false;
  const root = fakeElement('div');
  const net = {
    getService: async () => SERVICE_GET_EMPTY,
    saveService: async () => SERVICE_SAVE_OK,
    testService: async () => ({ status: 401, data: null }),
  };
  const view = mountAdminService(root, { getToken: () => TOKEN, onSignedOut: () => { signedOut = true; }, net }, document);
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true });
  await view.doTest();
  assert.equal(signedOut, true);
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.test_failed);
});

test('Test connection on network error shows test_failed', async () => {
  const { root, view } = mountView({ testService: async () => { throw new Error('offline'); } });
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true });
  await view.doTest();
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.test_failed);
});

test('Test connection on a row that is not saved says Save first and sends no request', async () => {
  let called = false;
  const { root, view } = mountView({ testService: async () => { called = true; return TEST_REACHABLE; } });
  await view.doTest();
  assert.equal(called, false, 'no test request for a row that is not saved');
  assert.equal(root.children[0].textContent, SAVE_FIRST);
});

test('Test connection on a saved row that is disabled says it is switched off and sends no request', async () => {
  let called = false;
  const { root, view } = mountView({ testService: async () => { called = true; return TEST_REACHABLE; } });
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: false });
  await view.doTest();
  assert.equal(called, false, 'no test request for a disabled row');
  assert.equal(root.children[0].textContent, SERVICE_NOTES.test_off);
});

test('Test result is shown as text', async () => {
  const { root, view } = mountView({ testService: async () => TEST_REACHABLE });
  view.fillForm({ name: 'whisper-server', base_url: 'https://example.com', api_key_set: true, enabled: true });
  await view.doTest();
  assert.equal(root.children[0].textContent, SERVICE_TEXTS.test_reachable);
  assert.equal(walk(root).some((e) => e.tag === 'img'), false, 'no image element is made from the result');
});

test('hostile text in form fields is shown literally (textContent)', async () => {
  const { root, view } = mountView({ getService: async () => ({ status: 200, data: { name: HOSTILE, base_url: 'https://example.com', api_key_set: true, enabled: true } }) });
  await view.refresh();
  const form = root.querySelector('form');
  assert.equal(form.querySelector('[name=name]').value, HOSTILE);
  assert.equal(form.querySelector('[name=base_url]').value, 'https://example.com');
  assert.equal(walk(root).some((e) => e.tag === 'img'), false, 'hostile text is not rendered as markup');
});

test('the panel shows the checking sentence until the first status answer is read', () => {
  const { roots } = panelWithService();
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.checking);
});

test('the panel shows reachable when the whisper-server entry is up', async () => {
  const { roots, view, served } = panelWithService();
  served.answer = UP_ANSWER;
  await view.refreshStatus();
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.up);
});

test('the panel shows not reachable when the whisper-server entry is down', async () => {
  const { roots, view, served } = panelWithService();
  served.answer = DOWN_ANSWER;
  await view.refreshStatus();
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.down);
});

test('the panel shows not reachable when whisper-server is down and the saved row is enabled', async () => {
  const { roots, view } = panelWithService(SERVICE_GET_CONFIGURED, DOWN_ANSWER);
  await view.refreshStatus();
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.down);
});

test('the panel shows the not-configured sentence when the status lists no whisper-server entry', async () => {
  const { roots, view, served } = panelWithService();
  served.answer = ABSENT_ANSWER;
  await view.refreshStatus();
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.absent);
});

test('the panel shows checking when status fails', async () => {
  const { roots, view, served } = panelWithService();
  served.answer = reply(503, null);
  await view.refreshStatus();
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.checking);
});

test('the panel shows checking when status returns unreadable', async () => {
  const { roots, view, served } = panelWithService();
  served.answer = reply(200, { services: [] });
  await view.refreshStatus();
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.checking);
});

test('the panel loads the transcription service config when status is up', async () => {
  const { roots, view } = panelWithService(SERVICE_GET_CONFIGURED);
  await view.refreshStatus();
  const form = roots.service.querySelector('form');
  assert.ok(form);
  assert.equal(form.querySelector('[name=name]').value, 'whisper-server');
  assert.equal(form.querySelector('[name=base_url]').value, 'https://example.com');
});

test('the panel refreshes the transcription service config when status is down', async () => {
  const { roots, view } = panelWithService(SERVICE_GET_DISABLED, DOWN_ANSWER);
  await view.refreshStatus();
  const form = roots.service.querySelector('form');
  assert.ok(form);
  assert.equal(switchOf(form).attributes['aria-checked'], 'false');
});

test('panel Save sends a PUT through the real service net and shows the Saved sentence', async () => {
  const { roots, view, calls } = panelFixture();
  await view.refreshStatus();
  typeInto(formOf(roots), { name: 'whisper-server', base_url: 'https://example.com', api_key: KEY, enabled: true });
  await formOf(roots).fire('submit');
  const put = calls.find((c) => c.method === 'PUT');
  assert.ok(put, 'Save sends a PUT (calls: ' + calls.map((c) => c.method + ' ' + c.url).join(' | ') + ')');
  assert.equal(put.url, SVC);
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.saved);
});

test('panel Test connection sends a POST through the real service net and shows the test sentence', async () => {
  const { roots, view, calls } = panelFixture({ saved: SERVICE_GET_CONFIGURED });
  await view.refreshStatus();
  await testButtonOf(roots).click();
  assert.ok(calls.some((c) => c.method === 'POST' && c.url === '/v1/admin/test-service'), 'Test sends a POST (calls: ' + calls.map((c) => c.method + ' ' + c.url).join(' | ') + ')');
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.test_reachable);
});

test('panel Test connection with nothing saved tests the server\'s own setting', async () => {
  const { roots, view, calls } = panelFixture({ saved: SERVICE_GET_EMPTY });
  await view.refreshStatus();
  await testButtonOf(roots).click();
  assert.equal(calls.some((c) => c.url === '/v1/admin/test-service'), true, 'the test asks for the service in use');
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.test_reachable);
});

test('panel Test connection on a disabled saved row says it is switched off and sends no test request', async () => {
  const { roots, view, calls } = panelFixture({ saved: SERVICE_GET_DISABLED });
  await view.refreshStatus();
  await testButtonOf(roots).click();
  assert.equal(calls.some((c) => c.url === '/v1/admin/test-service'), false, 'no test request for a disabled row');
  assert.equal(stateLineOf(roots), SERVICE_NOTES.test_off);
});

test('after a successful Save the typed key is in no value, attribute or text', async () => {
  const { roots, view, calls } = panelFixture();
  await view.refreshStatus();
  typeInto(formOf(roots), { name: 'whisper-server', base_url: 'https://example.com', api_key: KEY, enabled: true });
  await formOf(roots).fire('submit');
  const put = calls.find((c) => c.method === 'PUT');
  assert.ok(put && String(put.body).includes(KEY), 'the PUT carries the typed key, so the check below is not vacuous');
  assert.equal(keyVisible(roots, KEY), false, 'the key text is in a value, an attribute or a text after Save');
});

test('after a failed Save (400) the typed key is in no value, attribute or text', async () => {
  const { roots, view, calls } = panelFixture({ save: { status: 400, data: null } });
  await view.refreshStatus();
  typeInto(formOf(roots), { name: 'whisper-server', base_url: 'https://example.com', api_key: KEY, enabled: true });
  await formOf(roots).fire('submit');
  const put = calls.find((c) => c.method === 'PUT');
  assert.ok(put && String(put.body).includes(KEY), 'the PUT carries the typed key, so the check below is not vacuous');
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.save_failed);
  assert.equal(keyVisible(roots, KEY), false, 'the key text is in a value, an attribute or a text after a failed Save');
});

test('after Save the Saved sentence gives way to the status answer, not to the saved row', async () => {
  const { roots, view } = panelFixture({ status: DOWN_ANSWER });
  await view.refreshStatus();
  typeInto(formOf(roots), { name: 'whisper-server', base_url: 'https://example.com', api_key: KEY, enabled: true });
  await formOf(roots).fire('submit');
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.saved);
  await wait(1700);
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.down);
});

test('Save on an empty row sends enabled false with the switch off', async () => {
  const { roots, view, calls } = panelFixture();
  await view.refreshStatus();
  const form = formOf(roots);
  const sw = switchOf(form);
  assert.equal(sw.attributes['aria-checked'], 'false');
  assert.equal(sw.textContent, 'Off');
  typeInto(form, { name: 'whisper-server', base_url: 'https://example.com', api_key: '', enabled: false });
  await form.fire('submit');
  const put = calls.find((c) => c.method === 'PUT');
  assert.ok(put, 'Save sends a PUT');
  assert.equal(JSON.parse(put.body).enabled, false);
});

test('Save after GET enabled true sends enabled true', async () => {
  const { roots, view, calls } = panelFixture({ saved: SERVICE_GET_CONFIGURED });
  await view.refreshStatus();
  const form = formOf(roots);
  const sw = switchOf(form);
  assert.equal(sw.attributes['aria-checked'], 'true');
  assert.equal(sw.textContent, 'On');
  await form.fire('submit');
  const put = calls.find((c) => c.method === 'PUT');
  assert.ok(put, 'Save sends a PUT');
  assert.equal(JSON.parse(put.body).enabled, true);
});

test('the enabled switch carries aria-label Enabled', () => {
  const { root } = mountView();
  const form = root.querySelector('form');
  const sw = switchOf(form);
  assert.ok(sw, 'the enabled control is a switch');
  assert.equal(sw.tag, 'button');
  assert.equal(sw.attributes['aria-label'], 'Enabled');
});
