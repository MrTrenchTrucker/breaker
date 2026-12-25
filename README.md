<p align="center"><img src="docs/images/breaker-banner.jpg" alt="Breaker: self-hosted voice to text, hands free" width="100%"></p>

# Breaker

Open-source, privacy-first dictation system: a **phone app + self-hosted
server** that turns speech into Whisper Flow-style formatted text, with CB-slang
voice control (experimental; "Breaker Breaker" wakes, "And I'm Gone" sends).

**Voice is CB, look is trucking.** White/black/green, light + dark modes, CB mic
motif with a digital Cobra-style LED bar meter for state. The web FE and Android
app share one token set and look identical.

## How this repo is organized (read this first)

This repo follows a documented modular-architecture pattern — a Russian
nesting-doll model. Every level is documented the same complete way:

| Artifact | File | What it's for |
|---|---|---|
| Master architecture | `ARCHITECTURE.md` | The whole system: modules, connections, rules. Longer than a typical summary on purpose — it is the single source of truth. Read once; use the map + cards day-to-day. |
| Module registry (machine-checkable) | `modules.toml` | One entry per module: path, owns, does_not_own, depends_on, public, card. The consistency checker validates the tree against it. |
| Root module map | `MODULE_MAP.md` | One line per module — find the right module without opening anything. |
| Module cards | `<module>/AGENTS.md` | The full card per module: Purpose, Owns, Does Not Own, Public Interface, Depends On, Invariants, Test Locations, Test Requirement, Known Gotchas, and How This Module Is Built (recommended, not required). |
| Module READMEs | `<module>/README.md` | Plain-language summary; a parent's README names its sub-modules. |
| Decision records | `decisions/ADR-NNN-<slug>.md` | Why we chose what we chose. Index, template and how to propose one: `decisions/README.md`. |
| Requirements / build order / security / UI | `docs/00`–`docs/07` | The numbered specs. |
| Glossary | `docs/08-glossary.md` | Plain-language definitions of the terms these docs use. |
| Style guide | `docs/09-style-guide.md` | Colours, lettering, logo and how each piece of the app is drawn; logo files in `docs/brand/`. |
| Release checklist | `docs/10-release-checklist.md` | How an app release is cut: the bump, the tag, the CI check build, the five release scripts and the Phase 0 smoke test. |
| Consistency checker | `tools/check_repo.py` | Fails if the tree drifts from the registry. Run it after any structural change. |
| Module status | `tools/module_status.py` | Checks `docs/module-status.json` against the registry and the tree and prints the counts; a module marked NOT_STARTED must hold no code, test or script file. |
| Repo gate | `tools/gate.py` | One command that runs every test tier (check_repo, contract, unit, Gradle build, JUnit counts, NUL check, orphan check) and fails loudly: `python3 tools/gate.py`. `--skip-gradle` is a local shortcut that never reads as a pass. |

## How agents work here

Read `AGENTS.md` (repo root) for the lane playbooks — Bug Hunt, Orchestration,
and Coding each have their lane, their entry points, and their definition of
done. The short version: **read the module's `AGENTS.md` before touching any
code, follow the terminology, and prove every test fails loudly** (see the Test
Requirement in every module card).

Setting up your own AI agents to contribute? Start with
[`agent-skills/README.md`](agent-skills/README.md). It holds the skills this
project's agents run, one pair per rank plus one shared plan-file skill, and
says which rank to give which agent.

## Quick start

```bash
git clone https://github.com/MrTrenchTrucker/breaker.git breaker && cd breaker
python3 tools/check_repo.py     # must print REPO CONSISTENT
./gradlew --no-daemon build     # JDK 25 + Android SDK 36; see .github/CONTRIBUTING.md
```

## Security posture (Security Review, two audits)

- Base repo: clean bill of health with 4 fixes — no silent cloud fallthrough,
  in-app updater deleted, package ID changed, Gradle SHA-256 pinned — plus a
  NOTICE file (licensing) [1].
- sherpa-onnx: safe with three mitigations - name models by release-asset id + verify each model's own SHA-256 pin and byte size (ADR-050; upstream checksum.txt advisory, built, unit-tested, not tried on a phone); track decoder bug #3983; keep sherpa-onnx
  off the server's network-exposed path [2].
- Honest caveat: the new modules compile and their tests run, but the forked
  base app is not on `main` yet and has not passed its build and smoke test —
  **Phase 0 is that gate** [1][2].

## Where things stand

