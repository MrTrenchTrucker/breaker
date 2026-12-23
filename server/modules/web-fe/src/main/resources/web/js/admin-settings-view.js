// Admin settings view: the DOM part of the settings module. Everything is built
// inside the root it is given: no document lookups by id, no window, no browser
// storage. Every piece of text goes in with textContent, so a hostile string ends
// up as literal text and never as markup. A settings toggle needs no confirm: the
// change control sends the new value straight away, and the state it draws is the
// one the server answered, not the one clicked.
import { createAdminSettings, ADMIN_SETTINGS_TEXTS } from './admin-settings.js';
import { createToggle } from './toggle-button.js';

// The rows, in draw order. Each names the state key, the label sentence and
// the flow method its control calls.
const ROWS = [
  { key: 'wrongPwLimit', label: 'wrong_pw_limit_label', set: 'setWrongPwLimit' },
  { key: 'rateLimits', label: 'rate_limits_label', set: 'setRateLimits' },
  { key: 'registrationOpen', label: 'registration_open_label', set: 'setRegistrationOpen' },
];

export function mountAdminSettings(root, { getToken, onSignedOut, net }) {
  const message = document.createElement('div');
  message.className = 'admin-settings-message';
  const rows = {};

  for (const row of ROWS) {
    const box = document.createElement('div');
    box.className = 'admin-settings-row';
    const label = document.createElement('span');
    label.textContent = ADMIN_SETTINGS_TEXTS[row.label];
    // The switch draws On or Off. Before the first answer it draws no text, so the span after it draws the Unknown word.
    const unknown = document.createElement('span');
    unknown.textContent = ADMIN_SETTINGS_TEXTS.unknown_label;
    const control = createToggle(ADMIN_SETTINGS_TEXTS[row.label]);
    let busy = false;
    control.element.addEventListener('click', async () => {
      if (busy) return;
      busy = true;
      // The new value is the opposite of the state drawn at the click. The flow
      // answer, not this click, decides what the control shows.
      const next = !control.getState();
      control.element.disabled = true;
      try {
        const token = getToken();
        if (token === null || token === '') {
          render.showMessage(ADMIN_SETTINGS_TEXTS.no_token);
          return;
        }
        await settings[row.set](next);
      } finally {
        busy = false;
        control.element.disabled = control.getState() === null;
      }
    });
    box.appendChild(label);
    box.appendChild(control.element);
    box.appendChild(unknown);
    root.appendChild(box);
    rows[row.key] = { box, control, unknown };
  }
  root.appendChild(message);

  // A state this load did not get (null or absent) leaves the row unchanged.
  function showStates(states) {
    for (const row of ROWS) {
      const value = states[row.key];
      if (value === null || value === undefined) continue;
      rows[row.key].control.setState(value === true);
      rows[row.key].unknown.textContent = '';
    }
  }

  function showMessage(text) {
    message.textContent = text;
  }

  function showSignedOut() {
    message.textContent = '';
    onSignedOut();
  }

  const render = { showStates, showMessage, showSignedOut };
  const settings = createAdminSettings({ getToken, net, render });

  settings.load();

  return { render, settings, rows };
}
