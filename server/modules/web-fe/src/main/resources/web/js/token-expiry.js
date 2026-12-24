// The expiry box of a new agent token: a date field. An empty box means the token does not expire. A picked day is
// read as the end of that day in UTC, the form the server takes. A date that is half typed, over or not a day is
// refused with a sentence, so that it is never read as "does not expire". Any other text goes through unchanged:
// the server answers for it. The clock is asked at each read.

export const EXPIRY_WORDS = Object.freeze({
  past: 'That day is already over in UTC time. Pick a later day, or leave the box empty.',
  incomplete: 'The date is not complete. Pick a day, or leave the box empty.',
});

const DAY = /^\d{4}-\d{2}-\d{2}$/;
// The server's moment has four digits for the year.
const LONG_YEAR = /^\d{5,}-\d{2}-\d{2}$/;

function refused(sentence) {
  return { ok: false, sentence };
}

export function createExpiryField({ document, id, label, now = () => Date.now() }) {
  const input = document.createElement('input');
  input.type = 'date';
  input.max = '9999-12-31';
  input.id = id;
  input.className = 'admin-tokens-field';
  input.ariaLabel = label;

  function read() {
    // A date field with a half typed date has an empty value.
    if (input.validity?.badInput === true) return refused(EXPIRY_WORDS.incomplete);
    const text = input.value;
    if (text === '') return { ok: true, value: null };
    if (LONG_YEAR.test(text)) return refused(EXPIRY_WORDS.incomplete);
    if (!DAY.test(text)) return { ok: true, value: text };
    const value = text + 'T23:59:59Z';
    const end = Date.parse(value);
    // A day such as 30 February parses as a day of the next month, or not at all.
    if (Number.isNaN(end) || !new Date(end).toISOString().startsWith(text)) {
      return refused(EXPIRY_WORDS.incomplete);
    }
    if (end <= now()) return refused(EXPIRY_WORDS.past);
    return { ok: true, value };
  }

  return { input, read };
}
