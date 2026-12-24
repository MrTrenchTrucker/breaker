// Admin transcription-service view: a form to configure the transcription service.
// The form has: name, URL, API key (write-only, never echoed), enabled, Save, Test connection and, while a service is
// saved, a button that removes it. A note line says which service is in use and what a Save or a removal does.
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

// The words of the note line, of the causes the connection test names and of the way back to the server's own setting.
export const SERVICE_NOTES = Object.freeze({
  reading: 'Reading the saved settings.',
  read_failed: 'The saved settings could not be read.',
  own: "In use: the server's own setting. Nothing is saved here.",
  saved: 'In use: the service saved here.',
  saved_now: 'In use from now on: the service saved here. The change can take 10 seconds.',
  saved_no_answer: 'Saved, but the service did not pass the test. Dictations sent there can fail, and their audio is then deleted.',
  saved_key_refused: 'Saved, but the service refused the API key. Dictations sent there can fail, and their audio is then deleted.',
  saved_key_missing: 'Saved, but the service wants an API key. Dictations sent there can fail, and their audio is then deleted.',
  not_in_use: 'Saved earlier and not in use. Press Save to use it, or remove it below.',
  not_in_use_off: 'Switch it on first, or Save turns server dictations off.',
  off: 'Switched off. New server dictations are refused. Waiting ones go on when you switch it on again.',
  key_will_drop: 'The saved API key belongs to the old address. Saving removes it. Type a key if the new address needs one.',
  key_dropped: 'The old API key was removed.',
  save_refused: 'The server refused these settings. Check the name and the address.',
  test_off: 'Switched off. Switch it on and save, then test.',
  test_key_refused: 'Connection test: the service refused the API key.',
  test_key_missing: 'Connection test: the service wants an API key.',
  test_setting_unknown: 'Connection test: the server could not read the setting.',
  state_off: 'Transcription service: switched off.',
  remove: "Use the server's own setting",
  remove_ask: 'Remove the service saved here? The server then uses its own setting.',
  remove_ask_key: 'Remove the service saved here and its API key? The server then uses its own setting.',
  remove_ask_off: 'Server dictations are accepted again.',
  remove_yes: 'Remove',
  remove_no: 'Cancel',
  removed: "Removed. In use: the server's own setting. The change can take 10 seconds.",
  remove_failed: 'Could not remove the saved service.',
});

const KEEP_KEY = 'Leave blank to keep current';
const ROW_MEMBERS = Object.freeze(['name', 'base_url', 'api_key_set', 'enabled', 'in_use']);

// What a bad answer of the connection test reads as: the sentence on the state line after Test connection, and the
// sentences of the note after the test that follows a Save.
const CAUSES = Object.freeze({
  not_reachable: { line: 'test_not_reachable', note: ['saved_no_answer'] },
  key_refused: { line: 'test_key_refused', note: ['saved_key_refused'] },
  key_missing: { line: 'test_key_missing', note: ['saved_key_missing'] },
  switched_off: { line: 'test_off', note: ['off'] },
  setting_unknown: { line: 'test_setting_unknown', note: ['saved_now', 'test_setting_unknown'] },
});

const FIELD_SPECS = Object.freeze([
  { key: 'name', label: 'Service name', type: 'text', required: true, maxLength: 64, pattern: '[^\\x00-\\x1f\\x7f]+', placeholder: 'e.g. speaches' },
  { key: 'base_url', label: 'Base URL', type: 'url', required: true, maxLength: 512, placeholder: 'https://example.com', hint: 'Without /v1 at the end. A host name with an underscore (_) does not work.' },
  { key: 'api_key', label: 'API key', type: 'password', required: false, maxLength: 512 },
  { key: 'enabled', label: 'Enabled', type: 'switch', required: false },
]);

// True when both addresses name the same scheme, host and port; the path does not count. A text that is no address
// answers true, because the check of the field speaks about it.
export function sameServer(savedUrl, typedUrl) {
  try {
    return new URL(savedUrl).origin === new URL(typedUrl).origin;
  } catch {
    return true;
  }
}

// The sentences for a row as the server holds it.
function notesOf(row) {
  if (!row?.base_url) return ['own'];
  if (row.in_use === false) return row.enabled === true ? ['not_in_use'] : ['not_in_use', 'not_in_use_off'];
  return [row.enabled === true ? 'saved' : 'off'];
}

function sameRow(one, other) {
  return ROW_MEMBERS.every((member) => one?.[member] === other?.[member]);
}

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
  if (existing) parent.removeChild(existing);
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

