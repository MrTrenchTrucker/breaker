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
import { createTokenForm, TOKEN_FORM_WORDS } from './admin-tokens-form.js';
import { createQuestionPlace } from './question-place.js';
import { createCopyPart } from './copy-part.js';

const NAME_LABEL = 'Unnamed token';
const OWNER_LABEL = 'Unknown owner';
const COPY_FAILED = 'Could not copy. Mark the token and copy it by hand.';

export function mountAdminTokens(root, { getToken, onSignedOut, net, format, listUsers = null, now, copy = null }) {
  const list = document.createElement('div');
  list.className = 'admin-tokens-list';
  const message = document.createElement('div');
  message.className = 'admin-tokens-message';
  message.ariaLive = 'polite';
  // It takes the focus when the confirm button goes away with its question; it is no Tab stop.
  message.tabIndex = -1;

  // The one-time panel: a set label, the token value, the dismiss control, and the Copy button with its line.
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
  const copyPart = createCopyPart({ document, copy, read: () => secretValue.textContent, failed: COPY_FAILED });

  // The create form.
  const form = createTokenForm({ document, listUsers, getToken, now });
  const createButton = document.createElement('button');
  createButton.type = 'button';
  createButton.textContent = 'Create agent token';
  createButton.className = 'button-primary';

  secretPanel.appendChild(secretLabel);
  secretPanel.appendChild(secretValue);
  secretPanel.appendChild(dismissButton);
  secretPanel.appendChild(copyPart.button);
  secretPanel.appendChild(copyPart.line);

  root.appendChild(list);
  root.appendChild(message);
  root.appendChild(secretPanel);
  for (const row of form.rows) root.appendChild(row);
  root.appendChild(createButton);

  // The confirm control: shown only after a click on a row's revoke button, and
  // then inside that row. At rest it is hidden, last under the root.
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
  const place = createQuestionPlace({ question: confirm, home: root, cancel: cancelButton });

  // The token the confirm named, remembered when a revoke button is clicked so
  // the confirm always revokes the token it named.
  let pending = null;

  function clearList() {
    // The question stands in one of these rows: close it and forget its token.
    pending = null;
    place.close();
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
        place.openIn(rowEl, { opener: revokeButton });
      });
      rowEl.appendChild(revokeButton);

      list.appendChild(rowEl);
    }
  }

  function showMessage(text) {
    message.textContent = text;
  }

  // The answer to a click on the create button stands above the form, so it can be out of sight.
  function bringIntoView(element) {
    element.scrollIntoView?.({ block: 'nearest' });
  }

  function refuse(text) {
    showMessage(text);
    bringIntoView(message);
  }

  // Counts the tokens shown, so a click knows whether its answer is one.
  let secretsShown = 0;

  function showSecret(token) {
    secretsShown += 1;
    copyPart.clear();
    secretLabel.textContent = ADMIN_TOKENS_TEXTS.create_201;
    secretValue.textContent = token;
    secretPanel.hidden = false;
  }

  function showSignedOut() {
    copyPart.clear();
    clearList();
    onSignedOut();
  }

  dismissButton.addEventListener('click', () => {
    secretValue.textContent = '';
    secretPanel.hidden = true;
    copyPart.clear();
  });

  let createBusy = false;
  createButton.addEventListener('click', async () => {
    // The ordered refusal: the name, then the owner, then the expiry.
    // Whitespace-only counts as empty. The first fault shows one sentence in
    // the message element and nothing is built and nothing is sent. A refused
    // click never enters the busy state, so the button stays available.
    if (form.name.value.trim() === '') {
      refuse(ADMIN_TOKENS_TEXTS.create_name_required);
      return;
    }
    if (form.owner.value().trim() === '') {
      refuse(form.owner.listed() ? TOKEN_FORM_WORDS.noOwner : ADMIN_TOKENS_TEXTS.create_owner_required);
      return;
    }
    const expiry = form.expiry.read();
    if (!expiry.ok) {
      refuse(expiry.sentence);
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
        name: form.name.value,
        owner_username: form.owner.value(),
        scope: form.scope.value,
        expires_at: expiry.value,
      };
      const before = secretsShown;
      const outcome = await flow.createToken(request);
      if (outcome !== 'signed_out') bringIntoView(secretsShown === before ? message : secretPanel);
    } finally {
      createBusy = false;
      createButton.disabled = false;
    }
  });

  const render = { showTokens, showMessage, showSecret, showSignedOut };
  const flow = createAdminTokens({ getToken, net, format, render });

  let confirmBusy = false;
  confirmButton.addEventListener('click', async () => {
    place.close();
    if (pending === null) return;
    const id = pending.id;
    pending = null;
    message.focus?.({ preventScroll: true });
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
    place.close({ back: true });
    pending = null;
  });

  flow.load();
  form.owner.load();

  return { render, flow, reloadUsers: form.owner.load };
}
