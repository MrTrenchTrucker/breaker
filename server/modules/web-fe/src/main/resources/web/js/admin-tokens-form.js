// The create form of the agent tokens: four rows, each with a visible label tied to its box, and a hint where the box
// needs one. The owner is picked from the users and the expiry is a day; those two come from their own modules. Every
// text goes in with textContent. The document comes in as a parameter.
import { createSelectField } from './select-field.js';
import { createUserPick } from './user-pick.js';
import { createExpiryField } from './token-expiry.js';

export const TOKEN_FORM_WORDS = Object.freeze({
  name: 'Token name',
  owner: 'Owner',
  scope: 'What it may do',
  expiry: 'Expires (optional)',
  ownerHint: "What the agent sends lands in this account's History.",
  scopeHint: 'transcribe: can send audio. admin: can also reset and delete accounts; only for an admin owner.',
  expiryHint: 'Empty: it does not expire. Otherwise it works until the end of that day, UTC time.',
  noOwner: 'Choose an owner first.',
});

const FIELD_CLASS = 'admin-tokens-field';

function createRow(document, parts) {
  const row = document.createElement('div');
  row.className = 'form-field service-row admin-tokens-form-row';
  for (const part of parts) row.appendChild(part);
  return row;
}

// The hint is read out as the description of its box.
function createHint(document, text, id, control) {
  const hint = document.createElement('p');
  hint.id = id;
  hint.className = 'service-hint';
  hint.textContent = text;
  control.setAttribute?.('aria-describedby', id);
  return hint;
}

export function createTokenForm({ document, listUsers = null, getToken, now }) {
  const nameLabel = document.createElement('label');
  nameLabel.htmlFor = 'token-name';
  nameLabel.textContent = TOKEN_FORM_WORDS.name;
  const name = document.createElement('input');
  name.type = 'text';
  name.id = 'token-name';
  name.className = FIELD_CLASS;
  name.ariaLabel = TOKEN_FORM_WORDS.name;

  const owner = createUserPick({
    document,
    id: 'token-owner',
    label: TOKEN_FORM_WORDS.owner,
    fieldClass: FIELD_CLASS,
    listUsers,
    getToken,
  });

  const { label: scopeLabel, select: scope } = createSelectField({
    document,
    id: 'token-scope',
    label: TOKEN_FORM_WORDS.scope,
    className: FIELD_CLASS,
  });
  for (const value of ['transcribe', 'admin']) {
    const option = document.createElement('option');
    option.value = value;
    option.textContent = value;
    scope.appendChild(option);
  }

  const expiry = createExpiryField({ document, id: 'token-expiry', label: TOKEN_FORM_WORDS.expiry, now });
  const expiryLabel = document.createElement('label');
  expiryLabel.htmlFor = 'token-expiry';
  expiryLabel.textContent = TOKEN_FORM_WORDS.expiry;

  const rows = [
    createRow(document, [nameLabel, name]),
    createRow(document, [
      owner.label,
      owner.select,
      createHint(document, TOKEN_FORM_WORDS.ownerHint, 'token-owner-hint', owner.select),
      owner.note,
      owner.typedLabel,
      owner.typedInput,
    ]),
    createRow(document, [scopeLabel, scope, createHint(document, TOKEN_FORM_WORDS.scopeHint, 'token-scope-hint', scope)]),
    createRow(document, [
      expiryLabel,
      expiry.input,
      createHint(document, TOKEN_FORM_WORDS.expiryHint, 'token-expiry-hint', expiry.input),
    ]),
  ];

  return { rows, name, owner, scope, expiry };
}
