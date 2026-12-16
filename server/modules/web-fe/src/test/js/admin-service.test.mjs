import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createAdminService, SERVICE_TEXTS } from '../../main/resources/web/js/admin-service.js';
import { ADMIN_SETTINGS_TEXTS } from '../../main/resources/web/js/admin-settings.js';

// A fake service-calls object that records every call it is given.
function netOf(answers = {}) {
  const calls = [];
  const make = (op) => async (token, ...rest) => {
    calls.push({ op, token, args: rest });
    return answers[op] ?? { status: 200, body: { name: 'x', base_url: 'y', enabled: true, api_key_set: true } };
  };
  return {
    calls,
    getService: make('getService'),
    putService: make('putService'),
    testService: make('testService'),
  };
}

function renderOf() {
  const forms = [];
  const messages = [];
  const signedOut = [];
  const render = {
    showForm: (value) => { forms.push(value); },
    showMessage: (text) => { messages.push(text); },
    showSignedOut: () => { signedOut.push(true); },
  };
  return { render, forms, messages, signedOut };
}

function flowOf(net, render, getToken = () => 'tok-abc') {
  return createAdminService({ getToken, net, render });
}

// ---- load ----

test('load ok: reads the service and renders the form', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'whisper', base_url: 'https://example', enabled: true, api_key_set: true } },
  });
  const { render, forms, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, 'ok');
  assert.equal(net.calls.length, 1);
  assert.equal(net.calls[0].op, 'getService');
  assert.equal(net.calls[0].token, 'tok-abc');
  assert.deepEqual(forms[forms.length - 1], { name: 'whisper', baseUrl: 'https://example', enabled: true, keySet: true });
  assert.equal(messages.length, 0);
});

test('load passes the token to the call', async () => {
  const net = netOf();
  const { render } = renderOf();
  await flowOf(net, render, () => 'tok-xyz').load();
  assert.equal(net.calls[0].token, 'tok-xyz');
});

test('load 401 is a dead session: signs out and shows no sentence', async () => {
  const net = netOf({ getService: { status: 401, body: null } });
  const { render, messages, signedOut } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, 'signed_out');
  assert.equal(messages.length, 0);
  assert.equal(signedOut.length, 1);
});

test('load 403 is a dead session: signs out and shows no sentence', async () => {
  const net = netOf({ getService: { status: 403, body: null } });
  const { render, messages, signedOut } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, 'signed_out');
  assert.equal(messages.length, 0);
  assert.equal(signedOut.length, 1);
});

test('load 503 shows the unavailable sentence', async () => {
  const net = netOf({ getService: { status: 503, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, '503');
  assert.deepEqual(messages, [SERVICE_TEXTS.unavailable]);
});

test('load malformed 200 (wrong shape) shows unknown sentence', async () => {
  const net = netOf({ getService: { status: 200, body: { name: 'x' } } }); // missing fields
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, 'unknown');
  assert.equal(messages[0], ADMIN_SETTINGS_TEXTS.unknown_status);
});

test('load 418 (unknown status) shows unknown sentence', async () => {
  const net = netOf({ getService: { status: 418, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, '418');
  assert.equal(messages[0], ADMIN_SETTINGS_TEXTS.unknown_status);
});

test('load thrown fetch shows network sentence', async () => {
  const net = netOf();
  net.getService = async () => { throw new Error('down'); };
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, 'network');
  assert.equal(messages[0], ADMIN_SETTINGS_TEXTS.network_failed);
});

test('load with no token shows no-token sentence and sends nothing', async () => {
  const net = netOf();
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render, () => null).load();
  assert.equal(outcome, 'no_token');
  assert.equal(net.calls.length, 0);
  assert.equal(messages[0], ADMIN_SETTINGS_TEXTS.no_token);
});

test('load with empty token shows no-token sentence and sends nothing', async () => {
  const net = netOf();
  const { render, messages } = renderOf();
  await flowOf(net, render, () => '').load();
  assert.equal(net.calls.length, 0);
  assert.equal(messages[0], ADMIN_SETTINGS_TEXTS.no_token);
});

// ---- save ----

test('save with apiKey sends the api_key member', async () => {
  const net = netOf({
    putService: { status: 200, body: { name: 'whisper', base_url: 'https://example', enabled: true, api_key_set: true } },
  });
  const { render, forms, messages } = renderOf();
  const outcome = await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.equal(outcome, 'ok');
  assert.equal(net.calls.length, 1);
  assert.equal(net.calls[0].op, 'putService');
  assert.deepEqual(net.calls[0].args[0], { name: 'whisper', base_url: 'https://example', enabled: true, api_key: 'secret' });
  assert.deepEqual(forms[forms.length - 1], { name: 'whisper', baseUrl: 'https://example', enabled: true, keySet: true });
  assert.equal(messages[messages.length - 1], SERVICE_TEXTS.saved);
});

test('save with empty string apiKey does NOT send api_key member', async () => {
  const net = netOf({
    putService: { status: 200, body: { name: 'whisper', base_url: 'https://example', enabled: true, api_key_set: false } },
  });
  const { render } = renderOf();
  await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: '' });
  assert.deepEqual(net.calls[0].args[0], { name: 'whisper', base_url: 'https://example', enabled: true });
});

