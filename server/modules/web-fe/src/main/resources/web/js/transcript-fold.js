// The fold of a History row. A row that draws more than FOLD_LINES lines is clamped to
// that many lines and offers a middle button: Show all while the row is closed, Hide while
// it is open. FOLD_LINES is the same six lines as COLLAPSE_LINES in the app, and the clamp
// in css/history-look.css uses the same six. This module reads and writes element
// properties only: no window, no document, no computed style and no markup.

export const FOLD_LINES = 6;
export const CLAMP_CLASS = 'history-text-clamped';

// The one decision for a row. A row that is not long has no clamp and no middle button,
// closed or open. A long row is clamped while closed and offers Show all; a long row that
// is open is not clamped and offers Hide.
export function foldDecision(long, opened) {
  if (!long) return { clamp: false, middle: 'none' };
  if (opened) return { clamp: false, middle: 'hide' };
  return { clamp: true, middle: 'show_all' };
}

// Sets or removes one class name. The classes are read and written as one string, so the
// same code runs on any element that carries a className.
function setClass(element, name, on) {
  const names = new Set(String(element.className || '').split(/\s+/).filter(Boolean));
  if (on) names.add(name);
  else names.delete(name);
  element.className = [...names].join(' ');
}

// True when the text draws more than FOLD_LINES lines. The clamp is put on first, so the
// measure is taken on the clamped box: a text that is taller than that box is long. A
// text that is not laid out has no height, so it is not long and it is not clamped.
export function isLong(textEl) {
  setClass(textEl, CLAMP_CLASS, true);
  return textEl.scrollHeight > textEl.clientHeight;
}

// Applies the decision to one row: the clamp on the text, and the middle button shown or
// hidden and labelled. The text element is kept, so nothing is drawn again. Returns the
// middle it decided.
export function applyFold(textEl, toggleEl, long, opened) {
  const decision = foldDecision(long, opened);
  setClass(textEl, CLAMP_CLASS, decision.clamp);
  toggleEl.hidden = decision.middle === 'none';
  toggleEl.textContent = decision.middle === 'hide' ? 'Hide' : 'Show all';
  return decision.middle;
}
