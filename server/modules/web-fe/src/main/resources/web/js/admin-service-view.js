// Admin transcription-service view: a form to configure the transcription service.
// The form has: name, URL, API key (write-only, never echoed), enabled, Save, Test connection.
// Every sentence goes in with textContent, so a string is always literal text and never markup.
import { createToggle } from './toggle-button.js';

export const SERVICE_TEXTS = Object.freeze({
  checking: 'Transcription service: checking.',
  up: 'Transcription service: reachable.',
  down: 'Transcription service: not reachable.',
  absent: 'Transcription service: not configured.',
  saving: 'Saving.',
  saved: 'Saved.',
  save_failed: 'Save failed.',
  testing: 'Testing connection.',
  save_first: 'Save first: the test checks the saved settings.',
  test_reachable: 'Connection test: reachable.',
  test_not_reachable: 'Connection test: not reachable.',
  test_failed: 'Connection test failed.',
});

const FIELD_SPECS = Object.freeze([
  { key: 'name', label: 'Service name', type: 'text', required: true, maxLength: 64, pattern: '[^\\x00-\\x1f\\x7f]+', placeholder: 'e.g. whisper-server' },
  { key: 'base_url', label: 'Base URL', type: 'url', required: true, maxLength: 512, placeholder: 'https://example.com' },
  { key: 'api_key', label: 'API key', type: 'password', required: false, maxLength: 512, placeholder: 'Leave blank to keep current' },
  { key: 'enabled', label: 'Enabled', type: 'switch', required: false },
]);

function createField(spec, document) {
  if (spec.type === 'switch') {
    const toggle = createToggle(spec.label);
    toggle.setState(false);
    // The switch sits in a row with its visible name, as the Settings rows do.
    const row = document.createElement('div');
    row.className = 'service-row';
    const name = document.createElement('span');
    name.textContent = spec.label;
    row.appendChild(name);
    row.appendChild(toggle.element);
    return { wrapper: row, input: toggle.element, toggle };
  }
  const wrapper = document.createElement('div');
  wrapper.className = 'form-field service-row';
  const label = document.createElement('label');
  label.htmlFor = 'svc-' + spec.key;
  label.textContent = spec.label;
  const input = document.createElement('input');
  input.type = spec.type;
  input.name = spec.key;
  input.id = 'svc-' + spec.key;
  input.required = spec.required;
  if (spec.maxLength) input.maxLength = spec.maxLength;
  if (spec.pattern) input.pattern = spec.pattern;
  if (spec.placeholder) input.placeholder = spec.placeholder;
  wrapper.appendChild(label);
  wrapper.appendChild(input);
  return { wrapper, input, label };
}

function clearChildren(element) {
  while (element.firstChild) element.removeChild(element.firstChild);
}

function setInputValue(input, value) {
  input.value = value ?? '';
}

function getInputValue(input) {
  const v = input.value.trim();
  return v === '' ? null : v;
}

function setFieldError(input, message, document) {
  clearError(input, document);
  if (message) {
    const err = document.createElement('p');
    err.className = 'field-error';
    err.textContent = message;
    const parent = input.parentNode || input.parent;
    parent.appendChild(err);
    input.setAttribute('aria-invalid', 'true');
  }
}

function clearError(input, document) {
  const parent = input.parentNode || input.parent;
  const existing = parent.querySelector('.field-error');
  if (existing) existing.remove();
  input.removeAttribute('aria-invalid');
}

function setButtonsDisabled(buttons, disabled) {
  for (const btn of buttons) {
    btn.disabled = disabled;
    if (disabled) btn.setAttribute('aria-disabled', 'true');
    else btn.removeAttribute('aria-disabled');
  }
}

function showStatus(line, message) {
  line.textContent = message;
}

