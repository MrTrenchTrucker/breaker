import test from 'node:test';
import assert from 'node:assert/strict';
import { createPasswordChangeNet } from '../../main/resources/web/js/password-change-net.js';
import { createTranscriptionsNet } from '../../main/resources/web/js/transcriptions-net.js';
import { createTranscriptions, MESSAGES } from '../../main/resources/web/js/transcriptions.js';
import { createRecordUpload } from '../../main/resources/web/js/conversion-upload.js';
import { createBackoffUpload } from '../../main/resources/web/js/password-change-backoff.js';
import { CLIENT_ID, KEY_VERSION } from './conversion-fixtures.mjs';
import { CLIENT_A, DEK } from './transcriptions-fixtures.mjs';

// Each site under test gets a fetch that never answers, unless its signal fires. Every turn of the microtask
// queue is bounded, so a broken site fails an assertion instead of hanging the run. No real timer is used.
const BASE = 'https://example.test';
const TOKEN = 'tok-abc';
const ENCRYPTED = 'c29tZS1mcmFtZQ==';
const SETTLE_TURNS = 200;
const bytes = (size) => new Uint8Array(size).fill(7);
const MEMBERS = {
  oldAuthVerifier: bytes(32),
  newSalt: bytes(16),
  newKdfParams: { memoryKib: 65536, iterations: 3, parallelism: 1 },
  newAuthVerifier: bytes(32),
  newWrappedDek: bytes(60),
  newWrappedBoxPrivkey: bytes(60),
  newBoxPubkey: bytes(32),
  newKeyVersion: 4,
  prevWrappedDek: bytes(60),
};

// Replaces AbortSignal.timeout with a recorder that answers the signal of a controller the test holds.
// restore() puts the real method back and is called in a finally block.
function fakeTimeout() {
  const controller = new AbortController();
  const original = globalThis.AbortSignal.timeout;
  globalThis.AbortSignal.timeout = () => controller.signal;
  return {
    controller,
    restore() { globalThis.AbortSignal.timeout = original; },
  };
}

// A fetch that records each call and rejects with an AbortError only when the signal of its init fires.
function neverAnsweringFetch() {
  const calls = [];
  const fetchFn = (url, init) => {
    calls.push({ url, init });
    return new Promise((resolve, reject) => {
      if (init && init.signal) {
        init.signal.addEventListener('abort', () => {
          reject(Object.assign(new Error('The operation timed out.'), { name: 'AbortError' }));
        });
      }
    });
  };
  return { fetchFn, calls };
}

// The state of a promise after the microtask queue has turned a bounded number of times.
async function settledOf(promise) {
  const state = { settled: false, failed: false, value: undefined };
  promise.then(
    (value) => { state.settled = true; state.value = value; },
    (error) => { state.settled = true; state.failed = true; state.value = error; },
  );
  for (let i = 0; i < SETTLE_TURNS && !state.settled; i += 1) await Promise.resolve();
  return state;
}

async function untilCalled(fake) {
  for (let i = 0; i < SETTLE_TURNS && fake.calls.length === 0; i += 1) await Promise.resolve();
}

function recordingRender() {
  const render = { shown: [], messages: [], signedOut: 0 };
  render.showRows = (rows) => { render.shown.push(rows); };
  render.showMessage = (text) => { render.messages.push(text); };
  render.showSignedOut = () => { render.signedOut += 1; };
  return render;
}

// Runs one flow operation against a timed-out net, aborts the timeout, and returns the answer and the render.
async function flowTimesOut(operation) {
  const timeout = fakeTimeout();
  try {
    const fake = neverAnsweringFetch();
    const render = recordingRender();
    const net = createTranscriptionsNet({ baseUrl: BASE, fetchFn: fake.fetchFn });
    const flow = createTranscriptions({ getToken: () => TOKEN, net, dek: DEK, format: (iso) => 'fmt:' + iso, render });
    const pending = operation(flow);
    await untilCalled(fake);
    assert.equal(fake.calls.length, 1, 'one request is sent');
    assert.equal(fake.calls[0].init.signal, timeout.controller.signal);
    timeout.controller.abort();
    const done = await settledOf(pending);
    assert.equal(done.settled, true, 'the flow must settle after the abort');
    assert.equal(done.failed, false, 'the flow answers, it does not throw');
    return { answer: done.value, render };
  } finally {
    timeout.restore();
  }
}

