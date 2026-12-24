// The line under the text of a take spoken on the website: when it says that the take was saved, that it was not,
// or that the one before was not, and when it says nothing. The fakes are in mic-save-fixtures.mjs.
import test from 'node:test';
import assert from 'node:assert/strict';
import { mountMicSave } from '../../main/resources/web/js/mic-save.js';
import { createHomeStatus } from '../../main/resources/web/js/home-status.js';
import { fakeDocument } from './site-dom-fixtures.mjs';
import { EARLIER, FAILED, IDS, SAVED, drain, held, mountPage, notice, repeatNow, words } from './mic-save-fixtures.mjs';

test('the text stands on Home before the save is answered, and Saved to History only after a 204', async () => {
  const page = await mountPage();
  await page.speak();
  assert.equal(page.posts.length, 1);
  assert.equal(words(page), 'first words');
  assert.equal(notice(page), '', 'a sentence before the server answered');
  await page.posts[0].answer(204);
  assert.equal(notice(page), SAVED);
  assert.equal(words(page), 'first words');
});

test('a failed save is tried once more, leaves the text and says that it was not saved', async () => {
  const page = await mountPage();
  await page.speak();
  await page.posts[0].answer(503);
  assert.equal(notice(page), '');
  await repeatNow();
  assert.equal(page.posts.length, 2);
  assert.deepEqual(page.posts[1].body, page.posts[0].body);
  await page.posts[1].answer(503);
  assert.equal(notice(page), FAILED);
  assert.equal(words(page), 'first words');
  await repeatNow();
  assert.equal(page.posts.length, 2);
});

test('a second take in between: a saved first take says nothing under the second', async () => {
  const page = await mountPage();
  await page.speak();
  await page.speak();
  assert.equal(words(page), 'second words');
  await page.posts[0].answer(204);
  assert.equal(notice(page), '', 'the line of the first take stands under the second');
  await page.posts[1].answer(204);
  assert.equal(notice(page), SAVED);
});

test('a second take in between: a first take that was not saved is named, and the second does not hide it', async () => {
  const page = await mountPage();
  await page.speak();
  await page.posts[0].answer(503);
  await page.speak();
  await repeatNow();
  await page.posts[2].answer(503);
  assert.equal(notice(page), EARLIER);
  assert.equal(words(page), 'second words');
  await page.posts[1].answer(204);
  assert.equal(notice(page), EARLIER);
});

test('a take from before Home was opened again says nothing under a newer one', async () => {
  const page = await mountPage();
  await page.speak();
  await page.navigate('#devices');
  await page.navigate('#home');
  await page.speak();
  await page.posts[0].answer(204);
  assert.equal(words(page), 'second words');
  assert.equal(notice(page), '');
});

test('another sentence of the microphone keeps Saved to History away, but not the words of a failed save', async () => {
  for (const [status, after] of [[204, 'Nothing was heard.'], [503, FAILED]]) {
    const page = await mountPage({ texts: ['first words', '  '] });
    await page.speak();
    await page.speak();
    assert.equal(notice(page), 'Nothing was heard.');
    await page.posts[0].answer(status);
    if (status !== 204) { await repeatNow(); await page.posts[1].answer(status); }
    assert.equal(notice(page), after, String(status));
    assert.equal(words(page), 'first words');
  }
});

test('a first take that fails while the second records is named again under the second, and Saved does not hide it', async () => {
  const page = await mountPage();
  await page.speak();
  await page.posts[0].answer(503);
  await page.tap();
  await repeatNow();
  await page.posts[1].answer(503);
  assert.equal(notice(page), FAILED);
  await page.tap();
  assert.equal(words(page), 'second words');
  assert.equal(notice(page), EARLIER, 'the lost take is on no screen and no line');
  await page.posts[2].answer(204);
  assert.equal(notice(page), EARLIER);
});

test('a lost take of a session that ended is not named to the next one', async () => {
  const page = await mountPage();
  await page.speak();
  await page.posts[0].answer(503);
  await repeatNow();
  await page.posts[1].answer(503);
  assert.equal(notice(page), FAILED);
  await page.el['nav-signout'].fire('click');
  await page.signIn();
  await page.speak();
  assert.equal(notice(page), '');
  await page.posts[2].answer(204);
  assert.equal(notice(page), SAVED);
});

test('Saved to History may replace Copied, but not the words of a failed copy', async () => {
  for (const [clipboardFails, before, after] of [[false, 'Copied.', SAVED], [true, 'Could not copy.', 'Could not copy.']]) {
    const page = await mountPage({ clipboardFails });
    await page.speak();
    await page.el['transcript-copy'].fire('click');
    await drain();
    assert.equal(notice(page), before);
    await page.posts[0].answer(204);
    assert.equal(notice(page), after);
  }
});

test('an older take with the same words says nothing under the newer one', async () => {
  const page = await mountPage({ texts: ['yes', 'yes'] });
  await page.speak();
  await page.speak();
  await page.posts[0].answer(204);
  assert.equal(notice(page), '');
  await page.posts[1].answer(204);
  assert.equal(notice(page), SAVED);
});

