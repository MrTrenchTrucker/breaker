// The one call the admin git-tag view makes to the server's own route: a single
// GET /v1/admin/health with the admin bearer token. Every call carries the token,
// no cookies, no cache. A GET has no body. The fetch function is passed in and
// called as a plain function. The module never retries, so a failure is the
// caller's to handle. The answer is returned raw: the status and the parsed body,
// or a null body when the text is not JSON.
export function createAdminHealthNet({ baseUrl, fetchFn }) {
  function call(method, path, token) {
    const init = {
      method,
      headers: { Authorization: 'Bearer ' + token },
      credentials: 'omit',
      cache: 'no-store',
    };
    return fetchFn(`${baseUrl}${path}`, init);
  }

  // The parsed answer, or null when the text is not JSON.
  async function readBody(response) {
    try {
      return await response.json();
    } catch {
      return null;
    }
  }

  async function getHealth(token) {
    const response = await call('GET', '/v1/admin/health', token);
    return { status: response.status, body: await readBody(response) };
  }

  return { getHealth };
}