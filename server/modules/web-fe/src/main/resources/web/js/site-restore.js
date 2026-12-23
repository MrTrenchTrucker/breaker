// The restore that runs when the page opens. It asks the session to restore a kept sign-in, waits at most a cap for
// the answer, and writes the outcome to the status line and the banner. Past the cap the restore keeps running, and
// a late answer settles the same way and renders the page when the session is back. It never throws.
const TIMED_OUT = Symbol('timed out');
const NONE = Object.freeze({ ok: false, code: 'none' });

export function createSiteRestore({ session, store, say, showBanner, render, words, setTimeout, capMs = 3000 }) {
  function storeReady() {
    try {
      return store !== null && store !== undefined && store.available() === true;
    } catch {
      return false;
    }
  }

  // The session's answer as a promise that never rejects; a session that throws answers none.
  function start() {
    try {
      return Promise.resolve(session.restore()).catch(() => NONE);
    } catch {
      return Promise.resolve(NONE);
    }
  }

  function settle(result) {
    if (result && result.ok === true) {
      say('');
      showBanner(result.offline === true ? words.offline : '');
      return 'restored';
    }
    if (result && result.code === 'ended') {
      say(words.session_ended);
      return 'ended';
    }
    say('');
    return 'none';
  }

  async function restoreOnce() {
    if (!storeReady()) return 'skipped';
    say(words.restoring);
    const restoring = start();
    const cap = new Promise((resolve) => { setTimeout(() => resolve(TIMED_OUT), capMs); });
    const first = await Promise.race([restoring, cap]);
    if (first !== TIMED_OUT) return settle(first);
    // Past the cap the restoring sentence is cleared; a late answer also settles the banner and renders the page.
    say('');
    restoring.then((late) => {
      settle(late);
      if (late && late.ok === true) render();
    }).catch(() => {});
    return 'timeout';
  }

  return {
    async run() {
      try {
        return await restoreOnce();
      } catch {
        return 'none';
      }
    },
  };
}
