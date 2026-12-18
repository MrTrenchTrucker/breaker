// Password change, the upload backoff. It wraps the row upload so that a rate-limited answer is retried after a
// wait. The attempts for one row are bounded, and so is the total wait of one run. Once a wait would pass that total,
// the run stops: each later row answers 'FAILED' at once, with no upload call, until reset. Every other answer is
// returned unchanged after one call and is never retried. The wait is injected, so this module sets no timer, and it
// imports nothing. It touches no page, no network and no storage.

// The most upload attempts for one row, the first attempt included.
export const MAX_ATTEMPTS = 5;
// The longest single wait, in seconds.
export const MAX_WAIT_SECONDS = 60;
// The longest total of all waits in one run, in seconds.
export const TOTAL_WAIT_BUDGET_SECONDS = 600;
// The wait in seconds after attempt k when the answer has no usable Retry-After: the entry at index k - 1.
export const SCHEDULE_SECONDS = Object.freeze([2, 4, 8, 16]);

function isRateLimited(answer) {
  return answer !== null && typeof answer === 'object' && answer.outcome === 'RATE_LIMITED';
}

// The wait in seconds for one attempt: the server's Retry-After when it is an integer of at least one, else the
// schedule entry for this attempt. Never more than MAX_WAIT_SECONDS.
function delayFor(answer, attempt) {
  const asked = answer.retryAfter;
  const base = Number.isInteger(asked) && asked >= 1 ? asked : SCHEDULE_SECONDS[attempt - 1];
  return Math.min(base, MAX_WAIT_SECONDS);
}

// Returns backoffUpload(clientId, keyVersion, encrypted), which answers a string and never the rate-limited object.
// backoffUpload.reset() gives the whole budget back and lifts the stop; the row step calls it once at the start of each run.
export function createBackoffUpload({ upload, wait }) {
  let spent = 0;
  // Set when a wait would pass the total. It stays set until reset, so no later row reaches the upload.
  let stopped = false;
  async function backoffUpload(clientId, keyVersion, encrypted) {
    if (stopped) return 'FAILED';
    for (let attempt = 1; ; attempt += 1) {
      const answer = await upload(clientId, keyVersion, encrypted);
      if (!isRateLimited(answer)) return answer;
      if (attempt >= MAX_ATTEMPTS) return 'FAILED';
      const delay = delayFor(answer, attempt);
      if (spent + delay > TOTAL_WAIT_BUDGET_SECONDS) {
        stopped = true;
        return 'FAILED';
      }
      await wait(delay * 1000);
      spent += delay;
    }
  }
  backoffUpload.reset = () => { spent = 0; stopped = false; };
  return backoffUpload;
}
