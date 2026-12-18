// The request timeout for the web calls that send a request. A call that needs one passes its init through
// withTimeout, which answers a new init with every key of the input and a signal that aborts when the timeout
// passes. A signal the caller already set is kept: the merged signal aborts when either one does. The input init
// is never changed. FETCH_TIMEOUT_MS is the one place the length is set. AbortSignal.timeout is looked up at each
// call, so a test can replace it. No imports, no DOM, no storage and no network.

export const FETCH_TIMEOUT_MS = 30000;

// The caller's signal when init carries one that is an object, else null.
function callerSignalOf(init) {
  if (init === undefined || init === null) return null;
  const signal = init.signal;
  return signal !== null && typeof signal === 'object' ? signal : null;
}

// A new init for fetch: every key of init, and a signal that the timeout ends (or the caller's signal, merged).
export function withTimeout(init) {
  const timeoutSignal = globalThis.AbortSignal.timeout(FETCH_TIMEOUT_MS);
  const callerSignal = callerSignalOf(init);
  const signal = callerSignal === null
    ? timeoutSignal
    : globalThis.AbortSignal.any([callerSignal, timeoutSignal]);
  return { ...init, signal };
}
