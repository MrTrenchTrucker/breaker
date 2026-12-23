// The one call the reset page makes to the server's own route: POST /v1/auth/complete-reset with the
// six contract members, no cookies, no cache and no stored answer. The fetch function and the base URL
// are passed in, and the fetch function is called as a plain function. Every answer, named or not, is
// one fixed message from MESSAGES; a thrown or rejecting fetch is the network one. The refused message
// is the server's own fixed sentence and never says which of username or code was wrong. No password
// or reset-code text ever appears in a message. This file touches no page and keeps no state.
import { encodeBase64Padded } from './signin-link.js';

export const MESSAGES = Object.freeze({
  refused: 'Invalid username or reset code',
  bad_request: 'The reset was not accepted, so nothing was changed.',
  rate_limited: 'Too many attempts, so nothing was changed. Try again later.',
  unavailable: 'The service is unavailable, so nothing was changed. Try again later.',
  forbidden: 'This request is not allowed here, so nothing was changed.',
  unknown: 'The server answered in a way this page does not understand.',
  network: 'The connection failed, so nothing was changed.',
});

const COMPLETE_RESET_PATH = '/v1/auth/complete-reset';
const JSON_TYPE = 'application/json';
const USERNAME_RE = /^[A-Za-z0-9._-]{1,64}$/;
const SALT_BYTES = 16;
const VERIFIER_BYTES = 32;
const MEMORY_KIB = [65536, 262144];
const ITERATIONS = [3, 10];
const PARALLELISM = [1, 4];
const KDF_VERSION = 1;

function failure(code) {
  return { ok: false, code, message: MESSAGES[code] };
}

function isBytes(value, length) {
  return value instanceof Uint8Array && value.length === length;
}

function isObject(value) {
  return value !== null && typeof value === 'object';
}

function inRange(value, [low, high]) {
  return Number.isInteger(value) && value >= low && value <= high;
}

// Every check runs before any request. A member set the server would refuse is refused here first,
// with the same one sentence, and nothing is sent.
function validMembers(members) {
  if (!isObject(members)) return false;
  if (typeof members.username !== 'string' || !USERNAME_RE.test(members.username)) return false;
  if (typeof members.resetCode !== 'string' || members.resetCode === '') return false;
  if (!isBytes(members.salt, SALT_BYTES)) return false;
  if (!isObject(members.kdfParams)) return false;
  if (!inRange(members.kdfParams.memory_kib, MEMORY_KIB)
    || !inRange(members.kdfParams.iterations, ITERATIONS)
    || !inRange(members.kdfParams.parallelism, PARALLELISM)) return false;
  if (members.kdfVersion !== KDF_VERSION) return false;
  if (!isBytes(members.verifier, VERIFIER_BYTES)) return false;
  return true;
}

export function createResetNet({ baseUrl, fetchFn, getBrowserLabel = null }) {
  async function readBody(response) {
    try {
      return await response.json();
    } catch {
      return null;
    }
  }

  async function completeReset(members) {
    if (!validMembers(members)) return failure('bad_request');

    // The six contract members plus device_name when a label function is provided, each once, snake_case on the wire.
    const body = {
      username: members.username,
      reset_code: members.resetCode,
      salt: encodeBase64Padded(members.salt),
      kdf_params: {
        memory_kib: members.kdfParams.memory_kib,
        iterations: members.kdfParams.iterations,
        parallelism: members.kdfParams.parallelism,
      },
      kdf_version: members.kdfVersion,
      auth_verifier: encodeBase64Padded(members.verifier),
    };

    // Add device_name only when a label function is provided and returns non-empty
    if (getBrowserLabel !== null) {
      const label = getBrowserLabel();
      if (label && label.length > 0) {
        body.device_name = label;
      }
    }

    let response;
    try {
      response = await fetchFn(baseUrl + COMPLETE_RESET_PATH, {
        method: 'POST',
        headers: { 'Content-Type': JSON_TYPE },
        credentials: 'omit',
        cache: 'no-store',
        body: JSON.stringify(body),
      });
    } catch {
      return failure('network');
    }
    if (!isObject(response)) return failure('unknown');

    const status = response.status;
    const answer = await readBody(response);
    if (status === 401) return failure('refused');
    if (status === 400) return failure('bad_request');
    if (status === 403) return failure('forbidden');
    if (status === 429) return failure('rate_limited');
    if (status === 503) return failure('unavailable');
    if (status === 200) {
      // The login-shaped answer: an object with a non-empty session token. reset.js reads it on.
      if (isObject(answer) && typeof answer.token === 'string' && answer.token !== '') {
        return { ok: true, status: 200, body: answer };
      }
    }
    return failure('unknown');
  }

  return { completeReset };
}