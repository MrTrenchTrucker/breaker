/**
 * Settings flow module — pure logic, no DOM, no storage.
 * createSettings({ setTheme, initial }) returns { choose, current }
 */

// Frozen messages object — exact words used by the view
export const SETTINGS_MESSAGES = Object.freeze({
  system: 'System',
  light: 'Light',
  dark: 'Dark',
  appearance: 'Appearance',
  help: 'System matches your device\'s light or dark setting. Your choice lasts until you close this page.',
  session: 'Signing out ends this browser\'s session and removes what the browser stored.',
});

/**
 * Create the settings controller.
 * @param {Object} deps
 * @param {(value: 'light'|'dark'|null) => void} deps.setTheme — called with the chosen theme value
 * @param {'light'|'dark'|null} [deps.initial] — the theme the page already shows; anything else counts as the System setting
 * @returns {{ choose: (value: 'light'|'dark'|null) => void, current: () => 'light'|'dark'|null }}
 */
export function createSettings({ setTheme, initial = null }) {
  let currentValue = initial === 'light' || initial === 'dark' ? initial : null;
  let hasChosen = false;

  function choose(value) {
    // On first choose, always call setTheme to establish initial state explicitly
    // On subsequent chooses, only call if value actually changed
    if (!hasChosen || value !== currentValue) {
      currentValue = value;
      hasChosen = true;
      setTheme(value);
    }
  }

  function current() {
    return currentValue;
  }

  return { choose, current };
}
