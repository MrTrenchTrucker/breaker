# 05 — Decisions & Risks

## Decisions (ADR-style)

**D1 — Kotlin / native Android.**
The base repo is already Kotlin/Android; the accessibility service
(`AccessibilityService`), overlay (`WindowManager`), and sensor access need
native APIs.

**D2 — Base = swept OpenWhispr Android fork (`com.edib.openwhispr`).**
Security Review gave a clean bill of health; Apache-2.0 permits the fork. Package id
changes in Phase 0 (fix #3).

**D3 — On-device engine = sherpa-onnx (already in the base).**
Upstream k2-fsa/sherpa-onnx, Copyright XIAOMI Corporation, verified Apache-2.0, swept clean; no source is copied into this repository, the app uses a prebuilt pinned package (NOTICE).
Zero new supply-chain surface vs adding whisper.cpp. whisper.cpp AAR remains a
fallback if sherpa-onnx lacks a needed feature.

**D4 — Server = reuse the existing Local Server pipeline via Breaker's own
`whisper-server` container.**
The existing Whisper X pipeline (CPU Whisper, diarization) is reused as-is and
is NOT modified. The app never points at Whisper X directly — it talks to
Breaker's new `whisper-server` container, which async-queues jobs and forwards
them to the admin-configured downstream service (default: Whisper X). The queue/forward container is `whisper-server` (Phase 4), built on `main`.

**D5 — Accessibility-service text insert with clipboard fallback (supersedes
IME-first, ADR-022).**
Matches the user's UX spec exactly ("click to send; if it can't paste, copy to
clipboard") while working with whatever keyboard the user already uses — no
own IME to switch to, and no window to steal focus from the target field.
Text commit, not "injection."

**D6 — Server-primary with automatic local fallback.**
Local Server is the primary transcription + formatting path; on-device is the
fallback for connectivity issues. Per-dictation probe (TTL-cached); the whole
clip is recorded before routing, so no audio is dropped (ADR-002).
No silent cloud fallthrough (fix #1).

**D7 — Formatting = server LLM + rule-based local, one `format` interface.**
Server path reuses the existing `/v1/chat/completions` LLM with a strict
non-destructive prompt (temperature 0, plain-text output — structured/JSON mode off). Local path uses a
deterministic regex grammar (enumerations, casing, filler). Swappable + testable.

**D8 — Voice control = two phrases in v1, streaming ASR + phrase matching.**
**"Breaker Breaker"** (wake + auto-record) and **"And I'm Gone"** (send + audio
trim at phrase onset). v1 mechanism: streaming on-device sherpa-onnx ASR with
phrase matching in the text stream — no training, no new dependency. **Upgrade
path:** per-user trained KWS model (server training container). Grammar commands
("copy #27") deferred to v1.2. Shake + tap remain the manual fallbacks.

**D9 — Wake phrase = "Breaker Breaker" (not "Hey Breaker").**
CB-slang pairing with "And I'm Gone"; two identical distinctive tokens = lower
false-positive risk than "Hey" (a common speech word). The wake phrase IS the
product name, said the CB way.

**D10 — Permissions + power are explicit.**
The app explains and asks for every permission at first start, one screen per
permission (F11), and verifies high-power mode (F12). Battery is a non-issue by
design — the user runs plugged in.

**D11 — Sync = offline-first queue, idempotent push.**
Every transcription syncs to the server when reachable — even local-only mode.
Idempotent (N12): retries safe, no duplicates. No data loss on offline dictation.

**D12 — Training = server-side container.**
sherpa-onnx is inference-only; the phone records samples, the server trains a
per-user KWS model, the phone downloads it (F16).

**D13 — Multi-user = isolated namespaces, server-enforced auth.**
Each user's transcriptions, trained models, and settings are scoped by user_id
server-side (N13). The session token and the account keys are sealed under an Android Keystore key in the app (ADR-035, ADR-036), not verified on a device.

**D14 — Web FE = Debian container** on Local Server; also hosts the APK. Plain HTTP on Local Server; TLS is the admin's choice via any reverse proxy (ADR-034); no CA certificate to download.

**D15 — Deploy = git-pull of latest tagged release** from local GIT server.

**D16 — Updates = daily check + admin force-check, signed APK.**
The app polls `/v1/updates/latest.json` once a day (and on admin force-check),
verifies APK signature + SHA-256, and installs over the existing app (data
preserved). This is a proper rebuild of the deleted in-app updater [1] — pointed
at OUR server, signing key secured (never git) [1].
Status: built with tests (an update over an older app from inside the app ran on the emulator) - the check, the download, the signature check, the verify step, the daily rule, the install through the system installer, the daily timer, the key list and the app wiring are built; the About screen's Check for updates button is built and wired for admins; the Install row is wired; there is no phone rollback (project owner's decision 2026-11-18); see the updater card.

**D17 — Roles = first-account-is-admin.**
The first account to register on the web FE is admin by default and can assign
other admins. Server-enforced; no self-promotion (F22, T16).

**D18 — FIFO transcription queue.**
The server queues transcription jobs first-in-first-out: `POST
/v1/audio/transcriptions` enqueues and returns a job_id; one worker by default (`BREAKER_WHISPER_WORKERS`, 1 to 16) takes the jobs in order, and no two jobs of one account run at once; `GET /v1/jobs/{id}` returns status. Jobs persist in
SQLite (restart-safe). No priority in v1 — strict FIFO is fair across users (F23).

**D19 — Encryption by default (per-user DEK, client-derived, split
auth/KEK).**
At registration the **client** — not the server — derives one Argon2id
output from the password and a random salt, and HKDF-splits it (distinct
labels) into a KEK (never leaves the client) and an auth verifier — the only
password-derived value the server ever receives, at both register and login.
The DEK itself, and the ADR-018 box keypair, are generated only at the
account's first-login key bootstrap (ADR-006) — not at
registration. The generation code is built (`AccountKeyServiceImpl.kt:83`, `:93` in
`android/modules/crypto`), and so are the upload route `POST /v1/auth/keys`
(sync-api `AuthKeysRoute.kt`) and the client call behind `keyPorts`
(auth-client `ServerAuthServiceOps.kt:240`, path constant `AccountRules.kt:27`); the app does not
wire the bootstrap yet. Argon2id parameters (64 MiB, 3 iterations, parallelism 1) are
stored per account with a KDF version, enforced as a floor on both server
and client, so they can only be raised later at a password change, never
lowered. The server never generates the DEK, never derives the KEK, and
stores only the wrapped DEK + salt + a hash of the auth verifier. On login
the client re-derives both values locally and unwraps the DEK; transcriptions
encrypt with AES-256-GCM. The server stores ciphertext only (F24).

**The honest limit, stated once, and it differs by client:** for
**Android**, whose key-handling code ships in a signed APK, this protects
the server from ever holding a usable key, but whoever obtains the stored
verifier hash or a wrapped DEK — a DB/backup breach, a log line — can test
password guesses offline at Argon2id cost. For the **web FE**, the same
key-handling code is downloaded from the server on every login, so a
compromised server can serve a version that captures the password or the DEK
directly — no guessing needed (ADR-006). Protection (where it applies) is
the password's strength times Argon2id cost, not an absolute guarantee, and
this repo ships the optional per-agent-token request limit of the transcription server (off unless the admin sets a cap), rate limits on the open sync-api routes per source address (register 10/min, salt 60/min, complete-reset 10 failed/min, each with a global backstop; sync per account 600/min) and the wrong-password limit on sign-in of ADR-036 (after 5 wrong passwords an account waits 15 minutes, built on the server). It still has no account-enumeration defense beyond those limits (auth hardening is explicitly out of scope, above). The numbers are set in ADR-041's Updates of 2026-11-11, derived from the one-core cost of the register hash (about 0.1 s). Password change re-keys every
time — a new DEK, a new box keypair, and a new `key_version` that the client
re-encrypts and replaces the account's own records up to — so it bounds, but
does not erase, exposure from an old database/backup copy that still holds a
previous wrapped DEK: that copy still yields whatever it protected as of
itself, but nothing synced after the account's next password change. The
cost is symmetric: every password change re-encrypts all of the account's
stored transcriptions (bounded by the 3-month retention). An admin/agent-scoped
reset without the old password deletes the account's keys and its existing
transcriptions outright — old data is lost either way, and whoever completes
the reset holds the fresh keys until the account's *next* password change,
which rotates the DEK the same way any other password change does, to bound
that exposure (R20). See ADR-006
(amended) and ADR-018 for the full login/change-password/reset flows, and
for agent-token and queued-job results, which use a separate owner-keypair
sealed-box step since agents never hold the owner's password.

**D20 — Trucking theme (supersedes the CB Radio palette).**
White/black/green, modern but not futuristic, inspired by 18-wheeler door
logos. Light + dark modes. Shared theme tokens in `shared/ui-tokens` (CSS
variables / plain Kotlin values) — one-file swap (F25).

**D21 — Configurable transcription service.**
The transcription endpoint is not hardcoded: admins save it in the web FE, and `BREAKER_WHISPER_FORWARDER_URL` in the server's environment counts while none is saved.
The saved service is a container on the same Docker network, an IP or an external URL, with a connectivity test; `whisper-server` reads it through sync-api before each job. `whisper-server` forwards the audio, so service API keys never reach phones and the FIFO queue works whatever service is set (F26).

**D22 — Agent tokens.**
Admins generate scoped API tokens (name, optional expiry, owner account) for AI
agents. Agents call the same transcription API through the same FIFO queue;
results sync to the owner's account and appear in the web FE. No Android app
needed. Tokens are revocable (F27, T19).

**D23 — Retain the sherpa-onnx transducer path (pinned + verified).**
The audit: safe with three mitigations [2]. Models are named by release-asset id (upstream can re-point an id, so our own pin is the check) and verified against our own SHA-256 pin and byte size — ADR-050: the pin is the rule for every model, built, unit-tested, not tried on a phone, in the speech module and the registry; upstream's checksum.txt is advisory and never fetched on install (closes the tampered-model
delivery vector); track decoder bug #3983 and adopt the upstream fix when it
lands; revisit (beam-search / non-transducer models) only if the fix doesn't
land in a reasonable window. sherpa-onnx stays off Local Server's network-exposed
path [2].

