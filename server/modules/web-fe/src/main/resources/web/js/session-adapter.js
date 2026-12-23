// The one served script, besides session-store.js, that reads the browser's database factory and its subtle crypto
// object for the session store. Each read has its own guard: a getter that throws gives undefined for that member,
// and the store then reports itself unavailable.
export function browserStoreDeps(scope) {
  return { indexedDB: readOr(() => scope.indexedDB), subtle: readOr(() => scope.crypto && scope.crypto.subtle) };
}

function readOr(read) {
  try {
    return read();
  } catch {
    return undefined;
  }
}
