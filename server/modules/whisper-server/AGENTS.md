# AGENTS.md — server/modules/whisper-server/

## Purpose

Breaker's OWN server container: `/v1/audio/transcriptions` (async enqueue) +
FIFO queue worker + `/v1/jobs/{job_id}` (poll), **forwarding** audio to the
admin-configured downstream transcription service (F26/ADR-008). The target is
the service saved on the admin page, or `BREAKER_WHISPER_FORWARDER_URL` while
none is saved: that line is required, with no default, so the module never
picks Whisper X by itself.
Do NOT build a new transcription engine — this module never runs Whisper
itself; it queues, shapes the contract, and proxies.

**API (contract in `shared/api-contracts`):**
- `POST /v1/audio/transcriptions` — multipart `file` (audio bytes; this module checks no format, the downstream service decides), optional `model` (ignored),
  optional `language` (forwarded; see HTTP front) → `202 { job_id, status: "queued" }`
- `GET /v1/jobs/{job_id}?format=json|srt|vtt` → `{ status: queued|processing|done|failed, result:
  { text, segments[], language } | null }`; a queued job also carries `queue_position` (an integer of
  at least 1: one plus the queued jobs of every account created before it; present only while queued
  and only when the room is one, and absent when more than 1,000 are ahead and in every other state,
  ADR-052), plus a `words[]` member in the result when word
  timestamps are on and the reply carried any. `format=srt` or `format=vtt` on a done job answers a
  SubRip or WebVTT body (`application/x-subrip; charset=utf-8` or `text/vtt; charset=utf-8`) instead of
  JSON; on a job that is not done it answers the same JSON status body as without `format`. A value
  other than `json`, `srt` or `vtt` (case sensitive, an empty one included) answers 400
  `{"error":"unknown format"}` for any job that exists; the token, rate limit and unknown job answers
  come first, unchanged.
- Optional SSE streaming of partial segments (v1.1).
  Planned, not built: no streaming route exists.
