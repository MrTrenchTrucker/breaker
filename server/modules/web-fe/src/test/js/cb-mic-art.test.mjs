// The art of the Home microphone: the CB mic picture and the cancel cross and send check that sit beside it.
// The pictures are built inline from the shapes module, so this file pins that module's path data to literal
// values, and pins the cross and the check to the numbers of the app's control art. The colours are read from
// the style sheet and from the scripts that build the pictures: a literal colour or a system colour word outside
// the forced-colors block turns a named test red, and so does a colour set by a script.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { MIC_SHAPES, buildMicSvg } from '../../main/resources/web/js/mic-shapes.js';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const CSS = readFileSync(new URL('css/site.css', WEB), 'utf8');

const text = (path) => readFileSync(new URL(path, WEB), 'utf8');

// The art's path data as literal values: the paths of the trigger picture in the order of the shapes module, the
// body outlines and the ring outlines. Each value is the path string as the module writes it.
const ART_PATHS = [
  'M198 150H222C229.732 150 236 156.268 236 164V456C236 463.732 229.732 470 222 470H198C190.268 470 184 463.732 184 456V164C184 156.268 190.268 150 198 150Z',
  'M218 174H226V446H218Z',
  'M304 40H720C746.51 40 768 61.49 768 88V520H762L728.58 810.26C725.527 836.753 710.667 850 684 850H340C313.333 850 298.473 836.753 295.42 810.26L262 520H256V88C256 61.49 277.49 40 304 40Z',
  'M468 846H556V960H468Z',
  'M262 520H296L326 790L295 810Z',
  'M762 520H728L698 790L729 810Z',
  'M300 84H724L708 100H316Z',
  'M300 84L316 100V424L300 440Z',
  'M300 440L316 424H708L724 440Z',
  'M724 84V440L708 424V100Z',
];

// The cross and the check, from the app's control art (TileControlArt.kt, cancelXy and sendXy, in units of the
// 1024 box). The cross is a move with a line to each of its points and a close. The check is a move with a line
// to each of its points and a close. The path string is the move to the first point, then a line to each
// further point with a space between x and y, then the close.
const CANCEL_POINTS = [
  [710, 371.93], [586.93, 495], [710, 618.07], [635.07, 693], [512, 569.93], [388.93, 693],
  [314, 618.07], [437.07, 495], [314, 371.93], [388.93, 297], [512, 420.07], [635.07, 297],
];
const SEND_POINTS = [
  [314, 518.5], [459.86, 664.35], [710, 385.69], [643.1, 325.65], [456.36, 533.79], [377.53, 454.96],
];
const pathOf = (points) => points.map(([x, y], i) => `${i === 0 ? 'M' : 'L'}${x} ${y}`).join('') + 'Z';

// The ring band is 32 units of the 1024 box. The stroke is centred on each outline, so 16 units of it lie
// outside the silhouette, where they show, and 16 units lie under the body.
const RING_BAND_UNITS = '32';

test('the art picture has its view box and its paths as literal values', () => {
  assert.equal(MIC_SHAPES.art.viewBox, '0 0 1024 1024');
  assert.deepEqual([...MIC_SHAPES.art.paths], ART_PATHS, 'mic-shapes.js: the art path data differs from the pinned values');
});

test('the cancel cross and the send check hold the path data of the app control art', () => {
  assert.equal(MIC_SHAPES.cancel.viewBox, '0 0 1024 1024');
  assert.equal(MIC_SHAPES.send.viewBox, '0 0 1024 1024');
  assert.deepEqual([...MIC_SHAPES.cancel.paths], [pathOf(CANCEL_POINTS)],
    'mic-shapes.js: the cancel cross differs from the points of TileControlArt.kt cancelXy');
  assert.deepEqual([...MIC_SHAPES.send.paths], [pathOf(SEND_POINTS)],
    'mic-shapes.js: the send check differs from the points of TileControlArt.kt sendXy');
});