test('save with undefined apiKey does NOT send api_key member', async () => {
  const net = netOf({
    putService: { status: 200, body: { name: 'whisper', base_url: 'https://example', enabled: true, api_key_set: false } },
  });
  const { render } = renderOf();
  await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: undefined });
  assert.deepEqual(net.calls[0].args[0], { name: 'whisper', base_url: 'https://example', enabled: true });
});

test('save 200 shows the server answer, not the request', async () => {
  const net = netOf({
    putService: { status: 200, body: { name: 'whisper', base_url: 'https://example', enabled: false, api_key_set: true } },
  });
  const { render, forms, messages } = renderOf();
  await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.deepEqual(forms[forms.length - 1], { name: 'whisper', baseUrl: 'https://example', enabled: false, keySet: true });
  assert.equal(messages[messages.length - 1], SERVICE_TEXTS.saved);
});

test('save 400 shows invalid sentence and does not call showForm', async () => {
  const net = netOf({ putService: { status: 400, body: null } });
  const { render, forms, messages } = renderOf();
  const outcome = await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.equal(outcome, '400');
  assert.equal(messages[0], SERVICE_TEXTS.invalid);
  assert.equal(forms.length, 0);
});

test('save 401 is a dead session: signs out and shows no sentence', async () => {
  const net = netOf({ putService: { status: 401, body: null } });
  const { render, messages, signedOut } = renderOf();
  const outcome = await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.equal(outcome, 'signed_out');
  assert.equal(messages.length, 0);
  assert.equal(signedOut.length, 1);
});

test('save 403 is a dead session: signs out and shows no sentence', async () => {
  const net = netOf({ putService: { status: 403, body: null } });
  const { render, messages, signedOut } = renderOf();
  const outcome = await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.equal(outcome, 'signed_out');
  assert.equal(messages.length, 0);
  assert.equal(signedOut.length, 1);
});

test('save 503 shows the unavailable sentence', async () => {
  const net = netOf({ putService: { status: 503, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.equal(outcome, '503');
  assert.deepEqual(messages, [SERVICE_TEXTS.unavailable]);
});

test('save 418 shows unknown sentence', async () => {
  const net = netOf({ putService: { status: 418, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.equal(outcome, '418');
  assert.equal(messages[0], ADMIN_SETTINGS_TEXTS.unknown_status);
});

test('save thrown fetch shows network sentence', async () => {
  const net = netOf();
  net.putService = async () => { throw new Error('down'); };
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.equal(outcome, 'network');
  assert.equal(messages[0], ADMIN_SETTINGS_TEXTS.network_failed);
});

test('save with no token shows no-token sentence and sends nothing', async () => {
  const net = netOf();
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render, () => null).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.equal(outcome, 'no_token');
  assert.equal(net.calls.length, 0);
  assert.equal(messages[0], ADMIN_SETTINGS_TEXTS.no_token);
});

// ---- test ----

test('test with an empty stored address shows nothing-to-test after one re-read and sends no test', async () => {
  const net = netOf({ getService: { status: 200, body: { name: '', base_url: '', enabled: false, api_key_set: false } } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).test();
  assert.equal(outcome, 'nothing_to_test');
  assert.deepEqual(net.calls.map((c) => c.op), ['getService']);
  assert.deepEqual(messages, [SERVICE_TEXTS.nothing_to_test]);
});

test('test with empty baseUrl shows nothing-to-test and sends nothing', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
  });
  const { render } = renderOf();
  const flow = flowOf(net, render);
  await flow.load(); // the screen decides from the fresh read; no stored read-back
  // the flow internals are not reachable from outside, so the case below
  // uses a fresh flow: its load() returns a state with an empty base url,
  // and the test runs from there
  const net2 = netOf({
    getService: { status: 200, body: { name: 'x', base_url: '', enabled: true, api_key_set: true } },
  });
  const { render: r2, messages } = renderOf();
  const flow2 = flowOf(net2, r2);
  await flow2.load();
  const outcome = await flow2.test();
  assert.equal(outcome, 'nothing_to_test');
  assert.equal(net2.calls.filter(c => c.op === 'testService').length, 0);
  assert.equal(messages[messages.length - 1], SERVICE_TEXTS.nothing_to_test);
});

test('test with disabled service shows nothing-to-test and sends nothing', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: false, api_key_set: true } },
  });
  const { render, messages } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, 'nothing_to_test');
  assert.equal(net.calls.filter(c => c.op === 'testService').length, 0);
  assert.equal(messages[messages.length - 1], SERVICE_TEXTS.nothing_to_test);
});

