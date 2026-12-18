// Delete all for the transcriptions flow: removes every live transcription of the signed-in
// account, one DELETE per row, in list order. The whole list is read first (the search term
// does not narrow it), and a list failure sends no DELETE. A 204 counts as done, also for a
// row already gone. A 401 or 403 signs out with no reload. A 4xx answer other than a sign-out
// on the first DELETE is a fact, so the run ends as 'none_deleted' with no reload. A dropped
// request and every 5xx answer may have landed, so they reload: on the first DELETE they end
// as 'maybe_deleted', and a stop after a 204 ends as 'partial'. Any other answer also reloads.
// A reload that does not list the rows clears the drawn rows and ends as 'maybe_deleted_unlisted'
// or 'partial_unlisted', so no row that may be gone stays on screen. A run where every row is
// done also reloads the list. This module imports nothing: the flow passes in its own paged
// pull, reload, token check and fetch wrapper, so the paging and the error rules are the ones
// load() uses.

// The words for a run that may have landed on the server. Kept in this module.
export const DELETE_MESSAGES = Object.freeze({
  maybe_deleted: 'The transcriptions may or may not have been deleted, because the connection failed. The list below shows what is left.',
  maybe_deleted_no_list: 'The transcriptions may or may not have been deleted, because the connection failed. The list could not be read.',
  partial_no_list: 'Some transcriptions were deleted, but not all. The list could not be read. Try again in a moment.',
});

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
  // Reloads the list after a stop. The message is shown after the reload, so the rows the
  // reload draws cannot clear it. A sign-out from the reload has already been shown by it.
  // A reload that does not list the rows clears the drawn rows first, because the rows on
  // screen may be gone, and then shows the no-list words. Its answer is the unlisted one.
  async function reloadAfterStop(okMessage, noListMessage, listedResult, unlistedResult) {
    const reloaded = await load();
    if (reloaded === 'signed_out') return 'signed_out';
    if (reloaded === 'ok') {
      render.showMessage(okMessage);
      return listedResult;
    }
    render.showRows([]);
    render.showMessage(noListMessage);
    return unlistedResult;
  }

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
        if (Number.isInteger(answer.status) && answer.status >= 400 && answer.status <= 499) {
          render.showMessage(MESSAGES.none_deleted);
          return 'none_deleted';
        }
        return reloadAfterStop(
          DELETE_MESSAGES.maybe_deleted, DELETE_MESSAGES.maybe_deleted_no_list,
          'maybe_deleted', 'maybe_deleted_unlisted',
        );
      }
      return reloadAfterStop(
        MESSAGES.partial, DELETE_MESSAGES.partial_no_list,
        'partial', 'partial_unlisted',
      );
    }
    return load();
  }
  return deleteAll;
}
