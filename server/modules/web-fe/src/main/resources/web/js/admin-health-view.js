// Admin git-tag view: the DOM part of the git-tag module. Everything is built
// inside the root it is given: no document lookups by id, no window, no browser
// storage. The one line goes in with textContent, so a hostile string ends up as
// literal text and never as markup. The tag is what the server answered, and the
// line shows the version or one fixed sentence, never both.
import { createAdminHealth, HEALTH_TEXTS } from './admin-health.js';

export function mountAdminHealth(root, { getToken, net }) {
  const line = document.createElement('div');
  line.className = 'admin-health-line';
  root.appendChild(line);

  function showTag(tag) {
    line.textContent = HEALTH_TEXTS.version_label + tag;
  }

  function showMessage(text) {
    line.textContent = text;
  }

  const render = { showTag, showMessage };
  const health = createAdminHealth({ getToken, net, render });

  // The tag is read after the root is built, so the line exists before the first
  // answer lands and a slow answer never delays the mount.
  queueMicrotask(() => health.load());

  return { render, health, line };
}
