// The copy-text helper of the website page: one text into the clipboard, and the
// answer is 'COPIED' or 'FAILED'. A page marked secure copies through the clipboard
// API; a page on plain http, or a page without the API, copies through a temporary
// readonly textarea and the browser copy command, and the field is removed after the
// run whatever the answer. The helper never throws.

export function createCopy({ window, document, clipboard }) {
  return async function copy(text) {
    if (window.isSecureContext === true && clipboard !== null && clipboard !== undefined
        && typeof clipboard.writeText === 'function') {
      try {
        await clipboard.writeText(text);
        return 'COPIED';
      } catch {
        return 'FAILED';
      }
    }
    return copyThroughCommand(document, text);
  };
}

// The plain http path: a temporary readonly textarea on the page body, the browser
// copy command, and the field taken off the page in the finally, so a refused or
// thrown command leaves nothing behind.
function copyThroughCommand(document, text) {
  let field = null;
  let host = null;
  try {
    if (typeof document.execCommand !== 'function') return 'FAILED';
    host = document.body;
    if (host === null || host === undefined) return 'FAILED';
    field = document.createElement('textarea');
    field.value = text;
    field.readOnly = true;
    host.appendChild(field);
    if (typeof field.select === 'function') field.select();
    return document.execCommand('copy') === true ? 'COPIED' : 'FAILED';
  } catch {
    return 'FAILED';
  } finally {
    if (field !== null && host !== null && host !== undefined) {
      try {
        host.removeChild(field);
      } catch {
        // The field is removed; the page keeps nothing either way.
      }
    }
  }
}
