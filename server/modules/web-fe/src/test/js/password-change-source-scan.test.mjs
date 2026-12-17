// Static scan of the web password change sources. It reads the raw TEXT of every password-change*.js file in the
// web js folder, comments included (nothing is stripped), one line at a time. It is a text scan, not a parse: a
// token on any line is a finding, whatever the code means. It refuses:
//   - console., localStorage, sessionStorage, document.cookie and innerHTML;
//   - a random: option, the hook that could fix a nonce;
//   - a nonce or iv set to a literal, an array, a string or a number, and a zero-filled new Uint8Array(<digits>);
//   - a line that names a password, verifier or key variable together with a sink: console, alert(, document.title,
//     localStorage, sessionStorage, fetch(, a url, href or location.
// Two positive checks run beside it: the wrap forwards its options to createCipher (its nonce comes through the
// random hook), and the flow passes exactly three arguments to wrapPrevious. The last test is a control: planted
// violations must be flagged, so a scan that found nothing would fail here.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';

const JS_DIR = new URL('../../main/resources/web/js/', import.meta.url);
const SOURCE_NAME = /^password-change.*\.js$/;
const FORBIDDEN_TOKENS = ['console.', 'localStorage', 'sessionStorage', 'document.cookie', 'innerHTML'];
const RANDOM_OPTION = /\brandom\s*:/;
const LITERAL_NONCE = /\b(nonce|iv)\s*:\s*(\[|new Uint8Array|['"`]|\d|0x)/;
const ZERO_ARRAY = /new Uint8Array\(\s*\d+\s*\)/;
const SINK = /console|alert\(|document\.title|localStorage|sessionStorage|URL\b|fetch\(|[Uu]rl|href|location/;
const SECRET = /oldText|newText|password|verifier|[dD]ek\b|[pP]rivkey/;

// The findings in one source text: { where: file:line, rule }.
function scan(name, text) {
  const found = [];
  text.split('\n').forEach((line, index) => {
    const where = name + ':' + (index + 1);
    for (const token of FORBIDDEN_TOKENS) {
      if (line.includes(token)) found.push({ where, rule: token });
    }
    if (RANDOM_OPTION.test(line)) found.push({ where, rule: 'random option' });
    if (LITERAL_NONCE.test(line) || ZERO_ARRAY.test(line)) found.push({ where, rule: 'fixed nonce or iv' });
    if (SINK.test(line) && SECRET.test(line)) found.push({ where, rule: 'secret to a sink' });
  });
  return found;
}

function sourceNames() {
  return readdirSync(JS_DIR).filter((name) => SOURCE_NAME.test(name)).sort();
}

function sourceText(name) {
  return readFileSync(new URL(name, JS_DIR), 'utf8');
}

function findingsOverAllSources(rules) {
  return sourceNames()
    .flatMap((name) => scan(name, sourceText(name)))
    .filter((finding) => rules.includes(finding.rule));
}

test('the scan reads the password change sources, including the flow, the rows, the wrap and the words', () => {
  const names = sourceNames();
  assert.ok(names.length >= 6, 'expected at least six password-change sources, found ' + names.length);
  for (const name of ['password-change.js', 'password-change-rows.js', 'password-change-wrap.js', 'password-change-words.js']) {
    assert.ok(names.includes(name), name + ' is not scanned');
  }
});

test('no password-change source contains console., localStorage, sessionStorage, document.cookie or innerHTML', () => {
  assert.deepEqual(findingsOverAllSources(FORBIDDEN_TOKENS), []);
});

test('no password-change source sets a random option, or a literal or zero-filled nonce or iv', () => {
  assert.deepEqual(findingsOverAllSources(['random option', 'fixed nonce or iv']), []);
});

test('no password-change source passes a password, verifier or key to a console, alert, document.title, storage or a URL', () => {
  assert.deepEqual(findingsOverAllSources(['secret to a sink']), []);
});

test('the wrap forwards its options to createCipher, and the flow passes three arguments to wrapPrevious', () => {
  assert.match(sourceText('password-change-wrap.js'), /createCipher\(newDek, options\)/, 'the wrap does not forward its options');
  assert.match(sourceText('password-change.js'), /await wrapPrevious\(boot\.dek, state\.oldCopy, oldVersion\);/,
    'the flow passes more than three arguments to wrapPrevious');
});

test('the scanner flags planted violations and passes a clean line (control)', () => {
  const planted = [
    ['console.log(newText);', 'console.'],
    ['const o = { random: () => fixed };', 'random option'],
    ['const o = { iv: [0, 0, 0, 0] };', 'fixed nonce or iv'],
    ['alert(newText);', 'secret to a sink'],
    ['localStorage.setItem("k", v);', 'localStorage'],
    ['fetch("/v1/x?p=" + newText);', 'secret to a sink'],
    ['const url = newText;', 'secret to a sink'],
    ['a.href = newText;', 'secret to a sink'],
  ];
  for (const [line, rule] of planted) {
    const rules = scan('planted', line).map((finding) => finding.rule);
    assert.ok(rules.includes(rule), 'the scanner missed ' + rule + ' in: ' + line);
  }
  assert.deepEqual(scan('planted', 'const nonce = randomBytes(12);'), [], 'a clean line was flagged');
});
