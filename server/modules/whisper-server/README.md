# whisper-server — README

**Status:** on main. Session and agent token auth is wired into the transcription routes (enqueue uses `use`, poll uses `peek`, a refused token is one plain 401, an unreachable token check a plain 503); the card lists the module's surface.

Breaker's own transcription service on the server. The phone sends audio to it, it queues each job in order, and it forwards the audio to the speech-to-text service that an admin saved on the website, or to the one in `BREAKER_WHISPER_FORWARDER_URL` while none is saved (that line is required, there is no default). It never runs a speech model itself. Callers get a job id and poll for the result.

The job store, the queue worker, the forwarder, the HTTP front and the runnable entry point (`WhisperServer.kt`, `WhisperConfig.kt`) are all on main. See the card.

Full module card, including how to run its tests: `AGENTS.md` in this folder.

## Erasing an account

When an admin deletes an account, sync-api calls `POST /internal/v1/account-erase` with the service key in
`X-Service-Key` and the body `{"account_id":N,"gone":true|false}`. The module removes every job and every waiting sealed
copy of that account and empties its write-ahead log; `200 {"status":"erased"}` means that the rows are gone, `503`
means that the caller has to ask again. That is also the answer when `gone` is true and a reader keeps the log busy.
A busy log is emptied by a later call or the purge. With `gone` true the account's later uploads are refused with 401.
A call to the transcription service that is under way is not cancelled; its result is dropped. The proxy does not publish
the route.
With a blank service key it refuses every call. See the card.

## HTTP front

`POST /v1/audio/transcriptions` takes a multipart `file` (the audio), the only required part. An optional `model` part is accepted and ignored. An optional `language` part (such as `en` or `en-US`) is forwarded to the transcription service as its primary subtag (`en`); absent, blank or `auto` lets the service detect the language, and any other value also means detect. The upload is capped at 25 MiB; over that is refused. It answers `202 { job_id, status: "queued" }` and wakes the worker. `GET /v1/jobs/{job_id}` answers the job's status and, once done, its result; while the job is queued and the room is one (default, `BREAKER_WHISPER_WORKERS` unset or `1`) it also answers `queue_position` (1 = next in line), capped at 1000 jobs ahead — more than that and the position is omitted. A done result is
idempotently re-fetchable for a short TTL after completion (default 10 minutes,
`BREAKER_WHISPER_RESULT_TTL_S`, an upper bound of 86400 s = 24 h): every GET inside that window returns the same `done` result. After
the window the result is erased and a GET returns `404` reason `unknown or expired` — an
unknown id gives the same `404`. A purge runs at start and every 60 s and deletes every finished job
row (done or failed) past its window, so a failed job also answers `404` once its window has passed
and the purge has run, and nothing piles up in the job store. Audio is erased on completion (ADR-010). The erased bytes stay in the write-ahead log until a checkpoint finishes, and an unfinished checkpoint is retried on the next purge tick.

These routes require a caller session or agent token in the `Authorization: Bearer` header. A missing, not-live or foreign-scheme token is refused with one plain 401; an unavailable token check answers 503. Each job is owned by the account the token resolves to. The `model` part is optional and ignored; one fixed downstream model, `BREAKER_WHISPER_FORWARDER_MODEL` or `whisper-1` when unset, serves every job. Per-request model selection is a later schema change. While an admin has switched the transcription service off, an upload is refused with 503 `{"error":"transcription is switched off"}` before it is read; jobs that wait stay queued with their audio.

**Forwarder check.** `GET /health/forwarder` answers `{"forwarder":"<word>"}` with one of `reachable`, `key_refused`, `not_reachable`, `switched_off` and `setting_unknown`. It reads the saved setting fresh. It makes one GET of `/health` at the service in use, and after a 404 one GET of `/v1/models`, sent with the key saved with that service; sync-api reads it for its admin test route and for `GET /v1/status`. Like `GET /health` it needs no token and is not a published proxy path. The body never holds the forwarder address or key. It answers 404 when no check is wired.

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

**Upload and queue caps (built).** The upload route checks the framing headers after the token and
rate limit checks and before it reads the body:

- no `Content-Length`, or any `Transfer-Encoding`: `411` `{"error":"length_required"}`;
- a `Content-Length` that is not exactly one value of plain digits, or does not fit a 64-bit number:
  `400` `{"error":"bad_content_length"}`;
- a declared length above `BREAKER_WHISPER_MAX_BODY_BYTES` (default 27262976, which is 26 MiB; 1 to
  67108864): `413` `{"error":"payload_too_large"}`.

The HTTP engine under the route may refuse a malformed or repeated `Content-Length` itself, before
these checks, with its own answer and without this JSON body. A reverse proxy in front must pass
`Content-Length` on and must not re-send the upload as chunked, or the upload is answered `411`.

The job queue is capped, and a refused upload stores nothing:

- queued jobs of all accounts at `BREAKER_WHISPER_MAX_QUEUED_JOBS` (default 200; 1 to 100000): `503`
  `{"error":"the queue is full"}`;
- queued jobs of one account at `BREAKER_WHISPER_MAX_QUEUED_JOBS_PER_ACCOUNT` (default 20; 1 to
  100000): `429` `{"error":"this account has too many queued jobs"}`.

The total cap is checked first, so an upload over both caps is answered `503`.
The queue answers carry `Retry-After: 30`. Only queued jobs count; a job being processed does not.
A value of these variables that is not a whole number in its range refuses the start.

**Worker count (built, ADR-052).** One job at a time unless `BREAKER_WHISPER_WORKERS` is
set to a whole number from 1 to 16. With more than one, up to that many jobs are forwarded at once,
but never two jobs of one account, so each account's jobs still start in the order they were sent.
Keep it at 1 for a CPU-bound downstream such as the default WhisperX container.

**Forward timeout and retries (built).** One call to the transcription service may take
`BREAKER_WHISPER_FORWARD_TIMEOUT_S` seconds, a whole number from 10 to 3600, 300 when unset; any other value
refuses the start. A failed call is tried up to three more times, 10 seconds apart. A call that ran into this
timeout is not: the service is busy with it, and the job is `failed` at once. A higher value lets a slow
service finish longer dictations, but one job then holds a worker for that long. The phone does not wait
that long: it gives up after its own server wait, 10 seconds unless changed, 60 at most. The time is for
the website, for other clients and for the job itself.

Breaker serves plain HTTP; TLS is the admin's choice through a reverse proxy in front of it (ADR-034).