**D24 — Retention policy.**
Transcriptions auto-delete after 3 months (server + phone, tombstone-synced).
Audio files delete immediately once the job finishes (success or final
failure). Failed jobs auto-retry 3× at 10 s intervals (F28), except after a
request timeout: the transcription service had the job, so it is not asked again.

**D25 — Model hosted in the Breaker container.**
The web-fe serves the on-device model + checksums (licensing permitting) so the
phone downloads from the container instead of upstream — consistent with
treating every .onnx as untrusted [2]. Fallback: direct upstream download with
pinned checksums (R26).

**D26 — Training compute: CPU default, GPU via Local Inference if required.**
KWS fine-tuning is small — CPU is the default path (confirm model size in Phase
13). If GPU training is required, the training container registers with the
local inference engine and uses Local Inference (FIFO multi-agent, Fast Lane priority).

**D27 — Log policy.**
Logs record events per-user only — never plaintext transcriptions (F32, T22).

**D28 — Update rollback.** Superseded 2026-11-18: the phone has no rollback. A bad release is undone by a server re-offer (ADR-011, amendment 2026-11-18).

**D29 — Agent token scopes.**
`transcribe` (default) | `admin`. Admin-scoped tokens can trigger an account reset
(they never set or see the new password; ADR-018) and delete another account
(ADR-066) (F31).