- `POST /internal/v1/account-erase` (internal, ADR-066): sync-api calls it when an admin deletes an account. The proxy
  answers 404 for everything under `/internal/`. Header `X-Service-Key` (the service key this module shows sync-api);
  body exactly `{"account_id":N,"gone":true|false}`, N a whole number above 0, at most 4096 bytes. Answers, in the
  order of the checks: 401 `{"error":"unauthorized"}` (key missing or wrong, compared in constant time before the body
  is read), 413 `{"error":"payload_too_large"}`, 400 `{"error":"bad_request"}`, 503 `{"error":"unavailable"}` (the
  store failed, or `gone` is true and the write-ahead log could not be emptied), 200 `{"status":"erased"}`. The call can be repeated any
  number of times, also for an account that holds nothing. It erases every job of the account in every state, with its
  languages and seal targets, and every sealed copy of the account that waits for delivery, then empties the
  write-ahead log, waiting at most 500 ms for a busy file (sync-api gives up after 3 s; every other checkpoint keeps the
  connection's 5 s). When a reader keeps the log busy, the rows are gone and the id is kept, but erased bytes are still
  in the log: with `gone` true the answer is 503, and sync-api asks again; with `gone` false it stays 200, because the
  final call follows. Every later erase call (also with no row left), the purge tick and every start of the server empty
  the log again. No line is logged.
- Output formats (once done): JSON / SRT / VTT; word-level timestamps.
  Built: `subtitle/` writes SRT and VTT from the stored segments (one cue per non-empty segment, times
  rounded half up to the millisecond, hours never wrapped), `worker/` parses the downstream `words`
  into the result, and `http/JobFormat.kt` renders the requested format on the poll route.
- Word timestamps are opt-in: `BREAKER_WHISPER_WORD_TIMESTAMPS` is `true` or `false` (trimmed, any
  case), default `false`; any other value refuses the start and names the variable. When it is on, the
  forwarder adds the multipart part `timestamp_granularities[]` = `word` to the downstream call, and
  the stored result gains a `words` member after `segments`; when it is off, or the reply carried no
  word, the result is byte for byte what it was before.

**Implementation notes:**
- This module does not load a Whisper model. It forwards the WAV to the service saved on the admin page, or to the URL in `BREAKER_WHISPER_FORWARDER_URL` while none is saved (F26), as one OpenAI-style multipart request. The file part is named `audio.wav` with content type `audio/wav`. The other parts (model, response format, and language or word timestamps when set) are set by this module. The downstream service must accept that request shape; by default the target is Whisper X's existing interface. This module reads the admin's transcription-service row from sync-api before each job and keeps the answer for 10 seconds. This module's job is to make the FRONT of that forwarding
  OpenAI-shaped, queued, and admin-swappable — never to patch the downstream
  container.
- Diarization exists downstream but is NOT needed for this single-speaker
  dictation endpoint (leave it alone; don't wire it in here).
- **Formatting is NOT this module's job** — the app calls the existing
  `/v1/chat/completions` endpoint separately (see `android/modules/format`).
- Concurrency: this module's own queue + worker (one job at a time by default) is what prevents
  concurrent callers (multiple users, plus any agent tokens per F27) from
  hammering the downstream engine at once — that is the reason this module
  exists as its own container instead of as a patch to Whisper X (F23).
- Health: `GET /health` → `{ status: "ok", uptime }`, unauthenticated. `uptime` is the running time rendered as `HhMmSs` (for example `1h2m3s`), measured from a monotonic clock (`System.nanoTime`), so a wall-clock step cannot change it and it never runs backwards. The forwarder URL is deliberately not part of this body: the route is open, and that URL names where the internal inference engine lives. `uptime` is rendered on each request from the start mark taken at startup.

**Build phase:** Phase 4; it can start right after Phase 0. The token check client (`HttpTokenCheck`, `http/HttpTokenCheck.kt`) is built and wired into both transcription routes; the two internal token-check routes it calls are built in `sync-api`. The enqueue route (`POST /v1/audio/transcriptions`) resolves the caller's account with `HttpTokenCheck.use` (which moves a live session token's expiry) before reading the upload; the poll route (`GET /v1/jobs/{job_id}`) uses the read-only `peek` check. A missing, not-live or foreign-scheme token is refused with one plain 401, an unavailable token check answers 503 (`{"error":"unavailable"}`), and a job is owned by the account the token resolves to, so a foreign account's job id answers the same 404 as a missing id. This module asks sync-api over HTTP whether a token is live and fails closed when it cannot (ARCHITECTURE R31, ADR-015). Requires `BREAKER_WHISPER_SYNC_API_URL` and exactly one of `BREAKER_WHISPER_SYNC_API_SERVICE_KEY` (the key itself) and `BREAKER_WHISPER_SYNC_API_SERVICE_KEY_FILE` (the path of the key file sync-api makes; see Token check client). Needs first: `api-contracts`.

## Invariants
- Correct JSON for a known test WAV (golden transcript match).
- Word timestamps present when the setting is on; SRT/VTT output valid.
- Two concurrent requests don't corrupt state (queue works).
- Existing `/v1/chat/completions` behavior unchanged (regression).
- A missing, not-live or foreign-scheme token is refused with one plain 401 and nothing is enqueued; an unavailable token check answers 503 (`{"error":"unavailable"}`, error-only) before the upload is read; a foreign account's job id answers the same 404 as a missing id.
- After an erase with 200 no row of the account is in any table. With `gone` true, 200 also means that no erased byte is
  in the database file or its log. With `gone` false, a reader that holds the log can delay that.
- After an erase with `gone` true no later upload of that account is stored (the public route answers 401); an erase with
  `gone` false never lifts that.
- With a blank service key the erase route answers 401 to every call, also to a call with an empty header or none.

- two concurrent requests serialize
- order preserved
- worker restart resumes the queue
- failures surface as `failed` with a clear error
- retry 3× at 10 s verified; a request timeout is not tried again
- audio deleted on completion (F28). The erased bytes stay in the write-ahead log file until a checkpoint finishes; a checkpoint that does not finish is retried on the next purge tick.

**FIFO transcription queue (F23):** the transcription service is CPU-bound —
concurrent requests would contend. A queue serializes jobs:
- `POST /v1/audio/transcriptions` → enqueue → `{ job_id, status: "queued" }` (`job_id` is a JSON string).
- By default a single worker processes one job at a time (strict FIFO, fair across users),
  forwarding the uploaded audio bytes unchanged (this module does not check or convert the format or the sample rate) to the **admin-configured
  transcription service** (F26) — Docker network, IP, or external URL. The
  worker never starts the next job until the active one returns.
- Worker count (ADR-052, accepted): `BREAKER_WHISPER_WORKERS`, optional, default 1, a whole number
  from 1 to 16 (trimmed); anything else refuses the start and names the variable. With N above 1,
  `QueueWorker.run()` recovers interrupted jobs once, then runs N loops that share one wake channel
  (a loop that claims a job wakes a peer). `JobStore.claimNext` (one `BEGIN IMMEDIATE` transaction)
  refuses a claim while N jobs are processing, and otherwise takes the oldest queued job whose
  account has no job processing: never two jobs of one account at once, each account's jobs start in
  the order they were sent, and a later job of another account may go ahead of a busy account's
  job. With 1 the claim is exactly the old one. The forwarder may then get up to N calls at once.
  `queue_position` is reported only with one worker (then the claim is plain creation order and the count
  is exact) and reads at most 1,001 rows (`JobStore.positionCap`, 1,000): more ahead than that answers no
  position.
- Poll rate limit (ADR-052 decision 7, built): `GET /v1/jobs/{job_id}` counts a SESSION token's polls per
  account (`BREAKER_WHISPER_POLL_RATE_LIMIT_PER_MIN`, optional, default 120, whole number 1..10000, a bad
  value refuses the start and names the variable; absent means 120, not off), fixed 60 s window keyed by
  accountId, 429 with `Retry-After`, counters in memory. Agent tokens keep their own limit and are not
  counted here. The deploy stack does not set this variable, so the default applies.
- `GET /v1/jobs/{job_id}` → `{ status: queued|processing|done|failed, result }`.
- Jobs persist in SQLite → restart-safe (no queued audio lost).
- No priority in v1; the job size cap is built, per-user rate limits are built (T18).
  Built: the upload size cap (413 above the audio limit). Built: per-user rate limits
  (`BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN`, optional, off when absent, whole number
  1..10000, fixed 60 s window per account keyed by accountId, 429 with `Retry-After`
  before the upload is read; counters in memory, reset on restart).
  The code is `http/UserRateLimit.kt`, the check is in `TranscriptionRoutes.kt` (POST
  only, runs after the T19 check so a T19-refused request uses no account slot) and the
  setting is in `WhisperConfig.kt`.
- **Agent-token request limit (T19), built and optional.** Off unless
  `BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN` is set to a whole number from 1 to 10000; a blank,
  zero, negative, text or larger value refuses the start and names the variable. Only a live
  token of kind agent is counted: a session token is never limited. Each token has a fixed
  60 second window that opens at its first counted request. Over the cap,
  `POST /v1/audio/transcriptions` and `GET /v1/jobs/{job_id}` answer 429 with a `Retry-After`
  header in whole seconds (rounded up, at least 1), before the upload is read and before the job
  lookup. One counter per token serves both routes; it lives in memory under a SHA-256 of the
  presented token (never the token), so a restart resets it. A token that fails the token check
  is 401 first and is never counted; an unavailable token check answers 503 and creates no
  counter. The code is `http/AgentRateLimit.kt`, the check is in
  `TranscriptionRoutes.kt` and the setting is in `WhisperConfig.kt`.
- **Result retention:** a completed job's `result` stays fetchable for the result window after the job finished. The window is set by `BREAKER_WHISPER_RESULT_TTL_S` (default 600 seconds, that is 10 minutes; range 1 to 86400). Every `GET /v1/jobs/{job_id}` inside that window returns the same result. After the window the answer is `404` (unknown or expired), and the purge deletes the finished row at most about 60 seconds later. Until then the result sits here in **plaintext**, same as the queued audio does before the job finishes.
- **Finished-row purge (built).** `worker/PurgeLoop.kt` runs beside the worker (a child of the worker job, so the shutdown that cancels and joins the worker stops it too): it calls `JobStore.purgeFinished()` at start and then every 60 s (`PurgeLoop.INTERVAL`, fixed, no setting). `purgeFinished` deletes every `done` and `failed` row whose `finished_at_ms` is at least the result window old (the same cutoff the fetch uses), then truncates the write-ahead log; a truncation that does not finish is retried on the next purge tick, until one finishes; `queued` and `processing` rows are never touched. So an un-fetched result and a job row no longer stay forever: a done job answers 404 from the end of its window (the fetch clears it lazily, as before), and a failed job answers 404 at most about 60 s after its window ends, once the purge has deleted its row. An id is never handed out again after its row is deleted (`AUTOINCREMENT`). A purge that throws is only a missed tick: it is retried on the next one and logs one line, purge failed (<class name>), the class name only. `purgeExpired` (24 h) and `purgeTtl` (clear results, keep rows) are kept and tested but not wired: `purgeFinished` covers both. `BuildPurgeLoopTest`, `PurgeLoopTest` and `JobStorePurgeFinishedTest` pin it, and the whisper-server contract test pins that `main` runs it.

**Retry + audio lifecycle (F28):** failed jobs auto-retry **3× at 10 s
intervals** before failing, except after a request timeout, which fails the job at once. The audio file is deleted once the job finishes
(success or final failure) — audio is erased from the database at that point, and from the write-ahead log once a checkpoint finishes; while a
job is queued or processing, its audio sits in this module's SQLite store
(ADR-010), which is the honest at-rest statement, not "server memory only"
(ADR-018). The deploy backup scrubs the whisper-server copy it makes: queued and processing jobs are removed from that copy, and the audio and result text of every job are erased. A copy that cannot be scrubbed is not kept. So queued jobs are not restorable from a backup. The completed **result** (above) persists longer than the audio
does: it stays fetchable for the result window (default 10 minutes, at most 24 hours),
not deleted on finish, because the requester has to have a chance to actually poll for it.

**Owner sealed-box step (ADR-018; the hand-off is ADR-060):** the requester —
owner device or agent token — always gets its own plaintext result back from
`GET /v1/jobs/{job_id}`, unchanged, on the retention schedule above.
Separately, when the requester was an agent token, this module looks up the
owning account's box public key (the token already carries an owner
account, ADR-009). **If the account has no box public key** — pre-Phase-19
and never yet logged in, or mid-reset (ADR-018) — no sealed copy is made and
nothing is sealed and nothing is written to the outbox; the agent's own
`GET /v1/jobs/{job_id}` read is unaffected either way, so nothing about F27
breaks for that job. If the account does have a box public key, this module
seals the sync body of the result (v 1, text, source `server`, model `server`, duration_ms,
created_at = the queueing time of the job; `worker/SealedCopyBody.kt`, ADR-006 P5) to it with
**libsodium `crypto_box_seal`** (the shared SealedBox.seal module; ADR-018), then
writes it to the outbox, wakes the forward loop (ADR-060), and the loop posts it to sync-api.
Both are built. No account has a box public key until the key bootstrap ships
on the phone and on the website, and the enqueue route passes the owner's
box public key of an agent token's account as the seal target; a bad key is
not sealed and never fails the job, so the no-key rule above is what covers
the case where no key exists, not a separate check.

