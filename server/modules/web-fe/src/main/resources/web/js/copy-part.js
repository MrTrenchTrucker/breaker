// The Copy button of a value that the page shows once, with its status line. The caller hands over the copy helper
// of the page, a read() that gives the value at the moment of the click, and the sentence for a copy that did not
// work. The value is not kept here and is never written into the line.
export const COPY_WORDS = Object.freeze({ button: 'Copy', copied: 'Copied.' });

export function createCopyPart({ document, copy, read, failed }) {
  const button = document.createElement('button');
  button.type = 'button';
  button.className = 'button-primary';
  button.textContent = COPY_WORDS.button;
  const line = document.createElement('div');
  line.className = 'note';
  line.ariaLive = 'polite';
  // Goes up at each clear(), so a late answer finds its number gone and writes nothing.
  let generation = 0;

  async function copyShown() {
    const value = read();
    if (typeof value !== 'string' || value === '') return;
    const mine = generation;
    let answer;
    try {
      // The helper is called before the first wait: a browser lets a page copy only inside the click.
      answer = await copy(value);
    } catch {
      answer = 'FAILED';
    }
    if (mine === generation) line.textContent = answer === 'COPIED' ? COPY_WORDS.copied : failed;
  }
  button.addEventListener('click', copyShown);

  function clear() {
    generation += 1;
    line.textContent = '';
  }

  return { button, line, clear };
}
