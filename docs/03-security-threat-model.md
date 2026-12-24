# 03 — Security & Threat Model

Status: the mitigations in the threat table are the design, and every box in the
verification checklist is unchecked until its phase ships. The status paragraph
in `docs/00-executive-summary.md` names what is not built yet.

## Security Review (Bug Hunt) verdict — 2026-09

The base repo (OpenWhispr Android fork, `com.edib.openwhispr`) was swept and
received a **clean bill of health**:
- No malware, no obfuscation, no backdoor, no hidden exfiltration, no prompt-injection.
- Every network destination maps to a requested feature.
- Permissions are minimal (mic, internet, foreground service — no contacts, SMS,
  camera, location).
- No hardcoded secrets. Recordings stay app-private.
- Provenance: two real developers over 6.5 months, complete license text.
- Apache-2.0 explicitly permits the fork.

**Caveat:** when this review was written the code had never been built or run: compilation
and runtime behavior were **unverified**. Phase 0 includes a build + smoke-test gate. Today the
code is built and its tests run in GitHub CI on every pull request and on pushes to `main` and
`module/` branches; the smoke-test half of the Phase 0 gate is not passed (`docs/04-build-order.md`,
Gates and releases, says "Not passed").

## The four fixes (Phase 0, in order of importance)

| # | Fix | Why |
|---|-----|-----|
| 1 | **No silent cloud fallthrough** — local mode with no downloaded model currently falls through to a cloud path (WhisperAccessibilityService.kt:601-608). Audio only uploads if a Groq key is pasted, and the key is never prefilled, so nothing transmits — but the error says "Set API key," which is misleading when you never wanted cloud. Our server-first design removes the Groq path entirely and errors clearly. | Correctness + privacy |
| 2 | **Delete the in-app updater** — it downloads an APK over the network, its signing key is a custom cert committed in plaintext, and in a fork it still points at the ORIGINAL AUTHOR's releases. | Critical supply-chain |
| 3 | **Change the app package id** off `com.edib.openwhispr` — don't ship a fork under someone else's identity. | Identity |
| 4 | **Pin the Gradle distribution SHA-256.** | Supply-chain |

## Licensing

- **Private use: zero obligations.**
- **Public release (the repo is public):** (a) the root **NOTICE file** credits
  **XIAOMI CORPORATION** for sherpa-onnx (a prebuilt package, no source is copied into this repository; that package has no
  license file of its own; upstream verified Apache-2.0) and the upstream
  OpenWhispr authors; (b) it states that the files were modified; (c) keep the
  Apache-2.0 license — **you CANNOT relicense an Apache-2.0 derivative closed.**
- Keep `NOTICE` current: code copied from any other project adds its entry in the
  same PR.
- **ASR models:** runtime ASR models you download carry their own upstream terms,
  outside this audit — record per-model licenses in `shared/model-registry`.

## Assets
- A1. Audio recordings (privacy-critical). · A2. Transcription history. ·
  A3. Account session token and account keys (the phone holds no service API key, ADR-008).
  A4. Model files (integrity-critical).
  A5. Phone mic + overlay privileges.

## Threats & mitigations