## Owns
/v1/audio/transcriptions + FIFO queue worker + job API, forwarding to the admin-configured service, and (for agent-token jobs whose owner has a box public key) sealing a copy of the completed result to that key for the sync-api pending-sealed store (ADR-018). The seal step is built: the worker seals the copy with `SealedBox.seal` from the shared seal module (`worker/ResultSealer.kt`), and the forward loop (ADR-060) hands the copy to sync-api.

## Public Interface
TranscriptionApi, QueueWorker

## Depends On
- server (registered in modules.toml)
- shared_api_contracts (registered in modules.toml)
- shared_seal (registered in modules.toml)

## Does Not Own
- The configured transcription service itself
- Auth (sync-api)
- TLS and certificates: Breaker serves plain HTTP; an admin who wants https puts a reverse proxy in front (ADR-034)

## Test Locations
- Unit (Kotlin/Ktor, ADR-017): `server/modules/whisper-server/src/test/kotlin/`, created with the module's first code. Run: `./gradlew :server:modules:whisper-server:test`. Seal-step tests: `SealedCopyBodyTest`, `SealedCopyRealPathTest`, `SealedForwardWakeTest`, `ResultSealerTest`, `QueueWorkerSealTest` and `ResultSealerSourceScanTest` under `src/test/kotlin/dev/breaker/server/whisper/worker/`, `SealTargetKeyTest` under `src/test/kotlin/dev/breaker/server/whisper/jobs/`, and `ResultSealerInteropTest` under `src/test/kotlin/dev/breaker/server/whisper/` (the interop test reads its vector file by path and fails with a message naming that path while the file is absent).
- Token check client: `server/modules/whisper-server/src/test/kotlin/dev/breaker/server/whisper/http/HttpTokenCheckTest.kt` runs `HttpTokenCheck` against a local fake server on 127.0.0.1: live, not live, unavailable (403, 500, no account number, refused connection, timeout), both paths and both headers, an empty or non-ASCII token never sent, a blank address or key refused, and nothing printed.
- Token check client, bounded answer: `server/modules/whisper-server/src/test/kotlin/dev/breaker/server/whisper/http/HttpTokenCheckBoundTest.kt` runs `HttpTokenCheck` against fake servers that send too many bytes, exactly 4096 bytes, headers and then a body held back past the total timeout, a partial answer then a held body, a normal answer and a 401, and a closed port. `server/modules/whisper-server/src/test/kotlin/dev/breaker/server/whisper/http/HttpTokenCheckSocketCloseTest.kt` runs `HttpTokenCheck` against a dribbling fake server and asserts that when the total deadline fires the body subscriber cancels itself and closes the socket so the exchange is not left open (BUILT). `server/modules/whisper-server/src/test/kotlin/dev/breaker/server/whisper/http/HttpTokenCheckEarlyStopTest.kt` runs `HttpTokenCheck` against a fake server that answers 200 with Content-Length 100 MB then writes 1024-byte chunks with a 1 ms pause, and asserts that when the client cancels at the 4096-byte cap the server's write fails with IOException, the answer is Unavailable, and the chunk count at the failed write is below 1500 (a cap raised a thousand times would need about 4000).
- Sealed-box fence: `server/modules/whisper-server/src/test/kotlin/dev/breaker/server/whisper/SealedBoxOpenFenceTest.kt` scans `src/main` and fails if any main file calls `SealedBox.open` (the server seals a copy for the owner, it never opens one), with a control that shows the scan reports the token and stays quiet on `SealedBox.seal`. A second scan, `SealedBoxOpenSpellingFenceTest`, also fails on a constructor call, a call split over lines, a lower-case instance call, and any file that names `SealedBox` and calls `.open(`.
- Contract: `tests/contract/test_whisper_server_contract.py`. Run: `python3 -m unittest discover -s tests/contract -t tests/contract -p test_whisper_server_contract.py`
- Every run must report more than 0 tests. A mistyped path or pattern runs nothing and still prints OK.