// The save and the Home cards without the page, so that Home can be cleared while the session stays, as when the
// browser keeps the page and brings it back with a kept sign-in.
function cardsAndSave() {
  held.length = 0;
  const doc = fakeDocument(IDS);
  globalThis.document = doc;
  const home = createHomeStatus({ document: doc, host: 'breaker.lan' });
  home.setSignedIn(true);
  const answers = [];
  const key = new Uint8Array(32).fill(7);
  const save = mountMicSave({
    session: { dek: () => key, keyVersion: () => 1, getToken: () => 'token' }, home,
    fetchFn: () => new Promise((resolve) => { answers.push(async (status) => { resolve({ status, text: async () => '' }); await drain(); }); }),
  });
  const el = doc.elements;
  return { home, save, answers, page: { el } };
}

test('a save that answers after Home was cleared does not speak of a text that is not there', async () => {
  for (const [status, said] of [[503, EARLIER], [204, '']]) {
    const { home, save, answers, page } = cardsAndSave();
    save.onResult('one', {});
    await drain();
    home.setSignedIn(false);
    home.setSignedIn(true);
    await answers[0](status);
    if (status !== 204) { await repeatNow(); await answers[1](status); }
    assert.equal(notice(page), said, String(status));
  }
});

test('Home tells whether a text is on the page and whether its line is free', async () => {
  const { home } = cardsAndSave();
  assert.equal(home.shows(''), false);
  assert.equal(home.shows('one'), false);
  assert.equal(home.hasWords(), false);
  home.showDictation('one');
  assert.equal(home.hasWords(), true);
  assert.equal(home.shows('one'), true);
  assert.equal(home.shows('two'), false);
  for (const [sentence, free] of [['', true], ['Copied.', true], ['Could not copy.', false], [EARLIER, false], ['Nothing was heard.', false]]) {
    home.showSentence(sentence);
    assert.equal(home.lineIsFree(), free, sentence);
  }
  home.setSignedIn(false);
  assert.equal(home.hasWords(), false);
  assert.equal(home.shows('one'), false);
  assert.equal(home.lineIsFree(), true);
});

test('a take that was not saved is named again also when Home was opened again before the next one', async () => {
  const page = await mountPage();
  await page.speak();
  await page.posts[0].answer(503);
  await repeatNow();
  await page.posts[1].answer(503);
  assert.equal(notice(page), FAILED);
  await page.navigate('#devices');
  await page.navigate('#home');
  await page.speak();
  assert.equal(words(page), 'second words');
  assert.equal(notice(page), EARLIER);
});

test('nothing of a lost take is kept after a sign-out', async () => {
  // Every text the save hands to Home is noted, so words that were kept would show when they are asked about.
  let shown = '';
  let token = 'token one';
  const handed = [];
  const said = [];
  const home = {
    showDictation: (text) => { handed.push(text); shown = text; }, showSentence: (text) => { said.push(text); },
    shows: (text) => { handed.push(text); return text !== '' && shown === text; }, hasWords: () => shown !== '', lineIsFree: () => true,
  };
  const key = new Uint8Array(32).fill(7);
  const save = mountMicSave({
    session: { dek: () => key, keyVersion: () => 1, getToken: () => token }, home,
    fetchFn: async () => ({ status: 500, text: async () => '' }),
  });
  const first = save.onResult('words of the first person', {});
  await drain();
  await repeatNow();
  await first;
  assert.deepEqual(said, [FAILED]);
  shown = '';
  token = 'token two';
  handed.length = 0;
  said.length = 0;
  save.onResult('words of the second person', {});
  await drain();
  assert.deepEqual(handed.filter((text) => text !== 'words of the second person'), []);
  assert.deepEqual(said, []);
});

test('a lost take is named under the take after it and not under the one after that', async () => {
  const page = await mountPage();
  await page.speak();
  await page.posts[0].answer(503);
  await repeatNow();
  await page.posts[1].answer(503);
  assert.equal(notice(page), FAILED);
  await page.speak();
  assert.equal(words(page), 'second words');
  assert.equal(notice(page), EARLIER);
  await page.posts[2].answer(204);
  assert.equal(notice(page), EARLIER);
  await page.speak();
  assert.equal(words(page), 'third words');
  assert.notEqual(notice(page), EARLIER, 'a take that was saved is followed by no such sentence');
  await page.posts[3].answer(204);
  assert.equal(notice(page), SAVED);
});

test('a take that fails only under the next one is named there and not again under the one after that', async () => {
  const page = await mountPage();
  await page.speak();
  await page.speak();
  assert.equal(words(page), 'second words');
  await page.posts[0].answer(503);
  await repeatNow();
  await page.posts[2].answer(503);
  assert.equal(notice(page), EARLIER);
  await page.posts[1].answer(204);
  await page.speak();
  assert.equal(words(page), 'third words');
  assert.notEqual(notice(page), EARLIER, 'the lost take was named already');
  await page.posts[3].answer(204);
  assert.equal(notice(page), SAVED);
});