Early. The build compiles and the tests of the built modules run, but the
forked base app is not on `main` yet (Phase 0), so nothing runs on a phone.
`docs/04-build-order.md` gives the order: a module can be built once the
modules it needs are. "In progress (maintainers)" means the project's own
team has claimed it, so please pick an Open one. Once the project is on
GitHub, its issue list is the live version of this table. The parent folders
`android/`, `server/` and `shared/` hold no feature code of their own and
aren't listed.

The four words, once: **Built** means the module's code and tests are on `main` and the app or server uses it; **Built, switched off** means the same, but a switch keeps it off; **Partly built** means part of what the module is meant to do is not on `main` yet, or the app does not use it yet; **Not built** means there is no code of its own yet.

| Module | Build phase | Status | Notes |
|---|---|---|---|
| `agent-skills` | — | Built (instructions for AI agents, no code) | Instructions only, no code, so the status tool counts it as not started. |
| `android/modules/core` | — | Built |  |
| `android/modules/http` | — | Built | The one HTTP client for calls from the phone to the server and to the update host: GET, POST, PUT and DELETE, no redirect following, a reply-size cap the caller names, and no header or body in any log or error text. |
| `shared/modules/format-prompts` | — | Built |  |
| `shared/modules/ui-tokens` | — | Built |  |
| `shared/modules/seal` | — | Built |  |
| `shared/modules/web-libs/libsodium` | — | Built | Vendored libsodium 0.8.4 (`libsodium-sumo.mjs`, `libsodium-wrappers.mjs`) for the web client's crypto layer: unmodified copies, pinned by hash, never copied to a served path (ADR-040). |
| `shared/modules/web-libs/noble-ciphers` | — | Built | Vendored @noble/ciphers 2.4.0 for the web client's crypto layer: unmodified copies, pinned by hash. |
| `shared/modules/web-libs/noble-curves` | — | Built | Vendored @noble/curves 2.4.0 for the web client's crypto layer: unmodified copies, pinned by hash. |
| `shared/modules/web-libs/noble-hashes` | — | Built | Vendored @noble/hashes 2.4.0 for the web client's crypto layer: unmodified copies, pinned by hash. |
| `android/app` | 1 | Built |  |
| `android/ui` | 1 | Built |  |
| `android/modules/audio` | 2 | Partly built | Voice-activity detection and noise suppression exist but are not switched on. |
| `android/modules/history` | 2 | Built |  |
| `android/modules/settings` | 2 | Built |  |
| `shared/modules/model-registry` | before 2 | Built |  |
| `android/modules/stt-ondevice` | 3 | Built |  |
| `shared/modules/api-contracts` | — | Built | The sync, auth, transcription, updates, admin and training contracts are built; the streaming route is not specified. |
| `server/modules/whisper-server` | 4 | Partly built | The transcription queue works, and a finished result of an agent-token job is sealed to its owner's key and handed to the sync server (`server/modules/whisper-server/src/main/kotlin/dev/breaker/server/whisper/worker/ResultSealer.kt`, `SealedForwardLoop.kt`); the streaming route is not built. |
| `android/modules/stt-server` | 5 | Built |  |
| `android/modules/transport` | 5 | Built |  |
| `android/modules/gesture` | 6 | Built |  |
| `android/modules/overlay` | 6 | Partly built | The floating tile works, and the mic's cancel and confirm marks on Home answer while recording: the mic keeps its touch from the scrolling page (`TouchHold.kt`). The window check at the text insert is built outside this module (ADR-048). Sound and haptics are not built. |
| `android/modules/commit` | 7 | Built |  |
| `android/modules/commit/accessibility` | 7 | Built | The accessibility text insert (ADR-022): a service that finds the focused editable field and inserts the text there, merging at the cursor with ACTION_SET_TEXT, refuses password fields and publishes the focused field to its parent module; ACTION_PASTE is not used (ADR-049). |
| `android/modules/format` | 8 | Built |  |
| `android/modules/phrases` | 10 | Partly built | Spoken send is active only when the keyword model is installed; the app downloads that model by itself on an unmetered network while Voice control is on (built, not tried on a phone), and waking by voice while the app is idle runs only while Voice control is on, off by default (ADR-056; built, unit-tested, not tried on a phone). |
| `android/modules/auth-client` | 11 | Built |  |
| `android/modules/crypto` | 11 | Built | Key handling and opening sealed results are in; the app wires the account key service into the login path. The change of the password, which makes and wraps new keys, ran on the emulator; opening sealed results is not tried on a device. |
| `android/modules/sync` | 11 | Built | Sync is built and seals every push with the account's record keys (`android/app/src/main/kotlin/dev/breaker/dictation/wiring/SealedSyncWiring.kt`); a phone with no keys sends nothing. |
| `server/modules/sync-api` | 11 | Built |  |
| `server/modules/web-fe` | 12 | Partly built | 58 code files under `src/main/resources/web/js/` (73 `.mjs` files under `src/test/js/`). The sign-in page is built and enabled: the browser runs the crypto (`js/signin-crypto.js:4` is `available = true`), with the first-login key bootstrap and the pending-sealed conversion wired into it; the device list with its rename control, registration, transcriptions, admin status banner and admin panel client modules (users, agent tokens, store clear, settings, the transcription service) and the Settings page (System, Light or Dark, kept in memory only) are built with node tests, and the website page mounts them (`server/modules/web-fe/src/main/resources/web/js/site-page.js:42`; the admin view mounts its clients through `js/admin-panel.js:31-40`). |
| `android/modules/training-client` | 13 | Built | The recorder with its guided recording, the sample store, the typed server port with its test fake, the client with the verified model download and the core-port wrapper are built here; the real network client, the install of the downloaded model as the phone's own keyword model, the training screens and the Settings entry are built in `android/app` and `android/ui`. All of it is unit-tested, and one phrase training ran end to end between a phone and a real server. |
| `server/modules/training` | 13 | Built | The training service with its job worker, archive check and rate limits; unit-tested and run end to end on a test host, and one phrase training ran end to end between a phone and a real server. |
| `server/modules/deploy` | 14 | Partly built | Fifteen scripts are built (pull, health check, backup, release tags, address check, install, update, rollback, and the release pipeline: build APK, sign APK, sign manifest, write manifest, serve release, write web manifest, verify web manifest) with the shared `deploy-common.sh` helpers and the schema-record helper, and tests; rollback deploys the previous of the remote latest release tag (`--previous`), and the health retry in `deploy_check_health` is env-injectable through `HEALTH_STEP` (default 2) and `HEALTH_WAIT` (default 60), with no CLI flag; the three image recipes, the one compose file, the env example and the secrets gate are built; the release pipeline scripts are tested with a docker stub and have not been run on a real build; each server makes its own release keys and signs the app it serves (`server-keys.sh`, `fetch-release-apk.sh`; tested with a docker stub, not run on a real server); the rotation of the release keys is not built; the app wiring that pins the manifest key is built (`android/app/build.gradle.kts:132-165`, not tried on a phone). |
| `server/modules/model-mirror` | — | Built | The daily job that keeps the server's own checked copies of the hosted speech and keyword models, so an upstream change does not stop a phone's download (ADR-068). Unit-tested against a stand-in for GitHub; not run on a real server. |
| `android/modules/updater` | 16 | Partly built | The module and the app wiring (the system installer, the owner's key list, the daily timer) are built with tests, and an update over an older app from inside the app ran on the emulator; the About screen's Check for updates row is wired for admins (not tried on a phone), and its Install row is wired for every user while an update is held; there is no phone rollback (project owner's decision 2026-11-18). |

## Contributing

Want to help build Breaker, yourself or with an AI agent? Start with
[`.github/CONTRIBUTING.md`](.github/CONTRIBUTING.md). It covers picking a module, setup, tests
and opening a pull request. [`.github/GITHUB-WORKFLOW.md`](.github/GITHUB-WORKFLOW.md) has the
issue and branch mechanics.

## Related projects

Open-source dictation and speech-to-text projects we learned from. No code is
copied from them; if that ever changes, the copied code is credited in `NOTICE`.
- [Handy](https://github.com/cjpais/Handy) (MIT): a desktop dictation app. Its
  model catalog, where every file carries a pinned revision and a checksum,
  informed the model-registry and on-device speech cards.
- [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) (MIT): a
  speech-to-text library. Its model catalog (hand-edited, validated in CI,
  everything else generated from it) informed model-registry's checks.
- [SuperMouseAI](https://github.com/SurajSSingh/SuperMouseAI): a smaller desktop
  dictation app built on whisper.cpp.

## References

Citation markers used throughout these docs:
- **[1]** Base app (forked from OpenWhispr) security review, completed prior to Phase 0.
- **[2]** sherpa-onnx dependency security review, completed prior to Phase 0/3.

## License

Apache-2.0. See `LICENSE` and `NOTICE`.
