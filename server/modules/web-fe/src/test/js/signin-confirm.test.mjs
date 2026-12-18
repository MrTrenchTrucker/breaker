import test from 'node:test';
import assert from 'node:assert/strict';
import { CODE_TEXT, makeInput, readySignin, typedText } from './signin-fixtures.mjs';

const URL = 'breaker://handoff?code=' + CODE_TEXT;

test('with confirmHandoff the flow does not call location.replace itself', async () => {
  const seen = [];
  const { rec, signin } = readySignin({ confirmHandoff: (arg) => { seen.push(arg); } });
  const result = await signin.run(makeInput(typedText, ' alice '));
  assert.equal(result.ok, true);
  assert.deepEqual(rec.replaced, [], 'the flow must leave the hand-off to the confirmation');
  assert.equal(seen.length, 1, 'confirmHandoff is called once');
  assert.equal(typeof seen[0].open, 'function', 'confirmHandoff receives an open function');
  assert.equal(seen[0].username, 'alice', 'confirmHandoff receives the trimmed name');
});

test('open from the confirmation calls location.replace once with the hand-off URL', async () => {
  const seen = [];
  const { rec, signin } = readySignin({ confirmHandoff: (arg) => { seen.push(arg); } });
  await signin.run(makeInput(typedText, ' alice '));
  seen[0].open();
  assert.deepEqual(rec.replaced, [URL]);
});

test('the code never appears in the argument given to confirmHandoff except inside open', async () => {
  const seen = [];
  const { signin } = readySignin({ confirmHandoff: (arg) => { seen.push(arg); } });
  await signin.run(makeInput(typedText, ' alice '));
  const values = Object.values(seen[0]).filter((value) => typeof value === 'string');
  assert.deepEqual(values.filter((value) => value.includes(CODE_TEXT)), []);
});

test('without confirmHandoff the flow calls location.replace as before', async () => {
  const { rec, signin } = readySignin();
  const result = await signin.run(makeInput());
  assert.equal(result.ok, true);
  assert.deepEqual(rec.replaced, [URL]);
});

test('a confirmHandoff that throws opens the hand-off at once and the result stays ok', async () => {
  const { rec, signin } = readySignin({ confirmHandoff: () => { throw new Error('no block'); } });
  const result = await signin.run(makeInput());
  assert.equal(result.ok, true);
  assert.deepEqual(rec.replaced, [URL]);
});
