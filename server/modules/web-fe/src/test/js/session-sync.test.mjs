import test from 'node:test';
import assert from 'node:assert/strict';
import { createSessionSync } from '../../main/resources/web/js/session-sync.js';

// A channel stand-in: postMessage records what is sent, and dispatch hands a message to each listener.
function fakeChannel({ postThrows = false } = {}) {
  const channel = {
    posted: [],
    listeners: [],
    closed: false,
    postMessage(data) {
      if (postThrows) throw new Error('channel closed');
      channel.posted.push(data);
    },
    addEventListener(type, fn) { if (type === 'message') channel.listeners.push(fn); },
    close() { channel.closed = true; },
    dispatch(data) { for (const fn of channel.listeners) fn({ data }); },
  };
  return channel;
}

test('announce posts exactly the signed-out message on the named channel', () => {
  const channel = fakeChannel();
  const names = [];
  const sync = createSessionSync({ factory: (name) => { names.push(name); return channel; }, name: 'site', onSignOut: () => {} });
  sync.announce();
  assert.deepEqual(channel.posted, [{ type: 'signed-out' }]);
  assert.deepEqual(names, ['site']);
});

test('a signed-out message from another tab calls onSignOut once for each message', () => {
  const channel = fakeChannel();
  let calls = 0;
  createSessionSync({ factory: () => channel, name: 'site', onSignOut: () => { calls += 1; } });
  channel.dispatch({ type: 'signed-out' });
  channel.dispatch({ type: 'signed-out' });
  assert.equal(calls, 2);
});

test('a message of another shape is ignored, with an extra member, an inherited type, or no object at all', () => {
  const channel = fakeChannel();
  let calls = 0;
  createSessionSync({ factory: () => channel, name: 'site', onSignOut: () => { calls += 1; } });
  channel.dispatch({ type: 'other' });
  channel.dispatch({ type: 'signed-out', extra: true });
  channel.dispatch('signed-out');
  channel.dispatch(null);
  channel.dispatch(Object.create({ type: 'signed-out' }));
  assert.equal(calls, 0);
});

test('a factory that throws leaves a tab that works alone: announce and close do not throw', () => {
  const sync = createSessionSync({ factory: () => { throw new Error('no channels'); }, name: 'site', onSignOut: () => {} });
  assert.doesNotThrow(() => sync.announce());
  assert.doesNotThrow(() => sync.close());
});

test('no factory at all is a tab that works alone', () => {
  const sync = createSessionSync({ factory: null, name: 'site', onSignOut: () => {} });
  assert.doesNotThrow(() => sync.announce());
});

test('a post that throws is swallowed and the announce returns', () => {
  const sync = createSessionSync({ factory: () => fakeChannel({ postThrows: true }), name: 'site', onSignOut: () => {} });
  assert.doesNotThrow(() => sync.announce());
});

test('close closes the channel', () => {
  const channel = fakeChannel();
  const sync = createSessionSync({ factory: () => channel, name: 'site', onSignOut: () => {} });
  sync.close();
  assert.equal(channel.closed, true);
});