// --- (a) password change: the salt and the change calls -----------------------------

test('password change salt: the call carries the timeout signal, and its abort answers status 0 network', async () => {
  const timeout = fakeTimeout();
  try {
    const fake = neverAnsweringFetch();
    const net = createPasswordChangeNet({ baseUrl: BASE, fetchFn: fake.fetchFn });
    const pending = net.salt('account sample');
    assert.equal(fake.calls.length, 1);
    assert.equal(fake.calls[0].init.signal, timeout.controller.signal);
    timeout.controller.abort();
    const done = await settledOf(pending);
    assert.equal(done.settled, true);
    assert.deepEqual(done.value, { status: 0, code: 'network' });
  } finally {
    timeout.restore();
  }
});

test('password change, the change call: it carries the timeout signal, and its abort answers status 0 network', async () => {
  const timeout = fakeTimeout();
  try {
    const fake = neverAnsweringFetch();
    const net = createPasswordChangeNet({ baseUrl: BASE, fetchFn: fake.fetchFn });
    const pending = net.changePassword(TOKEN, MEMBERS);
    assert.equal(fake.calls.length, 1);
    assert.equal(fake.calls[0].init.signal, timeout.controller.signal);
    timeout.controller.abort();
    const done = await settledOf(pending);
    assert.equal(done.settled, true);
    assert.deepEqual(done.value, { status: 0, code: 'network' });
  } finally {
    timeout.restore();
  }
});

test('password change: the init keeps method, headers, credentials, cache and body, and gains only signal', async () => {
  const timeout = fakeTimeout();
  try {
    const fake = neverAnsweringFetch();
    const net = createPasswordChangeNet({ baseUrl: BASE, fetchFn: fake.fetchFn });
    const pending = net.changePassword(TOKEN, MEMBERS);
    const init = fake.calls[0].init;
    assert.deepEqual(Object.keys(init).sort(), ['body', 'cache', 'credentials', 'headers', 'method', 'signal']);
    assert.equal(init.method, 'POST');
    assert.deepEqual(init.headers, { 'Content-Type': 'application/json', Authorization: 'Bearer ' + TOKEN });
    assert.equal(init.credentials, 'omit');
    assert.equal(init.cache, 'no-store');
    assert.equal(typeof init.body, 'string');
    timeout.controller.abort();
    await settledOf(pending);
  } finally {
    timeout.restore();
  }
});

// --- (b) transcriptions net: list, older and delete -----------------------------------

test('transcriptions net: list, older and delete each pass the timeout signal, and the abort rejects each call', async () => {
  const runs = [
    (net) => net.listTranscriptions(TOKEN),
    (net) => net.listOlder(TOKEN, '1700000000000'),
    (net) => net.deleteTranscription(TOKEN, CLIENT_A),
  ];
  for (const run of runs) {
    const timeout = fakeTimeout();
    try {
      const fake = neverAnsweringFetch();
      const net = createTranscriptionsNet({ baseUrl: BASE, fetchFn: fake.fetchFn });
      const pending = run(net);
      assert.equal(fake.calls.length, 1);
      assert.equal(fake.calls[0].init.signal, timeout.controller.signal);
      timeout.controller.abort();
      const done = await settledOf(pending);
      assert.equal(done.settled, true);
      assert.equal(done.failed, true, 'the call rejects');
      assert.equal(done.value.name, 'AbortError');
    } finally {
      timeout.restore();
    }
  }
});

test('transcriptions flow: a timed-out list shows the retry message and answers retry with no rows', async () => {
  const { answer, render } = await flowTimesOut((flow) => flow.load());
  assert.equal(answer, 'retry');
  assert.deepEqual(render.messages, [MESSAGES.retry]);
  assert.deepEqual(render.shown, []);
});

