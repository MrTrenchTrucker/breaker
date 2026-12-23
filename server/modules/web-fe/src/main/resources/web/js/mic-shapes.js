// The picture data of the microphone card: the view box and the path data of each picture, held here.
// The card builds each picture as an inline svg from this module, so no picture is read from a file.
// The numbers are the app's own: the parts, the slots and the lettering of its microphone art, the strokes and
// the halo of its Home mic, and the cross and the check of its control art. A parity test reads both sides.
// No colour is here: the card's style sheet paints every part with a token of the app's roles.

const SVG_NS = 'http://www.w3.org/2000/svg';

// The trim line round each mark: its width, its join and its miter limit, in units of the 1024 box the app
// draws its marks in. The colour of the line is set in the style sheet, not here.
export const MARK_OUTLINE = Object.freeze({ width: 22, join: 'miter', miterLimit: 10 });

// The app draws the 1024 box at 0.9 of a cell 112.5 dp high, so one unit of the box is this share of a dp.
const DP_PER_UNIT = (112.5 * 0.9) / 1024;

// The green outline along the silhouette, 2 dp wide, and the three soft strokes round it, the innermost first:
// each reaches one dp further out on each side than the one before, and is fainter.
export const RING_DP = 2;
export const GLOW_STROKES = Object.freeze([
  Object.freeze({ dp: 4, opacity: 0.45 }),
  Object.freeze({ dp: 6, opacity: 0.25 }),
  Object.freeze({ dp: 8, opacity: 0.12 }),
]);

// The round halo behind the microphone: sixteen discs on the silhouette's centre, whose reach is 1.40 half cells.
// Disc i reaches ((i + 1) / 16) to the power 0.35 of the whole, and its strength falls from 6 to 2 of 255.
export const HALO = Object.freeze({
  layers: 16, power: 0.35, reach: 1.4, alphaInner: 6, alphaOuter: 2, centreX: 476, centreY: 500,
});

// One part of the microphone, in the app's drawing order. The name is the class the style sheet paints.
const part = (name, d) => Object.freeze({ name, d });

