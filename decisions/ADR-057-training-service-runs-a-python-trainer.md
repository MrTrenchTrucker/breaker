# ADR-057: The training service is Kotlin/Ktor, and a separate trainer-runner container runs the Python trainer

**Status:** proposed
**Date:** 2026-12-06

Read with ADR-017 (server language), ADR-051 (per-user phrase training), ADR-041 (rate limits) and the training card `server/modules/training/AGENTS.md`.

## Context

ADR-017 makes Breaker's HTTP services Kotlin on the JVM with Ktor. For `training` it says the language "is decided when that phase starts: model-training tooling may need Python".

ADR-051 D has the server train a per-user keyword model on the CPU. The phone installs that model as its own keyword model. It is unpacked with the keyword model's extraction profile (`android/modules/stt-ondevice`, `ExtractionProfiles` KEYWORD), so it has to be the same kind of model as the shipped `kws-gigaspeech-3m`: a streaming zipformer transducer. That means four files with fixed names (encoder, decoder, joiner, tokens.txt), each one folder deep in a tar inside bzip2, and a token table that covers the fixed phrases. The phone writes its own keywords file, so changing only thresholds or boost scores on the server would never reach it.

A model of that kind can only be fine-tuned with the k2-fsa toolchain (icefall recipes on PyTorch, k2 and lhotse), and that toolchain is Python. There is no JVM equivalent.

The contract already exists in `shared/modules/api-contracts/openapi.yaml`: six `/v1/training/*` operations, with the Kotlin types in the api package and `training/TrainingContract`.

## Decision

1. **Two parts in two images.** The service runs in its own image; the trainer runs in the trainer-runner image; the two share only two spool folders.
   - **The Kotlin/Ktor service** (`server/modules/training`, public type `TrainingApi`) owns everything the contract names: the token check, sample storage, jobs, the model download and the deletes. The token check goes through sync-api's internal `/internal/v1/token/use|peek`, as whisper-server's does: writes use, reads peek, and an agent token is refused with 403. Samples and models are stored per account in one SQLite file.
   - **The trainer** is a separate program that runs in the trainer-runner container, never in the service's: `<trainer> <input-folder> <output-file>`, started by the runner's supervisor. The input folder holds `wake/` and `send/` with the usable clips. The output is the model archive. The trainer's output and error streams are discarded. A run that exits non-zero, writes nothing or passes its time limit (`BREAKER_TRAINING_TRAINER_TIMEOUT_S`, default 3600 s; the service gives the runner 60 s more) is killed by the runner's supervisor, with its whole process tree, and ends the job as `training_error`; a runner that does not answer in time also ends it as `training_error`. The trainer is a Python program under `server/modules/training/trainer/` (k2-fsa/icefall fine-tune, ONNX export, int8 quantisation). When neither spool setting is set (`BREAKER_TRAINING_SPOOL_IN` and `BREAKER_TRAINING_SPOOL_OUT`), every job with enough samples ends as `training_error`. The runner needs `BREAKER_RUNNER_TRAINER` (the trainer command) and refuses to start without it. The trainer gets only `PATH`, `HOME`, `LANG`, `LC_ALL`, `TZ`, `TMPDIR` and `BREAKER_TRAINER_*` from the runner's environment, never the service key. It runs as uid and gid 10004 in a scratch folder on a tmpfs, has no network and no database volume, and by the mode bits has no access to either spool folder.
