// The network calls of the web password change: POST /v1/auth/change-password, and the salt call that the change
// needs first. Every byte value goes out as standard padded base64 (encodeBase64Padded, the same form the first-login
// key upload uses). Every call is a POST with a JSON body, no cookies, no cache and no retry. The fetch function and
// the base URL are passed in, and fetchFn is called as a plain function. This module keeps no state and touches no page.
import { encodeBase64Padded } from './signin-link.js';
import { withTimeout } from './fetch-timeout.js';

const JSON_TYPE = 'application/json';
const CHANGE_PATH = '/v1/auth/change-password';
const SALT_PATH = '/v1/auth/salt';
// The only KDF version this page writes for a change. The server accepts exactly this value.
const KDF_VERSION = 1;

// Only a non-empty session token is sent. Anything else is the signed-out answer, and no call is made.
function tokenText(token) {
  return typeof token === 'string' && token !== '' ? token : null;
}

// The parsed answer, or null when the text is not JSON.
async function readBody(response) {
  try {
    return await response.json();
  } catch {
    return null;
  }
}

export function createPasswordChangeNet({ baseUrl, fetchFn }) {
  // One fetch. A thrown or rejecting fetch is the network answer; any other answer is { status, body }.
  async function send(url, init) {
    let response;
    try {
      response = await fetchFn(url, withTimeout(init));
    } catch {
      return { status: 0, code: 'network' };
    }
    return { status: response.status, body: await readBody(response) };
  }

  // The salt for the username: the same call and bytes as the sign-in page's salt call.
  function salt(username) {
    return send(baseUrl + SALT_PATH, {
      method: 'POST',
      headers: { 'Content-Type': JSON_TYPE },
      credentials: 'omit',
      cache: 'no-store',
      body: JSON.stringify({ username }),
    });
  }

  // Changes the password. members carries the byte values as Uint8Array (the two verifiers, the new salt, the
  // wrapped keys, the box public key and the previous key), the KDF settings as numbers, and the new key version.
  // A member of the wrong type throws a TypeError before any call: that is a caller bug, not a server answer.
  async function changePassword(token, members) {
    const bearer = tokenText(token);
    if (bearer === null) return { status: 0, code: 'signed_out' };
    const body = {
      old_auth_verifier: encodeBase64Padded(members.oldAuthVerifier),
      new_salt: encodeBase64Padded(members.newSalt),
      new_kdf_params: {
        memory_kib: members.newKdfParams.memoryKib,
        iterations: members.newKdfParams.iterations,
        parallelism: members.newKdfParams.parallelism,
      },
      new_kdf_version: KDF_VERSION,
      new_auth_verifier: encodeBase64Padded(members.newAuthVerifier),
      new_wrapped_dek: encodeBase64Padded(members.newWrappedDek),
      new_wrapped_box_privkey: encodeBase64Padded(members.newWrappedBoxPrivkey),
      new_box_pubkey: encodeBase64Padded(members.newBoxPubkey),
      new_key_version: members.newKeyVersion,
      prev_wrapped_dek: encodeBase64Padded(members.prevWrappedDek),
    };
    return send(baseUrl + CHANGE_PATH, {
      method: 'POST',
      headers: { 'Content-Type': JSON_TYPE, Authorization: 'Bearer ' + bearer },
      credentials: 'omit',
      cache: 'no-store',
      body: JSON.stringify(body),
    });
  }

  return { changePassword, salt };
}
