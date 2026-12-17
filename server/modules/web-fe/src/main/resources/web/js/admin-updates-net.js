/**
 * admin-updates-net.js
 * Net module for the app-updates admin card.
 * Reads the PUBLIC manifest GET /v1/updates/latest.json (no token, no body).
 */
export function createAdminUpdatesNet({ baseUrl, fetchFn }) {
  /**
   * Fetches the latest app update manifest.
   * @returns {Promise<{status: number, body: object|null}>} status and parsed JSON body (null if not JSON)
   */
  async function getLatest() {
    const url = baseUrl + '/v1/updates/latest.json';
    const response = await fetchFn(url, {
      method: 'GET',
      headers: {},
      credentials: 'omit',
      cache: 'no-store',
    });
    let body = null;
    try {
      body = await response.json();
    } catch (_) {
      body = null;
    }
    return { status: response.status, body };
  }

  return { getLatest };
}