**D30 — Account deletion rules.**
An admin deletes another user's account: it cannot be undone and removes
everything the account holds on every server part, after a confirm under the
button. A backup made before the delete still holds the account. Nobody deletes
their own account. An admin account is deleted only after another admin takes
the role away, so the last admin stays (F33, ADR-066).

**D31 — User transcription management.**
Each user can delete their own transcriptions one-by-one or with a delete-all
button on the FE; deletes propagate via tombstones (F34).

**D32 — Responsive web FE.**
Mobile-first breakpoints; landscape/portrait layouts by viewport; the Android
app consumes the same `shared/ui-tokens` so both look identical (F35).

**D33 — CB mic motif + LED bar state indicators.**
The CB mic glyph is the favicon, floating tile, and web FE hero card (ComfyUI
art). A digital Cobra-style LED bar meter fills above the floating mic while
recording; state colors: **green** = sent (copy confirmed), **orange** = server
failed → local fallback, **red** = complete failure (F36).

**D34 — Sessions expire 30 days after last use.**
sliding; admin revoke stays; agent tokens keep their own expiry (ADR-031).

**D35 — Superseded by ADR-034: the server makes its own certificate; the one-time sign-in pairs the phone with it.**
ADR-034 decides plain HTTP; TLS is the admin's choice via any reverse proxy. The pairing is dropped with ADR-032 (not built).

