import test from 'node:test';
import assert from 'node:assert/strict';
import { createCopyPart, COPY_WORDS } from '../../main/resources/web/js/copy-part.js';

// The Copy button of a value shown once: it hands the copy helper exactly the value of the moment of the click,
// says whether the copy worked, and never holds the value or writes it into its line or an error.

const FAILED = 'Could not copy. Mark the value and copy it by hand.';
const VALUE = 'F3-made_up-value_for-tests ';

function fakeElement(tag) {
  const element = { tag, listeners: [], textContent: '', className: '', type: '', ariaLive: '' };
  element.addEventListener = (type, fn) => { element.listeners.push({ type, fn }); };
  element.click = () => Promise.all(element.listeners.filter((l) => l.type === 'click').map((l) => l.fn()));
  return element;
}
const document = { createElement: fakeElement };

function partOf({ answer = 'COPIED', read = () => VALUE, copy } = {}) {
  const copied = [];
  const helper = copy === undefined ? async (text) => { copied.push(text); return answer; } : copy;
  const part = createCopyPart({ document, copy: helper, read, failed: FAILED });
  return { ...part, copied };
}

// A copy helper that answers only when the test says so.
function held() {
  let release;
  const promise = new Promise((resolve) => { release = resolve; });
  return { copy: () => promise, release };
}

test('the part is a primary Copy button and an empty polite note line', () => {
  const { button, line } = partOf();
  assert.equal(button.tag, 'button');
  assert.equal(button.type, 'button');
  assert.equal(button.className, 'button-primary');
  assert.equal(button.textContent, 'Copy');
  assert.equal(line.tag, 'div');
  assert.equal(line.className, 'note');
  assert.equal(line.ariaLive, 'polite');
  assert.equal(line.textContent, '');
  assert.deepEqual(COPY_WORDS, { button: 'Copy', copied: 'Copied.' });
  assert.equal(Object.isFrozen(COPY_WORDS), true);
});

test('a click copies exactly the text of the moment of the click, the dash, the underscore and the blank included', async () => {
  let value = 'before';
  const { button, copied } = partOf({ read: () => value });
  value = VALUE;
  const done = button.click();
  value = 'after';
  assert.deepEqual(copied, [VALUE], 'the helper is called inside the click, with the value of that moment');
  await done;
});

test('the line says Copied. only after the helper answered', async () => {
  const wait = held();
  const { button, line } = partOf({ copy: wait.copy });
  const done = button.click();
  await Promise.resolve();
  assert.equal(line.textContent, '', 'nothing is claimed before the answer');
  wait.release('COPIED');
  await done;
  assert.equal(line.textContent, 'Copied.');
});

test('FAILED, a thrown error, a rejected answer and no copy function give the failed words', async () => {
  const cases = {
    FAILED: async () => 'FAILED',
    'an odd answer': async () => undefined,
    'a thrown error': () => { throw new Error('refused'); },
    'a rejected answer': async () => { throw new Error('refused'); },
    'no copy function': null,
  };
  for (const [name, copy] of Object.entries(cases)) {
    const { button, line } = partOf({ copy });
    await button.click();
    assert.equal(line.textContent, FAILED, name);
  }
});

test('an empty text copies nothing and writes nothing', async () => {
  for (const empty of ['', null, undefined]) {
    const { button, line, copied } = partOf({ read: () => empty });
    await button.click();
    assert.deepEqual(copied, [], 'no call for ' + String(empty));
    assert.equal(line.textContent, '');
  }
});

test('clear empties the line', async () => {
  const { button, line, clear } = partOf();
  await button.click();
  assert.equal(line.textContent, 'Copied.');
  clear();
  assert.equal(line.textContent, '');
});

test('an answer that comes after clear writes nothing, a later click writes again', async () => {
  for (const answer of ['COPIED', 'FAILED']) {
    const wait = held();
    const { button, line, clear } = partOf({ copy: wait.copy });
    const done = button.click();
    clear();
    wait.release(answer);
    await done;
    assert.equal(line.textContent, '', 'late ' + answer);
    await button.click();
    assert.equal(line.textContent, answer === 'COPIED' ? 'Copied.' : FAILED, 'the next click is heard');
  }
});

test('the text goes into no line and no element of the part', async () => {
  for (const answer of ['COPIED', 'FAILED']) {
    const { button, line } = partOf({ answer });
    await button.click();
    for (const node of [button, line]) {
      for (const value of Object.values(node)) {
        assert.equal(typeof value === 'string' && value.includes('made_up'), false, 'an element holds the text');
      }
    }
  }
  const { button, line } = partOf({ copy: async (text) => { throw new Error(text); } });
  await button.click();
  assert.equal(line.textContent, FAILED, 'an error that carries the text is not shown');
});
