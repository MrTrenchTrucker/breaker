// Admin panel: mounts the six built admin views (users, agent tokens, store, settings, transcription service, app-updates) into their roots and
// draws the service status lines (ADR-044 point 4) from one GET /v1/status. The views and the status modules hold
// the logic; this file only wires them. The DOM is built with document.createElement and textContent; there are no
// lookups by id and no window. The status memory (when this browser first saw a service down) is passed in and
// handed back, so it lives only as long as the page's session.
import { mountAdminUsers } from './admin-users-view.js';
import { createAdminUsersNet } from './admin-users-net.js';
import { mountAdminTokens } from './admin-tokens-view.js';
import { createAdminTokensNet } from './admin-tokens-net.js';
import { mountAdminStore } from './admin-store-view.js';
import { createAdminStoreNet } from './admin-store-net.js';
import { mountAdminSettings } from './admin-settings-view.js';
import { createAdminSettingsNet } from './admin-settings-net.js';
import { mountAdminHealth } from './admin-health-view.js';
import { createAdminHealthNet } from './admin-health-net.js';
import { mountAdminService } from './admin-service-view.js';
import { createAdminServiceNet } from './admin-service-net.js';
import { mountAdminUpdates } from './admin-updates-view.js';
import { createAdminUpdatesNet } from './admin-updates-net.js';
import { createStatusNet } from './status-net.js';
import { SPEECH_SERVICE, nextBanner, parseStatus } from './status-banner.js';
import { withTimeout } from './fetch-timeout.js';

export const PANEL_MESSAGES = Object.freeze({
  all_up: 'Every service is up.',
  unknown: 'The service status could not be read.',
});

function defaultMounts() {
  return { users: mountAdminUsers, tokens: mountAdminTokens, store: mountAdminStore, settings: mountAdminSettings, service: mountAdminService, updates: mountAdminUpdates };
}

// The transcription line follows the whisper-server entry (down, or absent when the server does not list it) and, behind
// it, the speech service the dictations are sent to: up, down or switched off.
function serviceStateOf(parsed) {
  const row = parsed.services.find((service) => service.name === 'whisper-server');
  if (row === undefined) return 'absent';
  if (!row.up) return 'down';
  const speech = parsed.services.find((service) => service.name === SPEECH_SERVICE);
  if (speech === undefined || speech.up) return 'up';
  return speech.reason === 'switched_off' ? 'state_off' : 'down';
}

// roots: { status, users, tokens, store, settings, gitTag, service, updates }. Answers { refreshStatus } and the memory through onMemory.
export function mountAdminPanel(roots, {
  getToken, onSignedOut, fetchFn, format, now, memory = null, onMemory = () => {}, mounts = defaultMounts(), ownUsername = null, copy = null,
}) {
  const net = { baseUrl: '', fetchFn };
  // The users view has no time limit on its calls: a reset must not be cut off. The list of names for the token owner
  // and the store pick has one, so a server that never answers ends in the box to type the name.
  const usersNet = createAdminUsersNet(net);
  const listNet = createAdminUsersNet({ baseUrl: '', fetchFn: (url, init) => fetchFn(url, withTimeout(init)) });
  // A deleted account leaves the token rows, the owner list of the token form and the list of the store pick at once.
  const onDeleted = () => { tokensView?.flow?.load?.(); tokensView?.reloadUsers?.(); storeView?.reloadUsers?.(); };
  mounts.users(roots.users, { getToken, onSignedOut, net: usersNet, ownUsername, copy, server: net, onDeleted });
  const tokensView = mounts.tokens(roots.tokens, {
    getToken, onSignedOut, net: createAdminTokensNet(net), format, copy, listUsers: listNet.listUsers, now,
  });
  const storeView = mounts.store(roots.store, { getToken, onSignedOut, net: createAdminStoreNet(net), listUsers: listNet.listUsers });
  mounts.settings(roots.settings, { getToken, onSignedOut, net: createAdminSettingsNet(net) });
  const serviceView = mounts.service(roots.service, { getToken, onSignedOut, net: createAdminServiceNet(net), onChanged: () => refreshStatus() });
  mounts.updates(roots.updates, { net: createAdminUpdatesNet(net), onSignedOut });
  mountAdminHealth(roots.gitTag, { getToken, net: createAdminHealthNet(net) });

  const statusNet = createStatusNet(net);
  let seen = memory;

  function draw(lines) {
    while (roots.status.firstChild !== null) roots.status.removeChild(roots.status.firstChild);
    for (const text of lines) {
      const line = document.createElement('p');
      line.textContent = text;
      roots.status.appendChild(line);
    }
  }

  async function refreshSaved() {
    if (typeof serviceView.refresh === 'function') await serviceView.refresh();
  }

  async function showUnknown() {
    serviceView.setState('unknown');
    draw([PANEL_MESSAGES.unknown]);
    await refreshSaved();
    return 'unknown';
  }

  // One status call. A 401 or 403 is a dead session; any other answer that is not understood says so in one line.
  // Every path that reads no known answer leaves the transcription line on its checking sentence. The saved service is
  // read also when the status answer is not understood: an empty form would look like nothing saved.
  async function refreshStatus() {
    const token = getToken();
    if (token === null || token === '') {
      serviceView.setState('unknown');
      return 'signed_out';
    }
    let answer;
    try {
      answer = await statusNet.getStatus(token);
    } catch {
      return showUnknown();
    }
    if (answer.status === 401 || answer.status === 403) {
      serviceView.setState('unknown');
      onSignedOut();
      return 'signed_out';
    }
    const parsed = parseStatus(answer);
    if (parsed.known !== true) return showUnknown();
    serviceView.setState(serviceStateOf(parsed));
    await refreshSaved();
    const next = nextBanner(seen, parsed, now());
    seen = next.memory;
    onMemory(seen);
    draw(next.lines.length === 0 ? [PANEL_MESSAGES.all_up] : next.lines);
    return next.lines.length === 0 ? 'up' : 'down';
  }

  return { refreshStatus };
}
