// Admin store view: the DOM part of the store panel. Everything is built inside
// the root it is given: no document lookups by id, no window, no browser storage.
// Every piece of text goes in with textContent, so a hostile user name ends up as
// literal text and never as markup. Both destructive controls sit behind an
// in-view question that names its target and stands under the button that was
// pressed; nothing is sent before the confirm control is used.
import { createAdminStore, ADMIN_STORE_TEXTS } from './admin-store.js';
import { createQuestionPlace } from './question-place.js';
import { createUserPick } from './user-pick.js';

const NAME_LABEL = 'User name';
const ONE_BUTTON = "Delete this user's transcriptions";
const ALL_BUTTON = "Delete all users' transcriptions";
const CONFIRM_ONE_BUTTON = 'Delete';
const CONFIRM_ALL_BUTTON = 'Delete all';
const CANCEL_BUTTON = 'Cancel';

export function mountAdminStore(root, { getToken, onSignedOut, net, listUsers = null }) {
  root.className = root.className === '' ? 'store-section' : root.className + ' store-section';
  const form = document.createElement('div');
  form.className = 'store-row';
  // Another choice makes a question about one user name the wrong person, so it closes.
  const pick = createUserPick({
    document, id: 'store-user', label: NAME_LABEL, listUsers, getToken, onChange: () => dropQuestionForOne(),
  });
  pick.label.className = 'store-label';
  const oneButton = document.createElement('button');
  oneButton.type = 'button';
  oneButton.textContent = ONE_BUTTON;
  oneButton.className = 'button-danger';

  const allButton = document.createElement('button');
  allButton.type = 'button';
  allButton.textContent = ALL_BUTTON;
  allButton.className = 'button-danger';

  const message = document.createElement('div');
  message.className = 'store-status';

  // The confirm control: shown only after a click on one of the two delete
  // buttons. Nothing is sent before the confirm button is clicked.
  const confirm = document.createElement('div');
  confirm.className = 'actions';
  confirm.hidden = true;
  const confirmWords = document.createElement('span');
  const confirmButton = document.createElement('button');
  confirmButton.type = 'button';
  confirmButton.textContent = CONFIRM_ONE_BUTTON;
  confirmButton.className = 'button-danger';
  const cancelButton = document.createElement('button');
  cancelButton.type = 'button';
  cancelButton.textContent = CANCEL_BUTTON;
  cancelButton.className = 'button-outline';
  confirm.appendChild(confirmWords);
  confirm.appendChild(confirmButton);
  confirm.appendChild(cancelButton);

  for (const element of [pick.label, pick.select, pick.note, pick.typedLabel, pick.typedInput]) {
    form.appendChild(element);
  }
  form.appendChild(oneButton);
  root.appendChild(form);
  root.appendChild(allButton);
  root.appendChild(message);
  root.appendChild(confirm);

  function showMessage(text) {
    message.textContent = text;
  }

  function showSignedOut() {
    message.textContent = '';
    onSignedOut();
  }

  const render = { showMessage, showSignedOut };
  const flow = createAdminStore({ getToken, net, render });
  const place = createQuestionPlace({ question: confirm, home: root, cancel: cancelButton });

  let pending = null; // { kind: 'one', username } or { kind: 'all' }
  let busy = false;

  function dropQuestionForOne() {
    if (pending === null || pending.kind !== 'one') return;
    pending = null;
    place.close();
  }

  oneButton.addEventListener('click', () => {
    const username = String(pick.value()).trim();
    if (username === '') {
      showMessage(pick.listed() ? ADMIN_STORE_TEXTS.needs_choice : ADMIN_STORE_TEXTS.needs_name);
      return;
    }
    pending = { kind: 'one', username };
    confirmWords.textContent = ADMIN_STORE_TEXTS.confirm_one.replace('{username}', () => username);
    confirmButton.textContent = CONFIRM_ONE_BUTTON;
    place.openIn(form, { opener: oneButton });
  });

  allButton.addEventListener('click', () => {
    pending = { kind: 'all' };
    confirmWords.textContent = ADMIN_STORE_TEXTS.confirm_all;
    confirmButton.textContent = CONFIRM_ALL_BUTTON;
    place.openIn(root, { after: [message], opener: allButton });
  });

  confirmButton.addEventListener('click', async () => {
    place.close({ back: true });
    if (busy) return;
    busy = true;
    confirmButton.disabled = true;
    const target = pending;
    pending = null;
    try {
      if (target === null) return;
      // No token means there is nothing to send: the flow shows the signed-out
      // view without a call. The token is read here and used for this click only.
      const token = getToken();
      if (token === null || token === '') {
        showSignedOut();
        return;
      }
      if (target.kind === 'one') {
        await flow.clearOne(target.username);
      } else {
        await flow.clearAll();
      }
    } finally {
      busy = false;
      confirmButton.disabled = false;
    }
  });

  cancelButton.addEventListener('click', () => {
    pending = null;
    place.close({ back: true });
  });

  pick.load();

  return { render, flow, reloadUsers: pick.load };
}
