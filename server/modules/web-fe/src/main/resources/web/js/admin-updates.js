/**
 * admin-updates.js
 * Logic module for the "App updates" admin card.
 * Flow: check() -> busy line, then result or error message.
 * Words are EXACT from the ruling (ref/RULING_NEMO_WEBADMIN_20261216.md).
 */

import { HEALTH_TEXTS } from './admin-health.js';
import { ADMIN_SETTINGS_TEXTS } from './admin-settings.js';

const UPDATES_TEXTS = Object.freeze({
  heading: 'App updates',
  button: 'Check now',
  busy: 'Checking for an update.',
  result_version: 'Latest app version: <version> (build <version_code>).',
  result_notes: 'Release notes:',
  not_found: 'No app release is published on this server.',
  unavailable: 'The server is unavailable. Try again in a moment.',
  // network_failed, unknown_status, unreadable reused from admin-settings/admin-health
});

export { UPDATES_TEXTS };

function buildVersionLine(version, version_code) {
  return `Latest app version: ${version} (build ${version_code}).`;
}

export function createAdminUpdates({ net, render }) {
  /**
   * Checks for app updates by fetching the public manifest.
   * @returns {Promise<string>} outcome: 'ok' | '404' | '503' | 'unreadable' | 'network' | 'unknown'
   */
  async function check() {
    render.showBusy(UPDATES_TEXTS.busy);

    let answer;
    try {
      answer = await net.getLatest();
    } catch (e) {
      render.showMessage(ADMIN_SETTINGS_TEXTS.network_failed);
      return 'network';
    }

    const { status, body } = answer;

    if (status === 404) {
      render.showMessage(UPDATES_TEXTS.not_found);
      return '404';
    }

    if (status === 503) {
      render.showMessage(UPDATES_TEXTS.unavailable);
      return '503';
    }

    if (status !== 200) {
      render.showMessage(ADMIN_SETTINGS_TEXTS.unknown_status);
      return String(status);
    }

    // Validate body: must be object with non-empty string version, integer version_code >= 0, string notes
    if (!body || typeof body !== 'object') {
      render.showMessage(HEALTH_TEXTS.unreadable);
      return 'unreadable';
    }

    const { version, version_code, notes } = body;

    if (typeof version !== 'string' || version.length === 0) {
      render.showMessage(HEALTH_TEXTS.unreadable);
      return 'unreadable';
    }

    if (!Number.isInteger(version_code) || version_code < 0) {
      render.showMessage(HEALTH_TEXTS.unreadable);
      return 'unreadable';
    }

    if (typeof notes !== 'string') {
      render.showMessage(HEALTH_TEXTS.unreadable);
      return 'unreadable';
    }

    // Success: show result
    const versionLine = buildVersionLine(version, version_code);
    render.showResult(versionLine, notes);

    return 'ok';
  }

  return { check, buildVersionLine };
}