## Test Requirement
Every test added or touched for this module must be proven to fail loudly:
break the protected behavior on purpose, confirm the test fails and says why,
then restore the code. A test that only ever passes proves nothing. This
applies to every tier and invariant listed above, not only the ones that seem
fragile.

## How This Module Is Built
One engineer owns this module and delivers it as one pull request, working on
one module at a time. The owner does not write the module's code. The owner:
- splits the work into sub-modules and has sub-agents write each one, code and
  tests;
- coordinates and orchestrates those sub-agents, checks every piece of their
  work, and sends back anything that is wrong until it is right;
- convenes a small council of sub-agents to advise on design, risks and tests
  before and during the build;
- hands the finished, checked module directly to the reviewer as a single pull
  request.
The owner's own work is orchestration, checking and correction, not writing
code.

This is how the project's own team builds modules. It is recommended for AI
agents, not required: an outside contributor may write the code themselves
(`.github/CONTRIBUTING.md`).

## Known Gotchas
- **The set of gone accounts** (`jobs/AccountErase.kt`) lives in memory. It is read and written only inside store
  transactions, which run one at a time, so an upload with a token checked before the delete is refused when it
  arrives after the erase. A check outside the transaction would let it through. A restart empties the set; it also
  ends every upload under way, and account ids are never used again.