export function mountAdminService(root, { getToken, onSignedOut, net, onChanged = () => {} }, document = globalThis.document) {
  clearChildren(root);

  const stateLine = document.createElement('p');
  stateLine.className = 'service-state';
  stateLine.setAttribute('role', 'status');
  stateLine.textContent = SERVICE_TEXTS.checking;
  root.appendChild(stateLine);

  const noteLine = document.createElement('p');
  noteLine.className = 'service-note';
  noteLine.setAttribute('role', 'status');
  noteLine.textContent = SERVICE_NOTES.reading;
  root.appendChild(noteLine);

  const form = document.createElement('form');
  form.className = 'service-form';
  form.setAttribute('novalidate', '');

  const fields = {};
  const switches = {};
  // True once a person set the switch: until then it shows what the form was filled with, and no wish.
  let switchTouched = false;
  for (const spec of FIELD_SPECS) {
    const { wrapper, input, toggle } = createField(spec, document);
    form.appendChild(wrapper);
    fields[spec.key] = input;
    if (spec.hint) {
      const hint = document.createElement('p');
      hint.className = 'service-hint';
      hint.id = input.id + '-hint';
      hint.textContent = spec.hint;
      input.setAttribute('aria-describedby', hint.id);
      form.appendChild(hint);
    }
    if (toggle) {
      switches[spec.key] = toggle;
      // A click flips the drawn state, so the value Save reads is the one the user drew.
      input.addEventListener('click', () => {
        switchTouched = true;
        toggle.setState(toggle.getState() !== true);
      });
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

  // The way back: empty while nothing is saved, one button while a service is saved, two while the question is open.
  const wayBack = document.createElement('div');
  wayBack.className = 'actions service-way-back';
  root.appendChild(wayBack);

  // statusState is the answer of the status call: only setState, which the panel calls, sets it. shownState is the
  // sentence on the line: a Save or a Test sentence shows for a moment over the status answer.
  let statusState = 'checking';
  let shownState = 'checking';
  // The row as the server gave it, null until the first answer.
  let currentData = null;
  let readFailed = false;
  // The sentences of the note while no question and no warning takes their place.
  let said = ['reading'];
  let asking = false;
  // True while a Save or a removal runs: no other change can start beside it.
  let busy = false;
  // Goes up with each change of the saved row, so an answer to an earlier question writes nothing.
  let changes = 0;
  // Goes up with each Test connection, so an earlier one does not free the buttons of a later one.
  let tests = 0;

  function show(state) {
    shownState = state;
    showStatus(stateLine, SERVICE_TEXTS[state] ?? SERVICE_NOTES[state] ?? SERVICE_TEXTS.checking);
  }

  // A status answer takes the line only from the status answer before it, so it never replaces a test answer.
  function setState(state) {
    const onLine = shownState === statusState;
    statusState = state;
    if (onLine) show(state);
  }

  // The status answer that follows speaks of the changed service, so it is asked for when the Saved sentence ends. A page
  // that closes in between asks nothing.
  function flashSaved(ms) {
    show('saved');
    setTimeout(() => {
      if (root.firstChild !== stateLine) return;
      if (shownState === 'saved') show(statusState);
      onChanged();
    }, ms);
  }

  // The server drops a saved key when the address names another server and no key comes with it.
  function keyWillDrop(data = readForm()) {
    return currentData?.api_key_set === true && data.api_key === undefined
      && !sameServer(currentData.base_url, data.base_url ?? '');
  }

  function setBusy(next) {
    busy = next;
    setButtonsDisabled([saveBtn, testBtn, ...wayBack.children], next);
  }

  function questionNotes() {
    const keys = [currentData?.api_key_set === true ? 'remove_ask_key' : 'remove_ask'];
    if (currentData?.enabled !== true && currentData?.in_use !== false) keys.push('remove_ask_off');
    return keys;
  }

  function drawNote() {
    const drops = keyWillDrop();
    fields.api_key.placeholder = currentData?.api_key_set === true && !drops ? KEEP_KEY : '';
    const usual = drops ? ['key_will_drop'] : said;
    const text = (asking ? questionNotes() : usual).map((key) => SERVICE_NOTES[key] ?? SERVICE_TEXTS[key]).join(' ');
    // A live line is spoken at each write, so the same words are not written twice.
    if (noteLine.textContent !== text) noteLine.textContent = text;
  }

  function say(keys) {
    said = keys;
    drawNote();
  }

  function addWayBackButton(look, words, onClick) {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'button ' + look;
    button.textContent = words;
    button.addEventListener('click', onClick);
    setButtonsDisabled([button], busy);
    wayBack.appendChild(button);
    return button;
  }

  // Draws the buttons that fit the row and the question, and answers the one the focus goes to.
  function drawWayBack() {
    clearChildren(wayBack);
    if (asking) {
      addWayBackButton('button-danger', SERVICE_NOTES.remove_yes, () => doRemove());
      return addWayBackButton('button-outline', SERVICE_NOTES.remove_no, () => setAsking(false)?.focus());
    }
    if (!currentData?.base_url) return null;
    return addWayBackButton('button-outline', SERVICE_NOTES.remove, () => setAsking(true)?.focus());
  }

  function setAsking(next) {
    asking = next;
    const button = drawWayBack();
    drawNote();
    return button;
  }

  // Takes a row as the server holds it, for the note and the buttons. The typing in the form stays.
  function takeRow(row) {
    currentData = row;
    readFailed = false;
    said = notesOf(row);
    setAsking(false);
  }

  // The saved row is not known: no sentence and no button speaks of one.
  function forgetRow() {
    changes += 1;
    takeRow(null);
    readFailed = true;
    say(['read_failed']);
  }

  function fillForm(data) {
    switchTouched = false;
    for (const key of Object.keys(fields)) {
      const input = fields[key];
      if (key === 'api_key') {
        setInputValue(input, '');
      } else if (switches[key]) {
        switches[key].setState(data?.[key] === true);
      } else {
        setInputValue(input, data?.[key] ?? '');
      }
      clearError(input, document);
    }
    takeRow(data);
  }

  function readForm() {
    const data = {};
    for (const key of Object.keys(fields)) {
      const val = switches[key] ? switches[key].getState() : getInputValue(fields[key]);
      if (val !== null) data[key] = val;
    }
    return data;
  }

  // True while the form holds something the server does not have.
  function isEdited() {
    const typed = readForm();
    return typed.api_key !== undefined
      || typed.enabled !== (currentData?.enabled === true)
      || ['name', 'base_url'].some((key) => (typed[key] ?? '') !== String(currentData?.[key] ?? '').trim());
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
    // The key travels in a request header, which carries visible ASCII only.
    if (/[^\x21-\x7e]/.test(data.api_key ?? '')) {
      setFieldError(fields.api_key, 'API key must be plain letters, digits and signs without spaces', document);
      valid = false;
    }
    return valid;
  }

  // One read of the saved row: { status, data }, or null when no answer came. A dead session signs out.
  async function readRow() {
    let result = null;
    try {
      result = await net.getService(getToken());
    } catch {
      result = null;
    }
    if (result?.status === 401 || result?.status === 403) onSignedOut();
    return result;
  }

  function endFailedSave(state) {
    show(state);
    setBusy(false);
    drawNote();
  }

  async function endGoodSave(row) {
    const dropped = currentData?.api_key_set === true && row?.api_key_set !== true ? ['key_dropped'] : [];
    const on = row?.enabled === true;
    changes += 1;
    fillForm(row);
    say([on ? 'saved_now' : 'off', ...dropped]);
    flashSaved(1500);
    setBusy(false);
    if (on) await testAfterSave(dropped);
  }

  // No answer, or a server error, does not say whether the row was saved, so the row is read once. A row that held the
  // same name, address and switch before cannot show whether a new key arrived, so that Save counts as failed.
  async function endLostSave(body) {
    const holds = (row) => ['name', 'base_url', 'enabled'].every((key) => row?.[key] === body[key]) && row.in_use !== false;
    const result = await readRow();
    if (result?.status === 200) {
      const row = result.data;
      if (holds(row) && (body.api_key === undefined || (row.api_key_set === true && !holds(currentData)))) {
        await endGoodSave(row);
        return;
      }
      changes += 1;
      takeRow(row);
    } else {
      forgetRow();
    }
    endFailedSave('save_failed');
  }

  async function doSave() {
    const data = readForm();
    const warned = noteLine.textContent === SERVICE_NOTES.key_will_drop;
    if (asking) setAsking(false);
    // The typed key leaves the form on every Save, success or not: no text or attribute keeps it.
    setInputValue(fields.api_key, '');
    for (const key of Object.keys(fields)) clearError(fields[key], document);
    if (!validateForm(data)) {
      drawNote();
      return;
    }
    setBusy(true);
    // Only the saved row tells whether a key is lost with this Save, so nothing is sent while the row is not known.
    if (currentData === null) {
      const result = await readRow();
      if (result?.status !== 200) {
        forgetRow();
        endFailedSave('read_failed');
        return;
      }
      const row = result.data;
      takeRow(row);
      // An untouched switch of an unread form is off whatever the row says, and sending it would switch the service off.
      if (row?.base_url && !switchTouched && (row.enabled === true) !== data.enabled) {
        switches.enabled.setState(row.enabled === true);
        endFailedSave('save_failed');
        return;
      }
    }
    // The warning comes before the Save that drops the key, never after it.
    if (keyWillDrop(data) && !warned) {
      endFailedSave(statusState);
      return;
    }
    show('saving');

    const body = {
      name: data.name,
      base_url: data.base_url,
      enabled: data.enabled ?? false,
    };
    if (data.api_key && data.api_key.length > 0) {
      body.api_key = data.api_key;
    }

    let res;
    try {
      res = await net.saveService(getToken(), body);
    } catch {
      await endLostSave(body);
      return;
    }
    if (res.status >= 500) {
      await endLostSave(body);
      return;
    }
    if (res.status === 401 || res.status === 403) {
      onSignedOut();
      endFailedSave('unknown');
      return;
    }
    if (res.status !== 200) {
      endFailedSave('save_failed');
      if (res.status === 400) setFieldError(fields.base_url, SERVICE_NOTES.save_refused, document);
      return;
    }
    await endGoodSave(res.data);
  }

  function causeOf(data) {
    const state = data?.state;
    if (state === 'key_refused') return currentData?.api_key_set === true ? CAUSES.key_refused : CAUSES.key_missing;
    return state === 'switched_off' || state === 'setting_unknown' ? CAUSES[state] : CAUSES.not_reachable;
  }

  // A wrong address is right in form, so the Save is taken and only a test shows that dictations are lost there.
  async function testAfterSave(dropped) {
    const mine = changes;
    let res = null;
    try {
      res = await net.testService(getToken());
    } catch {
      res = null;
    }
    if (mine !== changes) return;
    if (res?.status === 401 || res?.status === 403) {
      onSignedOut();
      return;
    }
    if (res?.status !== 200) say(['saved_now', 'test_failed', ...dropped]);
    else if (!res.data?.reachable) say([...causeOf(res.data).note, ...dropped]);
  }

  async function doTest() {
    // The server tests the service in use. Edits, a row that is not in use and a row that is off are not that service,
    // so the line says so and nothing is sent. With nothing saved the server's own setting is tested.
    if (currentData === null) {
      show(readFailed ? 'read_failed' : 'save_first');
      return;
    }
    if (isEdited() || currentData.in_use === false) {
      show('save_first');
      return;
    }
    if (currentData.base_url && currentData.enabled !== true) {
      show('test_off');
      return;
    }
    setButtonsDisabled([saveBtn, testBtn], true);
    show('testing');
    const mine = changes;
    tests += 1;
    const run = tests;
    let res = null;
    try {
      res = await net.testService(getToken());
    } catch {
      res = null;
    }
    // The answer speaks of the service that was in use when the test began.
    if (mine !== changes) {
      if (run === tests) {
        if (shownState === 'testing') show(statusState);
        setButtonsDisabled([saveBtn, testBtn], busy);
      }
      return;
    }
    if (res?.status === 401 || res?.status === 403) onSignedOut();
    if (res?.status !== 200) show('test_failed');
    else show(res.data?.reachable ? 'test_reachable' : causeOf(res.data).line);
    setButtonsDisabled([saveBtn, testBtn], busy);
  }

  async function doRemove() {
    setBusy(true);
    let res = null;
    try {
      res = await net.removeService(getToken());
    } catch {
      res = null;
    }
    setBusy(false);
    if (res?.status === 401 || res?.status === 403) {
      setAsking(false);
      onSignedOut();
      return;
    }
    if (res?.status !== 200) {
      // No answer does not mean that the row is there, so the row is read again and the note follows it.
      said = currentData?.base_url ? ['remove_failed', ...notesOf(currentData)] : notesOf(currentData);
      const button = setAsking(false);
      await refresh(true);
      (button !== null && wayBack.firstChild === button ? button : fields.name).focus();
      if (!currentData?.base_url) showStatusAgain();
      return;
    }
    changes += 1;
    fillForm(res.data);
    say(['removed']);
    // The pressed button is gone, so the focus goes to the first field.
    fields.name.focus();
    showStatusAgain();
  }

  // After a removal: a test answer on the line speaks of the removed service, and so does the status answer.
  function showStatusAgain() {
    show(statusState);
    onChanged();
  }

  // Reads the saved row. The form and the note change only when the row is another one, and unsaved typing stays unless
  // force is true. The reachability line is set by the status answer alone.
  async function refresh(force = false) {
    if (!getToken()) return;
    const mine = changes;
    const result = await readRow();
    if (mine !== changes || result?.status === 401 || result?.status === 403) return;
    if (result?.status !== 200) {
      // The form keeps what it shows; only a page that knows no row says so.
      if (currentData === null) forgetRow();
      return;
    }
    if (currentData !== null && (sameRow(result.data, currentData) || (isEdited() && !force))) return;
    changes += 1;
    fillForm(result.data);
  }

  form.addEventListener('submit', (e) => { e.preventDefault(); return doSave(); });
  testBtn.addEventListener('click', () => doTest());
  fields.base_url.addEventListener('input', () => drawNote());
  fields.api_key.addEventListener('input', () => drawNote());

  return {
    fillForm,
    setState,
    refresh: () => refresh(),
    readForm,
    validateForm,
    doSave,
    doTest,
    root,
  };
}
