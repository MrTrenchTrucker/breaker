// The picture data of the microphone card: the view box and the path data of each picture, held here.
// The card builds each picture as an inline svg from this module, so no picture is read from a file.
// This module is the source of the shapes; the cross and the check follow the numbers of the app's control art.
// No colour is here: the card's style sheet paints every part with a token of the app's roles.

const SVG_NS = 'http://www.w3.org/2000/svg';

// The trim line round each mark: its width, its join and its miter limit. The mark's view box is 1024 units,
// the same as the app's art box, so the width is 22 units of 1024, which is 22 / 1024 of the view box at
// any size on the page. The colour of the line is set in the style sheet, not here.
export const MARK_OUTLINE = Object.freeze({ width: 22, join: 'miter', miterLimit: 10 });

export const MIC_SHAPES = Object.freeze({
  // The trigger picture. The ring is a stroke on the outline paths, drawn behind the body, so only the
  // band outside the silhouette shows; the stroke width is the full band width, half of it under the body.
  art: Object.freeze({
    viewBox: '0 0 1024 1024',
    paths: Object.freeze([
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
    ]),
    ring: Object.freeze([0, 2, 3]),
    ringWidth: 32,
  }),
  // The cancel cross.
  cancel: Object.freeze({
    viewBox: '0 0 1024 1024',
    outlined: true,
    paths: Object.freeze([
      'M710 371.93L586.93 495L710 618.07L635.07 693L512 569.93L388.93 693L314 618.07L437.07 495L314 371.93L388.93 297L512 420.07L635.07 297Z',
    ]),
  }),
  // The send check.
  send: Object.freeze({
    viewBox: '0 0 1024 1024',
    outlined: true,
    paths: Object.freeze([
      'M314 518.5L459.86 664.35L710 385.69L643.1 325.65L456.36 533.79L377.53 454.96Z',
    ]),
  }),
});

// Builds one picture as an inline svg element on the document given. The svg is hidden from assistive
// technology and cannot take focus; the control that holds it carries the words. The ring group, when the
// picture has one, comes first, so the body is drawn over the inner half of its stroke.
export function buildMicSvg(doc, name, className) {
  const picture = MIC_SHAPES[name];
  if (!picture) throw new Error('mic-shapes: no picture named ' + name);
  const svg = doc.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('viewBox', picture.viewBox);
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('focusable', 'false');
  svg.setAttribute('class', className);
  if (picture.ring) {
    const ring = doc.createElementNS(SVG_NS, 'g');
    ring.setAttribute('class', 'cb-mic-ring');
    ring.setAttribute('fill', 'none');
    ring.setAttribute('stroke-width', String(picture.ringWidth));
    for (const index of picture.ring) {
      const outline = doc.createElementNS(SVG_NS, 'path');
      outline.setAttribute('d', picture.paths[index]);
      ring.appendChild(outline);
    }
    svg.appendChild(ring);
  }
  const body = doc.createElementNS(SVG_NS, 'g');
  body.setAttribute('class', 'cb-mic-body');
  for (const d of picture.paths) {
    const path = doc.createElementNS(SVG_NS, 'path');
    path.setAttribute('d', d);
    if (picture.outlined) {
      path.setAttribute('stroke-width', String(MARK_OUTLINE.width));
      path.setAttribute('stroke-linejoin', MARK_OUTLINE.join);
      path.setAttribute('stroke-miterlimit', String(MARK_OUTLINE.miterLimit));
    }
    body.appendChild(path);
  }
  svg.appendChild(body);
  return svg;
}
