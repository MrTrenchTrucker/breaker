// The art of the Home microphone: the CB mic picture and the cancel cross and send check that sit beside it.
// The pictures are built inline from the shapes module, so this file pins that module's parts to literal
// values (tests/unit/web_fe/test_mic_art_parity.py compares all its numbers with the app's art), and pins the cross and the check to the numbers of the app's control art. The colours are read from
// the style sheet and from the scripts that build the pictures: a literal colour or a system colour word outside
// the forced-colors block turns a named test red, and so does a colour set by a script.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { MIC_SHAPES, buildMicArt, buildMicSvg } from '../../main/resources/web/js/mic-shapes.js';

const WEB = new URL('../../main/resources/web/', import.meta.url);
const CSS = readFileSync(new URL('css/mic-look.css', WEB), 'utf8');

const text = (path) => readFileSync(new URL(path, WEB), 'utf8');

// The parts of the art in the app's drawing order (TileArt.kt, bodyShapes and ledgeShapes).
const BODY_PARTS = [
  'trigger-body', 'trigger-face', 'trigger-stripe', 'head-body', 'cord-body', 'lower-left',
  'lower-right', 'frame-top', 'frame-left', 'frame-bottom', 'frame-right', 'well',
];
const LEDGE_PARTS = ['ledge-edge', 'ledge-face', 'ledge-end-left', 'ledge-end-right'];
const HEAD = 'M304 40L720 40C746.51 40 768 61.49 768 88L768 520L762 520L728.58 810.26C725.527 836.753 710.667 850 684 850L340 850C313.333 850 298.473 836.753 295.42 810.26L262 520L256 520L256 88C256 61.49 277.49 40 304 40Z';
const WELL = 'M316 100L708 100L708 424L316 424Z';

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

test('the art holds the parts of the app in their order, six bars that lie inside the well, and the word', () => {
  const { art } = MIC_SHAPES;
  assert.equal(art.viewBox, '0 0 1024 1024');
  assert.deepEqual(art.body.map((p) => p.name), BODY_PARTS);
  assert.deepEqual(art.ledge.map((p) => p.name), LEDGE_PARTS);
  const named = (name) => art.body.find((p) => p.name === name).d;
  assert.equal(named('head-body'), HEAD);
  assert.equal(named('well'), WELL);
  assert.deepEqual([...art.silhouette], [named('trigger-body'), named('head-body'), named('cord-body')]);
  assert.equal(art.slots.length, 6);
  let right = 316;
  for (const { bar, top } of art.slots) {
    const [, x0, y0, x1, y1] = bar.match(/^M([\d.]+) ([\d.]+)L([\d.]+) \2L\3 ([\d.]+)L\1 \4Z$/).map(Number);
    assert.ok(x0 > right && x1 < 708 && y0 > 100 && y1 < 424, `the bar ${bar} does not lie in the window`);
    assert.ok(top.startsWith(`M${x0} ${y0}L${x1} ${y0}`), 'the strip does not lie at the top of its bar');
    right = x1;
  }
  assert.equal(art.word.length, 12, 'the word is not the twelve contours of the app lettering');
});