test('transcriptions flow: a timed-out older list shows the retry message and answers retry', async () => {
  const { answer, render } = await flowTimesOut((flow) => flow.loadOlder('1700000000000'));
  assert.equal(answer, 'retry');
  assert.deepEqual(render.messages, [MESSAGES.retry]);
});

test('transcriptions flow: a timed-out delete shows the retry message and answers retry', async () => {
  const { answer, render } = await flowTimesOut((flow) => flow.deleteOne(CLIENT_A));
  assert.equal(answer, 'retry');
  assert.deepEqual(render.messages, [MESSAGES.retry]);
});

test('transcriptions net: the init keeps method, headers, credentials and cache, and gains only signal', async () => {
  const timeout = fakeTimeout();
  try {
    const fake = neverAnsweringFetch();
    const net = createTranscriptionsNet({ baseUrl: BASE, fetchFn: fake.fetchFn });
    const pending = net.deleteTranscription(TOKEN, CLIENT_A);
    const init = fake.calls[0].init;
    assert.deepEqual(Object.keys(init).sort(), ['cache', 'credentials', 'headers', 'method', 'signal']);
    assert.equal(init.method, 'DELETE');
    assert.deepEqual(init.headers, { Authorization: 'Bearer ' + TOKEN });
    assert.equal(init.credentials, 'omit');
    assert.equal(init.cache, 'no-store');
    timeout.controller.abort();
    await settledOf(pending);
  } finally {
    timeout.restore();
  }
});

// --- (c) conversion upload, alone and through the backoff -------------------------------

test('conversion upload: the POST carries the timeout signal, and its abort answers FAILED', async () => {
  const timeout = fakeTimeout();
  try {
    const fake = neverAnsweringFetch();
    const upload = createRecordUpload({ baseUrl: BASE, fetchFn: fake.fetchFn, getToken: () => TOKEN });
    const pending = upload(CLIENT_ID, KEY_VERSION, ENCRYPTED);
    assert.equal(fake.calls.length, 1);
    assert.equal(fake.calls[0].init.signal, timeout.controller.signal);
    timeout.controller.abort();
    const done = await settledOf(pending);
    assert.equal(done.settled, true);
    assert.equal(done.value, 'FAILED');
  } finally {
    timeout.restore();
  }
});

test('conversion upload through the backoff: a timed-out POST is one call, answers FAILED, and waits for nothing', async () => {
  const timeout = fakeTimeout();
  try {
    const fake = neverAnsweringFetch();
    const upload = createRecordUpload({ baseUrl: BASE, fetchFn: fake.fetchFn, getToken: () => TOKEN });
    const waits = [];
    const backoff = createBackoffUpload({ upload, wait: async (ms) => { waits.push(ms); } });
    const pending = backoff(CLIENT_ID, KEY_VERSION, ENCRYPTED);
    await untilCalled(fake);
    assert.equal(fake.calls.length, 1);
    timeout.controller.abort();
    const done = await settledOf(pending);
    assert.equal(done.settled, true);
    assert.equal(done.value, 'FAILED');
    assert.equal(fake.calls.length, 1, 'a timeout is not retried');
    assert.deepEqual(waits, [], 'a timeout is not a rate limit and waits for nothing');
  } finally {
    timeout.restore();
  }
});

test('conversion upload: the init keeps method, headers, credentials, cache and body, and gains only signal', async () => {
  const timeout = fakeTimeout();
  try {
    const fake = neverAnsweringFetch();
    const upload = createRecordUpload({ baseUrl: BASE, fetchFn: fake.fetchFn, getToken: () => TOKEN });
    const pending = upload(CLIENT_ID, KEY_VERSION, ENCRYPTED);
    const init = fake.calls[0].init;
    assert.deepEqual(Object.keys(init).sort(), ['body', 'cache', 'credentials', 'headers', 'method', 'signal']);
    assert.equal(init.method, 'POST');
    assert.deepEqual(init.headers, { 'Content-Type': 'application/json', Authorization: 'Bearer ' + TOKEN });
    assert.equal(init.credentials, 'omit');
    assert.equal(init.cache, 'no-store');
    timeout.controller.abort();
    await settledOf(pending);
  } finally {
    timeout.restore();
  }
});
