/**
 * Settings view module — pure DOM construction, no storage.
 * mountSettings(root, { setTheme, document, initial }) builds the theme picker UI.
 */

import { SETTINGS_MESSAGES, createSettings } from './settings.js';

export { SETTINGS_MESSAGES };

/**
 * Mount the settings view into the given root element.
 * @param {Element} root — the element to populate
 * @param {Object} deps
 * @param {(value: 'light'|'dark'|null) => void} deps.setTheme — called when user picks a theme
 * @param {Document} deps.document — the page's document (injected, not global)
 * @param {'light'|'dark'|null} [deps.initial] — the theme the page already shows (null = System)
 */
export function mountSettings(root, { setTheme, document, initial = null }) {
  // Clear root
  while (root.firstChild) root.removeChild(root.firstChild);

  // Fieldset with its section title: the legend is drawn in capitals, as the app's section titles are.
  const fieldset = document.createElement('fieldset');
  fieldset.classList.add('settings-section');
  const legend = document.createElement('legend');
  legend.classList.add('settings-title');
  legend.textContent = SETTINGS_MESSAGES.appearance;
  fieldset.appendChild(legend);

  // The three choices sit in one outlined track of equal cells, as the app's segmented row does.
  const actions = document.createElement('div');
  actions.classList.add('actions');
  actions.classList.add('theme-segments');
  fieldset.appendChild(actions);

  // Three buttons: System, Light, Dark
  const options = [
    { value: null, label: SETTINGS_MESSAGES.system },
    { value: 'light', label: SETTINGS_MESSAGES.light },
    { value: 'dark', label: SETTINGS_MESSAGES.dark },
  ];

  const settings = createSettings({ setTheme, initial });

  // The theme in use is the primary button; the other themes take the outline button, never a flat grey one.
  function setLook(btn, isPressed) {
    btn.classList.remove(isPressed ? 'button-outline' : 'button-primary');
    btn.classList.add(isPressed ? 'button-primary' : 'button-outline');
  }

  function updatePressed() {
    buttons.forEach((btn, i) => {
      const isPressed = options[i].value === settings.current();
      btn.setAttribute('aria-pressed', isPressed ? 'true' : 'false');
      setLook(btn, isPressed);
    });
  }

  const buttons = options.map(({ value, label }, i) => {
    const btn = document.createElement('button');
    btn.type = 'button';
    btn.classList.add('theme-btn');
    btn.textContent = label;
    btn.setAttribute('aria-pressed', options[i].value === settings.current() ? 'true' : 'false');
    setLook(btn, options[i].value === settings.current());
    btn.addEventListener('click', () => {
      settings.choose(value);
      updatePressed();
    });
    actions.appendChild(btn);
    return btn;
  });

  // Help text
  const help = document.createElement('p');
  help.classList.add('help-text');
  help.classList.add('settings-help');
  help.textContent = SETTINGS_MESSAGES.help;
  fieldset.appendChild(help);

  // The sign-out sentence sits in its own paragraph after the help text.
  const session = document.createElement('p');
  session.classList.add('help-text');
  session.classList.add('settings-help');
  session.textContent = SETTINGS_MESSAGES.session;
  fieldset.appendChild(session);

  root.appendChild(fieldset);
}
