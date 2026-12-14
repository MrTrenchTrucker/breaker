# ADR-052: whisper-server runs one job at a time by default; an admin may allow up to N, never two jobs of one account at once

**Status:** accepted
**Date:** 2026-12-14

This amends ADR-007 (a single worker processes one job at a time: that stays the default) and changes the "one job at a time" wording of F23 and the single-worker line of ADR-015's Decision 2. ADR-015's async contract, location and forwarding are unchanged.

## Context
F23 says the server queues transcription jobs "one job at a time, order preserved". whisper-server builds exactly that: one worker loop, and a claim is refused while any job is processing.

Issue #9 asks for a configurable worker count. One downstream service (the WhisperX container) is CPU-bound, so one job at a time is right for it. But an admin may point whisper-server (F26, ADR-008) at a service with more capacity: a GPU box, or several replicas behind one URL. There, one job at a time leaves capacity idle while users wait.

Two orderings matter, and they are not the same:
- **Per account:** a user's takes must start in the order they were sent, and one user should not take every slot at once. The phone also reads its jobs in order.
- **Across accounts:** strict global FIFO is only what one worker gives for free. With more than one worker, the oldest job may belong to an account that already has one running.

## Decision
1. A new optional setting **`BREAKER_WHISPER_WORKERS`**: a whole number from 1 to 16, **default 1**. Anything else refuses the start with a message that names the variable.
2. With the default of 1, nothing changes: one job processing at a time, strict creation order across all accounts.
3. With N above 1, whisper-server runs N worker loops in one process. Recovery of interrupted jobs runs once, before any loop claims.
4. **Claim rule** (`JobStore.claimNext`, one `BEGIN IMMEDIATE` transaction):
   - no claim while N jobs are processing;
   - otherwise take the oldest queued job whose account has **no** job processing;
   - so **one account never has two jobs processing at once**, and its own jobs start in the order they were sent;
   - a later job of another account may start before an older job of a busy account. That is the only reordering, and only when N is above 1.
5. **`queue_position`** in `GET /v1/jobs/{job_id}`: while a job is `queued` **and the room is one** (default, `BREAKER_WHISPER_WORKERS` unset or `1`), the answer carries `queue_position`, an integer of at least 1 equal to 1 plus the number of queued jobs (of every account) created before it, capped at 1000 jobs ahead — more than that and the position is omitted. It is absent in every other state, and when the room is above one.
6. Nothing else changes: the job store, the retry policy (F28), the result window, and the token rules (ADR-015 amended).
7. **Poll rate limit** — a per-account rate limit applies to session-token polls of `GET /v1/jobs/{job_id}`. Default 120 requests per minute per account (`BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN`, 1 to 10000). Agent tokens are not counted by this limiter (they have their own limit, ADR-015). A refused poll is 429 with `Retry-After`. A token that fails the 401 check is never counted.

## Reasons
- The default keeps today's behavior and every existing test, so the CPU-bound default deploy is not touched.
- One job per account at a time keeps each user's order without a second queue, and stops one account from filling every slot.
- The rule lives in the claim transaction, so it holds across loops and across a restart. A second process on the same database would also obey it through the database write lock (this is not tested). (A second process is still not supported: its start-up recovery would requeue the first process's running jobs.)
- 16 is a ceiling against a typo (a stray zero), not a capacity figure.
- `queue_position` is a bounded count of queued rows (at most 1,001 are read), only reported with one worker, and is what the phone needs to say "3rd in line" instead of only "queued".

## Consequences
Rules in: F23 reads "one job at a time by default; an admin may allow up to N; never two jobs of one account at once". The forwarder may receive up to N calls at once and must be safe for that (`HttpTranscriptionForwarder` already is: it opens one connection per call). The `Job` schema gains an optional `queue_position`.

Rules out: per-account or paid priority (still no priority in v1); more than one job of one account processing at once; a global strict FIFO when N is above 1; running more than one whisper-server process against one database as a way to scale (one process, N loops).