// A fake svg element: the attributes the builder writes, the children it appends.
function fakeNode(tag) {
  const node = { tag, children: [], attributes: {} };
  node.setAttribute = (name, value) => { node.attributes[name] = String(value); };
  node.getAttribute = (name) => (Object.hasOwn(node.attributes, name) ? node.attributes[name] : null);
  node.appendChild = (child) => { node.children.push(child); return child; };
  return node;
}
const svgDoc = {
  createElementNS: (ns, tag) => {
    assert.equal(ns, 'http://www.w3.org/2000/svg', 'the picture is built in the svg namespace');
    return fakeNode(tag);
  },
};

test('the picture builder makes a hidden, unfocusable svg: the ring outline first, then the body paths', () => {
  const svg = buildMicSvg(svgDoc, 'art', 'cb-mic-art');
  assert.equal(svg.tag, 'svg');
  assert.equal(svg.getAttribute('class'), 'cb-mic-art');
  assert.equal(svg.getAttribute('aria-hidden'), 'true');
  assert.equal(svg.getAttribute('focusable'), 'false');
  assert.equal(svg.getAttribute('viewBox'), '0 0 1024 1024');
  assert.equal(svg.children.length, 2);
  const [ring, body] = svg.children;
  assert.equal(ring.getAttribute('class'), 'cb-mic-ring');
  assert.equal(ring.getAttribute('fill'), 'none');
  assert.equal(ring.getAttribute('stroke-width'), RING_BAND_UNITS, 'the ring band is 32 units of the 1024 box');
  assert.deepEqual(ring.children.map((p) => p.getAttribute('d')), MIC_SHAPES.art.ring.map((i) => MIC_SHAPES.art.paths[i]));
  assert.equal(body.getAttribute('class'), 'cb-mic-body');
  assert.deepEqual(body.children.map((p) => p.getAttribute('d')), [...MIC_SHAPES.art.paths]);
});

test('a picture without a ring builds only its body group, and an unknown name fails', () => {
  const mark = buildMicSvg(svgDoc, 'cancel', 'cb-mic-mark');
  assert.equal(mark.children.length, 1);
  assert.equal(mark.children[0].getAttribute('class'), 'cb-mic-body');
  assert.throws(() => buildMicSvg(svgDoc, 'nope', 'x'), /no picture named nope/);
});

// The site sheet paints each part of the picture with its token; the colours are not in the picture code.
test('site.css paints the art body with the body role token', () => {
  assert.match(CSS, /\.cb-mic-art \.cb-mic-body path \{ fill: var\(--mic-art-body\); \}/,
    'css/site.css: the art body is not painted with var(--mic-art-body)');
});

test('site.css draws the art ring as a stroke in the ring role token', () => {
  assert.match(CSS, /\.cb-mic-art \.cb-mic-ring path \{ stroke: var\(--mic-art-ring\); \}/,
    'css/site.css: the art ring is not a stroke in var(--mic-art-ring)');
});

test('site.css paints the meter well with the well token', () => {
  assert.match(CSS, /\.cb-mic-meter \{[^}]*background: var\(--mic-well\)/,
    'css/site.css: the meter well is not painted with var(--mic-well)');
});

