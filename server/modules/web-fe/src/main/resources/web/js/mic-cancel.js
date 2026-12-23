// The Cancel control of the home microphone: the X that drops a take. It is a real button
// with a label, hidden until a take runs. Its handler is called once per click and nothing
// else happens here: no request, no storage, no style. The caller passes the document it
// builds in and the label it reads from the app's words, so this file holds no words.

import { buildMicSvg } from './mic-shapes.js';

// Builds the cancel button on the document given. The control is a native button, so Enter
// and Space reach it as a click; it has no tabindex and no key listener.
export function createCancelButton(doc, onCancel, label) {
  const button = doc.createElement('button');
  button.type = 'button';
  button.className = 'cb-mic-cancel';
  button.setAttribute('data-mic', 'cancel');
  button.setAttribute('aria-label', label);
  button.hidden = true;

  // The mark is an inline svg picture: its shape comes from the picture data and its colour from the card's
  // style sheet. It is decorative, so assistive technology skips it; the button carries the label.
  const mark = buildMicSvg(doc, 'cancel', 'cb-mic-mark');
  button.appendChild(mark);

  button.addEventListener('click', () => { onCancel(); });
  return button;
}
