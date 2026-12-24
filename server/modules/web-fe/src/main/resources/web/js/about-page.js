// The page About: its title, the written parts of the shared source and, between the line on privacy and the rest, the
// live rows of the website: the server's address, its version when it is given, and a button that shows the licence
// notices. The words of the parts are not in this file: the page is given them, the notice and the version by the
// functions it is handed. The page is built with createElement and textContent in the root it is given.

export const ABOUT_TEXTS = Object.freeze({
  title: 'About',
  server: 'Server address: ',
  connected: ' (connected)',
  version: 'Server version: ',
  open: 'Open source licenses',
  close: 'Close the licenses',
});
export const ABOUT_FAILED = 'This page could not be loaded. Reload the website to try again.';
export const NOTICE_FAILED = 'The licenses could not be loaded. Try again.';

// The live rows stand after this section, and these sections are written in the muted colour.
const BEFORE_ROWS = 'privacy';
const MUTED = Object.freeze(['privacy', 'engines']);

function clear(root) {
  while (root.firstChild !== null) root.removeChild(root.firstChild);
}

// Fills the root with the title, in place of anything in it, and with the rest when load() has answered. ready
// resolves when the page or the failure line stands, never rejects, and does not wait for the version. dispose()
// empties the root as long as it holds this page, and an answer that comes after it or after a later mount draws
// nothing.
export function mountAboutPage({ root, document, host, load, loadNotice, loadVersion = null }) {
  function make(tag, text, className) {
    const element = document.createElement(tag);
    element.className = className;
    element.textContent = text;
    return element;
  }

  function add(tag, text, className) {
    const element = make(tag, text, className);
    root.appendChild(element);
    return element;
  }

  // Puts the element directly after the mark: what stands behind the mark is taken out and put back after it.
  function putAfter(mark, element) {
    const all = Array.from(root.children);
    const behind = all.slice(all.indexOf(mark) + 1);
    for (const one of behind) root.removeChild(one);
    root.appendChild(element);
    for (const one of behind) root.appendChild(one);
  }

  clear(root);
  const title = add('h1', ABOUT_TEXTS.title, 'about-title');
  // True only while this page is the one in the root.
  const current = () => root.firstChild === title;

  function addSection({ id, title: heading, paragraphs }) {
    if (heading !== null) add('p', heading, 'about-line');
    paragraphs.forEach((text, index) => add('p', text, MUTED.includes(id) || index > 0 ? 'about-licence' : 'about-line'));
  }

  function addLicences() {
    const button = add('button', ABOUT_TEXTS.open, 'button');
    let notice = null;
    let failure = null;
    let reading = false;
    let shown = false;
    const show = () => {
      putAfter(button, notice);
      shown = true;
      button.textContent = ABOUT_TEXTS.close;
    };
    // The notice is read at the first press and kept; a read that failed is made again at the next press.
    button.addEventListener('click', async () => {
      if (reading) return;
      if (shown) {
        root.removeChild(notice);
        shown = false;
        button.textContent = ABOUT_TEXTS.open;
        return;
      }
      if (notice !== null) {
        show();
        return;
      }
      if (failure !== null) root.removeChild(failure);
      failure = null;
      reading = true;
      try {
        const text = await loadNotice();
        if (!current()) return;
        notice = make('pre', text, 'about-notice');
        show();
      } catch {
        if (!current()) return;
        failure = make('p', NOTICE_FAILED, 'about-licence');
        putAfter(button, failure);
      } finally {
        reading = false;
      }
    });
  }

  // The line stands in its place, hidden and empty, before the version is asked for. A tag fills it; every other
  // answer takes it out. Nothing else on the page is moved, so the button and an open notice stay where they are.
  function addVersion() {
    const line = add('p', '', 'about-licence');
    line.hidden = true;
    return () => {
      const draw = (tag) => {
        if (!current()) return;
        if (typeof tag !== 'string' || tag === '') {
          root.removeChild(line);
          return;
        }
        line.textContent = ABOUT_TEXTS.version + tag;
        line.hidden = false;
      };
      loadVersion().then(draw, () => draw(null));
    };
  }

  function draw(sections) {
    if (!current()) return;
    const found = sections.findIndex((section) => section.id === BEFORE_ROWS);
    const cut = found < 0 ? sections.length : found + 1;
    sections.slice(0, cut).forEach(addSection);
    add('p', ABOUT_TEXTS.server + host + ABOUT_TEXTS.connected, 'about-licence');
    const askVersion = loadVersion === null ? null : addVersion();
    addLicences();
    sections.slice(cut).forEach(addSection);
    if (askVersion !== null) askVersion();
  }

  const failed = () => { if (current()) add('p', ABOUT_FAILED, 'about-licence'); };
  const ready = load().then(draw, failed);
  return { ready, dispose() { if (current()) clear(root); } };
}
