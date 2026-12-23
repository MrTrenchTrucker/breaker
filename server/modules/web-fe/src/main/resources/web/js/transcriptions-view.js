// Transcription dashboard view: the DOM part. Everything is built inside the root it
// is given; there is no lookup by id, no window and no browser storage. Every piece of
// text goes in with textContent, so a hostile transcription ends up as literal text
// and never as markup. Copy is client-side; delete is one row at a time, and delete-all
// runs behind a type-to-confirm step. Both confirms are built in the view.

import { createTranscriptions, MESSAGES } from './transcriptions.js';
import { applyFold, isLong } from './transcript-fold.js';

// The word the delete-all confirm must match exactly (case and spaces count).
const CONFIRM_WORD = 'DELETE ALL';

// These delete-all answers mean the list has been reloaded, so the view applies the typed
// search term again. Every other answer leaves the list unchanged.
const REAPPLY_AFTER = Object.freeze(['ok', 'partial', 'maybe_deleted']);

// After these answers the view puts back the sentence the flow showed. showRows sets the
// message line, so the re-apply would otherwise replace it. The 'ok' answer has no sentence.
const KEEP_MESSAGE_AFTER = Object.freeze(['partial', 'maybe_deleted']);

export function mountTranscriptions(root, {
  getToken, onSignedOut, net, dek, copy, format, createFlow = createTranscriptions, ...held
}) {
  const list = document.createElement('div');
  const message = document.createElement('div');
  const search = document.createElement('input');
  search.type = 'search';
  search.placeholder = 'Search transcriptions';
  // The delete-all box sits under the search field. It stays hidden until the list has
  // been drawn for a signed-in account, so the view does not read the token here.
  const deleteAllBox = document.createElement('div');
  deleteAllBox.hidden = true;
  // The rows held open, by id, and the measured fold of each row, by id.
  const opened = new Set();
  const longRows = new Map();

  root.appendChild(message);
  root.appendChild(list);
  root.appendChild(search);
  root.appendChild(deleteAllBox);

  function clearList() {
    while (list.firstChild !== null) list.removeChild(list.firstChild);
  }

  function showRows(rows) {
    clearList();
    deleteAllBox.hidden = false;
    // A drawn list carries no notice: the notice box look goes with a notice only.
    message.className = '';
    if (rows.length === 0) {
      message.textContent = MESSAGES.empty;
      return;
    }
    message.textContent = '';
    for (const row of rows) {
      const rowEl = document.createElement('div');
      rowEl.className = 'history-row';

      const text = document.createElement('span');
      text.className = 'history-text';
      if (row.text.trim() === '') {
        text.textContent = MESSAGES.blank_text;
        text.className = 'history-text is-blank';
      } else {
        text.textContent = row.text;
      }

      // The row time is the take time. A row without one (a row that cannot be read,
      // or a body without a stamp) draws its stored time, as before.
      const hasTakeTime = typeof row.created_at_text === 'string' && row.created_at_text !== '';
      const time = document.createElement('span');
      time.className = 'history-time';
      time.textContent = hasTakeTime ? row.created_at_text : row.stored_at_text;
      time.title = hasTakeTime ? row.created_at : row.stored_at;

      // The source tag pill: where the take came from, as the app's History rows show
      // it. A readable row carries the body's source, local or server; a row that
      // cannot be read has no source and draws no pill.
      let sourceTag = null;
      if (row.source === 'local' || row.source === 'server') {
        sourceTag = document.createElement('span');
        sourceTag.className = 'source-tag';
        sourceTag.textContent = row.source === 'local' ? 'Phone' : 'Server';
      }

      const copyButton = document.createElement('button');
      copyButton.type = 'button';
      copyButton.textContent = 'Copy';
      copyButton.className = 'button-primary';
      // A row that cannot be decrypted has no text to copy.
      if (row.unreadable === true) copyButton.disabled = true;

      // The middle button: Show all while the row is closed, Hide while it is open. It is
      // hidden until applyFold has measured the row after the list has drawn it.
      const toggle = document.createElement('button');
      toggle.type = 'button';
      toggle.className = 'button-outline';
      toggle.hidden = true;

      const deleteButton = document.createElement('button');
      deleteButton.type = 'button';
      deleteButton.textContent = 'Delete';
      deleteButton.className = 'button-danger';

      const confirm = document.createElement('div');
      confirm.className = 'actions';
      confirm.hidden = true;
      const confirmWords = document.createElement('span');
      confirmWords.textContent = 'Delete this transcription?' + (row.warning === undefined ? '' : ' ' + row.warning);
      const confirmButton = document.createElement('button');
      confirmButton.type = 'button';
      confirmButton.textContent = 'Delete';
      confirmButton.className = 'button-danger';
      const cancelButton = document.createElement('button');
      cancelButton.type = 'button';
      cancelButton.textContent = 'Cancel';
      cancelButton.className = 'button-outline';
      confirm.appendChild(confirmWords);
      confirm.appendChild(confirmButton);
      confirm.appendChild(cancelButton);

      rowEl.appendChild(text);
      rowEl.appendChild(time);
      if (sourceTag !== null) rowEl.appendChild(sourceTag);
      rowEl.appendChild(copyButton);
      rowEl.appendChild(toggle);
      rowEl.appendChild(deleteButton);
      rowEl.appendChild(confirm);
      list.appendChild(rowEl);
      // The fold is measured once the row is in the list, then applied in place.
      const long = isLong(text);
      longRows.set(row.id, long);
      applyFold(text, toggle, long, opened.has(row.id));

      copyButton.addEventListener('click', async () => {
        if (copyButton.disabled) return;
        copyButton.disabled = true;
        try {
          await transcriptions.copyText(row.text);
        } finally {
          copyButton.disabled = row.unreadable === true;
        }
      });

      // Show all opens the row in place and Hide folds it again: no list is drawn again.
      toggle.addEventListener('click', () => {
        if (opened.has(row.id)) opened.delete(row.id);
        else opened.add(row.id);
        applyFold(text, toggle, longRows.get(row.id) === true, opened.has(row.id));
      });

      let deleteBusy = false;
      deleteButton.addEventListener('click', () => {
        confirm.hidden = false;
      });
      cancelButton.addEventListener('click', () => {
        confirm.hidden = true;
      });
      confirmButton.addEventListener('click', async () => {
        confirm.hidden = true;
        if (deleteBusy) return;
        deleteBusy = true;
        confirmButton.disabled = true;
        try {
          const token = getToken();
          if (token === null || token === '') {
            showSignedOut();
            return;
          }
          const answer = await transcriptions.deleteOne(row.id);
          if (answer === 'ok') transcriptions.search(search.value);
        } finally {
          deleteBusy = false;
          confirmButton.disabled = false;
        }
      });
    }
  }

  // The notice sits above the rows in a box and is brought into view, as the app does. The tone
  // sets its colour: is-sent, or is-danger for every failure, which is the default. No text and
  // the empty sentence carry no box.
  function showMessage(text, tone = 'is-danger') {
    const boxed = text !== '' && text !== MESSAGES.empty;
    message.textContent = text;
    message.className = boxed ? `history-notice ${tone}` : '';
    if (boxed) message.scrollIntoView?.({ block: 'nearest' });
  }

  function showSignedOut() {
    clearList();
    deleteAllBox.hidden = true;
    onSignedOut();
  }

  const render = { showRows, showMessage, showSignedOut };
  const transcriptions = createFlow({ getToken, net, dek, copy, format, render, ...held });

  search.addEventListener('input', () => {
    transcriptions.search(search.value);
  });

  mountDeleteAll(deleteAllBox, {
    getToken,
    showSignedOut,
    deleteAll: () => transcriptions.deleteAll(),
    reapply: (answer) => {
      const kept = message.textContent;
      transcriptions.search(search.value);
      if (KEEP_MESSAGE_AFTER.includes(answer)) showMessage(kept);
    },
  });

  transcriptions.load();

  return { render, transcriptions };
}

