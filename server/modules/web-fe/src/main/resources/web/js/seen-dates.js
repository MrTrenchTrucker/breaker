// The dates of a key change and of an account reset that this browser has named to a person. The website names a date
// once per browser, as the app does. Only the dates are kept, in the plain storage of the browser: no name, no token and no key. A storage that is
// blocked or full only means that a date is named again.
const NAME = 'breaker-key-dates-seen';
const KEPT = 8;

export function createSeenDates(scope) {
  let dates = [];
  function load() {
    try {
      const text = scope.localStorage.getItem(NAME);
      if (typeof text === 'string') dates = text.split(' ').filter((one) => one !== '').slice(-KEPT);
    } catch { /* the dates of this page are all there is */ }
  }
  return {
    has(date) { load(); return dates.includes(date); },
    add(date) {
      load();
      dates = [...dates.filter((one) => one !== date), date].slice(-KEPT);
      try { scope.localStorage.setItem(NAME, dates.join(' ')); } catch { /* it is named again at the next sign-in */ }
    },
  };
}
