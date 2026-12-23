// The send control of the home mic card: the check mark that ends a take and sends it.
// It is a real button with a label and draws no look of its own: its mark is an inline svg built from the
// picture module, coloured by the card's style sheet. A click calls onSend once. A click on a control that is
// hidden or disabled does nothing, so a repeated tap cannot send the take twice.

import { buildMicSvg } from './mic-shapes.js';

export function createSendButton(doc, onSend, label) {
  const button = doc.createElement('button');
  button.type = 'button';
  button.className = 'cb-mic-send';
  button.setAttribute('data-mic', 'send');
  button.setAttribute('aria-label', label);
  button.hidden = true;

  // The mark is an inline svg picture: its shape comes from the picture data and its colour from the card's
  // style sheet. It is decorative, so assistive technology skips it; the button carries the label.
  const mark = buildMicSvg(doc, 'send', 'cb-mic-mark');
  button.appendChild(mark);

  button.addEventListener('click', () => {
    if (button.hidden || button.disabled) return;
    if (typeof onSend === 'function') onSend();
  });
  return button;
}
