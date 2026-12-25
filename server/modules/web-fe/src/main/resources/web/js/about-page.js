// The page About: its title and, in the order of the shared layout, the written parts, the card with the live rows of
// this website, the four buttons and the license texts. The layout (js/info-pages/about-layout.js) owns the order, the
// words, the link targets and the list of licenses; the app draws the same one. The written parts, the license texts,
// the version and the release come from the functions the page is handed. Every word is set with textContent.

import {
  ABOUT_BUTTONS, ABOUT_LICENSES, ABOUT_PARTS, ABOUT_WORDS, INTRO_LINK, aboutSection, linkStart, setupRows,
} from './info-pages/about-layout.js';
import { MESSAGES } from './download.js';

export const ABOUT_TEXTS = Object.freeze({ title: 'About' });
export const ABOUT_UPDATE = Object.freeze({ newest: 'The newest app is ', getApp: 'Get the App' });
export const ABOUT_FAILED = 'This page could not be loaded. Reload the website to try again.';

const PANEL_ID = 'about-licenses';
const OUTLINED = 'button button-outline';
const PRIMARY = 'button button-primary';

function clear(root) {
  while (root.firstChild !== null) root.removeChild(root.firstChild);
}

// Fills the root with the title, in place of anything in it, and with the rest when load() has answered. ready
// resolves when the page or the failure line stands, never rejects, and does not wait for the version or the release.
// dispose() empties the root as long as it holds this page, and an answer that comes after it or after a later mount
// draws nothing. loadNotice(file) gives the text of one license file; loadRelease() answers an object with a kind and
// never rejects.
export function mountAboutPage({ root, document, host, load, loadNotice, loadVersion = null, loadRelease }) {
  function make(tag, text, className) {
    const element = document.createElement(tag);
    element.className = className;
    element.textContent = text;
    return element;
  }

  function add(parent, tag, text, className) {
    const element = make(tag, text, className);
    parent.appendChild(element);
    return element;
  }

  function addButton(parent, text, className) {
    const button = add(parent, 'button', text, className);
    button.type = 'button';
    return button;
  }

  // A link that leaves the website opens in a new tab, which gets no hold on this page.
  function addOutsideLink(parent, text, url, className) {
    const link = add(parent, 'a', text, className);
    link.setAttribute('href', url);
    link.setAttribute('target', '_blank');
    link.setAttribute('rel', 'noopener noreferrer');
  }

  clear(root);
  const title = add(root, 'h1', ABOUT_TEXTS.title, 'about-title');
  // True only while this page is the one in the root.
  const current = () => root.firstChild === title;
  // Asked once at the mount, so that the answer is on its way while the text is read.
  const firstAnswer = loadRelease();

  // A paragraph with the link word in it holds the link between the text before and the text after the word.
  function addIntro(text) {
    const start = linkStart(text);
    const line = add(root, 'p', start < 0 ? text : text.slice(0, start), 'about-line');
    if (start < 0) return;
    addOutsideLink(line, INTRO_LINK.word, INTRO_LINK.url, 'about-link');
    add(line, 'span', text.slice(start + INTRO_LINK.word.length), '');
  }

  function addWritten(id, section) {
    if (section === null) return;
    if (section.title !== null) add(root, 'h2', section.title, 'about-heading');
    for (const text of section.paragraphs) {
      if (id === 'intro') addIntro(text);
      else add(root, 'p', text, id === 'convoy' ? 'about-line' : 'about-muted');
    }
  }

  // The line stands in its place, hidden and empty, until the version is known. A tag fills it; every other answer
  // takes it out, and nothing else on the page is moved.
  function addVersion(card) {
    if (loadVersion === null) return;
    const line = add(card, 'p', '', 'about-muted');
    line.hidden = true;
    const draw = (tag) => {
      if (!current()) return;
      if (typeof tag !== 'string' || tag === '') {
        card.removeChild(line);
        return;
      }
      line.textContent = `${ABOUT_WORDS.serverVersionLabel}: ${tag}`;
      line.hidden = false;
    };
    loadVersion().then(draw, () => draw(null));
  }

  // Answers the function that shows on the chip whether the server gave this answer. No release yet is an answer too.
  function addAddress(card) {
    const row = add(card, 'p', '', 'about-row');
    add(row, 'span', `${ABOUT_WORDS.serverAddressLabel}: ${host}`, 'about-muted');
    const chip = add(row, 'span', ABOUT_WORDS.checkingConnection, 'about-chip');
    chip.setAttribute('data-state', 'checking');
    return ({ kind }) => {
      const connected = kind === 'release' || kind === 'none';
      chip.textContent = connected ? ABOUT_WORDS.connected : ABOUT_WORDS.notConnected;
      chip.setAttribute('data-state', connected ? 'connected' : 'not-connected');
    };
  }

  function addCheck(card, answered) {
    const button = addButton(card, ABOUT_WORDS.checkForUpdates, PRIMARY);
    const line = add(card, 'p', '', 'about-muted');
    line.setAttribute('aria-live', 'polite');
    let running = false;
    button.addEventListener('click', async () => {
      if (running) return;
      running = true;
      line.textContent = MESSAGES.loading;
      const answer = await loadRelease();
      running = false;
      if (!current()) return;
      answered(answer);
      if (answer.kind !== 'release') {
        line.textContent = answer.kind === 'none' ? MESSAGES.none : MESSAGES.failed;
        return;
      }
      line.textContent = `${ABOUT_UPDATE.newest}${answer.version}. `;
      add(line, 'a', ABOUT_UPDATE.getApp, 'about-link').setAttribute('href', '#download');
    });
  }

  // The chip follows the answer to the mount and the answer to every check. The answer to the mount is the oldest one,
  // so it is not drawn once a check has answered.
  function addSetup() {
    const card = add(root, 'section', '', 'about-card');
    add(card, 'h2', ABOUT_WORDS.setupTitle, 'about-heading');
    let showState = () => {};
    let checked = false;
    const rows = {
      'server-version': () => addVersion(card),
      'server-address': () => { showState = addAddress(card); },
      'check-for-updates': () => addCheck(card, (answer) => { checked = true; showState(answer); }),
    };
    for (const { id } of setupRows('web')) rows[id]();
    firstAnswer.then((answer) => { if (current() && !checked) showState(answer); });
  }

  // One row for each license. A file is read at the first press on its row and kept; a read that failed is made again at
  // the next press. One text stands open at a time, and the row that was pressed last decides which. The text goes in
  // directly after its row and no row is moved, so the focus stays where it is. A long text that closes above the row
  // would take the row off the screen, so the row is brought back into sight: right after the press, and with its text
  // only when it is still in sight, so that a slow file does not pull back a reader who has scrolled on.
  function addRows(panel) {
    let open = null;
    let wanted = null;
    const close = () => {
      if (open === null) return;
      panel.removeChild(open.below);
      open.row.setAttribute('aria-expanded', 'false');
      open = null;
    };
    // An element that cannot say where it stands counts as in sight.
    const inSight = (row) => {
      const box = row.getBoundingClientRect?.();
      return box === undefined || (box.bottom > 0 && box.top < document.documentElement.clientHeight);
    };
    const bringBack = (row) => row.scrollIntoView?.({ block: 'nearest' });
    const show = (row, below, isText) => {
      const seen = inSight(row);
      close();
      row.after(below);
      row.setAttribute('aria-expanded', String(isText));
      open = { row, below, isText };
      if (seen) bringBack(row);
    };
    for (const { title: name, file } of ABOUT_LICENSES) {
      const row = addButton(panel, name, 'about-licence-row');
      row.setAttribute('aria-expanded', 'false');
      let notice = null;
      let reading = false;
      row.addEventListener('click', async () => {
        wanted = row;
        if (reading) return;
        const wasOpen = open !== null && open.row === row && open.isText;
        close();
        if (wasOpen) return;
        bringBack(row);
        if (notice !== null) {
          show(row, notice, true);
          return;
        }
        reading = true;
        try {
          notice = make('pre', await loadNotice(file), 'about-notice');
        } catch {
          notice = null;
        }
        reading = false;
        if (!current() || wanted !== row) return;
        if (notice === null) show(row, make('p', ABOUT_WORDS.licenseUnreadable, 'about-muted'), false);
        else show(row, notice, true);
      });
    }
  }

  function addLicences(label) {
    const button = addButton(root, label, OUTLINED);
    const panel = add(root, 'div', '', 'about-licences');
    panel.id = PANEL_ID;
    panel.hidden = true;
    button.setAttribute('aria-expanded', 'false');
    button.setAttribute('aria-controls', PANEL_ID);
    button.addEventListener('click', () => {
      panel.hidden = !panel.hidden;
      button.setAttribute('aria-expanded', String(!panel.hidden));
    });
    addRows(panel);
  }

  function addButtons() {
    for (const { label, url } of ABOUT_BUTTONS) {
      if (url === null) addLicences(label);
      else addOutsideLink(root, label, url, OUTLINED);
    }
  }

  function draw(sections) {
    if (!current()) return;
    for (const { id } of ABOUT_PARTS) {
      if (id === 'setup') addSetup();
      else if (id === 'buttons') addButtons();
      else addWritten(id, aboutSection(id, sections));
    }
  }

  const failed = () => { if (current()) add(root, 'p', ABOUT_FAILED, 'about-muted'); };
  const ready = load().then(draw, failed);
  return { ready, dispose() { if (current()) clear(root); } };
}
