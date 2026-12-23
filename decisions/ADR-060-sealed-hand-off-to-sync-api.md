# ADR-060: whisper-server hands each sealed copy to sync-api from a durable outbox

**Status:** accepted
**Date:** 2026-12-15

ADR-018 decides what is sealed and for whom. This ADR decides only how the sealed copy travels from whisper-server to sync-api, and it does not change ADR-018.

## Context

An agent-token job result is sealed by whisper-server to the owner's box public key (ADR-018). The sealed copy has to reach sync-api, where the owner's own client collects it. sync-api can be down, can refuse a copy for a reason that clears later, or can refuse the service key. A copy made while that happens must not be lost, and a retry must not make a second copy under a second identity. whisper-server and sync-api are separate modules with no compile edge between them. They share only the HTTP contract and the service key that the token check already uses.

## Decision

1. Each sealed copy is written to a durable outbox in whisper-server's own database, with a forward id (a UUID minted for that copy), the account id and the sealed text. A row is kept until the intake has stored it or has refused it for good. Delivery is at least once, and the intake is idempotent on the forward id.
2. A background loop in whisper-server runs as a child of the worker job. Each pass reads the outbox oldest first, in batches of 10, and posts the copies one request at a time to `POST {sync-api base URL}/internal/v1/pending-sealed`. The service key goes in the service-key header. The body is exactly three members: `account_id`, `job_id` (the forward id) and `sealed_b64`.
3. The intake's answer decides the row:
   - 201 and 200: the row is deleted. 200 means the intake already holds this forward id.
   - 409: the row is kept and retried until the retention ends. The other rows of that account wait for the rest of the pass.
   - 503, a connection error, a timeout and any other answer: the row is kept, the pass ends and the wait grows.
   - 403: the row is kept and the pass ends. The first refusal raises an alarm at once, and later passes of the same episode raise it at most once an hour, with the number of rows held. The loop never stops.
   - 404, 413 and 400: the row is deleted and counted in the log. A 400 means this module built a body the intake refuses, so it is logged as a defect.
4. At the start of each pass, rows older than the retention are deleted and counted. The retention defaults to 24 hours and is set by `BREAKER_WHISPER_SEALED_RETENTION_S` (60 to 604800 seconds).
5. The pass interval defaults to 30 seconds and is set by `BREAKER_WHISPER_SEALED_RETRY_S` (1 to 3600 seconds). After a pass that ends on an unavailable answer or a refused key, the wait doubles for each such pass in a row, up to eight times the interval and at most one hour. A pass that ends on a 409 waits the interval. A pass that delivered a full batch starts the next pass at once.
6. The transport reuses the sync-api base URL and the service key that the token check already reads. The answer body is never read, kept or logged.
7. Log lines carry counts and fixed text only. They never carry the sealed text, the forward id, the service key or an exception message, only the exception class name.

## Reasons

- The forward id is the same on every attempt, so a retry after a lost answer is harmless: the intake answers 200 for a copy it already holds.
- The intake's answers form a closed set, so each answer maps to one decision, and the loop needs no reading of the answer body.
- A durable outbox keeps a copy across restarts and does not depend on the owner being online.
- The retention bounds the time a copy can wait. The outbox cap bounds how many copies can wait: at most 10,000 rows, each holding at most 786,368 sealed bytes. Together they bound the disk the outbox can use: at most 10,000 rows, kept for at most the retention.
- The contract stays HTTP. whisper-server and sync-api keep no compile edge between them.

## Consequences

Rules in: whisper-server posts each sealed copy to the intake only through this outbox, one request at a time, with the forward id as the job id. A refused key is kept and alarmed at most once an hour, and a copy older than the retention is dropped and counted. The logs carry counts only.

Rules out: a direct call that skips the outbox; a compile dependency from whisper-server on sync-api; a retry cap that drops a copy sooner than the retention; reading, keeping or logging the answer body or the sealed text.

Consequences to accept: a copy sealed to a key that the owner has since replaced is dead but harmless. It holds one of the account's 100 intake slots until the owner converts it or a reset or password change clears it. A stored copy one byte over the intake's limit (786,369 sealed bytes against the 786,368 the intake accepts) is answered 413 and dropped. A copy can wait up to the retry interval (30 seconds by default) before its first attempt. The capture and seal step of ADR-018 fills the outbox; a job with no seal target writes no row, so the loop idles on an empty outbox for such jobs.

Not decided here: the capture and seal step itself (ADR-018).

Update 2026-12-23: a stored copy wakes the forward loop, so it goes out as soon as the job is done; the wake cuts short only the wait after a clean pass, and the interval and the longer waits remain for retries. So a first attempt waits only when the loop is in a longer wait after a refused key, a busy intake or a store fault. A pass that meets a full account ends clean, so a stored copy also sends the oldest copy of each full account again and counts an attempt.