test('test answered: GET then POST, reachable true', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    testService: { status: 200, body: { reachable: true } },
  });
  const { render, messages } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, 'answered');
  const testCalls = net.calls.filter(c => c.op === 'testService');
  assert.equal(testCalls.length, 1);
  assert.equal(testCalls[0].token, 'tok-abc');
  assert.equal(messages[messages.length - 1], SERVICE_TEXTS.answered);
});

test('test did not answer: GET then POST, reachable false', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    testService: { status: 200, body: { reachable: false } },
  });
  const { render, messages } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, 'did_not_answer');
  assert.equal(messages[messages.length - 1], SERVICE_TEXTS.did_not_answer);
});

test('test malformed 200 (not reachable boolean) shows unknown', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    testService: { status: 200, body: { reachable: 'yes' } },
  });
  const { render, messages } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, 'unknown');
  assert.equal(messages[messages.length - 1], ADMIN_SETTINGS_TEXTS.unknown_status);
});

test('test 401 is a dead session: signs out', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    testService: { status: 401, body: null },
  });
  const { render, messages, signedOut } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, 'signed_out');
  assert.equal(messages.length, 0);
  assert.equal(signedOut.length, 1);
});

test('test 403 is a dead session: signs out', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    testService: { status: 403, body: null },
  });
  const { render, messages, signedOut } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, 'signed_out');
  assert.equal(messages.length, 0);
  assert.equal(signedOut.length, 1);
});

test('test 503 shows the unavailable sentence', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    testService: { status: 503, body: null },
  });
  const { render, messages } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, '503');
  assert.equal(messages[messages.length - 1], SERVICE_TEXTS.unavailable);
});

test('test 418 shows unknown sentence', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    testService: { status: 418, body: null },
  });
  const { render, messages } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, '418');
  assert.equal(messages[messages.length - 1], ADMIN_SETTINGS_TEXTS.unknown_status);
});

test('test thrown fetch shows network sentence', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
  });
  net.testService = async () => { throw new Error('down'); };
  const { render, messages } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, 'network');
  assert.equal(messages[messages.length - 1], ADMIN_SETTINGS_TEXTS.network_failed);
});

test('test with no token shows no-token sentence and sends nothing', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
  });
  const { render, messages } = renderOf();
  const flow = flowOf(net, render, () => null);
  await flow.load();
  const outcome = await flow.test();
  assert.equal(outcome, 'no_token');
  assert.equal(net.calls.filter(c => c.op === 'testService').length, 0);
  assert.equal(messages[messages.length - 1], ADMIN_SETTINGS_TEXTS.no_token);
});

test('test reads token at each call', async () => {
  let tokenValue = 'tok-first';
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    testService: { status: 200, body: { reachable: true } },
  });
  const { render } = renderOf();
  const flow = flowOf(net, render, () => tokenValue);
  await flow.load();
  tokenValue = 'tok-second';
  await flow.test();
  const testCalls = net.calls.filter(c => c.op === 'testService');
  assert.equal(testCalls[0].token, 'tok-second');
});

test('amendment: test re-reads config via GET before POST', async () => {
  const net = netOf({
    getService: { status: 200, body: { name: 'x', base_url: 'https://example', enabled: true, api_key_set: true } },
    testService: { status: 200, body: { reachable: true } },
  });
  const { render } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  await flow.test();
  const getCalls = net.calls.filter(c => c.op === 'getService');
  const testCalls = net.calls.filter(c => c.op === 'testService');
  assert.equal(getCalls.length, 2, 'test() must call getService again before testService');
  assert.equal(testCalls.length, 1);
  assert.equal(net.calls[net.calls.length - 2].op, 'getService');
  assert.equal(net.calls[net.calls.length - 1].op, 'testService');
});

test('SERVICE_TEXTS is frozen and holds the exact words', () => {
  assert.equal(Object.isFrozen(SERVICE_TEXTS), true);
  assert.equal(SERVICE_TEXTS.saved, 'Saved.');
  assert.equal(SERVICE_TEXTS.invalid, 'Transcription service settings are not valid.');
  assert.equal(SERVICE_TEXTS.answered, 'The address answered. This does not check your key.');
  assert.equal(SERVICE_TEXTS.did_not_answer, 'The address did not answer.');
  assert.equal(SERVICE_TEXTS.nothing_to_test, 'Add an address and turn it on first.');
  assert.equal(SERVICE_TEXTS.unavailable, 'The server is unavailable. Try again in a moment.');
  assert.equal(SERVICE_TEXTS.too_large, 'The request was too large.');
});