// The delete-all control: one button and an in-view confirm, built inside the box. The
// confirm stays disabled until the entry is exactly CONFIRM_WORD. A run deletes every
// transcription of the account, not only the rows the search shows, and it is refused
// while it goes. The search term is re-applied only after an answer in REAPPLY_AFTER.
export function mountDeleteAll(box, { getToken, showSignedOut, deleteAll, reapply }) {
  const button = document.createElement('button');
  button.type = 'button';
  button.textContent = 'Delete all';
  button.className = 'button-danger';

  const confirm = document.createElement('div');
  confirm.className = 'actions';
  confirm.hidden = true;
  const words = document.createElement('span');
  words.textContent = 'This deletes every transcription in your account, not only the rows the search shows. This cannot be undone. Type DELETE ALL to confirm.';
  const entry = document.createElement('input');
  entry.type = 'text';
  entry.placeholder = CONFIRM_WORD;
  const confirmButton = document.createElement('button');
  confirmButton.type = 'button';
  confirmButton.textContent = 'Confirm delete all';
  confirmButton.className = 'button-danger';
  confirmButton.disabled = true;
  const cancelButton = document.createElement('button');
  cancelButton.type = 'button';
  cancelButton.textContent = 'Cancel';
  cancelButton.className = 'button-outline';
  confirm.appendChild(words);
  confirm.appendChild(entry);
  confirm.appendChild(confirmButton);
  confirm.appendChild(cancelButton);
  box.appendChild(button);
  box.appendChild(confirm);

  let busy = false;
  const typedWord = () => entry.value === CONFIRM_WORD;
  function refresh() {
    confirmButton.disabled = busy || !typedWord();
  }
  function closeConfirm() {
    confirm.hidden = true;
    entry.value = '';
    refresh();
  }

  button.addEventListener('click', () => {
    if (busy) return;
    entry.value = '';
    confirm.hidden = false;
    refresh();
  });
  entry.addEventListener('input', refresh);
  cancelButton.addEventListener('click', closeConfirm);
  confirmButton.addEventListener('click', async () => {
    if (busy || !typedWord()) return;
    const token = getToken();
    if (token === null || token === '') {
      closeConfirm();
      showSignedOut();
      return;
    }
    busy = true;
    button.disabled = true;
    confirm.hidden = true;
    refresh();
    try {
      const answer = await deleteAll();
      if (REAPPLY_AFTER.includes(answer)) reapply(answer);
    } finally {
      busy = false;
      button.disabled = false;
      refresh();
    }
  });
}