test('the cancel cross and the send check hold the path data of the app control art', () => {
  // Both boxes are the marks' own box, 396 units wide round 512, 495, with 20 units on each side for the trim.
  assert.equal(MIC_SHAPES.cancel.viewBox, '294 277 436 436');
  assert.equal(MIC_SHAPES.send.viewBox, '294 277 436 436');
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

const partsOf = (group) => group.children.map((p) => [p.getAttribute('class'), p.getAttribute('d')]);

test('the art is a hidden, unfocusable svg drawn as the app draws it: glow, outline, body, bars, ledge, word', () => {
  const { art } = MIC_SHAPES;
  const { svg, glow, bars } = buildMicArt(svgDoc, 'cb-mic-art', 6);
  assert.equal(svg.tag, 'svg');
  assert.equal(svg.getAttribute('class'), 'cb-mic-art');
  assert.equal(svg.getAttribute('aria-hidden'), 'true');
  assert.equal(svg.getAttribute('focusable'), 'false');
  assert.equal(svg.getAttribute('viewBox'), '0 0 1024 1024');
  assert.deepEqual(svg.children.map((c) => c.getAttribute('class')),
    ['cb-mic-glow', 'cb-mic-ring', 'cb-mic-body', 'cb-mic-meter', 'cb-mic-ledge', 'cb-mic-word']);
  const [first, ring, body, meter, ledge, word] = svg.children;
  assert.equal(first, glow);
  assert.equal(ring.getAttribute('d'), art.silhouette.join(''));
  assert.equal(ring.getAttribute('fill'), 'none');
  assert.deepEqual(partsOf(body), art.body.map((p) => ['cb-mic-' + p.name, p.d]));
  assert.deepEqual(meter.children, bars);
  assert.deepEqual(bars.map((bar) => partsOf(bar)), art.slots.map((s) => [['cb-mic-bar', s.bar], ['cb-mic-bar-top', s.top]]));
  assert.ok(bars.every((bar) => bar.getAttribute('data-lit') === 'true'), 'the bars are not lit before a take');
  assert.deepEqual(partsOf(ledge), art.ledge.map((p) => ['cb-mic-' + p.name, p.d]));
  assert.equal(word.getAttribute('d'), art.word.join(''));
  assert.equal(buildMicArt(svgDoc, 'cb-mic-art', 0).bars.length, 0, 'a missing count does not leave the window empty');
});

// The box of 1024 units is drawn at 0.9 of a cell of 112.5 dp, so 2 dp are 20.227 units.
test('the outline is 2 dp wide and the glow is sixteen discs and three soft strokes of 4, 6 and 8 dp', () => {
  const { svg, glow } = buildMicArt(svgDoc, 'cb-mic-art', 6);
  assert.equal(svg.children[1].getAttribute('stroke-width'), '20.227');
  const [halo, ...soft] = glow.children;
  assert.deepEqual(soft.map((p) => [p.getAttribute('stroke-width'), p.getAttribute('stroke-opacity')]),
    [['40.454', '0.45'], ['60.681', '0.25'], ['80.909', '0.12']]);
  assert.ok(soft.every((p) => p.getAttribute('d') === MIC_SHAPES.art.silhouette.join('')));
  assert.equal(halo.children.length, 16);
  assert.ok(halo.children.every((c) => c.tag === 'circle' && c.getAttribute('cx') === '476' && c.getAttribute('cy') === '500'));
  const widest = halo.children[0];
  const innermost = halo.children[15];
  assert.deepEqual([widest.getAttribute('r'), widest.getAttribute('fill-opacity')], ['796.44', '0.0078']);
  assert.deepEqual([innermost.getAttribute('r'), innermost.getAttribute('fill-opacity')], ['301.8', '0.0235']);
});

test('a mark builds only its body group, and an unknown name fails', () => {
  const mark = buildMicSvg(svgDoc, 'cancel', 'cb-mic-mark');
  assert.equal(mark.children.length, 1);
  assert.equal(mark.children[0].getAttribute('class'), 'cb-mic-body');
  for (const name of ['nope', 'art']) assert.throws(() => buildMicSvg(svgDoc, name, 'x'), new RegExp(`no picture named ${name}`));
});

// The sheet of the mic paints each part of the picture with its token; the colours are not in the picture code.
// The colours are the app's (TileArtRules.kt, faceColor and slotColor; TileStyle.kt, look and ringColor).
const paintOf = (selector) => {
  const rule = [...CSS.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)]
    .find(([, names]) => names.split(',').map((name) => name.trim()).includes(selector));
  return rule === undefined ? undefined : rule[2].trim();
};
test('mic-look.css paints every part of the art with the slot the app paints it with', () => {
  const want = {
    '.cb-mic-trigger-body': 'fill: var(--mic-art-body);',
    '.cb-mic-head-body': 'fill: var(--mic-art-body);',
    '.cb-mic-cord-body': 'fill: var(--mic-art-body);',
    '.cb-mic-well': 'fill: var(--mic-well);',
    '.cb-mic-trigger-face': 'fill: var(--mic-face-key);',
    '.cb-mic-trigger-stripe': 'fill: var(--mic-face-stripe);',
    '.cb-mic-lower-left': 'fill: var(--mic-face-left);',
    '.cb-mic-lower-right': 'fill: var(--mic-face-right);',
    '.cb-mic-frame-top': 'fill: var(--mic-art-ring);',
    '.cb-mic-frame-left': 'fill: var(--mic-frame-left);',
    '.cb-mic-frame-bottom': 'fill: var(--mic-frame-bottom);',
    '.cb-mic-frame-right': 'fill: var(--mic-frame-right);',
    '.cb-mic-ledge-edge': 'fill: var(--mic-face-ledge);',
    '.cb-mic-ledge-face': 'fill: var(--mic-ledge-face);',
    '.cb-mic-ledge-end-left': 'fill: var(--mic-ledge-end);',
    '.cb-mic-ledge-end-right': 'fill: var(--mic-ledge-end);',
    '.cb-mic-word': 'fill: var(--mic-meter-lit);',
    '.cb-mic-ring': 'stroke: var(--mic-meter-lit);',
    '.cb-mic-soft': 'stroke: var(--mic-meter-lit);',
    '.cb-mic-halo': 'fill: var(--mic-halo);',
    '.cb-mic-bar': 'fill: var(--mic-meter-unlit);',
    '.cb-mic-bar-top': 'fill: var(--mic-bar-top-unlit);',
    '.cb-mic-seg[data-lit="true"] .cb-mic-bar': 'fill: var(--mic-meter-lit);',
    '.cb-mic-seg[data-lit="true"] .cb-mic-bar-top': 'fill: var(--mic-bar-top-lit);',
  };
  for (const [selector, paint] of Object.entries(want)) assert.equal(paintOf(selector), paint, selector);
});

// The forced-colors block is the only place a system colour word may stand. It is cut out by its braces.
function forcedColorsSpan(css) {
  const start = css.indexOf('@media (forced-colors: active)');
  assert.notEqual(start, -1, 'css/mic-look.css: the forced-colors block is missing');
  const open = css.indexOf('{', start);
  let depth = 0;
  for (let i = open; i < css.length; i += 1) {
    if (css[i] === '{') depth += 1;
    if (css[i] === '}') {
      depth -= 1;
      if (depth === 0) return { start, open, end: i };
    }
  }
  throw new Error('css/mic-look.css: the forced-colors block is not closed');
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

test('mic-look.css paints every fill and stroke outside the forced-colors block with a mic token', () => {
  const paints = [...SHEET.matchAll(PAINT_DECLARATION)].map((m) => [m[1], m[2].trim()]);
  assert.ok(paints.length > 0, 'css/mic-look.css: no fill or stroke declaration could be read');
  for (const [prop, value] of paints) {
    assert.match(value, /^var\(--mic-[a-z-]+\)$/, `css/mic-look.css: ${prop} is ${value}, not a var(--mic-...) token`);
  }
});

test('mic-look.css has no literal colour and no system colour word outside the forced-colors block', () => {
  for (const [, prop, value] of SHEET.matchAll(COLOUR_DECLARATION)) {
    assert.doesNotMatch(value, LITERAL_VALUE, `css/mic-look.css: ${prop} carries a literal colour: ${value.trim()}`);
    assert.doesNotMatch(value, SYSTEM_WORD, `css/mic-look.css: ${prop} carries a system colour word outside the forced-colors block: ${value.trim()}`);
  }
});

test('the forced-colors block paints every colour declaration with CanvasText, ButtonText or none', () => {
  const found = [...FORCED.matchAll(COLOUR_DECLARATION)].map((m) => [m[1], m[2].trim()]);
  assert.ok(found.length >= 5, `css/mic-look.css: too few colour declarations could be read inside the forced-colors block: ${found.map(([p, v]) => `${p}: ${v}`).join('; ')}`);
  for (const [prop, value] of found) {
    assert.ok(FORCED_WORDS.has(value), `css/mic-look.css: ${prop} inside the forced-colors block is ${value}, not CanvasText, ButtonText or none`);
  }
});

test('the forced-colors block paints the cancel cross and the send check with ButtonText fill and stroke', () => {
  assert.match(FORCED, /\.cb-mic-cancel \.cb-mic-mark path, \.cb-mic-send \.cb-mic-mark path \{ fill: ButtonText; stroke: ButtonText; \}/,
    'css/mic-look.css: the cross and the check are not painted with ButtonText fill and stroke in the forced-colors block');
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

test('mic-look.css paints the cancel cross and the send check with their own tokens', () => {
  assert.match(CSS, /\.cb-mic-cancel \.cb-mic-mark path \{ fill: var\(--mic-cancel\); \}/,
    'css/mic-look.css: the cancel cross is not painted with var(--mic-cancel)');
  assert.match(CSS, /\.cb-mic-send \.cb-mic-mark path \{ fill: var\(--mic-send\); \}/,
    'css/mic-look.css: the send check is not painted with var(--mic-send)');
});

// The picture code writes no colour through an element's style property, in any of the forms below.
const STYLE_COLOUR_WRITE = /\.style\.(fill|stroke|color|background[\w-]*|border[\w-]*)\b|\.style\.setProperty\s*\(|\.style\.cssText\b/;
test('the picture files write no colour through an element style property', () => {
  for (const file of PICTURE_CODE) {
    assert.doesNotMatch(text(file), STYLE_COLOUR_WRITE, `${file}: writes a colour through an element style property`);
  }
});

// The elements a built picture may hold, and the attributes they may carry. A fill is allowed only as none.
const PICTURE_TAGS = new Set(['svg', 'g', 'path', 'circle']);
const PICTURE_ATTRIBUTES = new Set(['viewBox', 'aria-hidden', 'focusable', 'class', 'd', 'stroke-width', 'stroke-linejoin', 'stroke-linecap', 'stroke-miterlimit', 'stroke-opacity', 'fill', 'fill-opacity', 'cx', 'cy', 'r', 'data-lit']);
function elementsOf(node, found = []) {
  found.push(node);
  for (const child of node.children) elementsOf(child, found);
  return found;
}
test('each built picture holds only svg, g, path and circle elements, with listed attributes and no handler, link or inline style', () => {
  for (const name of ['art', 'cancel', 'send']) {
    for (const node of elementsOf(name === 'art' ? buildMicArt(svgDoc, 'cb-mic-test', 6).svg : buildMicSvg(svgDoc, name, 'cb-mic-test'))) {
      assert.ok(PICTURE_TAGS.has(node.tag), `${name}: a ${node.tag} element is not allowed in a picture`);
      for (const [attr, value] of Object.entries(node.attributes)) {
        assert.ok(PICTURE_ATTRIBUTES.has(attr), `${name}: attribute ${attr} on ${node.tag} is not on the allow-list, so no event handler, link or inline style`);
        if (attr === 'fill') assert.equal(value, 'none', `${name}: fill on ${node.tag} is ${value}, and only none is allowed`);
      }
    }
  }
});
