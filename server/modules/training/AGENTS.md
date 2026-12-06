# AGENTS.md — server/modules/training/

## Purpose

Per-user voice phrase model training (CPU; GPU via Local Inference). Per-user voice phrase model training container (F16). The phone
records, the server trains.

**In:** sample audio + user token: `PUT /v1/training/samples/{kind}/{sample_id}` (one WAV, 1 to 131072 bytes), then `POST /v1/training/jobs`. The six operations are in `shared/modules/api-contracts/openapi.yaml` (ADR-051 C). Built and unit-tested, not run on a real server.
**Out:** a small per-user KWS model archive for the phone to download, `GET /v1/training/jobs/{job_id}/model`, with `X-Model-Sha256`, `X-Model-Size-Bytes` and `X-Model-Samples-Used` (ADR-051 D). The route is built and unit-tested; a real model has not been trained yet: the trainer has only made a model from two steps on synthetic audio (ADR-057).

**Status on main:** the service is built and unit-tested, not run on a real server. Its image is built and smoke-tested on the fleet VM only. That covers the six `/v1/training/*` operations (`TrainingApi`), the per-account sample and model store, the FIFO job worker, the archive check, the token check through sync-api, the rate limits and `GET /health`. Not built:
- a real training run. The Python trainer (`trainer/`, ADR-057, proposed) is built: its checks are unit-tested with fake steps, and a tiny run on the fleet VM (20 one-second synthetic clips, 2 steps, 2 threads) went through fine-tune, export, int8 quantisation and the archive check in 11 s with at most 588 MB of memory and wrote a 5.2 MB archive whose three ONNX files load and run one streaming chunk in onnxruntime; not run on real recordings, not loaded in sherpa-onnx, not tried on a phone. Without `BREAKER_TRAINING_TRAINER`, every job with enough samples ends `failed` / `training_error`;
- the compose overlay and the proxy route.

**Image** (`server/modules/deploy/images/training/`, guarded by `tests/unit/server/training/test_training_image.py`): `python:3.14-slim-trixie` with the JRE from `eclipse-temurin:25-jre`, both pinned by digest. The venv is installed from `trainer/requirements.txt` with hashes required. `trainer/fetch_assets.py` fetches the base model and the icefall files at build time and checks each against `trainer/pins.toml`, so a mismatch fails the build. The trainer, its venv and its files are root-owned and read-only to the service user. The image sets `BREAKER_TRAINING_TRAINER` and `BREAKER_TRAINER_*`, and sets `HOME` to the data folder, where onnxruntime and lhotse keep about 28 KB of tool caches. Smoke: built with rootless podman on the fleet VM (133 s, 1.56 GB); in the image the trainer ran with no network on tiny fixtures (17 s), and the service, run as uid 10001 with cap_drop ALL and no-new-privileges against a stand-in token check, took 20 uploads, trained a job to done in 12 s and served a model whose X-Model-Sha256 matched its bytes; not run on a real server.

**Pipeline:**
- **Store samples.** Samples are stored per account (N13) in one SQLite file, with `secure_delete` on. Built and unit-tested.
  - At most 20 distinct samples are kept per kind; a 21st answers 409.
  - The same sample_id again answers 200 with the same receipt.
- **Delete samples.** `DELETE /v1/training/samples` removes them all (T15, ADR-051 F). Built and unit-tested.
  - A queued job of the account fails as `too_few_samples` at once.
  - A running one ends that way when it finishes, so no job reports done from deleted samples.
  - Samples are otherwise kept until the user deletes them (ADR-057).
- **Train.** One worker runs queued jobs one at a time, oldest first, on the CPU (D26). Built and unit-tested.
  - It keeps the clips that are 16 kHz mono 16-bit PCM WAV. Any other clip is accepted at upload and skipped here.
  - Fewer than 10 usable clips of either phrase ends the job as `too_few_samples`.
  - It writes the clips to a job folder, runs the trainer child process, and deletes the folder afterwards whatever happened.
- **Publish.** Before an archive is stored as the account's model, the service checks it against the phone's user keyword rules, and stores its SHA-256 with it (T21). Built and unit-tested.
  - The rules: a bzip2 tar; the four model files one folder deep; no links; limits on size and count; the fixed-phrase tokens present.
  - An archive that fails ends the job as `training_error` and is never offered.
