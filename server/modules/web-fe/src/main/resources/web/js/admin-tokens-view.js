// Admin agent-token view: the DOM part of the token module. Everything is built
// inside the root it is given: no document lookups by id, no window, no storage.
// Every piece of text goes in with textContent, so a hostile token name or owner
// name ends up as literal text and never as markup. A created token value is
// written once into one element; the dismiss control clears that element.
// Revoking a token is destructive, so it sits behind an in-view confirm that
// names the token; nothing is sent before the confirm button is clicked.
// Creating with a required field empty shows one sentence naming the field,
// the name before the owner, and nothing is sent while a required field is
// empty.
import { createAdminTokens, ADMIN_TOKENS_TEXTS } from './admin-tokens.js';

const NAME_LABEL = 'Unnamed token';
const OWNER_LABEL = 'Unknown owner';

function fieldLook(field, label) {
  field.className = 'admin-tokens-field';
  field.ariaLabel = label;
}

export function mountAdminTokens(root, { getToken, onSignedOut, net, format }) {
  const list = document.createElement('div');
  list.className = 'admin-tokens-list';
  const message = document.createElement('div');
  message.className = 'admin-tokens-message';
  message.ariaLive = 'polite';

  // The one-time panel: a set label, the token value, and the dismiss control.
  const secretPanel = document.createElement('div');
  secretPanel.className = 'admin-tokens-secret';
  secretPanel.hidden = true;
  const secretLabel = document.createElement('span');
  secretLabel.className = 'admin-tokens-secret-label';
  const secretValue = document.createElement('span');
  secretValue.className = 'admin-tokens-secret-value';
  const dismissButton = document.createElement('button');
  dismissButton.type = 'button';
  dismissButton.textContent = 'Dismiss';
  dismissButton.className = 'button-outline';

  // The create form.
  const nameField = document.createElement('input');
  const ownerField = document.createElement('input');
  const scopeField = document.createElement('select');
  const transcribeOption = document.createElement('option');
  transcribeOption.value = 'transcribe';
  transcribeOption.textContent = 'transcribe';
  const adminOption = document.createElement('option');
  adminOption.value = 'admin';
  adminOption.textContent = 'admin';
  scopeField.appendChild(transcribeOption);
  scopeField.appendChild(adminOption);
  const expiresField = document.createElement('input');
  fieldLook(nameField, 'Token name');
  fieldLook(ownerField, 'Token owner');
  fieldLook(scopeField, 'Token scope');
  fieldLook(expiresField, 'Token expiry, optional');
  const createButton = document.createElement('button');
  createButton.type = 'button';
  createButton.textContent = 'Create agent token';
  createButton.className = 'button-primary';

  secretPanel.appendChild(secretLabel);
  secretPanel.appendChild(secretValue);
  secretPanel.appendChild(dismissButton);

  root.appendChild(list);
  root.appendChild(message);
  root.appendChild(secretPanel);
  root.appendChild(nameField);
  root.appendChild(ownerField);
  root.appendChild(scopeField);
  root.appendChild(expiresField);
  root.appendChild(createButton);

  // The confirm control: shown only after a click on a row's revoke button.
  // Nothing is sent before the confirm button is clicked, and the confirm text
  // names the token it will revoke.
  const confirm = document.createElement('div');
  confirm.className = 'actions';
  confirm.hidden = true;
  const confirmWords = document.createElement('span');
  confirmWords.className = 'admin-tokens-confirm-text';
  const confirmButton = document.createElement('button');
  confirmButton.type = 'button';
  confirmButton.textContent = 'Revoke this token';
  confirmButton.className = 'button-danger';
  const cancelButton = document.createElement('button');
  cancelButton.type = 'button';
  cancelButton.textContent = 'Cancel';
  cancelButton.className = 'button-outline';
  confirm.appendChild(confirmWords);
  confirm.appendChild(confirmButton);
  confirm.appendChild(cancelButton);
  root.appendChild(confirm);

  // The token the confirm named, remembered when a revoke button is clicked so
  // the confirm always revokes the token it named.
  let pending = null;

  function clearList() {
    while (list.firstChild !== null) {
      list.removeChild(list.firstChild);
    }
  }

  function showTokens(rows) {
    clearList();
    if (rows.length === 0) {
      message.textContent = ADMIN_TOKENS_TEXTS.list_200;
      return;
    }
    message.textContent = '';
    for (const row of rows) {
      const rowEl = document.createElement('div');
      rowEl.className = 'admin-tokens-row';

      const name = document.createElement('span');
      name.className = 'admin-tokens-name';
      name.textContent =
        typeof row.name === 'string' && row.name !== '' ? row.name : NAME_LABEL;
      rowEl.appendChild(name);

      const owner = document.createElement('span');
      owner.className = 'admin-tokens-meta';
      owner.textContent =
        typeof row.owner_username === 'string' && row.owner_username !== ''
          ? row.owner_username
          : OWNER_LABEL;
      rowEl.appendChild(owner);

      const scope = document.createElement('span');
      scope.className = 'admin-tokens-meta';
      scope.textContent = typeof row.scope === 'string' ? row.scope : '';
      rowEl.appendChild(scope);

      const expires = document.createElement('span');
      expires.className = 'admin-tokens-meta';
      expires.textContent = row.expires_text;
      rowEl.appendChild(expires);

      const revokeButton = document.createElement('button');
      revokeButton.type = 'button';
      revokeButton.textContent = 'Revoke';
      revokeButton.className = 'button-danger';
      revokeButton.addEventListener('click', () => {
        // No token means there is nothing to confirm: sign the view out without
        // a call and without opening the confirm.
        const token = getToken();
        if (token === null || token === '') {
          showSignedOut();
          return;
        }
        // The id travels in pending; the button never reads it back. The confirm
        // names the token, and nothing is sent until the confirm button is used.
        const label = typeof row.name === 'string' && row.name !== '' ? row.name : NAME_LABEL;
        pending = { id: row.id };
        confirmWords.textContent = 'Revoke the agent token ' + label + '? It stops working at once.';
        confirm.hidden = false;
      });
      rowEl.appendChild(revokeButton);

      list.appendChild(rowEl);
    }
  }

  function showMessage(text) {
    message.textContent = text;
  }

  function showSecret(token) {
    secretLabel.textContent = ADMIN_TOKENS_TEXTS.create_201;
    secretValue.textContent = token;
    secretPanel.hidden = false;
  }

  function showSignedOut() {
    clearList();
    onSignedOut();
  }

  dismissButton.addEventListener('click', () => {
    secretValue.textContent = '';
    secretPanel.hidden = true;
  });

  let createBusy = false;
  createButton.addEventListener('click', async () => {
    // The ordered refusal: the name first, then the owner. Whitespace-only
    // counts as empty. The first missing field shows one sentence in the
    // message element and nothing is built and nothing is sent. A refused
    // click never enters the busy state, so the button stays available.
    if (nameField.value.trim() === '') {
      showMessage(ADMIN_TOKENS_TEXTS.create_name_required);
      return;
    }
    if (ownerField.value.trim() === '') {
      showMessage(ADMIN_TOKENS_TEXTS.create_owner_required);
      return;
    }
    if (createBusy) return;
    createBusy = true;
    createButton.disabled = true;
    try {
      // Same rule as a row's revoke button: no token means no call and a signed-out view.
      const token = getToken();
      if (token === null || token === '') {
        showSignedOut();
        return;
      }
      const request = {
        name: nameField.value,
        owner_username: ownerField.value,
        scope: scopeField.value,
        expires_at: expiresField.value === '' ? null : expiresField.value,
      };
      await flow.createToken(request);
    } finally {
      createBusy = false;
      createButton.disabled = false;
    }
  });

  const render = { showTokens, showMessage, showSecret, showSignedOut };
  const flow = createAdminTokens({ getToken, net, format, render });

  let confirmBusy = false;
  confirmButton.addEventListener('click', async () => {
    confirm.hidden = true;
    if (pending === null) return;
    const id = pending.id;
    pending = null;
    if (confirmBusy) return;
    confirmBusy = true;
    confirmButton.disabled = true;
    try {
      await flow.revoke(id);
    } finally {
      confirmBusy = false;
      confirmButton.disabled = false;
    }
  });

  cancelButton.addEventListener('click', () => {
    confirm.hidden = true;
    pending = null;
  });

  flow.load();

  return { render, flow };
}