2. **The service checks every archive before publishing it**, against the phone's rules: a bzip2 tar read to its end, at most 32 MiB decompressed and 32 entries, no links, safe names, the four model files one folder deep with content and together at most 8 MiB, and a token table holding every token of the fixed phrases. An archive that fails ends the job as `training_error` and is never offered for download. The phone still checks the sha256, the size and the extraction itself (T21, root rule 7).
3. **Sample format.** A sample that is not a 16 kHz mono 16-bit PCM WAV is accepted at upload (the contract's 400 names only the kind, the id and an empty body). It is skipped when a job runs, so it counts toward `too_few_samples` (fewer than 10 usable clips of either phrase).
4. **Retention.** Samples are kept until the user deletes them (`DELETE /v1/training/samples`), so a retrain works without new recordings. There is one current model per account, from its newest done job. A newer done job replaces it, and the delete removes it. An older done job then answers 404 for its model, as the contract says for a deleted model. Deleting the samples makes a queued job fail as `too_few_samples` at once, and a running job end that way when it finishes, so no job reports done with a model built from deleted samples. This sets the sample window that ADR-051 J left open.
5. **Rate limits** (ADR-041 shape): a fixed 60 s window per account per route group, with 429, `Retry-After` from 1 to 3600 and a fixed body. The defaults are upload 60, job start 10, reads (status and download) 120, and deletes 10. They are on by default; `BREAKER_TRAINING_RATE_LIMITS=off` switches them off. The numbers are about three times one training round of the phone (up to 40 uploads, one start, polls), not a measurement.
6. **The trainer trusts nothing it loads.**
   - Every Python package is pinned to one version with its wheel's SHA-256 (`trainer/requirements.txt`) and installed with hashes required and no dependency resolution.
   - The base model (gigaspeech KWS 3.3M zipformer, `icefall-kws-zipformer-gigaspeech-20240219`, linked from icefall's own `egs/gigaspeech/KWS/RESULTS.md`) and every icefall recipe file are pinned by size and SHA-256 in `trainer/pins.toml`, and checked before each run. The recipe files come from one pinned icefall commit. The trainer imports only those files and a small shim of six icefall helpers, not the icefall package and not the recipe's `train.py`.
   - The checkpoint is a pickle. The trainer scans its opcodes with the standard library and refuses any callable a tensor state dict does not need, then loads it only with `torch.load(weights_only=True)`. icefall's own loaders use `weights_only=False`; the trainer never calls them.
   - The base model has no published checksum (GitHub records no digest for the 2024 asset). Its pins come from the first download (2026-12-06), whose size matched the GitHub API's; it holds only a `model` state dict and loads with `weights_only=True`.
7. **The images hold what each part loads.** The trainer-runner image is `python:3.14-slim-trixie`, pinned by digest, with the trainer, its venv and its files. The service image is the JRE from `eclipse-temurin:25-jre`, pinned by digest, with no Python and no trainer. The base model and recipe files are fetched and checked against their pins at build time, not mounted, so a server needs no download and no model provisioning, and a mismatch fails the build rather than a job. The trainer checks every file again before each run.
8. **CPU only.** No GPU path and no Local Inference registration until a measurement shows one is needed and the owner approves it (ADR-051 J, section 13).

## Reasons

- The phone can only install a zipformer keyword model of the shipped kind, and only the Python k2-fsa toolchain can train one.
- Keeping the HTTP side in Kotlin keeps ADR-017's one language, one build and one set of contract types for everything a client talks to. Python is confined to one container, the trainer-runner, with a narrow interface: two spool folders, a job folder in and a status and an archive out.
- The runner kills the trainer's whole process tree on a time limit or a cancel; the service only asks for a cancel, through a file, and never starts or kills a process. The runner discards the trainer's printed output, which never reaches the service's log (F32).
- Checking the archive on the server means a broken trainer shows up as `training_error` on the phone, not as a download the phone refuses.

## Consequences

Rules in: a trainer that checks every package, model and recipe file against a pin and never loads a checkpoint with a plain pickle load; a Kotlin/Ktor training service that implements the six contract operations; a Python trainer run only inside the trainer-runner container, under the spool protocol; an archive check on the server before anything is published; samples kept until the user deletes them; per-account rate limits with an off switch; CPU only. The Python packages had the project's security and licence review on 2026-12-10 (see `server/modules/training/trainer/PROVENANCE.md`); the k2 dependency is a development build, accepted after that review and re-checked at every version change. Each new Python package is added only after the same review, and its source is kept in a repository the project controls.

Rules out: a second HTTP server in Python; the trainer reading the database or the network; publishing an archive the service has not checked; a GPU path before the owner approves one; a sample retention window set by the server.