- **A job that is erased under the worker** ends quietly: `beginRetryAttempt`, `complete`, `completeWithSealed` and
  `fail` throw `JobGoneException`, which is never retried, and so does `sealTarget` for an id whose row is removed (an
  id never handed out answers null). The worker asks `stillThere` before each retry pause. Do not add a store call
  between the claim and the forward: a shutdown that cancels there ends the worker early. A forward that is under
  way is not cancelled: its result is dropped, and the loop is free when the forward returns, at the latest at the
  request timeout. A pause that is under way runs to its end.
- **Sealed copies of an erased account** that the forward loop has read already are still handed over once; sync-api has
  no such account then, or drops the copy with the account, and the loop's delete finds no row.
- On main this module has source code: the database, the job store, the queue worker, the forwarder, the HTTP front and the runnable entry point (`WhisperServer.kt`, `WhisperConfig.kt`).
- On main: a runnable entry point, `main`, configured by `BREAKER_WHISPER_HOST`,
  `BREAKER_WHISPER_PORT`, `BREAKER_WHISPER_DB` and `BREAKER_WHISPER_FORWARDER_URL`; it binds 127.0.0.1 by default,
  refuses a bad configuration, and shuts down cleanly with the active job put back in the queue. An `IOException`
  while reading an upload is a failure of its own, never a 413. The forwarder URL must be
  http/https with a host and must not carry a userinfo component (`user:pass@`): a userinfo is
  refused at config time with a message naming `BREAKER_WHISPER_FORWARDER_URL`, because it can
  smuggle credentials into the downstream URL and hide a misconfigured proxy. The scheme and
  host checks are unchanged. The sync-api URL (`BREAKER_WHISPER_SYNC_API_URL`) is refused the
  same way, because it carries the service key header.
- It runs as a distribution: `./gradlew :server:modules:whisper-server:installDist` builds `build/install/whisper-server/`, entry `dev.breaker.server.whisper.WhisperServerKt`; the deploy images copy that tree. Main blocks until shutdown: the HTTP engine and the worker loop are daemon threads, so main must not return while the service is up.
- The link from whisper-server to sync-api is an HTTP contract, not an import. whisper-server asks sync-api over HTTP whether a token is live, and which transcription service is saved, through its internal routes and a service key. The link is plain HTTP, and the service key is sent in a header on each call, so the sync-api internal address is meant to stay inside the server stack. The deploy sets that address to the stack's own address and does not check it. No code imports sync-api, so no sync-api entry is listed under Depends On, and modules.toml lists none.
  The hand-off of the sealed copy to sync-api (ADR-018) is built: the transport is ADR-060, a durable outbox in this module's database and a forward loop that posts to sync-api's pending-sealed intake.
- FIFO: with the default worker count, never start the next job until the active one returns; with
  N workers, never two jobs of one account at once (ADR-052); retry 3× at 10 s, and no retry after a request timeout.