- **Fine-tune.** The trainer fine-tunes a small KWS model (sherpa-onnx KWS toolkit / k2-fsa recipes) for the user's wake/end phrases in their environment (ADR-057, proposed). Built; checks unit-tested; run once on tiny fixtures only. `trainer/breaker-trainer <input-folder> <output-file>`, in order:
  - checks the input folder (exactly `wake/` and `send/`, 10 to 20 16 kHz mono 16-bit WAV clips each, no links);
  - checks the base model (`pretrained.pt`, `tokens.txt`) and every icefall recipe file against `trainer/pins.toml` by size and SHA-256; an empty pin refuses;
  - scans the checkpoint's pickle with the standard library and refuses any callable a tensor state dict does not need, then loads it with `torch.load(weights_only=True)` only (never a plain pickle load);
  - fine-tunes the gigaspeech KWS 3.3M zipformer towards the fixed phrases' token ids, exports streaming ONNX at chunk 16 / left context 64, quantises the encoder and joiner to int8;
  - writes the archive in the phone's layout (`user-kws/` and the four files) and checks it with the same rules as `ArchiveCheck` before renaming it into place.
  - Exit codes: 0 written; 2 input; 3 pins or unsafe checkpoint; 4 a step or the archive; 5 its own settings. Output names no clip (F32).
- **Untrusted models.** These models are loaded by the phone's sherpa-onnx, so Security Review's mitigation 1 (treat every .onnx as untrusted, verify checksums) applies to them too [2].

**Compute (D26):** KWS fine-tuning is small — **CPU is the default path**;
confirm the model size in Phase 13. If GPU training is required, register with
the local inference engine and use **Local Inference** (FIFO multi-agent, Fast Lane
priority) for GPU job management.

**Build phase:** Phase 13, together with `training-client`. Needs first: auth (Phase 11), because every training call carries the user's token.

## Configuration

Environment, read once at start (`TrainingConfig`). A missing or bad value stops the start with a message that names the variable and never shows the service key.

| Variable | Required | Meaning |
|---|---|---|
| `BREAKER_TRAINING_HOST` | no (default `127.0.0.1`) | listen address |
| `BREAKER_TRAINING_PORT` | yes | listen port, 1..65535 |
| `BREAKER_TRAINING_DB` | yes | SQLite file |
| `BREAKER_TRAINING_WORK_DIR` | yes | folder for each job's clips while the trainer runs |
| `BREAKER_TRAINING_SYNC_API_URL` | yes | sync-api's internal listener (token check) |
| `BREAKER_TRAINING_SYNC_API_SERVICE_KEY` | one of these two | sync-api's service key |
| `BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE` | one of these two | the key file sync-api makes, read once at start with sync-api's rules (`config/ServiceKeyFileReader.kt`, a copy of whisper-server's): owner-only, 43 URL-safe characters, one trailing newline allowed; both set, or neither, refuses the start |
| `BREAKER_TRAINING_TRAINER` | no | the trainer executable; absent means every job ends `training_error` |
| `BREAKER_TRAINING_TRAINER_TIMEOUT_S` | no (default 3600) | 1..86400; a trainer past it is killed |
| `BREAKER_TRAINING_RATE_LIMITS` | no (default `on`) | `off` switches the per-account limits off |

The trainer child process does not inherit the service's environment: it sees only `PATH`, `HOME`, `LANG`, `LC_ALL`, `TZ`, `TMPDIR` and `BREAKER_TRAINER_*` (`childEnvironment` in `trainer/Trainer.kt`), so the service key never reaches it. The trainer's own settings:

| Variable | Required | Meaning |
|---|---|---|
| `BREAKER_TRAINER_PYTHON` | yes (for `breaker-trainer`) | the Python of the venv made from `trainer/requirements.txt` |
| `BREAKER_TRAINER_BASE_DIR` | yes | folder with the base model's `pretrained.pt` and `tokens.txt` |
| `BREAKER_TRAINER_RECIPE_DIR` | yes | folder with the pinned icefall files under `zipformer/` |
| `BREAKER_TRAINER_PINS` | no (default `trainer/pins.toml`) | the pins file |
| `BREAKER_TRAINER_STEPS` | no (default 200, not measured) | fine-tune steps, 1..100000 |
| `BREAKER_TRAINER_THREADS` | no (default 2) | torch CPU threads, 1..64 |

