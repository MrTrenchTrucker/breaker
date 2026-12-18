import test from 'node:test';
import assert from 'node:assert/strict';
import { FETCH_TIMEOUT_MS, withTimeout } from '../../main/resources/web/js/fetch-timeout.js';

// Replaces AbortSignal.timeout with a recorder that answers the signal of a controller the test holds. The caller
// calls restore() in a finally block, so the real method comes back whatever the test does.
function fakeTimeout() {
  const controller = new AbortController();
  const original = globalThis.AbortSignal.timeout;
  const calls = [];
  globalThis.AbortSignal.timeout = (ms) => {
    calls.push(ms);
    return controller.signal;
  };
  return {
    controller,
    calls,
    restore() { globalThis.AbortSignal.timeout = original; },
  };
}

function sampleInit() {
  return {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    credentials: 'omit',
    cache: 'no-store',
    body: '{"a":1}',
  };
}

test('the timeout constant is the integer 30000', () => {
  assert.equal(FETCH_TIMEOUT_MS, 30000);
  assert.equal(Number.isInteger(FETCH_TIMEOUT_MS), true);
});

test('withTimeout asks AbortSignal.timeout once, with the constant, with and without a caller signal', () => {
  const timeout = fakeTimeout();
  try {
    withTimeout({ method: 'GET' });
    assert.deepEqual(timeout.calls, [FETCH_TIMEOUT_MS]);
    timeout.calls.length = 0;
    withTimeout({ method: 'GET', signal: new AbortController().signal });
    assert.deepEqual(timeout.calls, [FETCH_TIMEOUT_MS]);
  } finally {
    timeout.restore();
  }
});

test('the result keeps every key of the input and the input is not mutated', () => {
  const timeout = fakeTimeout();
  try {
    const init = sampleInit();
    const result = withTimeout(init);
    assert.notEqual(result, init);
    assert.deepEqual(Object.keys(result).sort(), ['body', 'cache', 'credentials', 'headers', 'method', 'signal']);
    assert.equal(result.method, 'POST');
    assert.deepEqual(result.headers, { 'Content-Type': 'application/json' });
    assert.equal(result.credentials, 'omit');
    assert.equal(result.cache, 'no-store');
    assert.equal(result.body, '{"a":1}');
    assert.equal('signal' in init, false, 'the input must not gain a signal');
    assert.deepEqual(Object.keys(init).sort(), ['body', 'cache', 'credentials', 'headers', 'method']);
    assert.deepEqual(init, sampleInit());
  } finally {
    timeout.restore();
  }
});

test('a caller signal is kept: aborting the caller aborts the merged signal', () => {
  const timeout = fakeTimeout();
  try {
    const caller = new AbortController();
    const result = withTimeout({ method: 'GET', signal: caller.signal });
    assert.equal(result.signal.aborted, false);
    caller.abort();
    assert.equal(result.signal.aborted, true);
  } finally {
    timeout.restore();
  }
});

test('a caller signal keeps the timeout: aborting the timeout aborts the merged signal', () => {
  const timeout = fakeTimeout();
  try {
    const caller = new AbortController();
    const result = withTimeout({ method: 'GET', signal: caller.signal });
    assert.equal(result.signal.aborted, false);
    timeout.controller.abort();
    assert.equal(result.signal.aborted, true);
    assert.equal(caller.signal.aborted, false, 'the timeout must not abort the caller signal');
  } finally {
    timeout.restore();
  }
});

test('with no caller signal the result signal is exactly the timeout signal', () => {
  const timeout = fakeTimeout();
  try {
    assert.equal(withTimeout({ method: 'GET' }).signal, timeout.controller.signal);
    assert.equal(withTimeout({ method: 'GET', signal: null }).signal, timeout.controller.signal);
  } finally {
    timeout.restore();
  }
});
