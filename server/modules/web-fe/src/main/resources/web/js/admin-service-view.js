// Admin transcription-service view: the DOM part of the service module. Everything is built
// inside the root it is given: no document lookups by id, no window, no browser
// storage. Every piece of text goes in with textContent, so a hostile string ends
// up as literal text and never as markup. The key field is empty on load; an empty
// key on save keeps the stored one.
import { createAdminService, SERVICE_TEXTS } from './admin-service.js';
import { ADMIN_SETTINGS_TEXTS } from './admin-settings.js';

export function mountAdminService(root, { getToken, onSignedOut, net }) {
  const fields = {};

  // Name
  const nameBox = document.createElement('div');
  const nameLabel = document.createElement('label');
  const nameSpan = document.createElement('span');
  nameSpan.textContent = 'Name';
  const nameInput = document.createElement('input');
  nameInput.type = 'text';
  nameLabel.appendChild(nameSpan);
  nameLabel.appendChild(nameInput);
  nameBox.appendChild(nameLabel);
  root.appendChild(nameBox);
  fields.name = { box: nameBox, label: nameSpan, control: nameInput };

  // Address
  const addressBox = document.createElement('div');
  const addressLabel = document.createElement('label');
  const addressSpan = document.createElement('span');
  addressSpan.textContent = 'Address';
  const addressInput = document.createElement('input');
  addressInput.type = 'text';
  addressLabel.appendChild(addressSpan);
  addressLabel.appendChild(addressInput);
  addressBox.appendChild(addressLabel);
  root.appendChild(addressBox);
  fields.address = { box: addressBox, label: addressSpan, control: addressInput };

  // API key
  const keyBox = document.createElement('div');
  const keyLabel = document.createElement('label');
  const keySpan = document.createElement('span');
  keySpan.textContent = 'API key';
  const keyInput = document.createElement('input');
  keyInput.type = 'password';
  keyInput.autocomplete = 'off';
  keyLabel.appendChild(keySpan);
  keyLabel.appendChild(keyInput);
  keyBox.appendChild(keyLabel);
  root.appendChild(keyBox);
  fields.key = { box: keyBox, label: keySpan, control: keyInput };

  // Key hint
  const keyHint = document.createElement('p');
  keyHint.textContent = 'The key is kept on your server and is never shown again.';
  root.appendChild(keyHint);

  // Turn on
  const enabledBox = document.createElement('div');
  const enabledLabel = document.createElement('label');
  const enabledSpan = document.createElement('span');
  enabledSpan.textContent = 'Turn on';
  const enabledInput = document.createElement('input');
  enabledInput.type = 'checkbox';
  enabledLabel.appendChild(enabledSpan);
  enabledLabel.appendChild(enabledInput);
  enabledBox.appendChild(enabledLabel);
  root.appendChild(enabledBox);
  fields.enabled = { box: enabledBox, label: enabledSpan, control: enabledInput };

  // Buttons
  const saveBtn = document.createElement('button');
  saveBtn.textContent = 'Save';
  root.appendChild(saveBtn);

  const testBtn = document.createElement('button');
  testBtn.textContent = 'Test connection';
  root.appendChild(testBtn);

  // Help line
  const help = document.createElement('p');
  help.textContent = 'Saved for a later version. Dictation uses the transcription service set in the server\'s environment.';
  root.appendChild(help);

  // Message
  const message = document.createElement('div');
  root.appendChild(message);

  let saveBusy = false;
  let testBusy = false;

  const render = {
    showForm: (state) => {
      fields.name.control.value = state.name ?? '';
      fields.address.control.value = state.baseUrl ?? '';
      fields.enabled.control.checked = state.enabled ?? false;
      fields.key.control.value = ''; // the key is never shown
    },
    showMessage: (text) => {
      message.textContent = text;
    },
    showSignedOut: () => {
      message.textContent = '';
      onSignedOut();
    },
  };
  const service = createAdminService({ getToken, net, render });

  saveBtn.addEventListener('click', async () => {
    if (saveBusy) return;
    const held = getToken();
    if (held === null || held === '') {
      render.showMessage(ADMIN_SETTINGS_TEXTS.no_token);
      return;
    }
    saveBusy = true;
    saveBtn.disabled = true;
    try {
      await service.save({
        name: fields.name.control.value,
        baseUrl: fields.address.control.value,
        enabled: fields.enabled.control.checked,
        apiKey: fields.key.control.value,
      });
    } finally {
      saveBusy = false;
      saveBtn.disabled = false;
    }
  });

  testBtn.addEventListener('click', async () => {
    if (testBusy) return;
    const held = getToken();
    if (held === null || held === '') {
      render.showMessage(ADMIN_SETTINGS_TEXTS.no_token);
      return;
    }
    testBusy = true;
    testBtn.disabled = true;
    try {
      await service.test();
    } finally {
      testBusy = false;
      testBtn.disabled = false;
    }
  });

  // Load once at mount
  service.load();

  return { render, service, fields };
}
