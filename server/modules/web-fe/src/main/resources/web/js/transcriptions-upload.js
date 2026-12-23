// Audio transcription upload and job poll. The two calls the microphone take makes to the server's routes: POST
// /v1/audio/transcriptions with a multipart file part carrying the WAV bytes, then GET /v1/jobs/{job_id} to poll the
// job. Every call carries the bearer token, no cookies and no cache, and passes its init through withTimeout. The
// answer maps to one set outcome per status: a 202 answers a frozen { outcome: 'QUEUED', jobId } object; a 429, and
// a 503 that carries Retry-After, answer a frozen { outcome: 'RATE_LIMITED', retryAfter } object whose body is never
// read; a 401 answers a frozen { outcome: 'SIGNED_OUT' }; every other upload answer, a 503 without Retry-After
// included, answers a frozen { outcome: 'FAILED' }. The poll answers queued
// and processing as QUEUED (processing with processing true), failed and done as frozen objects, 404 as EXPIRED, 400
// as BAD_FORMAT and 401 as SIGNED_OUT; a done body that is not JSON is the subtitle text of the job. No token answers
// FAILED and nothing is sent. fetchFn and getToken are injected and called as plain functions. No DOM, no storage, no
// message text.

import { withTimeout } from './fetch-timeout.js';

// Reads the Retry-After header of a response as whole seconds of at least one.
// Answers null when the header is absent, unreadable, or not plain digits.
function retryAfterSeconds(response) {
  let raw;
  try {
    raw = response.headers.get('Retry-After');
  } catch {
    return null;
  }
  if (typeof raw !== 'string') return null;
  const digits = raw.trim();
  if (!/^[0-9]+$/.test(digits)) return null;
  const seconds = Number(digits);
  return seconds >= 1 ? seconds : null;
}

// True when the response carries a Retry-After header, whatever its value.
function carriesRetryAfter(response) {
  try {
    return typeof response.headers.get('Retry-After') === 'string';
  } catch {
    return false;
  }
}

// The file part of the upload: the WAV as a blob, so the multipart carries the
// bytes of the take. A blob passes through as it is; raw bytes are wrapped,
// because a part that is not a blob is sent as text and would lose them.
function filePartOf(wav) {
  if (wav instanceof Blob) return wav;
  return new Blob([wav], { type: 'audio/wav' });
}

export function createTranscriptionsUpload({ baseUrl, fetchFn, getToken }) {
  // The bearer token, or null when there is none: a throwing, missing or empty
  // token answers FAILED and sends nothing.
  function tokenOrFailed() {
    let token;
    try {
      token = getToken();
    } catch {
      return null;
    }
    if (token === null || token === undefined || token === '') return null;
    return token;
  }

  // POST /v1/audio/transcriptions. The file part is the WAV; model and language
  // are sent only when the caller carries them.
  async function upload(wav, model, language) {
    const token = tokenOrFailed();
    if (token === null) return Object.freeze({ outcome: 'FAILED' });

    const form = new FormData();
    form.append('file', filePartOf(wav));
    if (model !== undefined && model !== null) form.append('model', String(model));
    if (language !== undefined && language !== null) form.append('language', String(language));

    let response;
    try {
      response = await fetchFn(`${baseUrl}/v1/audio/transcriptions`, withTimeout({
        method: 'POST',
        headers: {
          Authorization: 'Bearer ' + token,
        },
        credentials: 'omit',
        cache: 'no-store',
        body: form,
      }));
    } catch {
      return Object.freeze({ outcome: 'FAILED' });
    }
    if (response === null || typeof response !== 'object') return Object.freeze({ outcome: 'FAILED' });

    // A 429, and a 503 that names a time to come back, answer the rate-limited object. The body is not read.
    if (response.status === 429 || (response.status === 503 && carriesRetryAfter(response))) {
      return Object.freeze({ outcome: 'RATE_LIMITED', retryAfter: retryAfterSeconds(response) });
    }
    // A 401 answers the signed-out object: the server has ended the session. The body is not read.
    if (response.status === 401) return Object.freeze({ outcome: 'SIGNED_OUT' });
    if (response.status !== 202) return Object.freeze({ outcome: 'FAILED' });

    let text;
    try {
      text = await response.text();
    } catch {
      return Object.freeze({ outcome: 'FAILED' });
    }
    let body;
    try {
      body = JSON.parse(text);
    } catch {
      return Object.freeze({ outcome: 'FAILED' });
    }
    if (body === null || typeof body !== 'object') return Object.freeze({ outcome: 'FAILED' });
    const jobId = body.job_id;
    if (typeof jobId !== 'string' || jobId === '') return Object.freeze({ outcome: 'FAILED' });
    return Object.freeze({ outcome: 'QUEUED', jobId });
  }

  // GET /v1/jobs/{job_id}. The job id is sent encoded. A 404 is the unknown or
  // expired job and a 400 the unknown format; both answer without reading the
  // body. A done body that is not JSON is the subtitle text of the job.
  async function pollJob(jobId) {
    const token = tokenOrFailed();
    if (token === null) return Object.freeze({ outcome: 'FAILED' });

    let response;
    try {
      response = await fetchFn(`${baseUrl}/v1/jobs/${encodeURIComponent(String(jobId))}`, withTimeout({
        method: 'GET',
        headers: {
          Authorization: 'Bearer ' + token,
        },
        credentials: 'omit',
        cache: 'no-store',
      }));
    } catch {
      return Object.freeze({ outcome: 'FAILED' });
    }
    if (response === null || typeof response !== 'object') return Object.freeze({ outcome: 'FAILED' });
    if (response.status === 404) return Object.freeze({ outcome: 'EXPIRED' });
    if (response.status === 400) return Object.freeze({ outcome: 'BAD_FORMAT' });
    if (response.status === 401) return Object.freeze({ outcome: 'SIGNED_OUT' });
    // Only a 200 carries a job body; every other status answers FAILED and the
    // body is not read, so an error body is never mistaken for a job.
    if (response.status !== 200) return Object.freeze({ outcome: 'FAILED' });

    let text;
    try {
      text = await response.text();
    } catch {
      return Object.freeze({ outcome: 'FAILED' });
    }
    let body;
    try {
      body = JSON.parse(text);
    } catch {
      // Not JSON: the subtitle body of a done job (SRT or VTT), as raw text.
      return Object.freeze({ outcome: 'DONE', result: text });
    }
    if (body === null || typeof body !== 'object') return Object.freeze({ outcome: 'FAILED' });
    // A processing job is being transcribed, so it is pending as a queued one is.
    if (body.status === 'queued' || body.status === 'processing') {
      const position = body.queue_position;
      return Object.freeze({
        outcome: 'QUEUED',
        queuePosition: typeof position === 'number' && Number.isFinite(position) ? position : null,
        ...(body.status === 'processing' ? { processing: true } : {}),
      });
    }
    if (body.status === 'failed') {
      return Object.freeze({ outcome: 'FAILED_JOB', error: body.error === undefined ? null : body.error });
    }
    if (body.status === 'done') {
      return Object.freeze({ outcome: 'DONE', result: body });
    }
    return Object.freeze({ outcome: 'FAILED' });
  }

  return { upload, pollJob };
}
