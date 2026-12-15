import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createAdminHealth, HEALTH_TEXTS } from '../../main/resources/web/js/admin-health.js';

// A fake health-calls object that records every call it is given. The net method
// is a plain function: it is called as (token) with no this.
function netOf(answers = {}) {
  const calls = [];
  return {
    calls,
    getHealth: async (token) => {
      calls.push({ op: 'getHealth', token });
      return answers.getHealth ?? { status: 200, body: { status: 'ok', git_tag: 'v1.2.3' } };
    },
  };
}

function renderOf() {
  const tags = [];
  const messages = [];
  const render = {
    showTag: (tag) => { tags.push(tag); },
    showMessage: (text) => { messages.push(text); },
  };
  return { render, tags, messages };
}

function flowOf(net, render, getToken = () => 'tok-abc') {
  return createAdminHealth({ getToken, net, render });
}

test('load shows the tag the server answered', async () => {
  const net = netOf({ getHealth: { status: 200, body: { status: 'ok', git_tag: 'v2.0.1' } } });
  const { render, tags, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, 'ok');
  assert.equal(net.calls.length, 1);
  assert.deepEqual(tags, ['v2.0.1']);
  assert.equal(messages.length, 0);
});

test('load passes the token to the call', async () => {
  const net = netOf();
  const { render } = renderOf();
  await flowOf(net, render, () => 'tok-xyz').load();
  assert.deepEqual(net.calls.map((call) => call.token), ['tok-xyz']);
});

test('load 401 shows the unauthorized sentence, not a sign-out', async () => {
  // This line is read-only, so a dead session draws a fixed sentence like every
  // other failure; there is no sign-out hand-over here.
  const net = netOf({ getHealth: { status: 401, body: null } });
  const { render, tags, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, '401');
  assert.equal(messages.length, 1);
  assert.equal(messages[0], HEALTH_TEXTS.unauthorized);
  assert.equal(tags.length, 0);
});

test('load 403 shows the forbidden sentence', async () => {
  const net = netOf({ getHealth: { status: 403, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, '403');
  assert.equal(messages.length, 1);
  assert.equal(messages[0], HEALTH_TEXTS.forbidden);
});

test('load 503 shows the unavailable sentence', async () => {
  const net = netOf({ getHealth: { status: 503, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, '503');
  assert.equal(messages.length, 1);
  assert.equal(messages[0], HEALTH_TEXTS.unavailable);
});

test('a status this module does not know shows the unknown sentence', async () => {
  const net = netOf({ getHealth: { status: 418, body: null } });
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, '418');
  assert.equal(messages.length, 1);
  assert.equal(messages[0], HEALTH_TEXTS.unknown_status);
});

test('a 200 whose body is not the good shape shows the unreadable sentence', async () => {
  for (const body of [{ status: 'ok', git_tag: 7 }, { status: 'fine', git_tag: 'v1' }, null, 'text']) {
    const net = netOf({ getHealth: { status: 200, body } });
    const { render, tags, messages } = renderOf();
    const outcome = await flowOf(net, render).load();
    assert.equal(outcome, 'unreadable');
    assert.equal(messages.length, 1);
    assert.equal(messages[0], HEALTH_TEXTS.unreadable);
    assert.equal(tags.length, 0);
  }
});

test('a rejected fetch shows the network sentence', async () => {
  const net = netOf();
  net.getHealth = async () => { throw new Error('down'); };
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render).load();
  assert.equal(outcome, 'network');
  assert.equal(messages.length, 1);
  assert.equal(messages[0], HEALTH_TEXTS.network_failed);
});

test('no token shows the no-token sentence and sends nothing', async () => {
  const net = netOf();
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render, () => null).load();
  assert.equal(outcome, 'no_token');
  assert.equal(net.calls.length, 0, 'no call may be made without a token');
  assert.equal(messages.length, 1);
  assert.equal(messages[0], HEALTH_TEXTS.no_token);
});

test('an empty token is treated as no token and sends nothing', async () => {
  const net = netOf();
  const { render, messages } = renderOf();
  const outcome = await flowOf(net, render, () => '').load();
  assert.equal(outcome, 'no_token');
  assert.equal(net.calls.length, 0);
  assert.equal(messages.length, 1);
});

test('HEALTH_TEXTS holds the fixed sentences and is frozen', () => {
  assert.equal(Object.isFrozen(HEALTH_TEXTS), true);
  assert.equal(HEALTH_TEXTS.version_label, 'Server version: ');
  assert.equal(HEALTH_TEXTS.unauthorized, 'A valid sign-in is required to view the server version.');
  assert.equal(HEALTH_TEXTS.forbidden, 'An admin role is required to view the server version.');
  assert.equal(HEALTH_TEXTS.unavailable, 'The server is unavailable. The server version was not shown.');
  assert.equal(HEALTH_TEXTS.network_failed, 'The server could not be reached. Try again in a moment.');
  assert.equal(HEALTH_TEXTS.no_token, 'You are not signed in. Sign in again to view the server version.');
  assert.equal(HEALTH_TEXTS.unknown_status, 'The server answered with a status this panel does not understand.');
  assert.equal(HEALTH_TEXTS.unreadable, 'The server answered with something this panel could not read.');
});

test('no message contains the token, for every status', async () => {
  const token = 'tok-99-c068-secret-value';
  for (const status of [400, 401, 403, 418, 503]) {
    const net = netOf({ getHealth: { status, body: null } });
    const { render, messages } = renderOf();
    await flowOf(net, render, () => token).load();
    assert.equal(messages.length, 1);
    assert.equal(messages[0].includes(token), false, 'status ' + status + ' wrote the token: ' + messages[0]);
    assert.equal(messages[0].includes('99-c068'), false, 'status ' + status + ' wrote part of the token: ' + messages[0]);
  }
});

test('admin-health.js contains no DOM or storage tokens', () => {
  const source = readFileSync(new URL('../../main/resources/web/js/admin-health.js', import.meta.url), 'utf8');
  for (const token of ['innerHTML', 'outerHTML', 'insertAdjacentHTML', 'localStorage', 'sessionStorage', 'document.cookie', 'window.confirm', 'console.']) {
    assert.equal(source.includes(token), false, 'forbidden token present: ' + token);
  }
});