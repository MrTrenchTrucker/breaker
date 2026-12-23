// Device list view: the DOM part of the devices module. Everything is built
// inside the root it is given: no document lookups by id, no window, no
// browser storage. Every piece of text goes in with textContent, so a hostile
// device name ends up as literal text and never as markup. The view uses the
// browser's document.createElement to build its own elements; it never looks
// anything up in the document by id.
import { createDevices, MESSAGES } from './devices.js';

const NAME_LABEL = 'Unknown device';

export function mountDevices(root, { getToken, onSignedOut, net, format, kept = () => false }) {
  const list = document.createElement('div');
  const message = document.createElement('div');

  const allButton = document.createElement('button');
  allButton.type = 'button';
  allButton.textContent = 'Sign out all my devices';
  allButton.className = 'button-danger';

  // The confirm control: shown only after the first click on "Sign out all my
  // devices". Nothing is sent before the confirm button is clicked.
  const confirm = document.createElement('div');
  confirm.className = 'actions';
  confirm.hidden = true;
  const confirmWords = document.createElement('span');
  confirmWords.textContent = 'Sign out all my devices?';
  const confirmButton = document.createElement('button');
  confirmButton.type = 'button';
  confirmButton.textContent = 'Sign out all';
  confirmButton.className = 'button-danger';
  const cancelButton = document.createElement('button');
  cancelButton.type = 'button';
  cancelButton.textContent = 'Cancel';
  cancelButton.className = 'button-outline';
  confirm.appendChild(confirmWords);
  confirm.appendChild(confirmButton);
  confirm.appendChild(cancelButton);

  root.appendChild(list);
  root.appendChild(message);
  root.appendChild(allButton);
  root.appendChild(confirm);
  // The session note is the last child, after the controls. It shows only while this browser keeps the sign-in.
  if (kept() === true) {
    const note = document.createElement('p');
    note.className = 'help-text';
    note.textContent = MESSAGES.session_note;
    root.appendChild(note);
  }

  function clearList() {
    while (list.firstChild !== null) {
      list.removeChild(list.firstChild);
    }
  }

  function showDevices(rows) {
    clearList();
    if (rows.length === 0) {
      message.textContent = MESSAGES.empty;
      return;
    }
    message.textContent = '';
    for (const row of rows) {
      const rowEl = document.createElement('div');

      const name = document.createElement('span');
      name.textContent =
        typeof row.name === 'string' && row.name !== '' ? row.name : NAME_LABEL;
      rowEl.appendChild(name);

      const seen = document.createElement('span');
      seen.textContent = row.last_seen_text;
      seen.title = row.last_seen;
      rowEl.appendChild(seen);

      // The sign-in date shows only when the row carries one. Its raw stamp is the title, as the last-seen line does.
      if (typeof row.created_at_text === 'string' && row.created_at_text !== '') {
        const signed = document.createElement('span');
        signed.textContent = MESSAGES.signed_in_on + row.created_at_text;
        signed.title = row.created_at;
        rowEl.appendChild(signed);
      }

      // The device in use has no sign-out button: its row shows the This browser label instead.
      if (row.current === true) {
        const marker = document.createElement('span');
        marker.className = 'current';
        marker.textContent = 'This browser';
        rowEl.appendChild(marker);
      } else {
        const button = document.createElement('button');
        button.type = 'button';
        button.textContent = 'Sign out';
        button.className = 'button-danger';
        let busy = false;
        button.addEventListener('click', async () => {
          if (busy) return;
          busy = true;
          button.disabled = true;
          try {
            // No token means there is nothing to send: sign the view out without a call.
            // The token is read here and used for this click only, never kept on the view.
            const token = getToken();
            if (token === null || token === '') {
              showSignedOut();
              return;
            }
            // The id travels in its own closure; the button never reads it back
            // from the row and never takes it from anywhere else.
            await devices.signOutOne(row.id);
          } finally {
            busy = false;
            button.disabled = false;
          }
        });
        rowEl.appendChild(button);
      }

      const renameButton = document.createElement('button');
      renameButton.type = 'button';
      renameButton.textContent = 'Rename';
      renameButton.className = 'button-outline';
      const editor = document.createElement('div');
      editor.className = 'actions';
      editor.hidden = true;
      const label = document.createElement('label');
      const labelText = document.createElement('span');
      labelText.textContent = 'Device name';
      const input = document.createElement('input');
      input.type = 'text';
      label.appendChild(labelText);
      label.appendChild(input);
      const saveButton = document.createElement('button');
      saveButton.type = 'button';
      saveButton.textContent = 'Save name';
      saveButton.className = 'button-primary';
      const cancelButton = document.createElement('button');
      cancelButton.type = 'button';
      cancelButton.textContent = 'Cancel';
      cancelButton.className = 'button-outline';
      editor.appendChild(label);
      editor.appendChild(saveButton);
      editor.appendChild(cancelButton);
      rowEl.appendChild(renameButton);
      rowEl.appendChild(editor);

      let renameBusy = false;
      const startingName = typeof row.name === 'string' && row.name !== '' ? row.name : '';
      renameButton.addEventListener('click', () => {
        input.value = startingName;
        renameButton.hidden = true;
        editor.hidden = false;
      });
      cancelButton.addEventListener('click', () => {
        input.value = startingName;
        editor.hidden = true;
        renameButton.hidden = false;
      });
      saveButton.addEventListener('click', async () => {
        if (renameBusy) return;
        renameBusy = true;
        saveButton.disabled = true;
        try {
          const held = getToken();
          if (held === null || held === '') {
            showSignedOut();
            return;
          }
          await devices.renameOne(row.id, input.value);
        } finally {
          renameBusy = false;
          saveButton.disabled = false;
        }
      });

      list.appendChild(rowEl);
    }
  }

  function showMessage(text) {
    message.textContent = text;
  }

  function showSignedOut() {
    clearList();
    onSignedOut();
  }

  const render = { showDevices, showMessage, showSignedOut };
  const devices = createDevices({ getToken, net, format, render });

  allButton.addEventListener('click', () => {
    confirm.hidden = false;
  });

  let allBusy = false;
  confirmButton.addEventListener('click', async () => {
    confirm.hidden = true;
    if (allBusy) return;
    allBusy = true;
    confirmButton.disabled = true;
    try {
      // Same rule as a row's sign-out button: no token means no call and a signed-out view.
      const token = getToken();
      if (token === null || token === '') {
        showSignedOut();
        return;
      }
      await devices.signOutAll();
    } finally {
      allBusy = false;
      confirmButton.disabled = false;
    }
  });

  cancelButton.addEventListener('click', () => {
    confirm.hidden = true;
  });

  devices.load();

  return { render, devices };
}
