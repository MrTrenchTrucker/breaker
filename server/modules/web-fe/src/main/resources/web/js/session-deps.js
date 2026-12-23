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

export function createSessionDeps(fetchFn, crypto) {
  const net = createNet(fetchFn, getCoarseBrowserLabel);
  const bootstrapNet = createBootstrapNet({ baseUrl: '', fetchFn });
  const pendingNet = createPendingSealedNet({ baseUrl: '', fetchFn });
  const silentRender = { showMessage() {}, showSignedOut() {} };
  const convert = async (token, keys) => {
    const conversion = createPendingSealed({
      unseal,
      encrypt: createRecordEncrypt({ cipher: createCipher(keys.dek) }),
      upload: createRecordUpload({ baseUrl: '', fetchFn, getToken: () => token }),
      fetch: pendingNet.fetchPendingSealed,
    });
    return conversion.run(token, keys.boxKey, keys.keyVersion, silentRender);
  };
  return {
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