**D36 — Signed out = a quiet notice on the Settings tab, nothing forced.**
the app keeps working offline (ADR-033).

**D37 — whisper-server asks sync-api whether a token is live.**
over HTTP, fail closed, internal route with a service key made at first start (ADR-015, amended; R31).

**D38 — Breaker serves plain HTTP; TLS is the admin's choice.**
any reverse proxy in front if https is wanted; the app will accept http and https addresses and show one quiet line in settings on plain http; ADR-034 decides it and supersedes ADR-032; built: cleartext is permitted and plain http is accepted for the configured server only, and the settings screen stores the address and shows the quiet line.

**D39 — Several devices; the server is the source of truth.**
each device pushes, then pulls; a delete reaches every device; a new device gets its keys sealed from the website sign-in (ADR-035; hand-off routes built on the server, sealing built on the website).

**D40 — Network model — VPN or private bind only; ordered server addresses.**
The server container binds either the VPN interface address or a private-network address (RFC 1918 IPv4, 100.64.0.0/10, fd00::/8 ULA, loopback) — never a public address and never 0.0.0.0 / ::. `vpn-bind.sh` refuses a public address even with `--allow-private`. The phone app keeps one ordered list of 1–3 server addresses (home first, road second), probes each in turn, uses the first that answers, and remembers the last good one. TLS is the admin's reverse-proxy choice (ADR-034). Decided in ADR-042 (accepted).

**D41 — Registration lock — first account is admin, no code needed.**
An admin-scoped `registration_open` switch (`GET`/`PUT /v1/admin/registration-open`, mirroring `/v1/admin/wrong-pw-limit`) gates registration: with zero accounts the first registration is always allowed and becomes the admin; once an account exists the register route answers `403 {"error":"registration_closed"}` unless the switch is on; after an upgrade on a server that already has accounts the default is closed. The check runs in the same transaction as the account insert. The first account needs no code: until it exists, whoever opens the address first becomes the admin, so the install script asks the owner twice to make it at once, and a clean install is the way out when somebody else came first. Admin-minted invites (slice D) come later only if the project owner wants them. Decided in ADR-043 and ADR-064 (accepted).

**D42 - Service status route.**
`GET /v1/status` answers `{"services":[{"name":"sync-api","up":true},{"name":"whisper-server","up":false}, ...]}` - service names plus up/down, and for the speech service, listed while whisper-server is up, one word from a closed list that says why it is down, no versions/addresses/error texts; readable by any signed-in user (not admin-only), not rate limited (`StatusRoute.kt` carries no limit check; the ADR-041 numbers belong to the open sync routes). whisper-server state comes from sync-api probing whisper-server's own `/health` (one env setting for the URL, unset = not listed, 1 s timeout, only 200 is up, body never read, about 10 s cache); the admin health route checks no service. Phone Home shows one plain strings.xml line: `All services are up.` / `Transcription is down.` / `<name> is down.` / `A part of the server is down.` / `Server not reachable.`; the app asks at front and ~every 2h while open, no background scheduler, no new permission. Admin web banner shows while a service is down, since when. No ntfy/webhook/notifier. Decided in ADR-044 (accepted).

