// Record conversion, upload side. The one call the
// conversion makes to the server's sync route: POST /v1/sync with the bearer
// token, Content-Type application/json, no cookies and no cache. The body is
// exactly {client_id, key_version, encrypted}; resave is never sent. The answer
// maps to one fixed outcome: a 204 with no body answers CONFIRMED; a 429 answers
// a frozen { outcome: 'RATE_LIMITED', retryAfter } object, where retryAfter is the
// Retry-After header as whole seconds of at least one, or null when it is absent
// or unusable; every other status, a body that is present but not JSON, or a
// thrown fetch answers FAILED. With tellRefusals on (off by default), a 5xx answers
// SERVER_ERROR and every other status but 204, 401, 403 and 429 answers REFUSED.
// No token answers FAILED and nothing is sent. fetchFn and getToken are injected
// and called as plain functions. No DOM, no storage, no message text.

import { withTimeout } from './fetch-timeout.js';

// Reads the Retry-After header of a response as whole seconds of at least one.
// Answers null when the header is absent, unreadable, or not plain digits.
function retryAfterSeconds(response) {
  let raw;
  try {
    raw = response.headers.get('Retry-After');
  } catch {
    return null;
  }
  if (typeof raw !== 'string') return null;
  const digits = raw.trim();
  if (!/^[0-9]+$/.test(digits)) return null;
  const seconds = Number(digits);
  return seconds >= 1 ? seconds : null;
}

// The statuses that say nothing against the record: it is stored, or the session has ended. A 429 is read first.
const NO_REFUSALS = Object.freeze([204, 401, 403]);

// What a status says about the record: SERVER_ERROR, REFUSED, or null when it is no refusal or no status at all.
function refusalOf(status) {
  if (!Number.isInteger(status) || status < 100 || NO_REFUSALS.includes(status)) return null;
  return status >= 500 && status <= 599 ? 'SERVER_ERROR' : 'REFUSED';
}

export function createRecordUpload({ baseUrl, fetchFn, getToken, tellRefusals = false }) {
  return async function uploadRecord(clientId, keyVersion, encrypted) {
    let token;
    try {
      token = getToken();
    } catch {
      return 'FAILED';
    }
    if (token === null || token === undefined || token === '') return 'FAILED';

    let response;
    try {
      response = await fetchFn(`${baseUrl}/v1/sync`, withTimeout({
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: 'Bearer ' + token,
        },
        credentials: 'omit',
        cache: 'no-store',
        body: JSON.stringify({
          client_id: clientId,
          key_version: keyVersion,
          encrypted,
        }),
      }));
    } catch {
      return 'FAILED';
    }
    if (response === null || typeof response !== 'object') return 'FAILED';

    // A 429 answers the rate-limited object. Its body is not read.
    if (response.status === 429) {
      return Object.freeze({ outcome: 'RATE_LIMITED', retryAfter: retryAfterSeconds(response) });
    }

    const refusal = tellRefusals ? refusalOf(response.status) : null;
    if (refusal !== null) return refusal;

    // A 204 carries no body (sync-api answers 204 No Content). Read it as text:
    // an empty body is the no-content form, and a body that is present but is
    // not JSON is a failure.
    let text;
    try {
      text = await response.text();
    } catch {
      return 'FAILED';
    }
    if (response.status !== 204) return 'FAILED';
    if (text !== '') {
      try {
        JSON.parse(text);
      } catch {
        return 'FAILED';
      }
    }
    return 'CONFIRMED';
  };
}
