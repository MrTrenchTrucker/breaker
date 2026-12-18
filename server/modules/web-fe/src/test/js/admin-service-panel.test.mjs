import test from 'node:test';
import assert from 'node:assert/strict';
import { mountAdminPanel } from '../../main/resources/web/js/admin-panel.js';
import { SERVICE_TEXTS, mountAdminService } from '../../main/resources/web/js/admin-service-view.js';
import { allText, fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

globalThis.document = fakeDocument();

const TOKEN = 'admin session sample';
const WORDS_OF_THE_REMOVED_FORM = ['Turn on', 'Save', 'API key', 'Test connection', 'Saved for a later version'];

function reply(status, body) {
  return { status, json: async () => body };
}

const UP_ANSWER = reply(200, { services: [{ name: 'sync-api', up: true }, { name: 'whisper-server', up: true }] });
const DOWN_ANSWER = reply(200, { services: [{ name: 'sync-api', up: true }, { name: 'whisper-server', up: false }] });
const ABSENT_ANSWER = reply(200, { services: [{ name: 'sync-api', up: true }] });

// The service view on its own, mounted into a fake root.
function mountView() {
  const root = fakeElement('div');
  const view = mountAdminService(root);
  return { root, view };
}

// The panel with the real service mount. The status answer can be changed between refreshes.
function panelWithService() {
  const roots = {
    status: fakeElement('div'), users: fakeElement('div'), tokens: fakeElement('div'), store: fakeElement('div'),
    settings: fakeElement('div'), gitTag: fakeElement('div'), service: fakeElement('div'), updates: fakeElement('div'),
  };
  const served = { answer: UP_ANSWER };
  const fetchFn = async (url) => {
    if (url !== '/v1/status') return reply(200, {});
    if (served.answer instanceof Error) throw served.answer;
    return served.answer;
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

function stateLineOf(roots) {
  return roots.service.children[0].textContent;
}

test('SERVICE_TEXTS holds the exact sentences and is frozen', () => {
  assert.deepEqual({ ...SERVICE_TEXTS }, {
    checking: 'Transcription service: checking.',
    up: 'Transcription service: reachable.',
    down: 'Transcription service: not reachable.',
    installer: 'Transcription service: set by the server\'s installer.',
    note: 'This is set by the server\'s installer and cannot be changed here.',
  });
  assert.equal(Object.isFrozen(SERVICE_TEXTS), true);
});

test('the mounted view shows the checking sentence and the note, and holds no control', () => {
  const { root } = mountView();
  assert.equal(root.children.length, 2, 'the service view mounts two lines');
  const line = root.children[0];
  assert.equal(line.tag, 'p');
  assert.equal(line.className, 'service-state');
  assert.equal(line.getAttribute('role'), 'status');
  assert.equal(line.textContent, SERVICE_TEXTS.checking);
  assert.equal(root.children[1].tag, 'p');
  assert.equal(root.children[1].className, 'note');
  assert.equal(root.children[1].textContent, SERVICE_TEXTS.note);
  const controls = walk(root).filter((el) => ['input', 'button', 'select', 'textarea'].includes(el.tag));
  assert.deepEqual(controls.map((el) => el.tag), [], 'the service view must hold no input, button or checkbox');
});

test('setState shows the mapped sentence, and any other value shows the checking sentence', () => {
  const cases = [
    ['up', SERVICE_TEXTS.up],
    ['down', SERVICE_TEXTS.down],
    ['absent', SERVICE_TEXTS.installer],
    ['unknown', SERVICE_TEXTS.checking],
    ['weird', SERVICE_TEXTS.checking],
  ];
  for (const [input, expected] of cases) {
    const { view } = mountView();
    view.setState(input);
    assert.equal(view.state.textContent, expected, `setState(${input}) in the service view`);
  }
});

test('setState with a value other than the named states after up shows the checking sentence, not up', () => {
  const { view } = mountView();
  view.setState('up');
  view.setState('weird');
  assert.equal(view.state.textContent, SERVICE_TEXTS.checking, 'setState(weird) after up in the service view');
});

test('the mounted text never holds the words of the removed form', () => {
  for (const state of ['up', 'down', 'absent', 'unknown']) {
    const { root, view } = mountView();
    view.setState(state);
    const text = allText(root);
    for (const word of WORDS_OF_THE_REMOVED_FORM) {
      assert.equal(text.includes(word), false, `service view after ${state} holds "${word}"`);
    }
  }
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

test('the panel shows the installer sentence when the status lists no whisper-server entry', async () => {
  const { roots, view, served } = panelWithService();
  served.answer = ABSENT_ANSWER;
  await view.refreshStatus();
  assert.equal(stateLineOf(roots), SERVICE_TEXTS.installer);
});

test('the panel shows the checking sentence when the status answer is unreadable or the call fails', async () => {
  const unreadable = [reply(503, null), reply(200, { services: [] }), reply(401, null), new Error('offline')];
  for (const answer of unreadable) {
    const { roots, view, served } = panelWithService();
    served.answer = UP_ANSWER;
    await view.refreshStatus();
    assert.equal(stateLineOf(roots), SERVICE_TEXTS.up, 'the panel first shows reachable');
    served.answer = answer;
    await view.refreshStatus();
    assert.equal(stateLineOf(roots), SERVICE_TEXTS.checking, 'the panel after an unreadable status or a failed call');
  }
});