## Risks

| # | Risk | Impact | Mitigation |
|---|------|--------|------------|
| R1 | Overlay focus limits on newer Android | Med | Tile is tap-only; dictation happens in place on the tile — no window takes focus (ADR-022) |
| R2 | Shake sensor missing or stopped by the system on some devices | Med | Fallback: always-visible tile toggle |
| R3 | On-device model accuracy vs speed | Low | S25 Ultra 16 GB → small/medium fine; size is a setting |
| R4 | VPN flakiness on mobile networks | Med | Probe TTL + auto-fallback to local; never block on server |
| R5 | Accessibility-service permission UX friction, including the Android 13+ "restricted setting" step for sideloaded apps | Low | Onboarding screen walks the user to the accessibility settings and through the restricted-setting step |
| R6 | **Missing server endpoint** - resolved: `POST /v1/audio/transcriptions` is on `main` in whisper-server | High | Phase 4 first priority after Phase 0 |
| R7 | **Base code never built/run** - resolved in part: the modules build and their tests pass in CI; the Phase 0 row in docs/04 is still open | High | Phase 0 build + smoke test |
| R8 | ASR model upstream terms (outside Security Review audit) | Med | Per-model license recorded in model-registry |
| R9 | Local Server cert infra state UNKNOWN | High | Amended by ADR-034: Breaker serves plain HTTP; TLS is the admin's choice via any reverse proxy. The open part of ADR-032 (pairing, renewal) is dropped with it; the state of any existing certificate set-up is still unverified. |
| R10 | **LLM formatting could hallucinate** | Med | Temperature 0, plain-text output (structured/JSON mode off), non-destructive prompt, diff-check tests (N9) |
| R11 | **High-power mode dependency** — app must verify power-saving is off | Med | Detect + prompt at startup (F12); battery itself is a non-issue (plugged in) |
| R12 | **Phrase-detection false positives** ("Breaker Breaker" heard in normal speech) | Med | Target < 1/day on device; tune threshold/matching; shake remains reliable fallback |
| R13 | **Multi-user isolation bugs** | High | Server-enforced scoping (N13) + cross-user tests; never trust client claims |
| R14 | **Sync conflicts/duplicates** | Med | Idempotent sync (N12): (client id, key_version) pair dedupe |
| R15 | **Training sample privacy** | Med | User-scoped storage, TLS, token auth, user-deletable |
| R16 | **Sideload friction for friends/family** | Med | Clear how-to (docs/06); plain HTTP on Local Server means no certificate authority to install (ADR-034); the one-time pairing is superseded. |
| R17 | **Update tampering / signing key compromise** | High | Signed APK + SHA-256 verify; key in secrets store (never git [1]); rotation procedure |
| R18 | **Admin escalation / role abuse** | Med | First-account-is-admin bootstrap; audited role changes; no self-promotion (T16). Open until the first account exists: whoever opens the address first becomes the admin (ADR-064) |
| R19 | **Queue backpressure / long waits under load** | Med | Job status UX ("queued…"), timeouts; per-user rate limits (T18) are built: `BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN`, optional, off when absent, whole number 1..10000, fixed 60 s window per account, 429 with `Retry-After` before the upload is read (`UserRateLimit.kt`, `TranscriptionRoutes.kt`, `WhisperConfig.kt` in the whisper-server module). |
| R20 | **Admin/agent-scoped reset destroys old data by design** | Med | Reset deletes the account's keys, transcriptions and any pending-sealed rows outright (ADR-018); whoever completes it holds the fresh keys until a password change is made by someone who does not pass the new password back to them, in practice the user's own change (every change re-keys, ADR-006, but one made by the admin keeps the admin's access), which bounds the exposure rather than leaving it permanent; the account records the reset and each re-key, and shows "reset on \<date\>" and "keys last changed on \<date\>", each when its date is new to the device, since the old password no longer working happens on every reset and cannot be relied on as a signal; no recovery-key option in v1 (F24) |
| R21 | **Client-side crypto complexity (Android + web FE)** | Med | One shared spec (ADR-006, "Exact bytes") + test vectors; the vectors live in the crypto module's tests today and move to a shared file in api-contracts when the web FE's crypto is built (Phase 19) |
| R22 | **Misconfigured transcription endpoint** | Med | Connectivity test + clear errors; queue fails jobs with visible status (F26) |
| R23 | **Agent token leakage** | Med | Scoped + revocable tokens, optional expiry (T19); an optional per-token request limit is built in whisper-server and is off unless the admin sets it |
| R24 | **sherpa-onnx transducer OOB write (issue #3983)** | Med | Models named by release-asset id (upstream can re-point an id, so our own pin is the check) + verified against our own SHA-256 pin and byte size — ADR-050: built, unit-tested, not tried on a phone, in the speech module and the registry; upstream's checksum.txt is advisory and never fetched on install; adopt upstream fix; revisit transducer path if fix doesn't land [2] |
| R25 | **Retention deletion surprises users** | Low | 3-month TTL warned in UI; admin override via store management (F28/F29) |
| R26 | **Model licensing blocks hosting** | Med | Fallback: direct upstream download with pinned checksums [2] |
| R27 | **CPU training infeasible** | Low | GPU via Local Inference (D26) |
| R28 | **Admin-scoped agent token leaked** | Med | Scoped tokens, revocation, audit (F31, T19, ADR-018); a leaked admin-scoped token can trigger an account reset (it wipes the account's keys and transcriptions and never sets the password itself) |
| R29 | **Account deletion data loss** | Med | Destructive + irreversible; admin only, a confirm under the button that names the account (F33, ADR-066) |
| R30 | **Last-admin lockout** | Low | Prevented by rule: nobody deletes their own account or an admin's, and the last admin cannot be demoted (F33, ADR-066) |
| R31 | **How whisper-server learns that a token is live — RULED and BUILT. The client and the sync-api routes are built and used by both job routes** | — | Jobs are to be owned by the token's account, and a missing, unknown, revoked or expired token refused with nothing enqueued, under the same expiry rule as sync-api (ADR-031). The maintainers ruled that whisper-server asks sync-api over HTTP (ADR-015, amended): the enqueue is the use that moves a session token's expiry; polls and the result fetch use a read-only check with the same live rule; if sync-api cannot be reached the request is refused with a plain 503 (nothing enqueued; amended 2026-11-10, a refused token stays a plain 401) and the phone falls back to on-device; the sync-api route is internal only, never on the VPN-facing interface, protected by a service key the server stack makes for itself at first start; a revoke never lags. Rejected: a shared database file, the token code as a shared library, a self-contained signed token. Where the route listens and where the key is kept: T32 in `docs/03-security-threat-model.md`. The job routes check the caller's token, and each job is owned by the account that token resolves to. |

## Deferred / out of scope (user decisions)
- **Auth hardening** (brute-force protection, refresh) — the VPN perimeter is the
  auth layer for now; an auth server may come later. Session expiry is no
  longer deferred: 30 days after the last use (ADR-031). ADR-036 adds one
  exception, a wrong-password limit on sign-in, built on the server.
- **Certificate lifecycle** - superseded by ADR-034: Breaker serves plain HTTP; TLS is the admin's choice via any reverse proxy.
  No module makes, keeps, pins or renews a certificate (not built).
- **Formal backups** — multi-drive redundancy + device copies of transcriptions;
  no dedicated backup subsystem.
