// The reader of the page's sheets. Many tests take the sheets of the page from it, so a sheet that it left out without
// a word would let a wrong rule pass in all of them. It gives every sheet in the order a browser applies them, and it
// stops at anything beside an import that it cannot read. The files here are made up.
import test from 'node:test';
import assert from 'node:assert/strict';
import { pageSheets } from './page-sheets.mjs';

const RULE = 'p { margin: 0; }\n';
const LINKS = ['tokens', 'first', 'looks', 'last'].map((name) => `<link rel="stylesheet" href="css/${name}.css">\n`).join('');

// The sheets of a page whose sheet css/looks.css holds this text. A file that is not named here cannot be read.
function sheetsWith(looks) {
  const files = { 'index.html': LINKS, 'css/first.css': RULE, 'css/last.css': RULE, 'css/one.css': RULE, 'css/two-look.css': RULE, 'css/looks.css': looks };
  return pageSheets((path) => {
    if (!(path in files)) throw new Error('no file ' + path);
    return files[path];
  });
}

test('a sheet with imports counts as the sheets it takes in, at its own place and in their order', () => {
  assert.deepEqual(sheetsWith('/* two sheets */\n@import "two-look.css";\n@import "one.css";\n'),
    ['css/tokens.css', 'css/first.css', 'css/two-look.css', 'css/one.css', 'css/last.css']);
  assert.deepEqual(sheetsWith('/* no @import here */\n' + RULE), ['css/tokens.css', 'css/first.css', 'css/looks.css', 'css/last.css']);
  assert.throws(() => sheetsWith('@import "gone.css";\n'), /no file css\/gone\.css/);
});

test('a rule beside an import is refused, before it and after it', () => {
  for (const text of ['@import "one.css";\n' + RULE, RULE + '@import "one.css";\n']) {
    assert.throws(() => sheetsWith(text), /^Error: css\/looks\.css: a sheet with imports holds something else: p \{ margin/, text);
  }
});

test('an import in a form that the reader does not know is refused', () => {
  for (const text of ['@import url("one.css");', "@import 'one.css';", '@import "one.css" print;', '@import "../one.css";', '@IMPORT "one.css";']) {
    for (const whole of [text, '@import "two-look.css";\n' + text]) {
      assert.throws(() => sheetsWith(whole + '\n'), /^Error: css\/looks\.css: a sheet with imports holds something else: @import/i, whole);
    }
  }
});