| # | Threat | Mitigation |
|---|--------|------------|
| T1 | **Model swap** — malicious/poisoned model file | SHA-256 pins in `shared/model-registry`; verify before load |
| T2 | **Session token and account-key exfiltration** | The phone holds no service API key (ADR-008). The session token and the account keys are sealed under an Android Keystore key in app-private storage and are not included in backups (ADR-035, ADR-036); not verified on a device. The settings credential reference holds no secret, by design |
| T3 | **VPN exposure** - server reachable by other members of the VPN | Bind to the VPN interface or a private-network address only; never a public address and never 0.0.0.0 / :: (ADR-042). API key; plain HTTP on Local Server; TLS only if an admin adds a reverse proxy (ADR-034) |
| T4 | **Overlay spoofing** — another app fakes our tile | Verify window ownership; tap-only tile |
| T5 | **Mic abuse** — another app records while we hold mic | Explicit per-session mic permission; recording indicator |
| T6 | **Audio interception on wire** | No TLS in Breaker (ADR-034): on a network without a VPN, plain http is readable by anyone on that network, a known and accepted risk; an admin may add TLS with any reverse proxy; the Settings screen shows a quiet line under a plain http address |
| T7 | **History theft** | App-private storage; optional encryption at rest |
| T8 | **Text insert abuse** — text inserted into the wrong field | Insert only on explicit send tap; never into password fields (`isPassword`); preview toggle |
| T9 | **In-app updater abuse** (inherited) | **Deleted in Phase 0** (Security Review fix #2) |
| T10 | **Silent cloud fallthrough** (inherited) | **Fixed in Phase 0** (Security Review fix #1) |
| T11 | **Update tampering** — malicious APK served as an update | Signed APK + SHA-256 verified before install; signing key in secrets store (never git) [1] |
| T12 | **Signing key compromise** | Key in secrets store; rotation procedure; no plaintext certs (base repo's flaw [1]) |
| T13 | **Cross-user data access** (multi-user) | Server-enforced user scoping (N13); token auth on every API |
| T14 | **Sync replay / duplicate transcriptions** | Idempotent sync (N12): (client id, key_version) pair dedupe |
| T15 | **Training sample exfiltration** | User-scoped storage, TLS, token auth, user-deletable |
| T16 | **Admin escalation / role abuse** | First-account-is-admin bootstrap; role changes audited; no self-promotion. **Accepted risk (ADR-064):** until the first account exists, whoever opens the address first becomes the admin. It is bounded by the VPN or private bind (ADR-042) and by registration that closes after the first account (ADR-043); the install script asks the owner twice to make that account, as soon as the vpn-bind check has passed and as its last line. A clean install is the way out |
| T17 | **Key management / DEK compromise** — a stolen DB leaks only wrapped keys, never plaintext or a usable key derived server-side | DEK generated + wrapped **client-side** (built on the phone and on the website); wrapped by a client-derived KEK (Argon2id + HKDF split, ADR-006); server never generates the DEK or derives the KEK; ciphertext only at rest (F24) from Phase 19, signed off on 2026-12-24; before that sync was development-only, and the only plaintext it stored was development data. Sync is on in every build now; the app and the website push nothing in plain form, and the server takes an unencrypted body from another program only while the account has no keys. Does **not** defend against offline password guessing against the leaked wrapped keys (Android — see T25) or against a compromised server serving password-capturing JS to a web-FE login (see T27) |
| T18 | **Queue abuse / DoS** — flooding the transcription queue | FIFO worker and job size caps are built; per-user rate limits are built (T18): `BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN` optional, off when absent, whole number 1..10000, fixed 60 s window per account, 429 with `Retry-After` before the upload is read, counters in memory and reset on restart (`UserRateLimit.kt`, `TranscriptionRoutes.kt`, `WhisperConfig.kt` in the whisper-server module). The unauthenticated auth endpoints (salt lookup, register, login) carry a 4096-byte request body cap (413); their other limits: see T25 |
| T19 | **Agent token leakage** — a leaked token transcribes as the owner | Scoped + revocable tokens, optional expiry (F27). An optional per-token request limit is built in whisper-server: off unless the admin sets it |
| T20 | **SSRF via transcription service config** — admin-configured URL probed by the server | Admin-only config; URL validation on save. For a saved service whisper-server checks the address its name leads to when it connects, for jobs and for the test, and connects to exactly that one: link-local and 0.0.0.0/8 are refused, private and loopback are allowed for home labs. The address in the server's environment is the owner's own and is not checked. The API key goes only to the address saved with it. whisper-server reads it from sync-api over an internal route behind the service key; training holds the same service key, so whoever takes over the training container can read the API key too (F26, ADR-008) |
| T21 | **Tampered model / transducer OOB write** — issue #3983, reachable via a malicious .onnx | Models named by release-asset id (upstream can re-point an id, so our own pin is the check) and verified against our own SHA-256 pin and byte size — ADR-050: the pin is the rule for every model, built, unit-tested, not tried on a phone, in the speech module and the registry; upstream's checksum.txt is advisory and never fetched on install; adopt upstream decoder fix when it lands; sherpa-onnx off the server network path [2] |
| T22 | **Plaintext leakage via logs** — a log line containing a transcription defeats encryption-at-rest | Log policy: events only, per-user, never plaintext transcriptions (F32) |
| T23 | **Store-clear abuse** — wiping another user's (or all) transcriptions | Admin-only endpoints + confirmation; audited (F29) |
| T24 | **Destructive account/delete-all abuse** — accidental or malicious self-wipe | Type-to-confirm + clear irreversible warning; audit event (F33, F34) |
| T25 | **Offline password guessing (Android)** — anyone holding the stored auth-verifier hash or a wrapped DEK (DB dump, backup, log line) can test password guesses offline, one Argon2id run per guess, against the Android key-handling path (signed APK, not server-served) | Argon2id cost floor, **enforced** server-side (register, change-password, complete-reset) and client-side (login) — ADR-006: 64 MiB, 3 iterations, parallelism 1, per-account KDF version; 12-character minimum password + client-side weak-password warning (ADR-006). **No brute-force protection or account-enumeration defense is implemented** except the sign-in limit of ADR-036: 5 wrong passwords, then a 15-minute wait, built on the server — brute-force protection is explicitly out of scope for v1 (docs/01, docs/05: "auth hardening"), and this repo reads that as covering account enumeration too, though neither list names it by that term; the VPN perimeter is the auth layer for now. Protection scales with password strength × KDF cost, never stronger. A **raw, unhashed** leaked verifier is not this threat — it is a direct login credential; see T27 |
| T26 | **Sealed-box owner-key substitution / forged sealed rows** — a party with database write access (an admin, or an agent given server access) replaces an account's `box_pubkey`, silently redirecting future agent-token results to a key of their choosing, **or inserts a forged sealed row directly**, which the owner's own client unseals and converts into an ordinary-looking transcription automatically, with no review | Detection only, for the key swap (built on the phone and on the website): there is no MAC over the public key under the DEK, so nothing prevents the swap, but at the account's next login the client recomputes the box public key from the unwrapped private half and treats a mismatch with the stored `box_pubkey` as tampering (ADR-018; `android/modules/crypto`, `server/modules/web-fe`) — results sealed to the swapped key before that login are already exposed. None for forged rows: the owner's client has no way to tell a forged sealed row from a real one — `crypto_box_seal` is anonymous by design. This is the same trust level the server already holds, since it processes every server-routed transcription in plaintext during the job itself (on-device transcriptions never reach it) (ADR-018) — the sealed box defends read-only exposure of a stored copy, not a party who can act as the server or write its database |
| T27 | **Served-JS key capture (web FE only)** — the web FE's Argon2id/HKDF/AES-GCM JavaScript is downloaded from the server on every login, with no signed-artifact pinning; a compromised server, or anyone with write access to the web-fe container's files, can serve a version that sends the password, the KEK, or the unwrapped DEK home directly at the user's next browser login | None in v1 beyond not letting the server get compromised — this is a structural property of running key-handling code in a browser fetched from the same server it is meant to keep honest, and it does not apply to Android (signed APK). **A raw, unhashed leaked auth verifier** is a related but distinct threat: it is a direct login credential (session + wrapped keys), and it authorizes `change-password` (now requiring the old verifier explicitly in the body, not a bearer token alone — ADR-006), so a holder can lock the real user out of their keys, though not decrypt anything without also breaking Argon2id |
| T28 | **Accessibility service misuse** — the service can read screen content; an `AccessibilityService` is a powerful permission, and Android lets it see whatever it is configured to see | The service's config requests exactly the event types `typeViewFocused`, `typeWindowsChanged` and `typeWindowStateChanged`, plus the flags `flagRetrieveInteractiveWindows` and `canRetrieveWindowContent` — this is the approved keyboard-window signal. It never stores or logs screen content or field text, never sends anything off the device, and acts only on an explicit send; it never inserts into password fields (`isPassword`). Onboarding explains the permission plainly before sending the user to Settings (ADR-022) |
| T29 | **sync-api gaps found by the Phase 9 server hunt, not closed** — (a) the process can listen outside the VPN interface and speaks plain HTTP; (b) an unhandled error reaches the client as the framework default; (c) the database file carries no permission setting from the server | **(a) OPEN, against ARCHITECTURE section 15 and R9.** Section 15 says every public listener binds to the VPN interface only, and internal listeners (the token-check routes) bind to loopback or the stack's internal network only. Breaker serves plain HTTP; TLS is the admin's choice through a reverse proxy in front of it (ADR-034). R9 says the cert setup is UNKNOWN: verify before TLS changes. The sync-api defaults to `127.0.0.1`, but `BREAKER_SYNC_API_HOST` can bind it to any address, including one outside the VPN, and the module has no TLS code (no `sslConnector`, no key store). Where TLS ends, in sync-api or in front of it, is not decided; nothing is claimed as by design, and no change is planned until it is decided. **(b)** `SyncApiApplication.kt` installs no plugin: no exception handler, no `StatusPages`, no call logging. A thrown error gives the framework's default 500, and the only line the server prints is the startup configuration error, which holds no request data (T22 holds). **(c)** `SqliteDatabase` sets no file permission on the database or its `-wal` and `-shm` files; the protection of the file rests on the deploy (owner and mode of the volume), to be checked when the deploy is built. See also T18 and T25 for the unauthenticated routes |
| T30 | **Lost or stolen phone** - whoever holds the phone holds its signed-in session | A session token expires 30 days after its last use and no session outlives 180 days from its creation (the slide is clamped at the cap, so a phone used every day still signs out at 180 days), and an admin can revoke it at once (ADR-031, ADR-009); the session token is wrapped with an Android Keystore key (built, ADR-036). Not covered: a phone that the finder uses every day stays signed in until the 180-day cap or an admin revokes it |
| T31 | **Server impersonation at pairing** (superseded: no pairing) | Re-based on the website sign-in (ADR-034); the hand-off is decided in ADR-036, built on the server, on the phone and on the website: a one-time code that only the app's own secret can redeem; the app calls a plain http address only when it names the configured server (`ServerAddressRule.kt`); no pairing step, no QR code. |
| T32 | **The token check route as an oracle** — an internal route that tells whisper-server whether a token is live and who owns it could be asked by anyone who reaches it | **Ruled (ADR-015, amended); the route, its key and the job routes' use of the check are built.** The route is internal only: never on the VPN-facing interface, called only by whisper-server and, when training is on, by the training service, and protected by a service key that the install script makes. It listens on a port of its own inside the stack's network; that port is not published, and the proxy never forwards `/internal/`. The key is kept on the server: as a file that sync-api and the training service read, and as a value in the env file for whisper-server. If sync-api cannot be reached, whisper-server refuses the request with one plain 503 and enqueues nothing |
| T33 | **A certificate authority the user installed can open the app's https traffic** — whoever holds the key of an authority installed on the phone (a company profile, a filter app, somebody who had the phone in hand) and can stand between the phone and the server can read and change that traffic | The app trusts, beside the system's certificate authorities, every authority the user installed on the phone, for every https host, and pins no certificate and no key (`android/app/src/main/res/xml/network_security_config.xml`): that way the owner's own root certificate lets his phone check his own server (TLS is the admin's choice, ADR-034). The session token and the audio and text of a dictation sent to the server are in that traffic. What limits it: the password itself is not sent (the value made from it that is sent signs in like it, T27); a downloaded speech or keyword model must match the SHA-256 pin and byte size built into the app (T21; a phrase model trained on the server has no such pin); an update is installed only when its signature verifies with a key the app carries, and an app without such a key refuses every update (T11). Open; the repair is for the next version. |
| T34 | **The key of the transcription service lies as plain text in sync-api's database** — whoever can read that database or a copy of it reads the API key an admin saved and can use the service with it | sync-api stores the key as typed, in the `api_key` column of the `transcription_service` table; nothing encrypts it, and the database file carries no permission setting from the server (T29). The copies of the database that `install.sh`, `update.sh` and `rollback.sh` make with `backup-data.py` hold the key too; each copy file has mode 0600. The admin route never sends the key back: it answers only whether one is set. Open; the repair is for the next version. |
| T35 | **Waiting recordings and results lie unencrypted in whisper-server's database** — whoever can read the database file (an administrator of the host, someone with a copy of its volume, a program inside the container) reads them | The audio of a job that waits or runs is in the database unencrypted, and the text of a finished job is there as plain text until the result time has passed (`BREAKER_WHISPER_RESULT_TTL_S`, 600 seconds unless set, at most a day); after that, a purge that runs once a minute deletes the row. Neither the program nor the image sets a file mode for the database, so it has the mode the container's defaults give. The copies that `backup-data.py` makes hold neither audio nor result text. Open; the repair is for the next version. |

## Verification checklist (Bug Hunt lane — Phase 9 gate; each item tagged with the phase(s) that deliver and hold it)

Items tagged **[Phase 0–8]** are what the Phase 9 gate blocks on — they must all be signed off before anything is released to users, per root `AGENTS.md` rule 6 (gate status: `docs/04-build-order.md`, "Gates and releases"). A single-phase tag (e.g. **[Phase 3]**) means the item is delivered once and does not change again before Phase 9. A phase-RANGE tag (e.g. **[Phase 4–8]**) means the item first becomes checkable at the range's start and must still hold, unregressed, when Phase 9 signs off — it is not a box ticked early and forgotten. Items tagged with a phase after 9 are listed here as the cumulative Bug Hunt record; they sign off when that phase's own exit criteria (docs/04-build-order.md) are met, not at Phase 9.

- [ ] Security Review's 4 fixes verified applied (updater gone, package id changed,
      Gradle pinned, no cloud fallthrough) **[Phase 0]**
- [ ] NOTICE file present + accurate (XIAOMI sherpa-onnx, OpenWhispr authors) **[Phase 0]**
- [ ] Gradle dependency audit clean **[Phase 0–8]**
- [ ] Model SHA-256 verification path tested (tamper test) **[Phase 3]**
- [ ] No unexpected network calls (packet capture during local-mode dictation) **[Phase 0–8]**
- [ ] Session token and account keys not present in logs/backups **[Phase 4-8]**
- [ ] Overlay window ownership verified **[Phase 6]**
- [ ] Mic permission flow reviewed **[Phase 2]**
- [ ] Base code compiled + smoke-tested (Security Review caveat closed) **[Phase 0]**
- [ ] Update path verified: signed APK + SHA-256 check; signing key NOT in git **[Phase 16]**
- [ ] Admin bootstrap verified: first account is admin; role assignment works; no self-promotion **[Phase 17]**
- [ ] Multi-user isolation tested (user A cannot read user B's data) **[Phase 11]**
- [ ] Sync stayed development-only until encryption shipped: before the Phase 19 sign-off of 2026-12-24 no release build turned sync on, and no real user's data was synced (except the agent results a password change saves as sealed rows right before its request, and the account's older rows that the re-key finish seals again). Since then every build pushes sealed rows only **[Phase 11–19]**
- [ ] Encryption verified: ciphertext at rest; server cannot decrypt without user password (F24) **[Phase 19]**
- [ ] Queue verified: concurrent requests serialize FIFO; restart-safe (F23) **[Phase 4]**
- [ ] Service config verified: connectivity test works; misconfigured URL fails clearly (F26) **[Phase 20]**
- [ ] Agent tokens verified: scoped, revocable; results to owner (F27, T19) **[Phase 20]** (whisper-server: both job routes now accept a live session token or a live agent token; tests in `TranscriptionAuthTest`). The optional per-token request limit is built in whisper-server and is off unless the admin sets it
- [ ] Model tamper test: corrupt/pinned-mismatch model refused (T21); verified against our own SHA-256 pin and byte size — ADR-050: built, unit-tested, not tried on a phone, in the speech module and the registry; upstream's checksum.txt is advisory and never fetched on install [2] **[Phase 3]**
- [ ] Retention verified: 3-month TTL; audio deleted on job completion; 3× retry @10 s, except after a request timeout: the transcription service had the job, so it is not asked again (F28) **[Phase 21]**
- [ ] Log audit: no plaintext transcription content in any log (F32, T22) **[Phase 21]**
- [ ] Sync idempotency tested (retries don't duplicate) **[Phase 11]**
