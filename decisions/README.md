# Decisions

This folder holds Breaker's Architecture Decision Records (ADRs) — one file
per settled decision, numbered in the order it was accepted.

## What an ADR is

An ADR is a short, dated record of one decision: the situation that forced
it, what was decided, why, and what it commits the project to (and rules
out). It isn't a design doc or a how-to. Once it's accepted, it's a rule the
rest of the codebase is judged against — until it's amended or superseded by
a later one.

`ADR-TEMPLATE.md` in this folder is a copy-ready, commented starting point —
copy it when you write a new one.

## When you need one

Most changes don't need an ADR — they just follow the module's card and the
ADRs it already cites.

- **Anything that contradicts `ARCHITECTURE.md` or an existing ADR** always
  needs one.
- **A new module or boundary, a public-interface change, or a new
  dependency** (a library added to `gradle/libs.versions.toml`) needs a
  maintainer's OK before you build it, as the contributing guide's PR
  checklist says. The maintainer may ask for an ADR to record that OK, and
  for a new module or boundary usually will, so the next person doesn't have
  to ask again. Ask in the issue first (step 1 below).

## How to propose one

1. **Open an issue first**, describing the decision you think is needed and
   why. This is where it gets discussed before anyone builds against it.
2. **Open a PR** adding `decisions/ADR-NNN-<slug>.md`, using the next free
   number (see the index below) and `Status: proposed`. Start from
   `ADR-TEMPLATE.md`.
3. **A maintainer approves it**, the same as any other PR into `main`. Before
   it merges, the same PR sets its Status to `accepted` and its Date to the
   merge day, and adds its row to the index below. Nothing is pushed to
   `main` directly; a later change is its own PR (amend or supersede, see
   `ADR-TEMPLATE.md`).

**Going against an existing ADR:** if your PR proposes something a settled
ADR already ruled out, it must **cite that ADR by number and argue for
changing it** in the PR description — not just do something different and
let the diff speak for itself. `ADR-TEMPLATE.md` has the two ways an
existing ADR can then change: amended in place, or superseded by a new one.

## Index