- Written in Kotlin on the JVM with Ktor (ADR-017). The body of the sealed copy is built with the sync body codec of api-contracts (`worker/SealedCopyBody.kt`). The sealing code comes from the shared seal module.
- The seal step only ever runs for an agent-token job, and only seals a copy (the sync body)
  — it never replaces the plaintext result the requester itself polls for
  (ADR-015's job contract is unchanged, ADR-018).
- Sealing is unauthenticated by construction (`crypto_box_seal`): this module
  trusts whatever `box_pubkey` sync-api's token check hands back (no account has one until the key bootstrap ships). It is not a defense
  against an attacker who can already write that row, and the pending-sealed
  store it forwards to is only as trustworthy as whoever can write to it —
  a forged row there converts into an ordinary-looking transcription on the
  owner's next login, with no review (T26, ADR-018).
- An owner account with no box public key yet gets no sealed copy, not a
  dropped job and not a plaintext one — see the Owner sealed-box step above.
- A job-store failure never ends the worker, and never holds its slot forever: each store call
  goes through one retry helper that pauses and tries again, a failed complete or fail is held
  and re-sent, and a cancelled worker still stops at once. The helper is bounded to 10 attempts
  (`MAX_STORE_ATTEMPTS`): after the tenth failure it gives up, fails the job (if the call carries
  one) with the plain reason `store call failed after 10 attempts` - the store exception message
  is never copied in, it can carry a path or a key - and frees the single slot instead of
  looping. A `CancellationException` is always rethrown first (it is a shutdown, not a store failure, so it is never logged or retried).
  The places this module logs are `worker/QueueWorker.kt`: the store-failure line, the failed forward wake line, the sealed-copy failure line, the outbox cap refusal line and,
  through its function `logWorkerLine` (defined in `worker/QueueWorker.kt`), the purge-failure line (`worker/PurgeLoop.kt`), the sealed-forward lines (`worker/SealedForwardLoop.kt`) and the sealed-copy refusal line (`worker/ResultSealer.kt`); and
  `worker/ResultSealer.kt`: the sealed-copy refusal line, also through `logWorkerLine`.
  Each failure line carries the exception class name (only the refusal line also carries the plaintext byte count) -
  never the exception message, the audio or the result.
  `SourceScanTest` allows `Logger` in that one file only (it is still reported
  in every other main file) and `QueueWorkerLoggingTest` pins what the line may contain.
  `QueueWorkerStoreExhaustionTest` pins the bound: a claim that never recovers is attempted
  exactly ten times and the slot is freed; a complete that never recovers fails the job with the
  plain reason. Reason: a store failure that stalls the queue without a trace is worse than one
  minimal line, and one that holds the slot forever is worse than a failed job.
- A 403 from sync-api keeps the sealed copies and writes one warning line at most once an hour (the first line of a refusal at once). A copy older than the retention is dropped and counted. The sealed forward logs counts only.
- A seal failure never ends a job: a sealed-copy body over 524,288 bytes, an invalid owner key or any seal failure gets no copy and the job still completes; the sealer writes one log line with the exception class name and the plaintext byte count, the worker writes one with the exception class name only, and neither writes the key, the sealed text or the result; the seal target is read once, at the start of the job. Enqueue refuses a seal target that is not canonical base64 of exactly 32 bytes (the same rule the sealer applies, defined once in `jobs/SealTargetKey.kt`) with an `IllegalArgumentException` whose message never echoes the key text; a null seal target means no copy.

## Forwarder contract
- A forwarder must bound its own call: it must not make an unbounded HTTP request. The forwarder sets a 10 second connect timeout on its client and the configured request timeout (300 seconds when unset) on each request, so each call is bounded. The body read after the response has no timer of its own.
  The worker's retry logic assumes each forward completes in a reasonable time.
- The stored error text is bounded at 500 characters (JobPolicy.ERROR_TEXT_LIMIT).
  The worker applies .take(ERROR_TEXT_LIMIT) to the full formatted failure string.
- The forwarder is `HttpTranscriptionForwarder`. It makes ONE attempt per call and never retries
  itself; the queue worker owns the retry schedule (three retries after the first call, four attempts in all, 10 s apart).
  A failure with `retryable = false` ends the job after that attempt. Only a request timeout is one: the service is
  busy with the first call, and another call would wait behind it. A connect timeout is tried again, because the
  service never got the job. The stored error names the attempts made, `failed after 1 attempt: ...` for one.
- It asks the downstream for `verbose_json` (`response_format=verbose_json`).
- `TranscriptionResponse` reads a plain-text body as the text, with no segments and an empty language.
- The request timeout is `BREAKER_WHISPER_FORWARD_TIMEOUT_S` (optional, whole seconds from 10 to 3600, default 300);
  any other value refuses the start and names the variable. The phone does not wait that long: it gives up after its own
  server wait, 10 seconds unless changed, 60 at most. The time is for the website, for other clients and for the job
  itself. `buildDownstreamConfig` in
  `WhisperServer.kt` hands it to `DownstreamConfig.requestTimeout`. It bounds the wait for the answer of one call,
  so a downstream that never answers holds a worker for that long and not longer. Tests: `WhisperConfigForwardTimeoutTest`,
  `BuildDownstreamConfigTest`, `ForwardTimeoutIsFinalTest`, `ConnectTimeoutIsRetriedTest`.
- Failure messages are fixed strings: they never contain the downstream URL or the API key. The forwarder adds an `Authorization` header only when a key is saved with the service, and sends it only to the address saved with that key; the service of the environment line gets none.
- Which service a job goes to is asked before the job is claimed. `HttpSettingReader` reads sync-api's
  `GET /internal/v1/transcription-service` with the service key (1 s to connect, 2 s in all, no redirect), and
  `ServiceSetting` keeps the answer for 10 seconds. A saved service wins. Only a 200 with `"saved":false` lets the
  environment line count; any other answer, a body over 16384 bytes or a timeout is no answer, and the last known
  setting goes on. With none known, or with the service switched off, nothing is claimed: no try is used, no slot is
  held and the audio stays. A job that runs ends where it began.
- While the service is switched off, `POST /v1/audio/transcriptions` answers 503
  `{"error":"transcription is switched off"}` without `Retry-After`, after the token check and before the limits; nothing
  of the upload is read. An unknown setting refuses nothing: the job is queued and waits.
- Address and key travel in one unchangeable `DownstreamConfig`, so a key never meets another address. For a saved
  service the address is checked at the connection (`AddressRule.kt`, `CheckedResolver.kt`): a link-local or 0.0.0.0/8
  address is refused, also when a name leads to it, and private and loopback addresses are allowed. The address of the
  environment line is the owner's own and is not checked. No redirect is followed and no proxy is used.
- `GET /health/forwarder` reads the setting fresh and answers one word: `reachable`, `key_refused`, `not_reachable`,
  `switched_off` or `setting_unknown`. It asks `/health`, and only after a 404 `/v1/models`, with the key saved with
  that service.
- A 2xx answer whose content type is not JSON is refused before parsing, so the plain-text branch
  of `TranscriptionResponse` is reached only by direct callers, never through the forwarder.

## Token check client
- `TokenCheck` is the port that asks sync-api over HTTP whether a presented token is live: `use` (moves a session token's expiry) and `peek` (read only). `HttpTokenCheck` is the adapter: it POSTs to `/internal/v1/token/use` or `/internal/v1/token/peek`, with the service key in `X-Service-Key` and the presented token in `X-Presented-Token`. A live answer may carry `box_pubkey` (base64 of the owner's 32-byte box public key); `TokenAnswer.Live.boxPubkey` holds it when it decodes to exactly 32 bytes and is null otherwise. The enqueue route passes the owner's box public key of an agent token's account as the seal target; a bad key is not sealed and never fails the job.
- The answer is `Live(accountId)` for a 200 whose body parses as `"account_id":N` with N a whole number of 1 to 18 digits, N at least 1, followed by optional white space and then a comma or closing brace, and whose top-level `"kind"` is exactly `session` or `agent`; `NotLive` for a 401; and `Unavailable` for anything else (403, 3xx, 5xx, a 200 without a clean account number, a 200 with account number 0, a 200 with no top-level kind or another kind, 19+ digits, `12abc`, `7.5`, `-3`, a refused connection, a timeout). No redirect is followed. The caller answers 503 on `Unavailable` and enqueues nothing.
- A token that is empty, or holds a character outside visible ASCII, is answered `NotLive` without a call.
- **Service key from a file (built).** `BREAKER_WHISPER_SYNC_API_SERVICE_KEY_FILE` names the key file sync-api makes at first start (sync-api's `ServiceKeyFile`); whisper-server only reads it, never makes, changes or removes it. `config/ServiceKeyFileReader.kt` keeps sync-api's read rules as a copy (no module imports another): a file larger than 44 bytes is refused without being read, a file whose mode gives group or others any bit is refused (so are a file system without POSIX permissions and a missing file), a symbolic link is refused, and the text must be exactly 43 characters of the URL-safe base64 alphabet with one trailing newline allowed. Exactly one of `BREAKER_WHISPER_SYNC_API_SERVICE_KEY` and `..._FILE` must be set: neither or both refuses the start and names both. Every refusal names the variable and the path, never the key text, and `WhisperConfig.toString()` prints `<redacted>` for the key. The file is read once at start: after a key rotation (delete sync-api's file and restart sync-api) whisper-server must be restarted too. Because the file is owner-only, the deploy must run whisper-server as the uid that owns it (a deploy concern, not this module's). `WhisperConfigServiceKeyFileTest` pins it. The deploy stack does not use this route: it passes the key to whisper-server as an environment value (`BREAKER_WHISPER_SYNC_API_SERVICE_KEY`).
- The call is bounded: 3 s to connect and 5 s in total, and the 5 s cover the answer body as well as the headers; the answer body is read up to 4096 bytes, more is `Unavailable`. Every failure of the call except a cancel of the caller is `Unavailable`. When the total deadline fires, the body subscriber cancels itself and closes the connection so the exchange is not left open (BUILT). The token and the key are never logged or put in an error text.

- **Sealed forward settings (built).** `BREAKER_WHISPER_SEALED_RETENTION_S` (optional, default 86400, whole seconds 60 to 604800) keeps an undelivered sealed copy for that long, and `BREAKER_WHISPER_SEALED_RETRY_S` (optional, default 30, whole seconds 1 to 3600) is the wait between passes; a stored copy cuts short the wait after a clean pass. A value outside its range refuses the start and names the variable. The deploy stack does not set either variable, so both defaults apply.
- The sealed forward runs as a child of the worker job. It reads the outbox oldest first and calls `POST /internal/v1/pending-sealed` on sync-api with the service key, one request at a time, and logs counts only. Within one pass it re-reads around accounts the intake answered full, up to a fixed number of reads per pass, so a full account cannot hold the batch against the others; a pass in which no account answered full reads one batch, exactly as before. The outbox holds at most 10,000 rows (`SealedOutbox.MAX_OUTBOX_ROWS`): at the cap a completed job still finishes but writes no copy, and the refusal is counted in one fixed log line, so the disk the outbox can use is bounded (ADR-060).

## HTTP front

- The two public routes live in `http/TranscriptionRoutes.kt` and are installed by
  `http/TranscriptionApi.kt` (`TranscriptionApi(store, wakeWorker).install(app)`), the module's
  public entry point. The runnable entry point ships here; the engine is CIO, and tests use
  `embeddedServer`.
- `POST /v1/audio/transcriptions` takes a multipart `file` part (required); an optional `model` part
  is accepted and ignored, and an optional `language` part is checked and forwarded. It enqueues a job and answers
  `202 { job_id, status: "queued" }` (`job_id` a JSON string), then wakes the worker.
- The upload cap is 25 MiB (`MAX_AUDIO_BYTES`), the OpenAI audio-transcriptions limit this
  OpenAI-shaped front follows. It is enforced while the part is read (a counted read plus Ktor's
  form-field limit), never by reading the whole body first; over the cap is `413`.
- A missing or empty `file` part is `400`; a missing or blank `model` part is accepted and ignored.
- **Language (built).** `http/LanguageField.kt` reads the first `language` part, trimmed: absent,
  blank or `auto` (any case) means "let the service detect it"; a tag of 2 or 3 ASCII letters,
  optionally followed by any number of subtags of 1 to 8 letters or digits (`en`, `yue`, `en-US`,
  `zh-Hant`, `zh-Hans-CN`), is kept as its primary subtag in lower case (`en`, `yue`, `en`, `zh`,
  `zh`); anything else also means detect, so no value answers `400` for the language. The code is
  stored with the job in `job_languages`
  (schema version 2, `db/SchemaV2.kt`): a table of its own so the `jobs` columns keep their storage
  order with the audio last, one row per job, 2 or 3 lower-case letters by a CHECK, removed with its
  job by the foreign key and removed by the store as soon as the job is done or failed (it is only
  needed for the forward, like the audio). The claim carries it (`ClaimedJob.language`), the worker
  passes it on every attempt (`ForwardRequest.language`), and `HttpTranscriptionForwarder` adds a
  `language` multipart part only when there is one; a request whose language is not 2 or 3 lower-case
  letters is refused before any call, so no value can forge another part. A version 1 database is
  upgraded in place; its queued jobs have no language. Rolling back to a build without this change
  needs a restore of the database file: an older build refuses a schema 2 file. A well-formed tag the
  transcription service does not know is forwarded as it is; whether the service then refuses the job
  is not tested here. Tests: `TranscriptionLanguageRouteTest`,
  `JobStoreLanguageTest`, `SchemaV2Test`, `QueueWorkerLanguageTest`, `LanguageMultipartTest`.
- `GET /v1/jobs/{job_id}` answers `{ status, result }` for a known id and `404` for an unknown one;
  a `failed` job also carries the stored `error`. Results stay fetchable for the result window
  (see Result retention above).
- **Honest limits of this slice:** the `model` part is optional and ignored (the forwarder sends one model name for every job, `BREAKER_WHISPER_FORWARDER_MODEL`, `whisper-1` when unset); the account of a job is the one the
  token check names (the owner constant `OWNER_ACCOUNT_ID` in `http/TranscriptionRoutes.kt` is declared but not used by the route logic); no audio-format check is done (the downstream service decides).
- `json/Json.kt` holds the one shared `escapeJsonString`, used by both the forwarder and the HTTP
  layer so the two cannot disagree about escaping.
