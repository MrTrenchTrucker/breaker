# AGENTS.md - android/modules/stt-server/

## Purpose

Client for Breaker's own `whisper-server` job queue (primary path). This
client never talks to the Whisper X container directly; it talks to
Breaker's server, which forwards to whichever transcription service the
admin has configured.

**Build phase:** Phase 5. Needs first: `core` (on main) and `api-contracts`.

## Owns
Enqueue + poll against Breaker's `whisper-server`; present the result as a
single `SttResult` once the job completes.

## Public Interface `core.SttEngine` (server path).

`class SttServerEngine(target: () -> ServerTarget, limits: ServerLimits = ServerLimits())`
implements `core.SttEngine`. `ServerTarget(base, key, waitSeconds)` is a plain public class
whose `toString` is fixed text; `waitSeconds` (Int, null for no cap) is the server wait of the app's
setting, and the engine does not clamp it. `serverWaitMs(waitSeconds, clipMs)` of core adds the length of the clip, up to
`MAX_SERVER_WAIT_MS` (5 minutes, the largest budget), and caps the whole attempt; the app's phone cap calls the same function. The provider is called once per call, so the
address and the key of a call come from one read. The app supplies it; this
module reads no settings and no storage.

The two-provider constructor `SttServerEngine(serverUrl, apiKey, limits)` stays
as an adapter over it. It builds the target with the address read first; the key
provider is called only when the address is usable, as before.

`ServerLimits` is a public data class holding every time limit and call count of
one transcription call. The size caps are separate constants: the reply size
(4 MiB), the job id length (128 characters) and the server text shown to the
user (160 units). Its defaults are listed under Known Gotchas.

**In:** `SttRequest` (WAV bytes, duration, `model`, `language`).
**Out:** `SttResult.Success(text, segments, language)` or
`SttResult.Failure(error, detail)`. `detail` is one fixed sentence from
`FailureSentences`, or, for a failed job, the server's failure text after
cleaning.

`transcribe` blocks, never throws, and never runs past its budget. The budget
is `baseBudgetMs + clipFactor * clip length`, capped at `maxBudgetMs`, measured
from the start of the call; when the target carries a `waitSeconds`, the attempt's overall deadline is
the smaller of that budget and the wait. The engine keeps no state between calls.

The job-queue mechanics (enqueue, poll, backoff) stay behind this port, so
`transport` and everything above it needs no change.

**API (async job contract, see `shared/api-contracts`):**
- `POST {base}/v1/audio/transcriptions`, multipart: part `file` (the WAV bytes,
  `audio.wav`), part `model`, part `language`. Expects `202` and a job id. The
  POST is never repeated. The in-repo server ignores the `model` part (its configured
  model serves every job). It reads the `language` part and forwards a usable code to
  the transcription service; an absent, blank, `auto` or unusable value means the
  service detects the language, and is never an error.
- Poll `GET {base}/v1/jobs/{job_id}`. The first poll waits 500 ms; each later
  pause is 1.5 times the one before (at least 1 ms more), capped at 2 s; at
  most 600 polls. `queued` and `processing` keep polling; `done` gives the
  success; `failed` gives a failure with the server's text, cleaned: the key is
  removed, long token-like runs are redacted, and the text is cut to 160 units.
- **This endpoint lives on Breaker's `whisper-server`, built in Phase 4**, not
  on the Whisper X container, which this client never addresses.
- Auth: `Authorization: Bearer <key>` on every call (the POST and each poll),
  with `Accept: application/json`. The key is never logged or stored, and never
  appears in a failure text. A key with a CR, LF or NUL is refused before
  anything is sent.

**Answers and results (fixed):**

| Answer | Result |
|---|---|
| POST 202 | go on and poll |
| POST 401, 403 | `OTHER`, key refused |
| POST 413 | `OTHER`, too large |
| POST 400 | `OTHER`, no recording (the in-repo server sends it for an empty or missing file part) |
| POST 404 | `SERVER_UNREACHABLE`, no endpoint (the in-repo server never sends it) |
| POST 429, 5xx | `SERVER_UNREACHABLE`, not taking work (429 and 500 are sent by the in-repo server); a 429 also carries the server's Retry-After on the failure (`SttResult.Failure.retryAfterSeconds`): seconds only, digits only, 1 to 3600, a single value, else null; the engine never waits for it and the sentence holds no number |
| POST any other status | `OTHER`, unexpected status |
| poll 200, `done` | success with text, segments and language |
| poll 200, `failed` | `OTHER`, the job's failure text, cleaned |
| poll 200, `queued` or `processing` | poll again |
| poll 200, unreadable or wrong fields | `OTHER`, bad answer |
| poll 401, 403 | `OTHER`, key refused |
| poll 404 | `OTHER`, job gone |
| poll 429, 5xx, or a lost connection | counted as transient; up to 3 in a row are tolerated, and the next one ends the call with that failure (a 429 ending the call carries its Retry-After as above; a 5xx never does) |
| read timeout | counted as transient; up to 3 in a row are tolerated, and the next one ends the call as `TIMEOUT` |
| budget used up, or 600 polls without `done` | `TIMEOUT` |
| TLS failure | `SERVER_UNREACHABLE`, at once, never retried |
| connection refused or unknown host | `SERVER_UNREACHABLE` on the POST; counted as transient on a poll |