| # | Title | Status |
|---|-------|--------|
| [ADR-001](ADR-001-repo-layout.md) | Modular monorepo layout (android / server / shared) | accepted |
| [ADR-002](ADR-002-server-primary-fallback.md) | Server-primary transcription with automatic local fallback | accepted, amended 2026-09-30 |
| [ADR-003](ADR-003-sherpa-onnx.md) | On-device engine = sherpa-onnx (pinned + verified) | accepted |
| [ADR-004](ADR-004-two-phrases.md) | Voice control = two phrases ("Breaker Breaker" / "And I'm Gone") | accepted |
| [ADR-005](ADR-005-ime-commit.md) | Text commit = IME-first with clipboard fallback | superseded by ADR-022 |
| [ADR-006](ADR-006-encryption.md) | Encryption by default — per-user DEK, password-wrapped | accepted, amended 2026-09-30, 2026-10-01, 2026-10-21 and 2026-11-01 |
| [ADR-007](ADR-007-fifo-queue.md) | FIFO transcription queue | accepted |
| [ADR-008](ADR-008-configurable-service.md) | Admin-configurable transcription service | accepted, amended 2026-12-23 |
| [ADR-009](ADR-009-roles-tokens.md) | Roles + agent tokens (first-account-is-admin) | accepted, amended 2026-11-01 |
| [ADR-010](ADR-010-retention.md) | Retention policy — 3-month TTL, audio deletes on completion | accepted |
| [ADR-011](ADR-011-updates.md) | Updates — daily check + signed APK + rollback | accepted, amended 2026-11-05, 2026-11-09, 2026-11-10, 2026-11-18 (signature scheme Ed25519 and the release tool, as built; 2026-11-18 also: no rollback on the phone, the held-rollback code removed); amendment 2026-12-06 (the CI check build) accepted 2026-12-10 |
| [ADR-012](ADR-012-trucking-ui.md) | Trucking UI + CB mic motif (supersedes CB Radio palette) | accepted |
| [ADR-013](ADR-013-model-hosting.md) | Model hosting in the Breaker container + checksum verification | accepted |
| [ADR-014](ADR-014-multi-user-isolation.md) | Multi-user isolation, server-enforced | accepted |
| [ADR-015](ADR-015-transcription-queue.md) | Async transcription job queue, hosted in Breaker's own whisper-server (not the Whisper X container) | accepted, amended 2026-11-01 |
| [ADR-016](ADR-016-model-registry-codegen.md) | Model registry compiled to Kotlin; no YAML parsing on the phone | accepted |
| [ADR-017](ADR-017-server-language.md) | Breaker's server services are written in Kotlin on the JVM | accepted |
| [ADR-018](ADR-018-owner-sealed-box.md) | Owner sealed box for agent-token job results; account reset | accepted, amended 2026-10-20, built-status update 2026-11-11, amended 2026-12-15 |
| [ADR-019](ADR-019-agent-skills-module.md) | Agent skills ship in the repo as their own module | accepted |
| [ADR-020](ADR-020-ci-concurrency-and-caching.md) | CI runs are deduplicated per commit and cache Gradle dependencies | accepted |
| [ADR-021](ADR-021-module-build-method.md) | The maintainers' team builds each module through sub-agents that write the code | accepted, amended 2026-10-07, 2026-10-08 and 2026-10-15 |
| [ADR-022](ADR-022-accessibility-text-insert.md) | Text goes into the app through an accessibility service (supersedes ADR-005) | accepted |
| [ADR-023](ADR-023-transcript-case-at-the-source.md) | A speech engine that prints capitals is fixed in the speech module, not in the formatter | accepted |
| [ADR-024](ADR-024-tile-feedback-and-visibility.md) | The tile shows busy and loudness, and hides itself when no keyboard is in use | accepted, amended 2026-10-12, 2026-10-14, 2026-10-15, 2026-10-17, 2026-10-20, 2026-10-29, 2026-11-02 |
| [ADR-025](ADR-025-say-where-the-speech-model-comes-from.md) | The app tells the user where the speech model is downloaded from | accepted |
| [ADR-026](ADR-026-home-mic-is-the-tile-mic.md) | The Home mic is the floating tile's mic, drawn and driven by the same code | accepted, amended 2026-10-20 |
| [ADR-027](ADR-027-view-measure-rules-and-emulator-gate.md) | App screens follow three layout rules and are proven on an Android 16 emulator before an APK ships | accepted |
| [ADR-028](ADR-028-keep-history-settings-and-model-across-updates.md) | An app update keeps the history, the settings and the speech model | accepted |
| [ADR-029](ADR-029-spoken-send-wiring.md) | The spoken send ("And I'm Gone") is wired through one app class, PhraseSendHandler | accepted |
| [ADR-030](ADR-030-one-http-client-for-server-calls.md) | One HTTP client for server calls, with no hidden defaults | accepted, amended 2026-11-01 |
| [ADR-031](ADR-031-session-expires-after-30-days-idle.md) | A session token expires 30 days after its last use | accepted, amended 2026-11-04 |
| [ADR-032](ADR-032-server-certificate-and-pairing.md) | The server makes its own certificate, and the one-time sign-in pairs the phone with it | accepted in principle, details to be designed; superseded by ADR-034 |
| [ADR-033](ADR-033-signed-out-is-a-quiet-notice-on-home.md) | Signed out is a quiet notice on Home, and nothing is forced | accepted |
| [ADR-034](ADR-034-plain-http-and-the-admins-choice-of-tls.md) | Breaker serves plain HTTP; TLS is the admin's choice | accepted |
| [ADR-035](ADR-035-several-devices-server-is-source-of-truth.md) | Several devices per account; the server is the source of truth | accepted; the points under To be designed are open; amendment 2026-12-06 (#62) accepted 2026-12-10 |
| [ADR-036](ADR-036-sign-in-from-the-website.md) | Sign-in from the website hands the login to the app | accepted, amended 2026-11-02; the points under To be designed are open |
| [ADR-037](ADR-037-busy-face-follows-the-microphone.md) | The busy face follows the microphone and clears when it is free | accepted; built, not yet tried on a phone |
| [ADR-038](ADR-038-permanent-refusal-parks-the-row.md) | Permanent refusal parks the row | accepted by the manager; built; 409 is decided in ADR-039 |
| [ADR-039](ADR-039-a-409-on-the-sync-push.md) | What a 409 on the sync push should do | accepted by the manager; no code now |
| [ADR-040](ADR-040-the-website-uses-noble-for-key-derivation-and-the-sealed-box.md) | The website uses noble for key derivation and the sealed box | accepted; first task is a phone timing |
| [ADR-041](ADR-041-rate-limits-on-the-open-sync-api-routes.md) | Rate limits on the open sync-api routes, keyed by source address | accepted (built); the limits are code constants and may be tuned later |
| [ADR-042](ADR-042-network-model-vpn-or-private-bind.md) | Network model — VPN or private bind only, ordered server addresses | accepted; code enforces part of it |
| [ADR-043](ADR-043-registration-lock-and-first-admin-install-code.md) | Registration lock - first account is admin (the install code of points 4 and 6 is replaced by ADR-064) | accepted, amended 2026-11-18 and 2026-12-23; built: the registration switch, the check in the insert transaction and the closed line |
| [ADR-044](ADR-044-service-status.md) | Service status route - signed-in users see which services are up | accepted, amended 2026-12-23; built: the server route GET /v1/status, the phone Home line and the admin banner |
| [ADR-045](ADR-045-permission-revoke-on-foreground-return.md) | Re-check permission state on return to foreground; treat kill-on-revoke as a fresh start | accepted |
| [ADR-046](ADR-046-app-depends-on-android-phrases.md) | App depends on android_phrases  -  registry edge added with the PhraseSendHandler code | accepted |
| [ADR-047](ADR-047-phone-30-days-server-3-months.md) | The phone keeps 30 days of transcriptions and delete notes, the server keeps 3 months | accepted |
| [ADR-048](ADR-048-t4-remember-the-window-at-take-start.md) | T4 window ownership: remember the window at take start, compare at commit | accepted; build planned |
| [ADR-049](ADR-049-no-paste-fallback-for-accessibility-insert.md) | No ACTION_PASTE fallback for the accessibility insert | accepted |
| [ADR-050](ADR-050-two-speech-models-user-chooses.md) | Two speech models (Good and Better), the user chooses between them, and each model is pinned by our own sha256 | accepted, amended 2026-12-24 |
| [ADR-051](ADR-051-per-user-phrase-training.md) | Per-user voice phrase training: the phone records, the server trains, the phone checks and installs the model; decided; phone client, contract and server container landed, phone install and training screen not built | accepted |
| [ADR-052](ADR-052-whisper-workers-one-job-per-account.md) | whisper-server runs one job at a time by default; an admin may allow up to N (BREAKER_WHISPER_WORKERS), never two jobs of one account at once; queue_position only when room is one (default) | accepted |
| [ADR-053](ADR-053-auto-falls-back-to-the-phone-when-the-server-fails.md) | In Auto mode the phone takes over, once, with the same audio when the server attempt fails | accepted |
| [ADR-054](ADR-054-phone-model-optional-outside-local-mode.md) | The phone speech model is optional outside Local mode; downloads ask first on mobile data and resume | accepted |
| [ADR-055](ADR-055-one-published-port-path-routing-proxy.md) | One published port: a path-routing proxy in front of the stack; built, tested in the Python tier | proposed |
| [ADR-056](ADR-056-idle-wake-listening.md) | Idle "Breaker Breaker" wake listening sits behind the one Voice control switch (off by default) and runs only inside the microphone service | accepted; built and unit-tested on the JVM, not tried on a phone |
| [ADR-057](ADR-057-training-service-runs-a-python-trainer.md) | The training service is Kotlin/Ktor, and a separate trainer-runner container runs the Python trainer; samples kept until the user deletes them | proposed; the service, the runner and the trainer are on main (see the ADR for the trainer's open items) |
| [ADR-058](ADR-058-website-keeps-its-own-session.md) | The website keeps its own signed-in session, with the data key in memory only; website files signed at release and every script pinned by SRI | accepted |
| [ADR-059](ADR-059-app-depends-on-android-training-client.md) | App depends on android_training_client  -  registry edge added with the training server adapter | accepted |
| [ADR-060](ADR-060-sealed-hand-off-to-sync-api.md) | whisper-server hands each sealed copy to sync-api from a durable outbox | accepted |
| [ADR-061](ADR-061-history-newest-first-by-spoken-time.md) | The History list shows the newest take first, by the time it was spoken, on the website and in the app | accepted |
| [ADR-062](ADR-062-voice-listen-and-sensitivity-settings.md) | Voice control gets a listening setting (anywhere or keyboard up only) and a sensitivity setting (low, normal or high), shown under the switch while it is on | accepted |
| [ADR-063](ADR-063-per-server-signing.md) | Each server signs its own app: the owner of a server holds both release keys, and the project publishes an unsigned APK without a key (supersedes the publisher-key parts of ADR-011) | proposed |
| [ADR-064](ADR-064-first-account-needs-no-code.md) | The first account needs no code: the first sign-up on a server without an account becomes the admin (replaces points 4 and 6 of ADR-043) | accepted |
| [ADR-065](ADR-065-info-pages-are-one-shared-module.md) | How it works and About come from one shared module (shared_info_pages) that the website and the app both read. | accepted |
| [ADR-066](ADR-066-admins-delete-accounts.md) | An admin can delete an account; the delete removes everything it holds on sync-api, the speech queue and the training server; never yourself, never an admin. | accepted |
| [ADR-067](ADR-067-website-takes-go-to-history.md) | A take made on the website goes to History like a take made in the app. | accepted |
| [ADR-068](ADR-068-models-come-from-the-owners-server.md) | Phones download speech and keyword models from the owner's server when one is set, else from GitHub by archive name (amended 2026-12-24: public model routes, the served APK carries its server's address); the server checks upstream once a day by archive name, integrity only, no quality test. | accepted |
| [ADR-069](ADR-069-about-is-one-shared-structure-and-the-app-plays-gifs.md) | About is one shared structure for app and website, licenses only under one button; the app plays the How it works GIFs (amends ADR-065). | accepted |

Next free number: **ADR-070** (ADR-055, ADR-056 and ADR-057 are taken by open pull requests or proposals).