test('the service block is its own admin card with the heading Transcription service', () => {
  const page = readFileSync(new URL('../../main/resources/web/index.html', import.meta.url), 'utf8');
  assert.match(page, /<section class="card">\s*<h2>Transcription service<\/h2>\s*<div id="admin-service-root" class="admin-service"><\/div>\s*<\/section>/);
  assert.equal(page.split('id="admin-service-root"').length, 2);
});

test('admin-service.js contains no DOM or storage tokens', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-service.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.']) {
    assert.equal(source.includes(token), false, 'forbidden token present: ' + token);
  }
});

// ---- test: the re-read before the decision ----

const READ_BACK_ON = { name: 'whisper', base_url: 'https://example', enabled: true, api_key_set: true };
const READ_BACK_OFF = { name: 'whisper', base_url: 'https://example', enabled: false, api_key_set: true };

test('test: a stale read-back that says disabled does not block a service the fresh read says is enabled', async () => {
  let reads = 0;
  const calls = [];
  const net = {
    getService: async () => { calls.push('getService'); reads += 1; return { status: 200, body: reads === 1 ? READ_BACK_OFF : READ_BACK_ON }; },
    putService: async () => { calls.push('putService'); return { status: 200, body: READ_BACK_ON }; },
    testService: async () => { calls.push('testService'); return { status: 200, body: { reachable: true } }; },
  };
  const { render, messages } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  calls.length = 0;
  const outcome = await flow.test();
  assert.equal(outcome, 'answered');
  assert.deepEqual(calls, ['getService', 'testService']);
  assert.equal(messages[messages.length - 1], SERVICE_TEXTS.answered);
});

test('test: a read-back that said enabled is overridden by a re-read that says disabled, and nothing is sent', async () => {
  let reads = 0;
  const calls = [];
  const net = {
    getService: async () => { calls.push('getService'); reads += 1; return { status: 200, body: reads === 1 ? READ_BACK_ON : READ_BACK_OFF }; },
    putService: async () => { calls.push('putService'); return { status: 200, body: READ_BACK_ON }; },
    testService: async () => { calls.push('testService'); return { status: 200, body: { reachable: true } }; },
  };
  const { render, messages } = renderOf();
  const flow = flowOf(net, render);
  await flow.load();
  calls.length = 0;
  const outcome = await flow.test();
  assert.equal(outcome, 'nothing_to_test');
  assert.deepEqual(calls, ['getService']);
  assert.equal(messages[messages.length - 1], SERVICE_TEXTS.nothing_to_test);
});

test('test: a failed re-read sends no test and shows its own sentence', async () => {
  const cases = [
    [{ status: 401, body: null }, 'signed_out'],
    [{ status: 403, body: null }, 'signed_out'],
    [{ status: 503, body: null }, 'unknown'],
    [{ status: 200, body: { name: 1 } }, 'unknown'],
  ];
  for (const [answer, expected] of cases) {
    const net = netOf({ getService: answer, testService: { status: 200, body: { reachable: true } } });
    const { render, signedOut, messages } = renderOf();
    const outcome = await flowOf(net, render).test();
    assert.equal(outcome, expected);
    assert.deepEqual(net.calls.map((c) => c.op), ['getService']);
    assert.equal(signedOut.length, expected === 'signed_out' ? 1 : 0);
    assert.equal(messages.includes(SERVICE_TEXTS.answered), false);
    if (answer.status === 503) {
      assert.deepEqual(messages, [SERVICE_TEXTS.unavailable]);
    }
  }
});

test('save 413 shows the too-large sentence', async () => {
  const net = netOf({ putService: { status: 413, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).save({ name: 'whisper', baseUrl: 'https://example', enabled: true, apiKey: 'secret' });
  assert.equal(outcome, '413');
  assert.deepEqual(messages, [SERVICE_TEXTS.too_large]);
});

test('load 413 keeps the unknown-status sentence', async () => {
  const net = netOf({ getService: { status: 413, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, '413');
  assert.deepEqual(messages, [ADMIN_SETTINGS_TEXTS.unknown_status]);
});

test('admin-service.js has no unused state', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-service.js', import.meta.url), 'utf8');
  const deadWord = 'last' + 'ReadBack';
  assert.equal(source.includes(deadWord), false, 'unused state present');
});
