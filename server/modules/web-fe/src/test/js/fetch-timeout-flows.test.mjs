import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptions } from '../../main/resources/web/js/transcriptions.js';
import { createTranscriptionsNet } from '../../main/resources/web/js/transcriptions-net.js';
import { DELETE_MESSAGES } from '../../main/resources/web/js/transcriptions-delete.js';
import { createPasswordChange } from '../../main/resources/web/js/password-change.js';
import { createPasswordChangeNet } from '../../main/resources/web/js/password-change-net.js';
import { mountPasswordChange } from '../../main/resources/web/js/password-change-view.js';
import { MESSAGES as CHANGE_WORDS } from '../../main/resources/web/js/password-change-words.js';
import { checkPassword } from '../../main/resources/web/js/register-policy.js';
import { encodeBase64Padded, wipeBytes } from '../../main/resources/web/js/signin-link.js';
import { CLIENT_A, CLIENT_B, DEK, rowOf } from './transcriptions-fixtures.mjs';
import { fakeDocument, fakeElement, walk } from './site-dom-fixtures.mjs';

// Whole flows over the real nets, with a timed-out request. The timeout is a fake: every AbortSignal.timeout call
// gets its own controller, and the test aborts the controller of the request it is holding. A request that is not
// aborted never settles. The waits for the flow are bounded microtask turns, so no real timer is used.
const BASE = 'https://example.test';
const TOKEN = 'tok-abc';
const USER = 'sample.user';
const OLD_TEXT = 'old sample phrase';
const NEW_TEXT = 'new sample phrase';
const OLD_VERSION = 3;
const SETTLE_TURNS = 500;

const ramp = (base, size) => Uint8Array.from({ length: size }, (_, i) => (base + i) & 255);

// Replaces AbortSignal.timeout with a fresh controller per call, kept in call order. restore() is called in finally.
function fakeTimeouts() {
  const controllers = [];
  const original = globalThis.AbortSignal.timeout;
  globalThis.AbortSignal.timeout = () => {
    const controller = new AbortController();
    controllers.push(controller);
    return controller.signal;
  };
  return {
    controllerFor: (signal) => controllers.find((controller) => controller.signal === signal),
    restore() { globalThis.AbortSignal.timeout = original; },
  };
}

// A fetch answer with the parts the real nets read: a status, a text and a json.
function reply(status, body) {
  const text = JSON.stringify(body);
  return { status, text: async () => text, json: async () => JSON.parse(text) };
}

// A pending request that rejects with an AbortError when its signal fires, and never otherwise.
function untilAborted(signal) {
  return new Promise((resolve, reject) => {
    signal.addEventListener('abort', () => {
      reject(Object.assign(new Error('The operation timed out.'), { name: 'AbortError' }));
    });
  });
}

async function turnsUntil(predicate) {
  for (let i = 0; i < SETTLE_TURNS && !predicate(); i += 1) await Promise.resolve();
}

// The state of a promise once the microtask queue has turned a bounded number of times.
async function settledOf(promise) {
  const state = { settled: false, failed: false, value: undefined };
  promise.then(
    (value) => { state.settled = true; state.value = value; },
    (error) => { state.settled = true; state.failed = true; state.value = error; },
  );
  await turnsUntil(() => state.settled);
  return state;
}

function recordingRender() {
  const render = { shown: [], messages: [], signedOut: 0 };
  render.showRows = (rows) => { render.shown.push(rows); };
  render.showMessage = (text) => { render.messages.push(text); };
  render.showSignedOut = () => { render.signedOut += 1; };
  return render;
}

// --- delete all, end to end ---------------------------------------------------------

test('delete all: a DELETE that times out ends as maybe_deleted, and the message line shows the maybe-deleted words', async () => {
  const timeouts = fakeTimeouts();
  try {
    const seen = { lists: 0, deletes: [] };
    const fetchFn = (url, init) => {
      if (init.method === 'GET') {
        seen.lists += 1;
        const items = [rowOf({ clientId: CLIENT_A, text: 'first row' }), rowOf({ clientId: CLIENT_B, text: 'second row' })];
        return Promise.resolve(reply(200, { items, next: null, more: false }));
      }
      seen.deletes.push(init);
      return untilAborted(init.signal);
    };
    const render = recordingRender();
    const net = createTranscriptionsNet({ baseUrl: BASE, fetchFn });
    const flow = createTranscriptions({ getToken: () => TOKEN, net, dek: DEK, format: (iso) => 'fmt:' + iso, render });
    const pending = flow.deleteAll();
    await turnsUntil(() => seen.deletes.length === 1);
    assert.equal(seen.deletes.length, 1, 'the first DELETE is pending');
    const deleteSignal = seen.deletes[0].signal;
    assert.notEqual(timeouts.controllerFor(deleteSignal), undefined, 'the DELETE carries a timeout signal');
    timeouts.controllerFor(deleteSignal).abort();
    const done = await settledOf(pending);
    assert.equal(done.settled, true, 'deleteAll must settle after the abort');
    assert.equal(done.failed, false, 'deleteAll answers, it does not throw');
    assert.equal(done.value, 'maybe_deleted');
    assert.equal(seen.deletes.length, 1, 'no second DELETE after the dropped one');
    assert.equal(seen.lists, 2, 'the list is read before the DELETE and reloaded after it');
    assert.deepEqual(render.messages, [DELETE_MESSAGES.maybe_deleted]);
  } finally {
    timeouts.restore();
  }
});

