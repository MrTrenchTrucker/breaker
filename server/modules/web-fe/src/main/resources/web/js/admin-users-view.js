// Admin users view: the DOM part of the users module. Everything is built
// inside the root it is given: no document lookups by id, no window, no
// browser storage. Every piece of text goes in with textContent, so a hostile
// user name, role or reset code ends up as literal text and never as markup.
// The view uses the browser's document.createElement to build its own elements.
// The signed-in admin's own name in the dropdown keeps the three action buttons
// unavailable, with one muted line saying why (ownUsername answers the name).
import { createAdminUsers, ADMIN_USERS_TEXTS } from './admin-users.js';
import { createSelectField, fillUserOptions, SELECT_WORDS } from './select-field.js';
import { createCopyPart } from './copy-part.js';
import { createDeleteAccount } from './admin-delete-account.js';

export function mountAdminUsers(root, { getToken, onSignedOut, net, ownUsername, copy = null, server = null, onDeleted = () => {} }) {
  // The dropdown: shows the full user list. The first option is a placeholder
  // that is disabled and selected by default. When the list loads, the
  // placeholder is replaced with the real users. An empty list shows a single
  // disabled option saying "No users found".
  const { select: username } = createSelectField({ document, id: 'admin-users-select', label: 'User' });
  username.disabled = true;
  const placeholder = document.createElement('option');
  placeholder.value = '';
  placeholder.disabled = true;
  placeholder.selected = true;
  placeholder.textContent = SELECT_WORDS.loading;
  username.appendChild(placeholder);

  const makeAdminButton = document.createElement('button');
  makeAdminButton.type = 'button';
  makeAdminButton.textContent = 'Make admin';
  makeAdminButton.className = 'button-primary';
  makeAdminButton.disabled = true;

  const removeAdminButton = document.createElement('button');
  removeAdminButton.type = 'button';
  removeAdminButton.textContent = 'Remove admin';
  removeAdminButton.className = 'button-danger';
  removeAdminButton.disabled = true;

  const resetButton = document.createElement('button');
  resetButton.type = 'button';
  resetButton.textContent = 'Reset account';
  resetButton.className = 'button-danger';
  resetButton.disabled = true;

  // The confirm control: shown only after a click on one of the three action
  // buttons (make admin, remove admin, reset). Nothing is sent before the
  // confirm button is clicked, and the confirm text names the account and the
  // action it will perform.
  const confirm = document.createElement('div');
  confirm.className = 'actions';
  confirm.hidden = true;
  const confirmWords = document.createElement('span');
  const confirmButton = document.createElement('button');
  confirmButton.type = 'button';
  confirmButton.textContent = 'Reset this account';
  confirmButton.className = 'button-danger';
  const cancelButton = document.createElement('button');
  cancelButton.type = 'button';
  cancelButton.textContent = 'Cancel';
  cancelButton.className = 'button-outline';
  confirm.appendChild(confirmWords);
  confirm.appendChild(confirmButton);
  confirm.appendChild(cancelButton);

  const message = document.createElement('div');
  const roleLine = document.createElement('div');

  // The own-name line: one muted sentence under the buttons. It is drawn only
  // while the chosen name is the signed-in admin's own, and it is the only
  // place that sentence appears.
  const ownLine = document.createElement('div');
  ownLine.className = 'note';
  ownLine.hidden = true;

  // The one-time code: written once with textContent into this one element.
  // The dismiss control clears the element, which is the only place the code
  // is held; no variable keeps it past the dismiss.
  const codeBox = document.createElement('div');
  codeBox.className = 'admin-users-code';
  codeBox.hidden = true;
  const codeText = document.createElement('span');
  const dismissButton = document.createElement('button');
  dismissButton.type = 'button';
  dismissButton.textContent = 'Dismiss the code';
  dismissButton.className = 'button-outline';
  codeBox.appendChild(codeText);
  codeBox.appendChild(dismissButton);
  const copyPart = createCopyPart({ document, copy, read: () => codeText.textContent, failed: 'Could not copy. Mark the code and copy it by hand.' });
  codeBox.appendChild(copyPart.button);
  codeBox.appendChild(copyPart.line);

  root.appendChild(username);
  root.appendChild(makeAdminButton);
  root.appendChild(removeAdminButton);
  root.appendChild(resetButton);
  root.appendChild(confirm);
  root.appendChild(message);
  root.appendChild(roleLine);
  root.appendChild(codeBox);
  root.appendChild(ownLine);

  function name() {
    return typeof username.value === 'string' ? username.value : '';
  }

  // Whether the user list has loaded and the buttons are free to be available.
  let listLoaded = false;

  function isOwn(chosen) {
    const own = typeof ownUsername === 'function' ? ownUsername() : null;
    return typeof own === 'string' && own !== '' && chosen.toLowerCase() === own.toLowerCase();
  }

  // The own-name refusal: while the chosen name is the signed-in admin's own,
  // the three action buttons are unavailable (a click on them reaches nothing)
  // and the one muted line says why. Any other choice leaves the buttons in
  // the state the loaded list gives them and hides the line.
  function refreshOwn() {
    deletion?.refresh();
    if (isOwn(name())) {
      makeAdminButton.disabled = true;
      removeAdminButton.disabled = true;
      resetButton.disabled = true;
      confirm.hidden = true;
      pending = null;
      ownLine.textContent = ADMIN_USERS_TEXTS.own_account_hint;
      ownLine.hidden = false;
      return;
    }
    ownLine.hidden = true;
    ownLine.textContent = '';
    if (listLoaded) {
      makeAdminButton.disabled = false;
      removeAdminButton.disabled = false;
      resetButton.disabled = false;
    }
  }

  function isBlank(text) {
    return text.trim() === '';
  }

  function showMessage(text) {
    message.textContent = text;
  }

  function showRole(role) {
    roleLine.textContent = typeof role === 'string' ? role : '';
  }

  function showResetCode(code) {
    copyPart.clear();
    codeText.textContent = code;
    codeBox.hidden = false;
  }

  function showSignedOut() {
    message.textContent = '';
    roleLine.textContent = '';
    codeBox.hidden = true;
    codeText.textContent = '';
    copyPart.clear();
    deletion?.close();
    onSignedOut();
  }

  function showUsers(users) {
    if (fillUserOptions({ document, select: username, users }) === 0) {
      makeAdminButton.disabled = true;
      removeAdminButton.disabled = true;
      resetButton.disabled = true;
      listLoaded = false;
      deletion?.refresh();
      ownLine.hidden = true;
      ownLine.textContent = '';
      return;
    }
    makeAdminButton.disabled = false;
    removeAdminButton.disabled = false;
    resetButton.disabled = false;
    listLoaded = true;
    // The browser selects the first option on its own, so the load itself may
    // land on the signed-in admin's own name.
    refreshOwn();
  }

  const render = { showMessage, showRole, showResetCode, showSignedOut, showUsers };
  const users = createAdminUsers({ getToken, net, render });

  // "Delete account" is one more box, the last child of the root. Only one question of this part is open at a time.
  // onDeleted tells the page that an account left, or was not there, so that other lists can be read again.
  const deletion = server === null ? null : createDeleteAccount({ ...server, getToken, onSignedOut: showSignedOut,
    onListStale: () => { users.loadUsers(); onDeleted(); }, getName: () => (listLoaded ? name() : ''), isOwnName: isOwn });
  if (deletion !== null) {
    root.appendChild(deletion.box);
    deletion.box.children[0].addEventListener('click', () => { confirm.hidden = true; pending = null; });
    for (const other of [makeAdminButton, removeAdminButton, resetButton]) other.addEventListener('click', deletion.close);
  }

  // Load the user list on mount. If it fails, the placeholder stays and the
  // error is shown in the message area.
  users.loadUsers();

  // The account and action the confirm named, remembered when an action button
  // is clicked so the confirm always acts on the account it named. action is
  // 'grant', 'remove' or 'reset'.
  let pending = null;

  // Make/remove admin now opens the confirm instead of sending the role change
  // directly: the role call waits for the confirm button, like reset.
  function askRole(admin) {
    const target = name();
    if (isBlank(target)) {
      pending = null;
      confirm.hidden = true;
      render.showMessage(ADMIN_USERS_TEXTS.name_required);
      return;
    }
    pending = { username: target, action: admin ? 'grant' : 'remove' };
    confirmWords.textContent = admin
      ? 'Make ' + target + ' an admin?'
      : 'Remove the admin role from ' + target + '?';
    confirmButton.textContent = admin ? 'Make admin' : 'Remove admin';
    // A grant is primary; removing an admin role is destructive, so it is red.
    confirmButton.className = admin ? 'button-primary' : 'button-danger';
    confirm.hidden = false;
  }

  makeAdminButton.addEventListener('click', () => askRole(true));

  removeAdminButton.addEventListener('click', () => askRole(false));

  username.addEventListener('change', refreshOwn);

  resetButton.addEventListener('click', () => {
    const target = name();
    if (isBlank(target)) {
      pending = null;
      confirm.hidden = true;
      render.showMessage(ADMIN_USERS_TEXTS.name_required);
      return;
    }
    pending = { username: target, action: 'reset' };
    confirmWords.textContent = 'Reset the account ' + target + '? This deletes the keys, the password check, the sessions, the agent tokens and all stored transcriptions.';
    confirmButton.textContent = 'Reset this account';
    confirmButton.className = 'button-danger';
    confirm.hidden = false;
  });

  let confirmBusy = false;
  confirmButton.addEventListener('click', async () => {
    confirm.hidden = true;
    if (pending === null) return;
    const target = pending.username;
    const action = pending.action;
    pending = null;
    if (confirmBusy) return;
    confirmBusy = true;
    confirmButton.disabled = true;
    try {
      if (action === 'reset') {
        await users.resetAccount(target);
      } else if (action === 'grant') {
        await users.setRole(target, true);
      } else if (action === 'remove') {
        await users.setRole(target, false);
      }
    } finally {
      confirmBusy = false;
      confirmButton.disabled = false;
    }
  });

  cancelButton.addEventListener('click', () => {
    confirm.hidden = true;
    pending = null;
  });

  dismissButton.addEventListener('click', () => {
    codeText.textContent = '';
    codeBox.hidden = true;
    copyPart.clear();
  });

  return { render, users };
}




