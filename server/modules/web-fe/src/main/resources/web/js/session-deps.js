// The session's injected steps, built on the page's fetch and crypto. The pending-sealed conversion runs on every
// sign-in, exactly as on the app hand-off page, and writes nothing to the page itself. This module is the glue
// between the page and web-session.js: every step is a function the session calls, and nothing here touches the
// document, the window or any browser storage.
import { createNet } from './signin-net.js';
import { createBootstrapCrypto } from './bootstrap-crypto.js';
import { createBootstrapNet } from './bootstrap-net.js';
import { createCipher } from './aesgcm.js';
import { unseal } from './unseal.js';
import { createRecordEncrypt } from './conversion-encrypt.js';
import { createRecordUpload } from './conversion-upload.js';
import { createPendingSealed } from './pending-sealed.js';
import { createPendingSealedNet } from './pending-sealed-net.js';
import { getCoarseBrowserLabel } from './browser-label.js';
import { createBackoffUpload } from './password-change-backoff.js';
import { createRowRekey, decodeRowFrame, encodeRowFrame } from './password-change-rows.js';
import { createRekeyAtSignin } from './password-change-wrap.js';
import { createTranscriptionsNet } from './transcriptions-net.js';
import { isStrictBody } from './conversion-encrypt.js';

// The one assembly of the pending-sealed conversion: it opens each copy, encrypts it under the data key and uploads
// it. The sign-in and the password change both build it here, each with its own list fetch and upload.
export function createConversion({ dek, upload, fetch, unseal: openCopy = unseal }) {
  return createPendingSealed({ unseal: openCopy, encrypt: createRecordEncrypt({ cipher: createCipher(dek) }), upload, fetch });
}

// The pause between upload attempts, in milliseconds.
export const pause = (ms) => new Promise((resolve) => { setTimeout(resolve, ms); });

// The one assembly of the row step: the list call, the upload with its backoff, the frame codec and the strict
// check. The password change and the sign-in both build it here. Nothing is sent after stopped() answers true.
export function createRowStep({ fetchFn, getToken, wait, stopped = () => false, tellRefusals = false }) {
  const send = createRecordUpload({ baseUrl: '', fetchFn, getToken, tellRefusals });
  const upload = createBackoffUpload({
    upload: async (clientId, keyVersion, encrypted) => (stopped() ? 'FAILED' : send(clientId, keyVersion, encrypted)),
    wait,
  });
  return createRowRekey({
    listPage: createTranscriptionsNet({ baseUrl: '', fetchFn }).listTranscriptions,
    upload,
    decodeFrame: decodeRowFrame,
    encodeFrame: encodeRowFrame,
    strict: isStrictBody,
  });
}

export function createSessionDeps(fetchFn, crypto, wait = pause) {
  const net = createNet(fetchFn, getCoarseBrowserLabel);
  const bootstrapNet = createBootstrapNet({ baseUrl: '', fetchFn });
  const pendingNet = createPendingSealedNet({ baseUrl: '', fetchFn });
  const silentRender = { showMessage() {}, showSignedOut() {} };
  const convert = async (token, keys) => {
    const conversion = createConversion({
      dek: keys.dek,
      upload: createRecordUpload({ baseUrl: '', fetchFn, getToken: () => token }),
      fetch: pendingNet.fetchPendingSealed,
    });
    return conversion.run(token, keys.boxKey, keys.keyVersion, silentRender);
  };
  // The row step of one re-seal at sign-in; onWait is told while a retry waits. The wait goes in steps of a second,
  // so a sign-out ends it soon and the sign-in form opens again.
  const createRows = ({ token, stopped, onWait }) => createRowStep({
    fetchFn,
    getToken: () => token,
    stopped,
    tellRefusals: true,
    wait: async (ms) => {
      onWait(true);
      try {
        for (let left = ms; left > 0 && !stopped(); left -= 1000) await wait(Math.min(left, 1000));
      } finally {
        onWait(false);
      }
    },
  });
  return {
    rekey: createRekeyAtSignin({ createRows }).run,
    getSalt: net.getSalt,
    derive: crypto.derive,
    login: net.login,
    logout: net.logout,
    boxPublicKey: crypto.boxPublicKey,
    bootstrap: createBootstrapCrypto().bootstrap,
    postKeys: bootstrapNet.postKeys,
    convert,
  };
}