export const MIC_SHAPES = Object.freeze({
  art: Object.freeze({
    viewBox: '0 0 1024 1024',
    // The edge the outline and the soft strokes follow: the side key, the head and the cord.
    silhouette: Object.freeze([
      'M198 150L222 150C229.732 150 236 156.268 236 164L236 456C236 463.732 229.732 470 222 470L198 470C190.268 470 184 463.732 184 456L184 164C184 156.268 190.268 150 198 150Z',
      'M304 40L720 40C746.51 40 768 61.49 768 88L768 520L762 520L728.58 810.26C725.527 836.753 710.667 850 684 850L340 850C313.333 850 298.473 836.753 295.42 810.26L262 520L256 520L256 88C256 61.49 277.49 40 304 40Z',
      'M468 846L556 846L556 960L468 960Z',
    ]),
    body: Object.freeze([
      part('trigger-body', 'M198 150L222 150C229.732 150 236 156.268 236 164L236 456C236 463.732 229.732 470 222 470L198 470C190.268 470 184 463.732 184 456L184 164C184 156.268 190.268 150 198 150Z'),
      part('trigger-face', 'M196 150L198 150C204.628 150 210 155.372 210 162L210 458C210 464.628 204.628 470 198 470L196 470C189.372 470 184 464.628 184 458L184 162C184 155.372 189.372 150 196 150Z'),
      part('trigger-stripe', 'M218 174L226 174L226 446L218 446Z'),
      part('head-body', 'M304 40L720 40C746.51 40 768 61.49 768 88L768 520L762 520L728.58 810.26C725.527 836.753 710.667 850 684 850L340 850C313.333 850 298.473 836.753 295.42 810.26L262 520L256 520L256 88C256 61.49 277.49 40 304 40Z'),
      part('cord-body', 'M468 846L556 846L556 960L468 960Z'),
      part('lower-left', 'M262 520L296 520L326 790L295 810Z'),
      part('lower-right', 'M762 520L728 520L698 790L729 810Z'),
      part('frame-top', 'M300 84L724 84L708 100L316 100Z'),
      part('frame-left', 'M300 84L316 100L316 424L300 440Z'),
      part('frame-bottom', 'M300 440L316 424L708 424L724 440Z'),
      part('frame-right', 'M724 84L724 440L708 424L708 100Z'),
      part('well', 'M316 100L708 100L708 424L316 424Z'),
    ]),
    // The six gain bars of the window, left to right: the bar and the darker strip at its top.
    slots: Object.freeze([
      Object.freeze({ bar: 'M333.04 112L378.49 112L378.49 412L333.04 412Z', top: 'M333.04 112L378.49 112L378.49 128L333.04 128Z' }),
      Object.freeze({ bar: 'M395.54 112L440.99 112L440.99 412L395.54 412Z', top: 'M395.54 112L440.99 112L440.99 128L395.54 128Z' }),
      Object.freeze({ bar: 'M458.03 112L503.48 112L503.48 412L458.03 412Z', top: 'M458.03 112L503.48 112L503.48 128L458.03 128Z' }),
      Object.freeze({ bar: 'M520.52 112L565.97 112L565.97 412L520.52 412Z', top: 'M520.52 112L565.97 112L565.97 128L520.52 128Z' }),
      Object.freeze({ bar: 'M583.01 112L628.46 112L628.46 412L583.01 412Z', top: 'M583.01 112L628.46 112L628.46 128L583.01 128Z' }),
      Object.freeze({ bar: 'M645.51 112L690.96 112L690.96 412L645.51 412Z', top: 'M645.51 112L690.96 112L690.96 128L645.51 128Z' }),
    ]),
    ledge: Object.freeze([
      part('ledge-edge', 'M300 440L724 440L724 462L300 462Z'),
      part('ledge-face', 'M330 462L694 462L694 520L330 520Z'),
      part('ledge-end-left', 'M300 462L330 462L330 520Z'),
      part('ledge-end-right', 'M724 462L694 462L694 520Z'),
    ]),
    // The word BREAKER, one path of twelve contours.
    word: Object.freeze([
      'M332.5 694.091L347.63 622.909L366.173 622.909C369.219 622.909 372.055 623.143 374.68 623.612C377.304 624.08 379.531 624.974 381.36 626.292C383.189 627.61 384.445 629.485 385.13 631.916C385.814 634.348 385.733 637.555 384.886 641.539C384.276 644.41 383.337 646.827 382.07 648.789C380.804 650.752 379.27 652.319 377.468 653.491C375.666 654.663 373.638 655.454 371.383 655.864C374.062 656.215 376.186 657.109 377.756 658.544C379.326 659.979 380.339 661.898 380.795 664.3C381.251 666.702 381.118 669.602 380.396 673C379.611 676.691 378.452 679.869 376.919 682.535C375.386 685.201 373.53 687.383 371.353 689.082C369.176 690.781 366.667 692.041 363.827 692.861C360.987 693.681 357.839 694.091 354.382 694.091Z',
      'M350.565 683.106L353.905 683.106C357.361 683.106 359.936 682.227 361.627 680.47C363.319 678.712 364.526 676.135 365.248 672.736C365.821 670.042 365.983 667.903 365.733 666.321C365.484 664.739 364.763 663.582 363.571 662.85C362.379 662.118 360.641 661.752 358.356 661.752L355.104 661.752Z',
      'M357.309 651.382L360.384 651.382C362.786 651.382 364.68 651.016 366.066 650.283C367.452 649.551 368.515 648.482 369.253 647.076C369.991 645.67 370.572 643.971 370.995 641.979C371.394 640.104 371.39 638.537 370.984 637.277C370.578 636.017 369.784 635.065 368.603 634.421C367.422 633.777 365.835 633.454 363.843 633.454L361.119 633.454Z',
      'M388.128 694.091L403.258 622.909L422.855 622.909C427.659 622.909 431.707 623.436 434.998 624.491C438.289 625.545 440.626 627.435 442.01 630.159C443.393 632.883 443.556 636.735 442.497 641.715C441.875 644.644 441.086 647.251 440.132 649.536C439.178 651.821 437.893 653.798 436.279 655.468C434.664 657.138 432.567 658.529 429.987 659.642L432.419 694.091L416.161 694.091L415.121 662.191L410.639 662.191L403.858 694.091Z',
      'M412.563 653.139L416.957 653.139C419.183 653.139 420.995 652.744 422.394 651.953C423.792 651.162 424.899 650.02 425.715 648.526C426.53 647.032 427.162 645.23 427.611 643.121C428.258 640.075 428.206 637.702 427.454 636.003C426.702 634.304 424.832 633.454 421.844 633.454L416.747 633.454Z',
      'M444.81 694.091L459.94 622.909L491.929 622.909L489.65 633.63L473.392 633.63L469.637 651.294L482.028 651.294L479.712 662.191L467.321 662.191L462.801 683.458L479.234 683.458L476.974 694.091Z',
      'M484.62 694.091L513.195 622.909L531.123 622.909L529.262 694.091L514.762 694.091L515.584 679.064L505.126 679.064L499.471 694.091Z',
      'M508.531 669.661L516.088 669.661L518.212 641.891Z',
      'M540.423 694.091L555.553 622.909L571.284 622.909L565.101 651.997L583.235 622.909L598.614 622.909L578.596 655.073L584.099 694.091L568.105 694.091L564.51 662.63L562.243 665.442L556.154 694.091Z',
      'M594.205 694.091L609.336 622.909L641.324 622.909L639.045 633.63L622.787 633.63L619.033 651.294L631.424 651.294L629.107 662.191L616.716 662.191L612.196 683.458L628.63 683.458L626.369 694.091Z',
      'M637.442 694.091L652.572 622.909L672.17 622.909C676.974 622.909 681.021 623.436 684.312 624.491C687.603 625.545 689.941 627.435 691.324 630.159C692.708 632.883 692.87 636.735 691.812 641.715C691.189 644.644 690.401 647.251 689.446 649.536C688.492 651.821 687.208 653.798 685.593 655.468C683.978 657.138 681.881 658.529 679.301 659.642L681.733 694.091L665.476 694.091L664.435 662.191L659.953 662.191L653.173 694.091Z',
      'M661.877 653.139L666.271 653.139C668.497 653.139 670.31 652.744 671.708 651.953C673.107 651.162 674.214 650.02 675.029 648.526C675.845 647.032 676.477 645.23 676.925 643.121C677.572 640.075 677.52 637.702 676.768 636.003C676.016 634.304 674.146 633.454 671.158 633.454L666.061 633.454Z',
    ]),
  }),
  // The cancel cross and the send check. The app gives both the same box, 396 units wide round 512, 495; the view
  // box is that box with 20 units on each side, which holds the trim line and its corners.
  cancel: Object.freeze({
    viewBox: '294 277 436 436',
    paths: Object.freeze([
      'M710 371.93L586.93 495L710 618.07L635.07 693L512 569.93L388.93 693L314 618.07L437.07 495L314 371.93L388.93 297L512 420.07L635.07 297Z',
    ]),
  }),
  send: Object.freeze({
    viewBox: '294 277 436 436',
    paths: Object.freeze([
      'M314 518.5L459.86 664.35L710 385.69L643.1 325.65L456.36 533.79L377.53 454.96Z',
    ]),
  }),
});

