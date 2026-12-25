// The website's half of the About layout, held to the golden file that also holds the app's half, and the real
// about.txt, which must give every part of the page its section and the first paragraph its link.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import * as layout from '../../../../shared/modules/info-pages/src/main/resources/info-pages/about-layout.js';
import { parseSections } from '../../../../shared/modules/info-pages/src/main/resources/info-pages/info-pages.js';

const ROOT = new URL('../../../../', import.meta.url);
const read = (path) => readFileSync(new URL(path, ROOT), 'utf8');
const SOURCES = 'shared/modules/info-pages/src/main/resources/info-pages/';
const GOLDEN = JSON.parse(read('tests/fixtures/info-pages/about-layout.json'));
const { setupRows, aboutSection, linkStart } = layout;

// Which export holds which key of the golden file.
const VALUES = {
  parts: 'ABOUT_PARTS', buttons: 'ABOUT_BUTTONS', setupRows: 'SETUP_ROWS', words: 'ABOUT_WORDS', licenses: 'ABOUT_LICENSES',
  repoUrl: 'REPO_URL', issuesUrl: 'ISSUES_URL', introLink: 'INTRO_LINK',
};

test('every value is the one of the golden file, in its order, and nothing else is exported', () => {
  assert.deepEqual(Object.keys(GOLDEN).sort(), Object.keys(VALUES).sort());
  for (const [key, name] of Object.entries(VALUES)) {
    // As text, so that the order of the fields counts too.
    assert.equal(JSON.stringify(layout[name], null, 1), JSON.stringify(GOLDEN[key], null, 1), name);
  }
  assert.deepEqual(Object.keys(layout).sort(), [...Object.values(VALUES), 'setupRows', 'aboutSection', 'linkStart'].sort());
});

test('no value of the layout can be changed, at any depth', () => {
  const visit = (value, path) => {
    if (value === null || typeof value !== 'object') return;
    assert.throws(() => { value.added = 1; }, TypeError, `${path} takes a new field`);
    for (const key of Object.keys(value)) {
      assert.throws(() => { value[key] = 'other'; }, TypeError, `${path}.${key} can be written`);
      visit(value[key], `${path}.${key}`);
    }
  };
  for (const name of Object.values(VALUES)) visit(layout[name], name);
});

test('each platform has its rows of the setup box, in order', () => {
  const ids = (platform) => setupRows(platform).map((row) => row.id);
  assert.deepEqual(ids('app'), ['app-version', 'server-version', 'server-address', 'check-for-updates', 'install-update']);
  assert.deepEqual(ids('web'), ['server-version', 'server-address', 'check-for-updates']);
  for (const platform of ['app', 'web']) assert.throws(() => { setupRows(platform).push('more'); }, TypeError, platform);
});

test('a platform nobody knows is a mistake of the caller, not an empty box', () => {
  for (const platform of ['APP', 'Web', '', null, undefined, ['web'], 'constructor']) {
    assert.throws(() => setupRows(platform), TypeError, String(platform));
  }
});

test('a part gets the first section that has its section id, and null when there is none', () => {
  const sections = [{ id: 'convoy' }, { id: 'what', nth: 1 }, { id: 'what', nth: 2 }, { id: 'intro' }];
  assert.equal(aboutSection('intro', sections), sections[1]);
  assert.equal(aboutSection('convoy', sections), sections[0]);
  assert.equal(aboutSection('credits', sections), null, 'a section that is not there');
  assert.equal(aboutSection('credits', []), null, 'no section at all');
});

test('a part without a section, and a part nobody knows, get null whatever the sections are', () => {
  const sections = [{ id: null }, { id: undefined }, { id: 'setup' }, { id: 'buttons' }, { id: 'nope' }, { id: 'what' }];
  for (const part of ['setup', 'buttons', 'nope', 'what', '', undefined, 'constructor']) {
    assert.equal(aboutSection(part, sections), null, String(part));
  }
});

test('the link word is found where it first stands, with its capitals', () => {
  assert.equal(linkStart('by MrTrenchTrucker and MrTrenchTrucker'), 3);
  assert.equal(linkStart('MrTrenchTrucker'), 0);
  for (const text of ['', 'mrtrenchtrucker', 'MrTrench Trucker']) assert.equal(linkStart(text), -1, text);
});

test('a link word is looked for in a text only', () => {
  for (const text of [42, null, undefined, ['MrTrenchTrucker'], { indexOf: () => 0 }]) {
    assert.throws(() => linkStart(text), TypeError, String(text));
  }
});

test('the real About text gives every part its section, and its first paragraph holds the link word', () => {
  for (const platform of ['app', 'web']) {
    const sections = parseSections(read(SOURCES + 'about.txt'), platform);
    const drawn = GOLDEN.parts.map(({ id }) => aboutSection(id, sections)).filter((one) => one !== null);
    assert.deepEqual(drawn.map((one) => one.id), ['what', 'privacy', 'credits', 'convoy'], platform);
    assert.deepEqual(sections.filter((one) => !drawn.includes(one)), [], 'a section that no part draws');
    const [first] = aboutSection('intro', sections).paragraphs;
    assert.equal(linkStart(first), first.split('MrTrenchTrucker')[0].length, platform);
    assert.ok(linkStart(first) < first.length, 'the link word is not in the first paragraph');
  }
});

test('the layout stands alone: it imports nothing and knows no page', () => {
  const code = read(SOURCES + 'about-layout.js').replace(/^\s*\/\/.*$/gm, '');
  assert.doesNotMatch(code, /\b(?:import|fetch|XMLHttpRequest|document|window|globalThis|localStorage|sessionStorage|eval)\b/);
});