**Transport:** http and https addresses (https is the admin's choice, ADR-034). Any other scheme, a missing host, user
information, or a space or control character is refused before anything is
sent. Platform trust only: no certificate pinning, no custom CA, no TrustManager. No module in Breaker makes or pins a certificate; TLS is the admin's choice through any reverse proxy (ADR-034). Redirects are not followed and caches are off. Each call has a
connect timeout (1.5 s by default), so a dead server is reported fast. Every
exchange runs under a watchdog, so a stuck call ends at its deadline rather
than in a hang.

## Invariants
- End-to-end transcription from a phone over a VPN (F2) is not verified
  yet; the server module (Phase 4) is on main, so it waits for a run on a phone.
- Correct JSON parse for both the enqueue response and the poll response,
  incl. segments + timestamps on `done`.
- Timeout/error at either step surfaced as `SttResult.failure`, never a
  hang (R4).
- The upload is sent at most once. No retry of the POST.
- Only http and https addresses are called, and only the one address the engine was given: every URL it calls is that base plus a fixed path. The check runs before any request and refuses another scheme, a missing host, user information, a space or a control character with one fixed sentence. It does not read ports, host characters or brackets. The settings screen's address field, its plain-http line and its remove row are built in the ui module (PRs #387 and #653), not in this module.
- The key never reaches a log line (the module logs nothing), an exception
  message, or a failure text.

## Depends On
- android (registered in modules.toml)
- android_core (registered in modules.toml)
- shared_api_contracts (registered in modules.toml)

## Does Not Own
- Local transcription (stt-ondevice)
- The server queue (server/whisper-server)
- TLS and certificates: Breaker serves plain HTTP; an admin who wants https puts a reverse proxy in front (ADR-034).

## Test Locations
- Unit (Kotlin): `android/modules/stt-server/src/test/kotlin/`. Run: `./gradlew :android:modules:stt-server:test`
- Contract: `tests/contract/test_stt_server_contract.py`. Run: `python3 -m unittest discover -s tests/contract -t tests/contract -p test_stt_server_contract.py`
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
- convenes a small panel of sub-agents to advise on design, risks and tests
  before and during the build;
- hands the finished, checked module directly to the reviewer as a single pull
  request.
The owner's own work is orchestration, checking and correction, not writing
code.

This is how the project's own team builds modules. It is recommended for AI
agents, not required: an outside contributor may write the code themselves
(`.github/CONTRIBUTING.md`).

## Known Gotchas
- OpenAI-compatible contract lives in shared/api-contracts - no drift.
- The address check is a deliberate duplicate. The engine's own check (`ServerEndpoint.addressProblem`) and the http module's rule (`ServerAddressRule`) are two copies on purpose until stt-server moves onto the http module, which is its own later slice. The engine's copy is looser: it reads only the start of the address and the text up to the first slash, because the engine sends to the one address it was given and there is no other host to protect. A table test in this module pins the addresses on which the two agree and, in named groups, the ones on which they differ.
- The address and the key of a call are read once, together, from the target provider, so a key cannot be paired with an address read at another moment.
- The build wires both code edges: `project(":android:modules:core")` and
  `project(":shared:modules:api-contracts")`. The contract helper requires the
  api-contracts edge, because that module applies `kotlin.jvm` and
  `java-library` and so publishes an artifact; the contract test asserts that
  the edge is declared.
- Default limits (`ServerLimits.kt`): connect 1.5 s; POST reply 10 s, POST cap
  30 s; poll read 5 s, poll cap 10 s; first poll after 500 ms, pauses capped at
  2 s; budget 60 s plus 3 times the clip, at most 300 s; 600 polls; 3 transient
  poll failures in a row. None of these is measured on a device or against a
  real server.
- What the in-repo server sends, read from its code and not from a running server: POST 202, 400, 401,
  413, 429 (with Retry-After), 500 (the upload could not be read) and 503 (its token check is
  unavailable), never a 404; job GET 200, 401, 404, 429 (with Retry-After) and 503 (token check
  unavailable), and 400 only for an unknown `format` query value, which this client never sends.
  The 503s fall in the 5xx rows above, so no new handling is needed.
- While a job is `queued`, the server may add `queue_position` (an integer, at least 1) to the
  job reply. It is sent only while the server runs one worker, and is
  left out when more than 1,000 jobs are ahead. This client ignores it: a queued reply
  with it keeps polling (pinned in
  `ContractDecoderTest` and `SuccessPathTest`). Showing "N ahead of you" is not built. The
  api-contracts `Job` type already carries the field (`queuePosition`), but this decoder does
  not read it, and the `core.SttEngine` port returns one result per call, so there is no way
  to report progress.
- Not verified yet (the server module is on main; these wait for a running server and a phone):
  - those answers on a real running server (the 404, 429 and 5xx rows above are read from code only);
  - the retry timings and the default time limits, on a real server;
  - the certificate state of the real server. The module trusts the platform
    only, with no pinning and no custom CA, so the real certificate has not
    been checked;
  - an end-to-end dictation on a phone. The app uses this engine through its composition root (in automatic mode only when the probe answers, in server mode always); an end-to-end run on a phone is not verified yet.
