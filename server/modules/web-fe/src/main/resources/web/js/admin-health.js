// Admin git-tag flow: read the server's own health answer and show its version
// tag. Everything is injected: getToken() -> token string or null; net is the
// health-calls object ({ getHealth }); render is { showTag(tag), showMessage(text) }.
// No DOM access, no browser storage. The token is never kept beyond the one call
// it is used for, and a rejected fetch becomes the network sentence instead of a
// throw into the view.

export const HEALTH_TEXTS = Object.freeze({
  // The tag line the view draws when the answer is a version it can show.
  version_label: 'Server version: ',

  // One fixed sentence per answer the panel cannot show as a tag.
  unreadable: 'The server answered with something this panel could not read.',
  unauthorized: 'A valid sign-in is required to view the server version.',
  forbidden: 'An admin role is required to view the server version.',
  unavailable: 'The server is unavailable. The server version was not shown.',
  network_failed: 'The server could not be reached. Try again in a moment.',
  no_token: 'You are not signed in. Sign in again to view the server version.',
  unknown_status: 'The server answered with a status this panel does not understand.',
});

function isObject(value) {
  return value !== null && typeof value === 'object';
}

// The server's good answer is an object with status "ok" and a string git_tag.
// Anything else is not a tag this module can show.
function tagOf(body) {
  return isObject(body) && body.status === 'ok' && typeof body.git_tag === 'string'
    ? body.git_tag
    : null;
}

export function createAdminHealth({ getToken, net, render }) {
  // A thrown fetch error becomes the network path; net methods are plain functions.
  async function call(fn, ...args) {
    try {
      return await fn(...args);
    } catch {
      return { status: 0, body: null };
    }
  }

  // One fixed sentence per status. A 401 is a fixed sentence here, not a sign-out:
  // this line is read-only, so a dead session draws a message like every other failure.
  function textFor(status) {
    if (status === 401) return HEALTH_TEXTS.unauthorized;
    if (status === 403) return HEALTH_TEXTS.forbidden;
    if (status >= 500 && status < 600) return HEALTH_TEXTS.unavailable;
    if (status === 0) return HEALTH_TEXTS.network_failed;
    return HEALTH_TEXTS.unknown_status;
  }

  async function load() {
    const token = getToken();
    if (token === null || token === '') {
      render.showMessage(HEALTH_TEXTS.no_token);
      return 'no_token';
    }
    const answer = await call(net.getHealth, token);
    const status = answer.status;
    if (status === 200) {
      const tag = tagOf(answer.body);
      if (tag === null) {
        render.showMessage(HEALTH_TEXTS.unreadable);
        return 'unreadable';
      }
      render.showTag(tag);
      return 'ok';
    }
    render.showMessage(textFor(status));
    return status === 0 ? 'network' : String(status);
  }

  return { load };
}