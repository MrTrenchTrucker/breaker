// The processing state of a transcription job. The server answers a job that is
// being transcribed with status 'processing' and a null result. That job is
// pending: the poll answers QUEUED, so the caller polls again, and it is not FAILED.
// A status the server does not name answers FAILED.

import test from 'node:test';
import assert from 'node:assert/strict';
import { createTranscriptionsUpload } from '../../main/resources/web/js/transcriptions-upload.js';

const BASE_URL = 'https://example.test';
const TOKEN = 'tok-abc';
const JOB_ID = 'job-processing-1';

// A response with a status and a text body; the headers are not read on a poll.
function response({ status, text = '' }) {
  return {
    status,
    text: async () => text,
    headers: { get: () => null },
  };
}

// A net whose every poll answers a 200 with the given job body.
function netAnswering(body) {
  const fetchFn = () => Promise.resolve(response({ status: 200, text: JSON.stringify(body) }));
  return createTranscriptionsUpload({ baseUrl: BASE_URL, fetchFn, getToken: () => TOKEN });
}

test('a processing job answers QUEUED with queuePosition null', async () => {
  const net = netAnswering({ status: 'processing', result: null });
  // A processing answer carries the processing flag the flow counts toward its cap.
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'QUEUED', queuePosition: null, processing: true });
});

test('a processing job with a queue position answers QUEUED with that position', async () => {
  const net = netAnswering({ status: 'processing', result: null, queue_position: 3 });
  // A processing answer carries the processing flag the flow counts toward its cap.
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'QUEUED', queuePosition: 3, processing: true });
});

test('a job status the server does not name answers FAILED', async () => {
  const net = netAnswering({ status: 'running', result: null });
  assert.deepEqual(await net.pollJob(JOB_ID), { outcome: 'FAILED' });
});
