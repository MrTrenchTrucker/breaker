import test from 'node:test';
import assert from 'node:assert/strict';
import { createQuestionPlace } from '../../main/resources/web/js/question-place.js';

// A fake that knows its parent, the focus and scrollIntoView. As in the landed fakes, appendChild does not take a
// child out of its old parent, so a question that is in two places shows.
function makeWorld({ reach = true } = {}) {
  const world = { focused: null, scrolls: [] };
  world.node = (name) => {
    const node = { name, children: [], parentNode: null, hidden: false };
    node.appendChild = (child) => { node.children.push(child); child.parentNode = node; return child; };
    node.removeChild = (child) => {
      const index = node.children.indexOf(child);
      assert.notEqual(index, -1, name + ' has no child ' + child.name);
      node.children.splice(index, 1);
      child.parentNode = null;
      return child;
    };
    if (reach) {
      node.focus = () => { world.focused = node; world.hiddenAtFocus = world.question?.hidden; };
      node.scrollIntoView = (options) => { world.scrolls.push({ name, options, hidden: node.hidden }); };
    }
    return node;
  };
  return world;
}

function setUp(options) {
  const world = makeWorld(options);
  const home = world.node('home');
  const first = world.node('first');
  const second = world.node('second');
  const opener = world.node('opener');
  const other = world.node('other');
  const question = world.node('question');
  const cancel = world.node('cancel');
  const note = world.node('note');
  const tail = world.node('tail');
  world.question = question;
  first.appendChild(world.node('name'));
  first.appendChild(opener);
  second.appendChild(other);
  home.appendChild(world.node('list'));
  home.appendChild(question);
  question.hidden = true;
  const place = createQuestionPlace({ question, home, cancel });
  return { world, home, first, second, opener, other, question, cancel, note, tail, place };
}

const namesOf = (node) => node.children.map((child) => child.name);
const holders = (all, question) => all.filter((node) => node.children.includes(question)).map((node) => node.name);

test('openIn puts the question last into the row, in one place only, in view, with the focus on Cancel', () => {
  const t = setUp();
  assert.equal(t.place.isOpen(), false);
  t.place.openIn(t.first, { opener: t.opener });
  assert.deepEqual(namesOf(t.first), ['name', 'opener', 'question']);
  assert.deepEqual(holders([t.home, t.first, t.second], t.question), ['first']);
  assert.equal(t.question.hidden, false);
  assert.equal(t.place.isOpen(), true);
  assert.deepEqual(t.world.scrolls, [{ name: 'question', options: { block: 'nearest' }, hidden: false }]);
  assert.equal(t.world.focused, t.cancel);
  assert.equal(t.world.hiddenAtFocus, false, 'a hidden control takes no focus');
});

test('the elements named in after stand behind the question, in their order', () => {
  const t = setUp();
  t.first.appendChild(t.note);
  t.first.appendChild(t.tail);
  t.place.openIn(t.first, { after: [t.note, t.tail] });
  assert.deepEqual(namesOf(t.first), ['name', 'opener', 'question', 'note', 'tail']);
});

test('close puts the question back at the end of home, hidden, and leaves the focus alone', () => {
  const t = setUp();
  t.place.openIn(t.first, { opener: t.opener });
  t.place.close();
  assert.deepEqual(namesOf(t.home), ['list', 'question']);
  assert.deepEqual(holders([t.home, t.first, t.second], t.question), ['home']);
  assert.equal(t.question.hidden, true);
  assert.equal(t.place.isOpen(), false);
  assert.equal(t.world.focused, t.cancel);
});

test('close with back gives the focus to the opener of this opening', () => {
  const t = setUp();
  t.place.openIn(t.first, { opener: t.opener });
  t.place.close();
  t.place.openIn(t.second, { opener: t.other });
  t.place.close({ back: true });
  assert.equal(t.world.focused, t.other);
});

test('opening it in a second row takes it out of the first', () => {
  const t = setUp();
  t.place.openIn(t.first, { opener: t.opener });
  t.place.openIn(t.second, { opener: t.other });
  assert.deepEqual(namesOf(t.first), ['name', 'opener']);
  assert.deepEqual(namesOf(t.second), ['other', 'question']);
  assert.deepEqual(holders([t.home, t.first, t.second], t.question), ['second']);
  t.place.close();
  assert.deepEqual(holders([t.home, t.first, t.second], t.question), ['home'], 'it is taken out of the second row');
});

test('closing a closed question does nothing', () => {
  const t = setUp();
  t.place.close({ back: true });
  t.place.openIn(t.first, { opener: t.opener });
  t.place.close();
  t.world.focused = null;
  t.place.close({ back: true });
  assert.equal(t.world.focused, null);
  assert.deepEqual(namesOf(t.home), ['list', 'question']);
});

test('it works on elements without focus and scrollIntoView', () => {
  const t = setUp({ reach: false });
  t.place.openIn(t.first, { opener: t.opener });
  assert.deepEqual(namesOf(t.first), ['name', 'opener', 'question']);
  t.place.close({ back: true });
  assert.deepEqual(namesOf(t.home), ['list', 'question']);
});