// Makes one svg element with its attributes and hangs it on its parent, when there is one.
function draw(doc, parent, tag, attributes) {
  const node = doc.createElementNS(SVG_NS, tag);
  for (const [name, value] of Object.entries(attributes)) node.setAttribute(name, String(value));
  if (parent !== null) parent.appendChild(node);
  return node;
}

// The svg of one picture. It is hidden from assistive technology and cannot take focus; the control that
// holds it carries the words.
function drawSvg(doc, viewBox, className) {
  return draw(doc, null, 'svg', { viewBox, 'aria-hidden': 'true', focusable: 'false', class: className });
}

const units = (dp) => Math.round((dp / DP_PER_UNIT) * 1000) / 1000;
const ROUND_STROKE = Object.freeze({ fill: 'none', 'stroke-linejoin': 'round', 'stroke-linecap': 'round' });

// Builds one mark, the cancel cross or the send check, as an inline svg element on the document given.
export function buildMicSvg(doc, name, className) {
  const picture = Object.hasOwn(MIC_SHAPES, name) && name !== 'art' ? MIC_SHAPES[name] : null;
  if (picture === null) throw new Error('mic-shapes: no picture named ' + name);
  const svg = drawSvg(doc, picture.viewBox, className);
  const body = draw(doc, svg, 'g', { class: 'cb-mic-body' });
  for (const d of picture.paths) {
    draw(doc, body, 'path', {
      d,
      'stroke-width': MARK_OUTLINE.width,
      'stroke-linejoin': MARK_OUTLINE.join,
      'stroke-miterlimit': MARK_OUTLINE.miterLimit,
    });
  }
  return svg;
}

