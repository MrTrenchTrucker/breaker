// Where a question with its buttons stands: the one question element of a view is moved into the part of the page it
// asks about, and goes back to its home when it is closed. The caller puts the question into home as its last child,
// hidden. A parent may hold the question in one place only, so it is always taken out before it is put somewhere.

export function createQuestionPlace({ question, home, cancel }) {
  let holder = home;
  let opener = null;
  let open = false;

  // after: elements of parent that have to stand behind the question. opener: what gets the focus back on close.
  function openIn(parent, { after = [], opener: from = null } = {}) {
    holder.removeChild(question);
    parent.appendChild(question);
    holder = parent;
    for (const element of after) {
      parent.removeChild(element);
      parent.appendChild(element);
    }
    opener = from;
    open = true;
    question.hidden = false;
    question.scrollIntoView?.({ block: 'nearest' });
    cancel.focus?.();
  }

  function close({ back = false } = {}) {
    if (!open) return;
    open = false;
    question.hidden = true;
    holder.removeChild(question);
    home.appendChild(question);
    holder = home;
    const from = opener;
    opener = null;
    if (back) from?.focus?.();
  }

  return { openIn, close, isOpen: () => open };
}