export function mountAdminService(root, { getToken, onSignedOut, net }, document = globalThis.document) {
  clearChildren(root);

  const stateLine = document.createElement('p');
  stateLine.className = 'service-state';
  stateLine.setAttribute('role', 'status');
  stateLine.textContent = SERVICE_TEXTS.checking;
  root.appendChild(stateLine);

  const form = document.createElement('form');
  form.className = 'service-form';
  form.setAttribute('novalidate', '');

  const title = document.createElement('p');
  title.className = 'service-title';
  title.textContent = 'Transcription service';
  form.appendChild(title);

  const fields = {};
  const switches = {};
  for (const spec of FIELD_SPECS) {
    const { wrapper, input, toggle } = createField(spec, document);
    form.appendChild(wrapper);
    fields[spec.key] = input;
    if (toggle) {
      switches[spec.key] = toggle;
      // A click flips the drawn state, so the value Save reads is the one the user drew.
      input.addEventListener('click', () => toggle.setState(toggle.getState() !== true));
    }
  }

  const actions = document.createElement('div');
  actions.className = 'actions';

  const saveBtn = document.createElement('button');
  saveBtn.type = 'submit';
  saveBtn.className = 'button button-primary';
  saveBtn.textContent = 'Save';

  const testBtn = document.createElement('button');
  testBtn.type = 'button';
  testBtn.className = 'button button-outline';
  testBtn.textContent = 'Test connection';

  actions.appendChild(saveBtn);
  actions.appendChild(testBtn);
  form.appendChild(actions);

  root.appendChild(form);

  // statusState is the answer of the status call: only setState, which the panel calls, sets it. shownState is the
  // sentence on the line: a Save or a Test sentence shows for a moment over the status answer.
  let statusState = 'checking';
  let shownState = 'checking';
  let currentData = null;

  function show(state) {
    shownState = state;
    showStatus(stateLine, SERVICE_TEXTS[state] ?? SERVICE_TEXTS.checking);
  }

  function setState(state) {
    statusState = state;
    show(state);
  }

  function flash(state, ms) {
    show(state);
    setTimeout(() => { if (shownState === state) show(statusState); }, ms);
  }

  function fillForm(data) {
    currentData = data;
    for (const key of Object.keys(fields)) {
      const input = fields[key];
      if (key === 'api_key') {
        setInputValue(input, '');
        input.placeholder = data?.api_key_set ? 'Leave blank to keep current' : '';
      } else if (switches[key]) {
        switches[key].setState(data?.[key] === true);
      } else {
        setInputValue(input, data?.[key] ?? '');
      }
      clearError(input, document);
    }
  }

  function readForm() {
    const data = {};
    for (const key of Object.keys(fields)) {
      const val = switches[key] ? switches[key].getState() : getInputValue(fields[key]);
      if (val !== null) data[key] = val;
    }
    return data;
  }

  function validateForm(data) {
    let valid = true;
    if (!data.name || data.name.length < 1 || data.name.length > 64) {
      setFieldError(fields.name, 'Name must be 1 to 64 characters', document);
      valid = false;
    }
    if (/[\x00-\x1f\x7f]/.test(data.name)) {
      setFieldError(fields.name, 'Name must not contain control characters', document);
      valid = false;
    }
    if (!data.base_url) {
      setFieldError(fields.base_url, 'Base URL is required', document);
      valid = false;
    } else {
      try {
        const u = new URL(data.base_url);
        if (u.protocol !== 'http:' && u.protocol !== 'https:') {
          setFieldError(fields.base_url, 'URL must be http or https', document);
          valid = false;
        }
      } catch {
        setFieldError(fields.base_url, 'Invalid URL', document);
        valid = false;
      }
    }
    if (data.api_key !== undefined && data.api_key !== null && data.api_key !== '' && (data.api_key.length < 1 || data.api_key.length > 512)) {
      setFieldError(fields.api_key, 'API key must be 1 to 512 characters', document);
      valid = false;
    }
    return valid;
  }

  async function doSave() {
    const data = readForm();
    // The typed key leaves the form on every Save, success or not: no text or attribute keeps it.
    setInputValue(fields.api_key, '');
    if (!validateForm(data)) return;

    setButtonsDisabled([saveBtn, testBtn], true);
    show('saving');

    try {
      const body = {
        name: data.name,
        base_url: data.base_url,
        enabled: data.enabled ?? false,
      };
      if (data.api_key && data.api_key.length > 0) {
        body.api_key = data.api_key;
      }

      const res = await net.saveService(getToken(), body);

      if (res.status === 401 || res.status === 403) {
        onSignedOut();
        show('unknown');
        setButtonsDisabled([saveBtn, testBtn], false);
        return;
      }
      if (res.status === 400) {
        show('save_failed');
        setButtonsDisabled([saveBtn, testBtn], false);
        return;
      }
      if (res.status !== 200) {
        show('save_failed');
        setButtonsDisabled([saveBtn, testBtn], false);
        return;
      }

      fillForm(res.data);
      flash('saved', 1500);
      setButtonsDisabled([saveBtn, testBtn], false);
    } catch {
      show('save_failed');
      setButtonsDisabled([saveBtn, testBtn], false);
    }
  }

  async function doTest() {
    // Test checks the saved row only. With no saved row, or a disabled one, it says so and sends nothing.
    if (currentData?.enabled !== true) {
      show('save_first');
      return;
    }
    setButtonsDisabled([saveBtn, testBtn], true);
    show('testing');

    try {
      const res = await net.testService(getToken());

      if (res.status === 401 || res.status === 403) {
        onSignedOut();
        show('test_failed');
        setButtonsDisabled([saveBtn, testBtn], false);
        return;
      }
      if (res.status !== 200) {
        show('test_failed');
        setButtonsDisabled([saveBtn, testBtn], false);
        return;
      }

      show(res.data.reachable ? 'test_reachable' : 'test_not_reachable');
      setButtonsDisabled([saveBtn, testBtn], false);
    } catch {
      show('test_failed');
      setButtonsDisabled([saveBtn, testBtn], false);
    }
  }

  form.addEventListener('submit', (e) => { e.preventDefault(); return doSave(); });
  testBtn.addEventListener('click', () => doTest());

  return {
    fillForm,
    setState,
    // The saved row fills the form only. The reachability line is set by the status answer alone.
    refresh: async () => {
      const token = getToken();
      if (!token) return;
      try {
        const result = await net.getService(token);
        if (result.status === 401 || result.status === 403) { onSignedOut(); return; }
        if (result.status !== 200) return;
        fillForm(result.data);
      } catch {
        // No saved row could be read: the form keeps what it shows.
      }
    },
    readForm,
    validateForm,
    doSave,
    doTest,
    root,
  };
}
