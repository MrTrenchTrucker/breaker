// Admin transcription-service flow: read the service settings, save them, and test the
// connection. Everything is injected: getToken() -> token string or null; net is the
// service-calls object ({ getService, putService, testService }); render is
// { showForm(state), showMessage(text), showSignedOut() }. No DOM access, no browser
// storage. The token is never kept beyond the one call it is used for, and a rejected
// fetch becomes the network sentence instead of a throw into the view.
import { ADMIN_SETTINGS_TEXTS } from './admin-settings.js';

export const SERVICE_TEXTS = Object.freeze({
  saved: 'Saved.',
  invalid: 'Transcription service settings are not valid.',
  answered: 'The address answered. This does not check your key.',
  did_not_answer: 'The address did not answer.',
  nothing_to_test: 'Add an address and turn it on first.',
  unavailable: 'The server is unavailable. Try again in a moment.',
  too_large: 'The request was too large.',
});

function isObject(value) {
  return value !== null && typeof value === 'object';
}

function stateOf(body) {
  return isObject(body)
    && typeof body.name === 'string'
    && typeof body.base_url === 'string'
    && typeof body.enabled === 'boolean'
    && typeof body.api_key_set === 'boolean'
    ? { name: body.name, baseUrl: body.base_url, enabled: body.enabled, keySet: body.api_key_set }
    : null;
}

export function createAdminService({ getToken, net, render }) {

  async function call(fn, ...args) {
    try {
      return await fn(...args);
    } catch {
      return { status: 0, body: null };
    }
  }

  async function load() {
    const held = getToken();
    if (held === null || held === '') {
      render.showMessage(ADMIN_SETTINGS_TEXTS.no_token);
      return 'no_token';
    }
    const answer = await call(net.getService, held);
    const status = answer.status;
    if (status === 200) {
      const state = stateOf(answer.body);
      if (state === null) {
        render.showMessage(ADMIN_SETTINGS_TEXTS.unknown_status);
        return 'unknown';
      }
      render.showForm(state);
      return 'ok';
    }
    if (status === 401 || status === 403) {
      render.showSignedOut();
      return 'signed_out';
    }
    if (status === 0) {
      render.showMessage(ADMIN_SETTINGS_TEXTS.network_failed);
      return 'network';
    }
    if (status === 503) {
      render.showMessage(SERVICE_TEXTS.unavailable);
      return '503';
    }
    render.showMessage(ADMIN_SETTINGS_TEXTS.unknown_status);
    return String(status);
  }

  async function save(form) {
    const held = getToken();
    if (held === null || held === '') {
      render.showMessage(ADMIN_SETTINGS_TEXTS.no_token);
      return 'no_token';
    }
    const putObject = { name: form.name, base_url: form.baseUrl, enabled: form.enabled };
    if (typeof form.apiKey === 'string' && form.apiKey !== '') {
      putObject.api_key = form.apiKey;
    }
    const answer = await call(net.putService, held, putObject);
    const status = answer.status;
    if (status === 200) {
      const state = stateOf(answer.body);
      if (state === null) {
        render.showMessage(ADMIN_SETTINGS_TEXTS.unknown_status);
        return 'unknown';
      }
      render.showForm(state);
      render.showMessage(SERVICE_TEXTS.saved);
      return 'ok';
    }
    if (status === 400) {
      render.showMessage(SERVICE_TEXTS.invalid);
      return '400';
    }
    if (status === 401 || status === 403) {
      render.showSignedOut();
      return 'signed_out';
    }
    if (status === 0) {
      render.showMessage(ADMIN_SETTINGS_TEXTS.network_failed);
      return 'network';
    }
    if (status === 503) {
      render.showMessage(SERVICE_TEXTS.unavailable);
      return '503';
    }
    if (status === 413) {
      render.showMessage(SERVICE_TEXTS.too_large);
      return '413';
    }
    render.showMessage(ADMIN_SETTINGS_TEXTS.unknown_status);
    return String(status);
  }

  // The configuration is read again right before every test, so a stale screen cannot test the wrong address:
  // the decision is made on the fresh answer, and a failed re-read sends no test at all.
  async function test() {
    const held = getToken();
    if (held === null || held === '') {
      render.showMessage(ADMIN_SETTINGS_TEXTS.no_token);
      return 'no_token';
    }
    const fresh = await call(net.getService, held);
    if (fresh.status === 401 || fresh.status === 403) {
      render.showSignedOut();
      return 'signed_out';
    }
    if (fresh.status === 0) {
      render.showMessage(ADMIN_SETTINGS_TEXTS.network_failed);
      return 'network';
    }
    if (fresh.status === 503) {
      render.showMessage(SERVICE_TEXTS.unavailable);
      return 'unknown';
    }
    const state = fresh.status === 200 ? stateOf(fresh.body) : null;
    if (state === null) {
      render.showMessage(ADMIN_SETTINGS_TEXTS.unknown_status);
      return 'unknown';
    }
    if (state.baseUrl.trim() === '' || state.enabled === false) {
      render.showMessage(SERVICE_TEXTS.nothing_to_test);
      return 'nothing_to_test';
    }
    const answer = await call(net.testService, held);
    const status = answer.status;
    if (status === 200) {
      if (isObject(answer.body) && typeof answer.body.reachable === 'boolean') {
        if (answer.body.reachable === true) {
          render.showMessage(SERVICE_TEXTS.answered);
          return 'answered';
        } else {
          render.showMessage(SERVICE_TEXTS.did_not_answer);
          return 'did_not_answer';
        }
      }
      render.showMessage(ADMIN_SETTINGS_TEXTS.unknown_status);
      return 'unknown';
    }
    if (status === 401 || status === 403) {
      render.showSignedOut();
      return 'signed_out';
    }
    if (status === 0) {
      render.showMessage(ADMIN_SETTINGS_TEXTS.network_failed);
      return 'network';
    }
    if (status === 503) {
      render.showMessage(SERVICE_TEXTS.unavailable);
      return '503';
    }
    render.showMessage(ADMIN_SETTINGS_TEXTS.unknown_status);
    return String(status);
  }

  return { load, save, test };
}
