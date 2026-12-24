// The website's reader of the information pages, held to the golden files that also hold the app's reader, and the two
// real sources, which must be readable for both platforms.
import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { parseSections } from '../../../../shared/modules/info-pages/src/main/resources/info-pages/info-pages.js';

const ROOT = new URL('../../../../', import.meta.url);
const read = (path) => readFileSync(new URL(path, ROOT), 'utf8');
const golden = (name) => read('tests/fixtures/info-pages/' + name);
const SOURCES = 'shared/modules/info-pages/src/main/resources/info-pages/';
const PLATFORMS = ['app', 'web'];

// The sections as the golden files write them.
const written = (sections) => sections.flatMap(({ id, title, paragraphs, picture, alt }) => [
  `id ${id}`, title === null ? 'no title' : `title ${title}`, ...paragraphs.map((one) => `paragraph ${one}`),
  picture === null ? 'no picture' : `picture ${picture}`, alt === null ? 'no alt' : `alt ${alt}`,
]).join('\n') + '\n';

// The refused sources: [reason, id or null, name, text] of each block "=== <reason> <id or -> <name>".
function refused() {
  return golden('refused.txt').split(/^=== /m).slice(1).map((block) => {
    const end = block.indexOf('\n');
    const [, reason, id, name] = /^(\S+) (\S+) (.+)$/.exec(block.slice(0, end));
    return [reason, id === '-' ? null : id, name, block.slice(end + 1)];
  });
}

function refusalOf(text, platform = 'web') {
  try {
    parseSections(text, platform);
  } catch (error) {
    assert.ok(error instanceof Error, 'the refusal is no Error');
    return [error.reason, error.sectionId];
  }
  return null;
}

for (const platform of PLATFORMS) {
  test(`the golden source gives the golden sections of the platform ${platform}`, () => {
    assert.equal(written(parseSections(golden('good.txt'), platform)), golden(`good.${platform}.txt`));
  });
}

test('every refused source is refused with its reason and its section, for both platforms', () => {
  const cases = refused();
  assert.ok(cases.length > 25, 'the golden file of the refused sources is not read');
  for (const platform of PLATFORMS) {
    for (const [reason, id, name, text] of cases) {
      const expected = reason === 'MISSING_PICTURE' ? null : [reason, id];
      assert.deepEqual(refusalOf(text, platform), expected, `${name} (${platform})`);
    }
  }
});

test('every reason but the missing files has a refused source', () => {
  const reasons = [...new Set(refused().map(([reason]) => reason))].sort();
  assert.deepEqual(reasons, ['BAD_HEADER', 'BAD_ID', 'DUPLICATE_ID', 'EMPTY_BODY', 'MISSING_PICTURE', 'UNKNOWN_PLATFORM']);
});

test('line ends of another system and a byte order mark are refused', () => {
  const good = golden('good.txt');
  assert.deepEqual(refusalOf(good.replaceAll('\n', '\r\n')), ['BAD_HEADER', 'first\r']);
  assert.deepEqual(refusalOf('\uFEFF' + good), ['BAD_HEADER', null]);
});

test('the answer is frozen all the way down', () => {
  const sections = parseSections(golden('good.txt'), 'web');
  assert.ok(sections.length > 0);
  assert.ok([sections, ...sections, ...sections.map((one) => one.paragraphs)].every(Object.isFrozen));
});

test('the reader has no import and uses no network, no document and no storage', () => {
  const code = read(SOURCES + 'info-pages.js').replace(/\/\/.*$/gm, '');
  assert.doesNotMatch(code, /\b(?:import|fetch|XMLHttpRequest|document|window|globalThis|localStorage|sessionStorage|eval)\b/);
});

test('both real sources can be read for both platforms, and each platform has its sections', () => {
  const ids = (file, platform) => parseSections(read(SOURCES + file), platform).map((one) => one.id);
  const [tourApp, tourWeb] = PLATFORMS.map((platform) => ids('how-it-works.txt', platform));
  assert.equal(tourApp.length, 16);
  assert.equal(tourWeb.length, 23);
  assert.deepEqual(tourApp.filter((id) => !tourWeb.includes(id)), []);
  for (const platform of PLATFORMS) assert.deepEqual(ids('about.txt', platform), ['what', 'privacy', 'engines', 'share', 'convoy']);
});

test('every picture a source names is there as a PNG and as a GIF, and no picture lies there unnamed', () => {
  const named = ['how-it-works.txt', 'about.txt'].flatMap((file) => parseSections(read(SOURCES + file), 'web'))
    .map((one) => one.picture).filter((name) => name !== null);
  assert.equal(new Set(named).size, named.length, 'two sections share a picture');
  assert.ok(existsSync(new URL(SOURCES + 'pictures/', ROOT)));
  const files = readdirSync(new URL(SOURCES + 'pictures/', ROOT)).sort();
  assert.deepEqual(files, named.flatMap((name) => [`${name}.gif`, `${name}.png`]).sort());
});

// What a person hears who cannot see the picture. It describes the still PNG, the one both sides can show.
const ALTS = [
  ['hiw-01-home', 'The start page of the app with its switch, the microphone and the last transcript.'],
  ['hiw-02-talk', 'The start page of the app after a recording, with the spoken words under Last transcript.'],
  ['hiw-03-history', 'History in the app, a list of texts with Copy and Delete under each one.'],
  ['hiw-04-appearance', 'The Appearance setting with System, Light and Dark.'],
  ['hiw-05-where', 'The setting for where speech turns into text, with Automatic, Phone and Server.'],
  ['hiw-06-wake', 'The settings for Wake gesture and Voice control.'],
  ['hiw-07-model', 'The settings with two speech models and the server address.'],
  ['hiw-08-training', 'The Train your voice page, where a phrase is recorded.'],
  ['hiw-09-tile', 'The small Breaker tile floats over a chat with AI Agent, above the keyboard.'],
  ['hiw-10-move-tile', 'The small Breaker tile at the edge of a chat.'],
];

test('every picture of the tour is described with these words', () => {
  const found = parseSections(read(SOURCES + 'how-it-works.txt'), 'web').filter((one) => one.picture !== null);
  assert.deepEqual(found.map((one) => [one.picture, one.alt]), ALTS);
});

test('a platform nobody knows is a mistake of the caller, not an empty page', () => {
  for (const platform of ['Web', '', undefined, 'constructor']) {
    assert.throws(() => parseSections(golden('good.txt'), platform), TypeError, String(platform));
  }
});
