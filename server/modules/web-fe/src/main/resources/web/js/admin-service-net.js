// The three calls the admin transcription-service view makes to the server's own routes: read and
// set the service, and test the connection. Every call carries the bearer token, no cookies,
// no cache. A GET has no body; a PUT carries a JSON body with name, base_url, enabled and
// optionally api_key; a POST has no body and no Content-Type. The fetch function is passed
// in and called as a plain function. The module never retries, so a failure is the caller's
// to handle.
export function createAdminServiceNet({ baseUrl, fetchFn }) {
  function call(method, path, token, body) {
    const init = {
      method,
      headers: { Authorization: 'Bearer ' + token },
      credentials: 'omit',
      cache: 'no-store',
    };
    if (body !== undefined) {
      init.headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(body);
    }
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

  async function getService(token) {
    const response = await call('GET', '/v1/admin/transcription-service', token);
    return { status: response.status, body: await readBody(response) };
  }

  async function putService(token, settings) {
    const response = await call('PUT', '/v1/admin/transcription-service', token, settings);
    return { status: response.status, body: await readBody(response) };
  }

  async function testService(token) {
    const response = await call('POST', '/v1/admin/test-service', token);
    return { status: response.status, body: await readBody(response) };
  }

  return {
    getService,
    putService,
    testService,
  };
}