// The forced-colors block is the only place a system colour word may stand. It is cut out by its braces.
function forcedColorsSpan(css) {
  const start = css.indexOf('@media (forced-colors: active)');
  assert.notEqual(start, -1, 'css/site.css: the forced-colors block is missing');
  const open = css.indexOf('{', start);
  let depth = 0;
  for (let i = open; i < css.length; i += 1) {
    if (css[i] === '{') depth += 1;
    if (css[i] === '}') {
      depth -= 1;
      if (depth === 0) return { start, open, end: i };
    }
  }
  throw new Error('css/site.css: the forced-colors block is not closed');
}
function outsideForcedColors(css) {
  const { start, end } = forcedColorsSpan(css);
  return css.slice(0, start) + css.slice(end + 1);
}
function insideForcedColors(css) {
  const { open, end } = forcedColorsSpan(css);
  return css.slice(open + 1, end);
}
const UNCOMMENTED = CSS.replace(/\/\*[\s\S]*?\*\//g, '');
const SHEET = outsideForcedColors(UNCOMMENTED);
const FORCED = insideForcedColors(UNCOMMENTED);
// Every declaration that sets a colour, by its property name: the colour, the paint, the background, the borders,
// the outlines, the caret, the decoration and the shadows.
const COLOUR_DECLARATION = /(?<![\w-])(fill|stroke|color|background|background-color|border|border-color|border-top|border-right|border-bottom|border-left|border-top-color|border-right-color|border-bottom-color|border-left-color|outline|outline-color|box-shadow|caret-color|text-decoration-color|accent-color|text-shadow)\s*:\s*([^;}]+)/g;
const PAINT_DECLARATION = /(?<![\w-])(fill|stroke)\s*:\s*([^;}]+)/g;
const LITERAL_VALUE = /#[0-9A-Fa-f]{3,8}\b|\b(rgba?|hsla?)\(|\b(black|white|red|green|blue|gray|grey|silver|yellow|orange|purple)\b/;
const SYSTEM_WORD = /\b(CanvasText|ButtonText|Canvas|ButtonFace|ButtonBorder|Highlight|HighlightText|LinkText|GrayText|FieldText|AccentColor|AccentColorText|MarkText|SelectedItem|SelectedItemText)\b/;
const FORCED_WORDS = new Set(['CanvasText', 'ButtonText', 'none']);

test('site.css paints every fill and stroke outside the forced-colors block with a mic token', () => {
  const paints = [...SHEET.matchAll(PAINT_DECLARATION)].map((m) => [m[1], m[2].trim()]);
  assert.ok(paints.length > 0, 'css/site.css: no fill or stroke declaration could be read');
  for (const [prop, value] of paints) {
    assert.match(value, /^var\(--mic-[a-z-]+\)$/, `css/site.css: ${prop} is ${value}, not a var(--mic-...) token`);
  }
});

test('site.css has no literal colour and no system colour word outside the forced-colors block', () => {
  for (const [, prop, value] of SHEET.matchAll(COLOUR_DECLARATION)) {
    assert.doesNotMatch(value, LITERAL_VALUE, `css/site.css: ${prop} carries a literal colour: ${value.trim()}`);
    assert.doesNotMatch(value, SYSTEM_WORD, `css/site.css: ${prop} carries a system colour word outside the forced-colors block: ${value.trim()}`);
  }
});

test('the forced-colors block paints every colour declaration with CanvasText, ButtonText or none', () => {
  const found = [...FORCED.matchAll(COLOUR_DECLARATION)].map((m) => [m[1], m[2].trim()]);
  assert.ok(found.length >= 5, `css/site.css: too few colour declarations could be read inside the forced-colors block: ${found.map(([p, v]) => `${p}: ${v}`).join('; ')}`);
  for (const [prop, value] of found) {
    assert.ok(FORCED_WORDS.has(value), `css/site.css: ${prop} inside the forced-colors block is ${value}, not CanvasText, ButtonText or none`);
  }
});

test('the forced-colors block paints the cancel cross and the send check with ButtonText fill and stroke', () => {
  assert.match(FORCED, /\.cb-mic-cancel \.cb-mic-mark path, \.cb-mic-send \.cb-mic-mark path \{ fill: ButtonText; stroke: ButtonText; \}/,
    'css/site.css: the cross and the check are not painted with ButtonText fill and stroke in the forced-colors block');
});

