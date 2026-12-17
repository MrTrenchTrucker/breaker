# whisper-server — README

**Status:** on main. Session and agent token auth is wired into the transcription routes (enqueue uses `use`, poll uses `peek`, a refused token is one plain 401, an unreachable token check a plain 503); the card lists the module's surface.

Breaker's own transcription service on the server. The phone sends audio to it, it queues each job in order, and it forwards the audio to whichever speech-to-text service the operator has set up (the address is required, there is no default). It never runs a speech model itself. Callers get a job id and poll for the result.

The job store, the queue worker, the forwarder, the HTTP front and the runnable entry point (`WhisperServer.kt`, `WhisperConfig.kt`) are all on main. See the card.

Full module card, including how to run its tests: `AGENTS.md` in this folder.

## HTTP front

`POST /v1/audio/transcriptions` takes a multipart `file` (the audio), the only required part. An optional `model` part is accepted and ignored. An optional `language` part (such as `en` or `en-US`) is forwarded to the transcription service as its primary subtag (`en`); absent, blank or `auto` lets the service detect the language, and any other value also means detect. The upload is capped at 25 MiB; over that is refused. It answers `202 { job_id, status: "queued" }` and wakes the worker. `GET /v1/jobs/{job_id}` answers the job's status and, once done, its result; while the job is queued and the room is one (default, `BREAKER_WHISPER_WORKERS` unset or `1`) it also answers `queue_position` (1 = next in line), capped at 1000 jobs ahead — more than that and the position is omitted. A done result is
idempotently re-fetchable for a short TTL after completion (default 10 minutes,
`BREAKER_WHISPER_RESULT_TTL_S`, an upper bound of 86400 s = 24 h): every GET inside that window returns the same `done` result. After
the window the result is erased and a GET returns `404` reason `unknown or expired` — an
unknown id gives the same `404`. A purge runs at start and every 60 s and deletes every finished job
row (done or failed) past its window, so a failed job also answers `404` once its window has passed
and the purge has run, and nothing piles up in the job store. Audio is erased on completion (ADR-010). The erased bytes stay in the write-ahead log until a checkpoint finishes, and an unfinished checkpoint is retried on the next purge tick.

These routes require a caller session or agent token in the `Authorization: Bearer` header. A missing, not-live or foreign-scheme token is refused with one plain 401; an unavailable token check answers 503. Each job is owned by the account the token resolves to. The `model` part is optional and ignored; the fixed downstream model `whisper-1` serves every job today. Per-request model selection is a later schema change.

**Service key.** The key whisper-server shows sync-api comes from exactly one of
`BREAKER_WHISPER_SYNC_API_SERVICE_KEY` (the key) or `BREAKER_WHISPER_SYNC_API_SERVICE_KEY_FILE` (the
path of the key file sync-api makes; it must be owner-only, must not be a symbolic link and must
hold one well-formed key). It is read once at start, so restart whisper-server after a key rotation.

**Token check (built).** Jobs are owned by the account of the caller's session token, and a missing, unknown, revoked or expired token is refused with one plain 401 and nothing enqueued. The module asks sync-api over HTTP whether the presented token is live (`ARCHITECTURE.md` R31, ADR-015): the enqueue moves the token's expiry via `use`, polls and the result fetch use the read-only `peek` check, and when sync-api cannot be reached the request is refused with a plain 503 (fail closed) and nothing is enqueued.

**Agent-token request limit (built, optional).** Off unless
`BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN` is set to a whole number from 1 to 10000. An agent token
that sends more requests than that inside a fixed 60 second window gets 429 with a `Retry-After`
header; both routes share one counter per token, kept in memory. A session token is never limited.

**Per-account rate limit (built, optional).** Off unless
`BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN` is set to a whole number from 1 to 10000. A live token of
any kind (session or agent) is counted against its account: more requests than that number from one
account inside a fixed 60 second window get 429 with a `Retry-After` header before the upload is
read. Only the upload route, POST /v1/audio/transcriptions, counts against it, one counter per account kept in
memory; a poll of a job is never counted and never refused by it. The per-account check runs after
the per-agent-token check, so a request refused by T19 uses no account slot. A restart resets the counters.

**Per-account poll rate limit (built).** Always on, default 120 requests per minute per account.
A session token that polls GET /v1/jobs/{job_id} more than this number inside a fixed 60 second window
gets 429 with a `Retry-After` header. Agent tokens are not counted by this limiter (they have their
own limit). One counter per account kept in memory; a restart resets the counters.

**Worker count (built, ADR-052).** One job at a time unless `BREAKER_WHISPER_WORKERS` is
set to a whole number from 1 to 16. With more than one, up to that many jobs are forwarded at once,
but never two jobs of one account, so each account's jobs still start in the order they were sent.
Keep it at 1 for a CPU-bound downstream such as the default WhisperX container.

Breaker serves plain HTTP; TLS is the admin's choice through a reverse proxy in front of it (ADR-034).