// --- password change, the change request, through the view ------------------------------

const salt = () => ({ salt: encodeBase64Padded(ramp(0x30, 16)), kdf_version: 1, kdf_params: { memory_kib: 65536, iterations: 3, parallelism: 1 } });

// The key work and the row step as fakes. The preflight is the only row call before the change request.
function changeFlowDeps(events, net) {
  return {
    net,
    rows: {
      preflight: async () => { events.push('preflight'); return { status: 'ok' }; },
      run: async () => { events.push('rows'); return { converted: 0, skipped: 0, failed: 0, listFailed: false, signedOut: false }; },
    },
    derive: async () => ({ kek: ramp(0x10, 32), verifier: ramp(0x50, 32) }),
    bootstrap: async () => ({
      dek: ramp(0x80, 32), boxPrivkey: ramp(0x90, 32), boxPubkey: ramp(0xa0, 32),
      wrappedDek: ramp(0xb0, 60), wrappedBoxPrivkey: ramp(0xf0, 60),
    }),
    randomBytes: () => ramp(0x60, 16),
    checkPassword,
    wrapPrevious: async () => ramp(0xc0, 60),
    wipe: wipeBytes,
  };
}

test('password change: a timed-out change request shows the network words in the status line, which say it may or may not have gone through', async () => {
  const timeouts = fakeTimeouts();
  globalThis.document = fakeDocument();
  try {
    const seen = { changes: [] };
    const fetchFn = (url, init) => {
      if (new URL(url).pathname === '/v1/auth/salt') return Promise.resolve(reply(200, salt()));
      seen.changes.push({ url, init });
      return untilAborted(init.signal);
    };
    const events = [];
    const flow = createPasswordChange(changeFlowDeps(events, createPasswordChangeNet({ baseUrl: BASE, fetchFn })));
    let doneCalls = 0;
    const root = fakeElement('div');
    mountPasswordChange(root, {
      run: ({ oldText, newText }) => flow.run({
        token: TOKEN, username: USER, oldDek: Uint8Array.from(DEK), oldVersion: OLD_VERSION, oldText, newText,
      }),
      onDone: () => { doneCalls += 1; },
    });
    const nodes = walk(root);
    const byId = (id) => nodes.find((el) => el.getAttribute('id') === id);
    const form = nodes.find((el) => el.tag === 'form');
    const status = nodes.find((el) => el.getAttribute('role') === 'status');
    byId('password-change-current').value = OLD_TEXT;
    byId('password-change-new').value = NEW_TEXT;
    byId('password-change-repeat').value = NEW_TEXT;
    const submitted = form.fire('submit');
    await turnsUntil(() => seen.changes.length === 1);
    assert.equal(seen.changes.length, 1, 'the change request is pending');
    assert.equal(seen.changes[0].url, BASE + '/v1/auth/change-password');
    const changeController = timeouts.controllerFor(seen.changes[0].init.signal);
    assert.notEqual(changeController, undefined, 'the change request carries a timeout signal');
    changeController.abort();
    const done = await settledOf(submitted);
    assert.equal(done.settled, true, 'the submit must settle after the abort');
    assert.equal(done.failed, false, 'the submit answers, it does not throw');
    assert.equal(status.textContent, CHANGE_WORDS.network);
    assert.match(CHANGE_WORDS.network, /may or may not have gone through/);
    assert.doesNotMatch(status.textContent, /not changed|nothing changed/i);
    assert.deepEqual(events, ['preflight'], 'the preflight ran before the change request, and no row step ran');
    assert.equal(doneCalls, 0, 'a timed-out change is not a finished change');
  } finally {
    timeouts.restore();
    delete globalThis.document;
  }
});