// The picture code builds its marks through the DOM only and takes its colours from the style sheet.
const PICTURE_CODE = ['js/mic-shapes.js', 'js/mic-cancel.js', 'js/mic-send.js', 'js/mic-view.js'];
const COLOUR_SETTER = /setAttribute\(\s*['"](fill|stroke|color)['"]\s*,\s*([^)]*)\)/g;
for (const file of PICTURE_CODE) {
  test(`${file} has no literal colour, no system colour word, no html string, no inline style and no colour set by script`, () => {
    const source = text(file);
    assert.doesNotMatch(source, /#[0-9A-Fa-f]{3,8}\b/, `${file}: a hex colour literal`);
    assert.doesNotMatch(source, /\b(rgba?|hsla?)\(/, `${file}: a functional colour literal`);
    assert.doesNotMatch(source, SYSTEM_WORD, `${file}: a system colour word`);
    assert.doesNotMatch(source, /innerHTML|outerHTML|insertAdjacentHTML/, `${file}: builds markup from a string`);
    assert.doesNotMatch(source, /setAttribute\(\s*['"]style['"]/, `${file}: sets an inline style`);
    for (const [, name, value] of source.matchAll(COLOUR_SETTER)) {
      const allowed = name !== 'color' && value.trim() === "'none'";
      assert.ok(allowed, `${file}: setAttribute('${name}', ${value.trim()}) sets a colour`);
    }
  });
}

test('the marks and the art are not built with an img element or a picture file', () => {
  for (const file of ['js/mic-cancel.js', 'js/mic-send.js']) {
    assert.doesNotMatch(text(file), /createElement\(\s*['"]img['"]\s*\)/, `${file}: builds an img element`);
  }
});

test('site.css paints the cancel cross and the send check with their own tokens', () => {
  assert.match(CSS, /\.cb-mic-cancel \.cb-mic-mark path \{ fill: var\(--mic-cancel\); \}/,
    'css/site.css: the cancel cross is not painted with var(--mic-cancel)');
  assert.match(CSS, /\.cb-mic-send \.cb-mic-mark path \{ fill: var\(--mic-send\); \}/,
    'css/site.css: the send check is not painted with var(--mic-send)');
});

// The picture code writes no colour through an element's style property, in any of the forms below.
const STYLE_COLOUR_WRITE = /\.style\.(fill|stroke|color|background[\w-]*|border[\w-]*)\b|\.style\.setProperty\s*\(|\.style\.cssText\b/;
test('the picture files write no colour through an element style property', () => {
  for (const file of PICTURE_CODE) {
    assert.doesNotMatch(text(file), STYLE_COLOUR_WRITE, `${file}: writes a colour through an element style property`);
  }
});

// The elements a built picture may hold, and the attributes they may carry. A fill is allowed only as none.
const PICTURE_TAGS = new Set(['svg', 'g', 'path']);
const PICTURE_ATTRIBUTES = new Set(['viewBox', 'aria-hidden', 'focusable', 'class', 'd', 'stroke-width', 'stroke-linejoin', 'stroke-miterlimit', 'fill']);
function elementsOf(node, found = []) {
  found.push(node);
  for (const child of node.children) elementsOf(child, found);
  return found;
}
test('each built picture holds only svg, g and path elements, with listed attributes and no handler, link or inline style', () => {
  for (const name of ['art', 'cancel', 'send']) {
    for (const node of elementsOf(buildMicSvg(svgDoc, name, 'cb-mic-test'))) {
      assert.ok(PICTURE_TAGS.has(node.tag), `${name}: a ${node.tag} element is not allowed in a picture`);
      for (const [attr, value] of Object.entries(node.attributes)) {
        assert.ok(PICTURE_ATTRIBUTES.has(attr), `${name}: attribute ${attr} on ${node.tag} is not on the allow-list, so no event handler, link or inline style`);
        if (attr === 'fill') assert.equal(value, 'none', `${name}: fill on ${node.tag} is ${value}, and only none is allowed`);
      }
    }
  }
});
