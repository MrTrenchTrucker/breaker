// Tests for the microphone upload and job poll when the server refuses the token with a 401: the adapter answers
// a signed-out outcome, so the page can end the website session. The fetch is a fake that answers a 401 only.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptionsUpload } from '../../main/resources/web/js/transcriptions-upload.js';

const WAV_BYTES = Uint8Array.from([0x52, 0x49, 0x46, 0x46, 0x24, 0x00, 0x00, 0x00]);

function adapterAnsweringStatus(status) {
  const fetchFn = async () => ({ status, text: async () => '{"error":"no"}', headers: { get: () => null } });
  return createTranscriptionsUpload({ baseUrl: 'https://example.test', fetchFn, getToken: () => 'tok-abc' });
}

test('a 401 on the microphone upload answers a signed-out outcome', async () => {
  const net = adapterAnsweringStatus(401);
  const answer = await net.upload(new Blob([WAV_BYTES], { type: 'audio/wav' }));
  assert.equal(answer.outcome, 'SIGNED_OUT', 'a 401 on the upload did not answer a signed-out outcome');
});

test('a 401 on the microphone job poll answers a signed-out outcome', async () => {
  const net = adapterAnsweringStatus(401);
  const answer = await net.pollJob('job-77');
  assert.equal(answer.outcome, 'SIGNED_OUT', 'a 401 on the poll did not answer a signed-out outcome');
});
