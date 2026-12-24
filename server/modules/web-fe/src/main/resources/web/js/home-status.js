// The Home cards: the status card rows, the Last transcript card with its time and its Copy button, and the notice
// line under it. The page module hands over the document, the origin host, the copy helper, the clock and the status
// net. Every element is looked up by id and guarded, every sentence is written with textContent, nothing is read from
// any storage, and a sign-out empties every word this module wrote.
import { SPEECH_SERVICE, formatLocalTime, parseStatus } from './status-banner.js';

// The words the app's Home shows in the same places (HistoryTexts.kt, ControlTexts.kt, HomeTexts.kt).
export const HOME_WORDS = Object.freeze({
  empty: 'Nothing here yet. What you dictate will show up here.',
  copied: 'Copied.',
  copyFailed: 'Could not copy.',
  ready: 'Ready',
  notAvailable: 'Not available',
  // The app leaves this value empty. The page has room for a word, so the row does not look broken.
  noDictation: 'None yet',
});

// The name the server's status answer gives the part of Breaker that takes the dictations.
const DICTATION_SERVER = 'whisper-server';

// The time of the Last dictation row: the short time in the language and the zone of the browser, with no date, as
// the app's LocalizedTimeFormat writes it. The time in the transcript card is HH:MM, as the app's formatTime writes it.
export function formatShortTime(ms) {
  return new Intl.DateTimeFormat(undefined, { timeStyle: 'short' }).format(new Date(ms));
}

export function createHomeStatus({ document, host, copy = null, now = () => Date.now(), net = null, getToken = null }) {
  const $ = (id) => document.getElementById(id);
  const el = {
    app: $('home-app'), mic: $('mic-card'), notice: $('home-notice'), copy: $('transcript-copy'),
    speechRow: $('speech-row'), speechDash: $('speech-dash'), speechValue: $('speech-value'),
    dictationRow: $('last-dictation-row'), dictationValue: $('last-dictation-value'),
    card: $('transcript-card'), words: $('last-transcript'), time: $('last-transcript-time'),
  };
  const write = (node, text) => { if (node !== null) node.textContent = text; };
  const show = (node, on) => { if (node !== null) node.hidden = !on; };
  const look = (node, name) => { if (node !== null) node.className = name; };
  // The words the card shows, for Copy; '' while there are none.
  let shown = '';
  // The sentence in the line under the card; '' while the line is hidden.
  let line = '';
  // Goes up at each sign-out and at each speech question, so a late answer finds its number gone and writes nothing.
  let session = 0;
  let question = 0;
  write($('server-value'), host);
  breakAfterColon($('server-value'));

  // A narrow row breaks the address after its colon, so the port stays in one piece. The text itself does not change.
  function breakAfterColon(node) {
    const words = node?.firstChild;
    if (typeof words?.splitText !== 'function') return;
    const at = words.data.lastIndexOf(':') + 1;
    if (at > 0) node.insertBefore(document.createElement('wbr'), words.splitText(at));
  }

  // The transcript card and the Last dictation row for one dictation, or the empty look when there are no words.
  function paintDictation(text, cardTime, rowTime) {
    shown = text;
    write(el.words, text === '' ? HOME_WORDS.empty : text);
    look(el.words, text === '' ? 'transcript-text is-empty' : 'transcript-text');
    write(el.time, cardTime);
    write(el.dictationValue, rowTime);
    show(el.copy, text !== '');
  }

  // Shows the Home cards only while the visitor is signed in. A sign-out hides them and empties the words, the times,
  // the sentence and the speech state, so the page keeps nothing of a past session.
  function setSignedIn(signedIn) {
    for (const node of [el.app, el.mic, el.card, el.dictationRow]) show(node, signedIn);
    if (signedIn) {
      if (shown === '') paintDictation('', '', HOME_WORDS.noDictation);
      loadSpeech();
      return;
    }
    session += 1;
    question += 1;
    paintDictation('', '', '');
    write(el.words, '');
    showSentence('');
    setSpeech(null);
  }

  // Takes the text of a finished dictation, the real value the microphone card keeps.
  function showDictation(text) {
    if (typeof text !== 'string' || text === '') return;
    const at = now();
    showSentence('');
    paintDictation(text, formatLocalTime(at), formatShortTime(at));
  }

  // One sentence under the transcript card; '' hides the line. A sentence that another live line says at the same time
  // is shown and not said, so a screen reader says it once.
  function showSentence(text, saidElsewhere = false) {
    const sentence = typeof text === 'string' ? text : '';
    if (el.notice !== null) el.notice.setAttribute('aria-live', saidElsewhere ? 'off' : 'polite');
    write(el.notice, sentence);
    show(el.notice, sentence !== '');
    line = sentence;
  }

  // Whether these words are the dictation on the page, and whether a new sentence may take the line: it is empty, or
  // it only says that a copy worked.
  const shows = (text) => text !== '' && shown === text;
  const hasWords = () => shown !== '';
  const lineIsFree = () => line === '' || line === HOME_WORDS.copied;

  // The Speech model row: true is Ready with the accent square, false is Not available with the muted square, and
  // null hides the row, because the page has no answer to show.
  function setSpeech(up) {
    const known = typeof up === 'boolean';
    look(el.speechRow, 'status-row');
    show(el.speechRow, known);
    look(el.speechDash, up === false ? 'status-dash is-off' : 'status-dash');
    write(el.speechValue, known ? (up ? HOME_WORDS.ready : HOME_WORDS.notAvailable) : '');
  }

  // Asks the server's status route, which answers any signed-in person, whether dictations are transcribed: the part
  // that takes them is up and the speech service behind it is not down. A server that does not list the first, a
  // refusal and a failed call give no answer about it.
  async function loadSpeech() {
    question += 1;
    const mine = question;
    if (net === null || typeof getToken !== 'function') {
      setSpeech(null);
      return;
    }
    // Until the first answer the row holds its place unseen, so the microphone does not move when the answer comes.
    if (el.speechRow !== null && el.speechRow.hidden) {
      look(el.speechRow, 'status-row is-waiting');
      show(el.speechRow, true);
    }
    let up = null;
    try {
      const answer = parseStatus(await net.getStatus(getToken()));
      const find = (name) => (answer.known ? answer.services.find((service) => service.name === name) : undefined);
      const row = find(DICTATION_SERVER);
      if (row !== undefined) up = row.up && find(SPEECH_SERVICE)?.up !== false;
    } catch {
      up = null;
    }
    if (mine === question) setSpeech(up);
  }

  async function copyWords() {
    if (shown === '' || typeof copy !== 'function') return;
    const mine = session;
    let answer = 'FAILED';
    try {
      answer = await copy(shown);
    } catch {
      answer = 'FAILED';
    }
    if (mine === session) showSentence(answer === 'COPIED' ? HOME_WORDS.copied : HOME_WORDS.copyFailed);
  }
  if (el.copy !== null) el.copy.addEventListener('click', copyWords);

  return { setSignedIn, showDictation, showSentence, setSpeech, shows, hasWords, lineIsFree };
}
