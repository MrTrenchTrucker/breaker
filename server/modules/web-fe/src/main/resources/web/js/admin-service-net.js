// Network helpers for the admin transcription service view.
// All calls include the Bearer token. No logging of key material.

export function createAdminServiceNet({ baseUrl = '', fetchFn }) {
  function authHeaders(token) {
    return { Authorization: 'Bearer ' + token };
  }

  return {
    async getService(token) {
      const res = await fetchFn(baseUrl + '/v1/admin/transcription-service', {
        method: 'GET',
        headers: authHeaders(token),
      });
      if (res.status === 401 || res.status === 403 || res.status === 503) {
        return { status: res.status, data: null };
      }
      if (res.status !== 200) {
        return { status: res.status, data: null };
      }
      const data = await res.json();
      return { status: res.status, data };
    },

    async saveService(token, body) {
      const res = await fetchFn(baseUrl + '/v1/admin/transcription-service', {
        method: 'PUT',
        headers: { ...authHeaders(token), 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      });
      if (res.status === 401 || res.status === 403 || res.status === 503) {
        return { status: res.status, data: null };
      }
      if (res.status !== 200) {
        return { status: res.status, data: null };
      }
      const data = await res.json();
      return { status: res.status, data };
    },

    async removeService(token) {
      const res = await fetchFn(baseUrl + '/v1/admin/transcription-service', {
        method: 'DELETE',
        headers: authHeaders(token),
      });
      if (res.status !== 200) {
        return { status: res.status, data: null };
      }
      const data = await res.json();
      return { status: res.status, data };
    },

    async testService(token) {
      const res = await fetchFn(baseUrl + '/v1/admin/test-service', {
        method: 'POST',
        headers: authHeaders(token),
      });
      if (res.status === 401 || res.status === 403 || res.status === 503) {
        return { status: res.status, data: null };
      }
      if (res.status !== 200) {
        return { status: res.status, data: null };
      }
      const data = await res.json();
      return { status: res.status, data };
    },
  };
}
