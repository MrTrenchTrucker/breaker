// Delete all for the transcriptions flow: removes every live transcription of the signed-in
// account, one DELETE per row, in list order. The whole list is read first (the search term
// does not narrow it), and a list failure sends no DELETE. A 204 counts as done, also for a
// row already gone; 401 or 403 signs out; any other answer stops the run as 'partial', or as
// 'none_deleted' when it is the first DELETE and nothing was deleted yet. The
// list is reloaded only when every row is done. This module imports nothing: the flow passes
// in its own paged pull, reload, token check and fetch wrapper, so the paging and the error
// rules are the ones load() uses.

function isObject(value) {
  return value !== null && typeof value === 'object';
}

function isString(value) {
  return typeof value === 'string';
}

// Returns the deleteAll function of one flow. net is the transcriptions-calls object,
// render the view's render object, MESSAGES the flow's message table, and call, pull,
// load and tokenOrSignedOut the flow's own helpers.
export function createDeleteAll({ net, render, MESSAGES, call, pull, load, tokenOrSignedOut }) {
  async function deleteAll() {
    const token = await tokenOrSignedOut();
    if (token === null) return 'signed_out';
    const pulled = await pull(token, net.listTranscriptions, null);
    if (pulled.status !== 'ok') return pulled.status;
    const ids = [];
    for (const item of pulled.items) {
      if (isObject(item) && item.deleted !== true && isString(item.client_id) && item.client_id !== '') {
        ids.push(item.client_id);
      }
    }
    if (ids.length === 0) {
      render.showMessage(MESSAGES.empty);
      return 'empty';
    }
    let deletedSoFar = 0;
    for (const id of ids) {
      const answer = await call(net.deleteTranscription, token, id);
      if (answer.status === 204) {
        deletedSoFar += 1;
        continue;
      }
      if (answer.status === 401 || answer.status === 403) {
        render.showSignedOut();
        return 'signed_out';
      }
      if (deletedSoFar === 0) {
        render.showMessage(MESSAGES.none_deleted);
        return 'none_deleted';
      }
      render.showMessage(MESSAGES.partial);
      return 'partial';
    }
    return load();
  }
  return deleteAll;
}