## Invariants
- **Training completes; model + checksum downloadable (F16).**
  - Built and unit-tested: a done job serves its archive with the three headers; the sha256 is computed by the server; `?kind=wake` and `?kind=send` give the same bytes.
  - Run once on tiny synthetic fixtures only; no model has been trained on real recordings (ADR-057).
- **Cross-user access refused (N13); samples deletable (T15).** Built and unit-tested.
  - Every store query carries the account id the token check resolved.
  - Another account's job answers the same 404 as an unknown job.
  - The deletes are idempotent 204s.
- **Only a user session may train.** Built and unit-tested.
  - An agent token answers 403.
  - A missing or dead token answers 401.
  - A failed check answers 503 with the fixed body.
  - Writes use the token (moving its idle expiry); reads only peek.
- **A model the phone would refuse is never published.** Built and unit-tested (`ArchiveCheck`).
  - This module cannot import the phone's rules (stt-ondevice `ExtractionProfiles` KEYWORD, `EntryRules`, `ModelExtractor`, `KeywordTokenFile`, `FixedPhrases`), so they are written out in `model/ArchiveCheck.kt`. A change there must be made here too.
- **Tampered model refused on the phone (T21).** That is the phone's check; the server's header digest is what it checks against.
- **No sample, token, id or exception text in a log or an error body (F32).**
  - Built and unit-tested: the worker logs one event per job, without ids.
  - The trainer's output is discarded, and it prints events only.
- **The trainer never runs a file it has not checked.** Its checks are built and unit-tested with fakes (`tests/unit/server/training`).
  - Every base-model and recipe file is checked against its pin first.
  - The checkpoint's pickle is scanned before torch opens it, and is loaded only with `weights_only=True`. A source test fails on any `torch.load` without it and on any `pickle.load`.
  - The trainer gets none of the service's secrets (`childEnvironment`).
  - Error bodies are fixed strings.
- **For the model size confirmed in Phase 13, a training run completes on the CPU path; if it cannot, training uses the GPU through Local Inference (D26, R27).** Not measured yet (ADR-051 J).

## Owns
Per-user voice phrase model training (CPU; GPU via Local Inference).

## Public Interface
TrainingApi: the Ktor routes of the six training operations plus `GET /health`, installed with `TrainingApi.install(app)`. The entry point is `dev.breaker.server.training.TrainingServerKt` (`main`).

## Depends On
- server (registered in modules.toml)
- shared_api_contracts (registered in modules.toml): the training types and `training/TrainingContract` limits and header names

## Does Not Own
- Sample recording (android/training-client)
- Model hosting (web-fe)
- The token store (sync-api); this module only asks its internal check routes.

## Test Locations
- Unit (Kotlin): `server/modules/training/src/test/kotlin/`. Run: `./gradlew :server:modules:training:test`
- Unit (Python, the trainer, its asset fetch and the image recipe; standard library only): `tests/unit/server/training/`. Run: `python3 -m unittest discover -s tests/unit/server/training`
- Contract: `tests/contract/test_training_contract.py`. Run: `python3 -m unittest discover -s tests/contract -t tests/contract -p test_training_contract.py`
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
- CPU default; GPU via Local Inference only if the model size requires it (confirm in Phase 13).
- One model per account. A newer done job replaces it, so an older done job's download answers 404 (ADR-057).
- The rate-limit numbers are defaults, not measured (ADR-041 asks for a measurement).
- Account delete in sync-api (F33) does not reach this service yet: a deleted account's samples and model stay until a follow-up wires it.
- The store and `TrainingWorker` read no wall clock; the only clock is the rate limiter's, injected for tests.
- The trainer's base model has no published checksum: GitHub records no digest for the 2024 release asset, and neither the release nor icefall publishes one. Its sha256 pins come from the first download (2026-12-06), whose size matched the GitHub API's.
- The trainer exports with the pinned icefall's `export-onnx-streaming.py`, which is newer than the export behind the shipped `kws-gigaspeech-3m`. Its files load and run in onnxruntime and carry the zipformer2 metadata sherpa-onnx reads; whether sherpa-onnx or the phone loads them is not tried.
- `phrases.py` in the trainer is a third copy of the phone's file names and phrase tokens (after the phone and `ArchiveCheck`). `test_trainer_sources.py` fails when it drifts from either.
- The step count, learning rate and batch size are taken from the recipe or chosen, not measured on real recordings.