// Draws the soft glow: the halo's discs, then the three soft strokes. The app draws them behind the microphone.
function drawGlow(doc, svg, silhouette) {
  const glow = draw(doc, svg, 'g', { class: 'cb-mic-glow' });
  const halo = draw(doc, glow, 'g', { class: 'cb-mic-halo' });
  // Half a cell is 1024 / 1.8 units, because the box is drawn at 0.9 of the cell.
  const reach = HALO.reach * (1024 / 1.8);
  for (let i = HALO.layers - 1; i >= 0; i -= 1) {
    const alpha = HALO.alphaInner + (HALO.alphaOuter - HALO.alphaInner) * (i / (HALO.layers - 1));
    draw(doc, halo, 'circle', {
      cx: HALO.centreX,
      cy: HALO.centreY,
      r: Math.round(reach * ((i + 1) / HALO.layers) ** HALO.power * 100) / 100,
      'fill-opacity': Math.round((alpha / 255) * 10000) / 10000,
    });
  }
  for (const stroke of GLOW_STROKES) {
    draw(doc, glow, 'path', {
      class: 'cb-mic-soft', d: silhouette, ...ROUND_STROKE, 'stroke-width': units(stroke.dp), 'stroke-opacity': stroke.opacity,
    });
  }
  return glow;
}

// Builds the microphone in the app's drawing order: the glow, the outline, the body with its window, the gain
// bars in the window, the ledge under it and the word. The card lights the bars and dims the glow, so both are
// handed back with the svg. The count of bars comes from the caller, who reads it from the token sheet.
export function buildMicArt(doc, className, segments) {
  const art = MIC_SHAPES.art;
  const silhouette = art.silhouette.join('');
  const svg = drawSvg(doc, art.viewBox, className);
  const glow = drawGlow(doc, svg, silhouette);
  draw(doc, svg, 'path', { class: 'cb-mic-ring', d: silhouette, ...ROUND_STROKE, 'stroke-width': units(RING_DP) });
  const body = draw(doc, svg, 'g', { class: 'cb-mic-body' });
  for (const { name, d } of art.body) draw(doc, body, 'path', { class: 'cb-mic-' + name, d });
  const meter = draw(doc, svg, 'g', { class: 'cb-mic-meter' });
  const bars = art.slots.slice(0, segments).map((slot) => {
    const bar = draw(doc, meter, 'g', { class: 'cb-mic-seg', 'data-lit': 'true' });
    draw(doc, bar, 'path', { class: 'cb-mic-bar', d: slot.bar });
    draw(doc, bar, 'path', { class: 'cb-mic-bar-top', d: slot.top });
    return bar;
  });
  const ledge = draw(doc, svg, 'g', { class: 'cb-mic-ledge' });
  for (const { name, d } of art.ledge) draw(doc, ledge, 'path', { class: 'cb-mic-' + name, d });
  draw(doc, svg, 'path', { class: 'cb-mic-word', d: art.word.join('') });
  return { svg, glow, bars };
}
