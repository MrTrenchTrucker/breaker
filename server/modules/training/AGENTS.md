# AGENTS.md — server/modules/training/

## Purpose

Per-user voice phrase model training (CPU; GPU via Local Inference). Per-user voice phrase model training container (F16). The phone
records, the server trains.

**In:** sample audio + user token: `PUT /v1/training/samples/{kind}/{sample_id}` (one WAV, 1 to 131072 bytes), then `POST /v1/training/jobs`. The six operations are in `shared/modules/api-contracts/openapi.yaml` (ADR-051 C). Built and unit-tested, not run on a real server.
**Out:** a small per-user KWS model archive for the phone to download, `GET /v1/training/jobs/{job_id}/model`, with `X-Model-Sha256`, `X-Model-Size-Bytes` and `X-Model-Samples-Used` (ADR-051 D). The route is built and unit-tested; a real model has not been trained yet: the trainer has only made a model from two steps on synthetic audio (ADR-057).

**Status on main:** the service is built and unit-tested (the module's Gradle build passes), never deployed to a live server. In box runs on 2026-12-10 the service image `breaker/training:test-2bb5f996-nocache` (sha256:2e3484be) was run end to end against the runner image `breaker/trainer-runner:test-1334aa77-nocache` (sha256:067a5bf1) with `server/modules/deploy/scripts/prove_training_e2e.sh`, twice, and both runs passed (the second on the script as in this tree: 29 checks passed, 0 failed); the runs were made by the box operator, not by the author of this change, and the author did not reproduce them. The older single image was smoke-tested (run) on a separate build host. Not covered: no run on a live server and none on real recordings. That covers the six `/v1/training/*` operations (`TrainingApi`), the per-account sample and model store, the FIFO job worker, the archive check, the token check through sync-api, the rate limits and `GET /health`.

**Measured, on synthetic clips** (measured 2026-12-10 in a box run on images built with `--no-cache`; the run logs and the proof output are kept with the work record for this change): the real trainer (`trainer/`, ADR-057, proposed; its checks are also unit-tested with fake steps) ran three times inside `breaker/trainer-runner:test-89e27550-nocache` through the spool protocol, with synthetic 16 kHz tones, the default 200 steps, 2 threads and the compose flags: 12+12 one-second clips in 46 s (peak 620,957,696 B), 20+20 two-second clips in 83 s (747,114,496 B) and 20+20 four-second clips, the maximum input, in 159 s (1,063,395,328 B, 1014.1 MiB); each ended `done` with exit 0 and a model archive, with no out-of-memory kill. Nobody has loaded the archives of these three runs. An earlier, separate tiny run on a separate build host (20 one-second synthetic clips, 2 steps, 2 threads) went through fine-tune, export, int8 quantisation and the archive check in 11 s with at most 588 MB of memory and wrote a 5.2 MB archive whose three ONNX files load and run one streaming chunk in onnxruntime. Without the two spool folders (`BREAKER_TRAINING_SPOOL_IN` and `_OUT`), every job with enough samples ends `failed` / `training_error`. On the layout with the scratch on a tmpfs (the layout of this change), the maximum contract input (20+20 four-second clips of 128,044 bytes) finished `done` with exit 0 under 1600m, with cgroup memory.peak 1,105,952,768 B (66% of 1600m, 34% headroom) and no out-of-memory kill, measured in a box run on 2026-12-10 on the image `breaker/trainer-runner:test-1334aa77-nocache` (sha256:067a5bf1, `--no-cache`), with the compose flags of this change and a 512m tmpfs on `/tmp`; the measurement was made by the box operator, not by the author of this change, and the author did not reproduce it.

**Not built or not run:**
- a training run on real recordings; the model is not loaded in sherpa-onnx and not tried on a phone;
- the compose overlay and the proxy route.

**Image** (`server/modules/deploy/images/training/`, guarded by `tests/unit/server/training/test_training_image.py`): the service only: the JRE from `eclipse-temurin:25-jre` pinned by digest, no Python, no trainer. The trainer lives in its own image (below). The images of the layout in this tree were built without cache (service `test-2bb5f996-nocache`, sha256:2e3484be; runner `test-1334aa77-nocache`, sha256:067a5bf1) and were run together end to end (see Proof below). The service image takes the SQLite driver's native library out of the pinned jar at build, in a separate stage, and keeps it at `/opt/breaker/training/native`; the service's `/tmp` is mounted `noexec`, so nothing executable is ever written there. The smoke run below was made with the old single image and says nothing about the two-container layout. In the trainer image the venv is installed from `trainer/requirements.txt` with hashes required. `trainer/fetch_assets.py` fetches the base model and the icefall files at build time and checks each against `trainer/pins.toml`, so a mismatch fails the build. The trainer, its venv and its files are root-owned and not writable by the trainer uid. The trainer image sets `BREAKER_RUNNER_*` and `BREAKER_TRAINER_*`, and sets `HOME` to `/tmp` (its root filesystem is read-only). Smoke of the old single image: built with rootless podman on a separate build host (133 s, 1.56 GB); in the image the trainer ran with no network on tiny fixtures (17 s), and the service, run as uid 10001 with cap_drop ALL and no-new-privileges against a stand-in token check, took 20 uploads, trained a job to done in 12 s and served a model whose X-Model-Sha256 matched its bytes; not run on a real server.

**Pipeline:**
- **Store samples.** Samples are stored per account (N13) in one SQLite file, with `secure_delete` on. Built and unit-tested.
  - At most 20 distinct samples are kept per kind; a 21st answers 409.
  - The same sample_id again answers 200 with the same receipt.
- **Delete samples.** `DELETE /v1/training/samples` removes them all (T15, ADR-051 F). Built and unit-tested.
  - A queued job of the account fails as `too_few_samples` at once.
  - A running one ends that way when it finishes, so no job reports done from deleted samples.
  - Samples are otherwise kept until the user deletes them (ADR-057).
- **Erase an account (ADR-066).** `POST /internal/v1/account-erase`, called by sync-api only; the proxy answers 404 under `/internal/`. Built and unit-tested, not run on a real server.
  - Header `X-Service-Key` (the shared service key), body exactly `{"account_id":<whole number above 0>,"gone":true|false}`, at most 4096 bytes.
  - 401 `unauthorized` for a missing or wrong key, checked in constant time before the body is read; with no configured key (empty or blank) every call is 401. 413 `payload_too_large`. 400 `bad_request`. 503 `unavailable` when the store fails or the erase is not complete, also while the trainer runner may still hold clips of a stopped job. 200 `{"status":"erased"}`, also for an account that holds nothing: the call can be repeated.
  - One transaction removes the samples, the model and every job row. With `gone` false the `accounts` row (a number and its generation) stays and the generation moves on; an id with no row gets none. With `gone` true the row is deleted too: no table names the account.
  - With `gone` true the id goes into a set in memory, in the same transaction: a later sample upload, sample delete or job start for it answers the 401 of a dead token. Memory is enough: a restart ends every upload under way, and account ids are not reused.
  - A running job of the account is cancelled, so its work folder and its spool copies are deleted; the call waits at most 2 seconds for it. A job of the account whose row is still there then ends `training_error`.
  - A job folder taken away without a `cancel_ack` or a `status`, while the runner had made its out folder, keeps the account's erase at 503 until a heartbeat (`.alive`) is dated more than 5 seconds after the folder went. A silent runner keeps it there; operations restart it. This is remembered in memory only, so a restart of the service forgets it.
  - If the training service restarts at the very moment a delete arrives, recordings in a training job's temporary folder can stay for up to 4 minutes before they are removed; if the training runner itself has stopped responding, until it is restarted.
  - After the commit the work folders of the account's jobs are deleted and the write-ahead log is truncated; if a reader keeps it from being emptied, a call with `gone` true answers 503 and one with `gone` false 200, and the next call truncates again. The truncate waits at most 500 ms for a reader. When the worker starts, it clears the job folders a stopped process left in the work folder.
- **Train.** One worker runs queued jobs one at a time, oldest first, on the CPU (D26). Built and unit-tested.
  - It keeps the clips that are 16 kHz mono 16-bit PCM WAV. Any other clip is accepted at upload and skipped here.
  - Fewer than 10 usable clips of either phrase ends the job as `too_few_samples`.
  - It writes the clips to a job folder, hands the job to the trainer runner through the spool folders (`SpoolTrainer`), and deletes the folders afterwards whatever happened. The service never starts or kills a process. At start the service sweeps both spool folders (`trainer/SpoolSweep.kt`): each job folder left in the input is asked to stop, the service waits up to 10 s for the runner's answer, and then both of that job's folders are removed; output folders with no input folder are removed too.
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
| `BREAKER_TRAINING_SPOOL_IN` and `BREAKER_TRAINING_SPOOL_OUT` | no, both or neither | the two shared folders of the trainer runner (job folders go in, status and archive come out); neither means every job ends `training_error`; one alone stops the start |
| `BREAKER_TRAINING_TRAINER_TIMEOUT_S` | no (default 3600) | 1..86400; the runner kills a trainer past it; the service gives the runner 60 s more, then ends the job as `training_error` (the log says `runner unresponsive`) |
| `BREAKER_TRAINING_RATE_LIMITS` | no (default `on`) | `off` switches the per-account limits off |

The trainer does not run in the service's container at all (see Isolation). Inside the runner it is started with an empty environment plus only `PATH`, `HOME`, `LANG`, `LC_ALL`, `TZ`, `TMPDIR` and `BREAKER_TRAINER_*` (`runner/runner.py`, pinned by `runner/launch_fixture.json`, which was recorded from the old child-process launcher before it was removed); its `HOME` and `TMPDIR` are set to the job's scratch folder. The trainer's own settings:

| Variable | Required | Meaning |
|---|---|---|
| `BREAKER_TRAINER_PYTHON` | yes (for `breaker-trainer`) | the Python of the venv made from `trainer/requirements.txt` |
| `BREAKER_TRAINER_BASE_DIR` | yes | folder with the base model's `pretrained.pt` and `tokens.txt` |
| `BREAKER_TRAINER_RECIPE_DIR` | yes | folder with the pinned icefall files under `zipformer/` |
| `BREAKER_TRAINER_PINS` | no (default `trainer/pins.toml`) | the pins file |
| `BREAKER_TRAINER_STEPS` | no (default 200, not measured) | fine-tune steps, 1..100000 |
| `BREAKER_TRAINER_THREADS` | no (default 2) | torch CPU threads, 1..64 |

The runner's own settings (`runner/runner.py`, read from the environment of the trainer-runner container; the image sets the first three):

| Variable | Required | Meaning |
|---|---|---|
| `BREAKER_RUNNER_TRAINER` | yes | the trainer command the runner starts (`/opt/breaker/trainer/breaker-trainer` in the image); without it the runner refuses to start |
| `BREAKER_RUNNER_IN` and `BREAKER_RUNNER_OUT` | no (default `/spool/in` and `/spool/out`) | the two spool folders |
| `BREAKER_RUNNER_SCRATCH` | no (default `/tmp`) | the folder in which each job's scratch folder `job-<id>` is made; in the container `/tmp` is a tmpfs |
| `BREAKER_RUNNER_FSIZE_BYTES` | no (default 2147483648) | the trainer's file-size limit (`RLIMIT_FSIZE`) in bytes |
| `BREAKER_RUNNER_MAX_ARCHIVE_BYTES` | no (default 33554432) | the largest archive the supervisor publishes; an empty or larger archive ends the job `failed` |
| `BREAKER_RUNNER_MAX_INPUT_FILES` | no (default 1000) | the most input files a job may have; over it the job ends `failed` with exit 126 |
| `BREAKER_RUNNER_MAX_INPUT_FILE_BYTES` | no (default 67108864) | the largest single input file, in bytes |
| `BREAKER_RUNNER_MAX_INPUT_BYTES` | no (default 2147483648) | the largest total input of a job, in bytes |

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
- **Isolation (built, and proven in box runs of 2026-12-10 on the current layout; the proof of the earlier layout is kept below, marked superseded; see Proof below).** The trainer runs in the `trainer-runner` container (`server/modules/deploy/images/trainer-runner/`). The supervisor is PID 1, runs as root with primary group 10003 (the spool group) and supplementary group 10004, and holds exactly three capabilities, SETUID, SETGID and KILL; every other capability is dropped (`docker-compose.yml`, `user: "0:10003"`, `group_add`, `cap_drop: ALL`, `cap_add`). The trainer runs as uid and gid 10004 with no capabilities. The container has `network_mode: none`, a read-only root, `/tmp` as a 512 MiB tmpfs with `noexec,nosuid,nodev,mode=0777` (not sticky, so the supervisor can remove the trainer's entries), `no-new-privileges`, 256 processes, memory limit `TRAINER_RUNNER_MEM_LIMIT` (default 1600m: the worst-case peak of three real runs, measured 2026-12-10 in image `breaker/trainer-runner:test-89e27550-nocache`, 1,063,395,328 B at the maximum input of 20 clips per phrase of 4 s each, times 1.5, rounded up to the next 100 MiB; the clips were synthetic tones, not speech, and the peak is the container's high-water mark), no ports, no docker socket, no device, and json-file logs capped at 10 MB in 3 files. That first figure was measured with the trainer's work folder on the output volume (`trainer/train.py` makes it beside the archive). The per-job scratch folder now lives on the `/tmp` tmpfs, which counts against this limit, so it was measured again on this layout: with the same maximum input the run finished `done`, with cgroup memory.peak 1,105,952,768 B (1054.7 MiB, 65.9% of 1600m; times 1.5 is 1582.1 MiB, which rounds up to the same 1600m) and no out-of-memory kill, measured by the box operator on 2026-12-10 on image `breaker/trainer-runner:test-1334aa77-nocache` (sha256:067a5bf1), not reproduced by the author. It mounts only the two spool volumes (`trainer_in` read-only, `trainer_out` read-write) and never the service's data volume. The service container mounts the same two volumes and joins group 10003. **The two volumes are the whole interface.** Each side can read what the other writes there; nothing else is shared.
  - **Permissions (`images/trainer-runner/Dockerfile`; `runner/runner.py`).** `/spool/in` is `root:spool` mode 2770, and the runner mounts it read-only. `/spool/out` is `root:spool` mode 2770. Each job's folder `out/<id>` is mode 0770. The supervisor alone writes `model.tar.bz2`, `status`, `cancel_ack` and `.alive`: mode 0640, group `spool` (the supervisor's primary group is 10003). The scratch folders are mode 2770, group 10004. The trainer uid is not in group `spool` and, by these mode bits, cannot list `/spool/in` or write `/spool/out`.
  - **Trainer run (`runner/runner.py`).** The trainer's ids are one constant, `TRAINER_IDS = (10004, 10004)`. For each job the supervisor makes a scratch folder `job-<id>` under `BREAKER_RUNNER_SCRATCH` (the `/tmp` tmpfs) and clears it before the job's trainer starts and again after the job, before it writes `cancel_ack` or `status`; while the folder cannot be removed it writes neither and tries again, and after about a minute it exits with code 1: Docker starts the container again, with an empty `/tmp`. It copies the job's input into the scratch folder: regular files and folders only, with links and devices skipped; a cap breach is a refusal (exit 126). It starts the trainer through one spawn helper as uid and gid 10004, in its own session, with no supplementary groups, `HOME` and `TMPDIR` set to the scratch folder, and a file-size limit (`BREAKER_RUNNER_FSIZE_BYTES`, `RLIMIT_FSIZE`). The trainer writes its archive into the scratch folder. A folder the trainer made that only its own uid can list (mode 0700) is cleared by the trainer uid in a bounded cleanup through the same spawn helper; the supervisor then removes what is left. After the trainer exits 0 the supervisor alone publishes the archive into `out/<id>`: a regular file of 1 to the size cap, opened without following links, copied to a partial name at mode 0640, then renamed into place. The supervisor alone writes `status` and the heartbeat `.alive`.
  - The tmpfs is 512 MiB, and the default total input cap is 2 GiB, so an input that does not fit in the tmpfs fails when it is written. That is not an input refusal: after one retry the job ends `failed` with exit 126 (read from `runner.py`; not run).
  - The runner (`runner/runner.py`) is PID 1 of its container. A job folder is visible only after the service renames it into place with `job.json` already inside; a folder without a valid `job.json` is never claimed and never fails. The runner writes the archive as `model.tar.bz2` only when the trainer exits 0, and writes `status` last. On a timeout, a cancel (the service creates `cancel`; or the job folder is gone; the runner writes `cancel_ack`), and after every job, it kills the whole tree with `kill(-1, SIGKILL)` and reaps until there is nothing left, which also ends a grandchild that double-forked or called `setsid`. The sweep after a normal exit runs before the archive is renamed into place, so an escaped process still writing the archive is killed first and that job's archive is not published. Outside PID 1 (tests, development) it falls back to killing the trainer's session and descendants, which cannot reach an escaped process. While the job folder is gone and the scratch folder is not yet cleared, the runner does not beat.
  - From the service's side the runner is untrusted: every read from the output spool is opened without following links, must be a regular file under a size cap, and the status must match the exact two keys. A link planted in the output spool never yields a file of the service. The archive still goes through `ArchiveCheck` before it is stored. A runner that does not answer in time (no status past the job timeout plus 60 s, or a heartbeat older than 30 s) is logged as `runner unresponsive` at the end of the job, and the job ends `training_error`; operations restart the runner container. The heartbeat is the modification time of `.alive`, which the host kernel stamps and the service compares with its own wall clock, so the 30 s rule and the rule that ignores a heartbeat dated ahead of the service's clock assume one host clock (true today: the runner and the service share a host and the output volume); a runner on another host, or on a network filesystem with a different clock, would have its heartbeats ignored and lose its jobs, so revisit the bound if a split-host layout is planned. A cancel whose acknowledgement is missed twice (one re-ask) is logged as `runner unresponsive after cancel` and the cancellation is rethrown; the job stays running and is recovered at the next start.
  - **The pickle boundary.** The base model is a pickle, and unpickling is arbitrary code execution. It happens only in the trainer, which runs inside the runner container with no network, no secret, no database volume and a read-only root. A malicious pickle there runs as uid 10004 with no capabilities and no access to either spool folder, and gets nothing else. The service never loads or deserialises an uploaded or extracted model. A parsed source scan (comments stripped, whole tokens only; `SpoolTrainerTest`) fails if the service's main sources name `pickle`, `torch`, `ProcessBuilder`, `Runtime.getRuntime`, `docker.sock`, `__import__`, `importlib`, `eval(` or `exec(`. `runner/runner.py` imports neither `pickle` nor `torch` and uses no dynamic-code call (a test parses it and fails on any of them). The one legitimate occurrence is the JVM shutdown hook `Runtime.getRuntime().addShutdownHook(...)` in `http/TrainingApi.kt` (line 33), which starts no process; the scan matches only `Runtime.getRuntime().exec`, and a test pins the hook as named and unflagged. Any other occurrence must be named here with its reason.
  - Proof (SUPERSEDED: the earlier layout, runner as uid 10002 with all capabilities dropped, kept as history; the current layout's proof is the next item), measured 2026-12-10 in a box run on runner image `breaker/trainer-runner:test-89e27550-nocache` (built with `--no-cache`; output kept with the work record for this change), with `server/modules/deploy/scripts/prove_trainer_runner.sh`: RESULT PASS. PID 1 is the runner; no effective or bounding capabilities; no new privileges; only the loopback interface; no docker socket; root mounted read-only; `/tmp` not executable; the input spool not writable; the service key (with a control) and the database path absent; no URL source in the recipe. For both a timeout and a cancel, a sleeper that double-forked and called `setsid` was alive before and gone after, the cancel was acknowledged, and the finished reap is logged after the kill. The five negative runs (network, read-only, noexec, cap-drop, no-new-privileges) each reported exactly the one expected failure. That run proved neither the current compose block nor the scratch folder, the trainer uid or the archive publish; the next item does.
  - Proof (the current layout), measured by the box operator on 2026-12-10 on runner image `breaker/trainer-runner:test-1334aa77-nocache` (sha256:067a5bf1; not reproduced by the author), with `server/modules/deploy/scripts/prove_trainer_runner.sh` unchanged: RESULT PASS, 43 checks passed and 0 failed. They include the trainer's own capability and no-new-privileges status (read from its own process, not from PID 1), the scan of the pinned base model inside the image, kill-on-timeout and cancel with the sleeper in the scratch folder, and the publish case (status done with exit 0, archive mode 0640 and readable by uid 10001 in group 10003, refused to uid 10004). Each of the five negative runs showed its one expected failure, after its precheck passed: network, only the loopback interface; read-only, `root mounted read-only`; noexec, `/tmp exec denied`; cap-drop, `pid1-cap-bnd`; no-new-privileges, `NoNewPrivs is set`. The service was then run against this runner with `server/modules/deploy/scripts/prove_training_e2e.sh` (service image `breaker/training:test-2bb5f996-nocache`, sha256:2e3484be; two runs, the second on the script as in this tree, 29 checks passed and 0 failed): the private network has no route out; the service answered its health route; the service's `/tmp` mount was read from inside the container and carries `noexec`, and `/tmp` held no native library; the stand-in token check answered 200, 401 and 403 as planned and the service refused an unknown token; 10 wake and 10 send samples were accepted; a job ended `done` and its model came back with the size and SHA-256 headers equal to the body, as a bzip2 tar in the user-keyword layout; and two negative controls, a wrong SQLite library path and a wrong library name, each made the service exit non-zero with the loader's `NativeLibraryNotFoundException` in its log. Not covered: no run on real recordings and none on a live server. The static compose rules are pinned by `tests/unit/server/deploy/`.
- **Archive refusal names.** Every `ArchiveCheck` refusal that mirrors an answer of the phone's extractor carries the phone's exact `ExtractionReason` name (for example `OUTSIDE_TOP` for a second top folder or a file directly in the root), so the parity test needs no mapping. The one server-only reason is `TOKENS_MISSING` (the phone checks the token table in its keyword check, under the same name in a different enum). The phone's names cover less than the server's old ones in two places: a bad header checksum and bytes after the compressed stream both answer `STREAM_ERROR`, and a sparse entry answers `NOT_REGULAR`. A cut archive is told from other stream errors by structure only, never by exception text (the service's logs and errors carry none): an end-of-input error anywhere in the failure chain, or the decompressor running out of input before the stream's end, answers `TRUNCATED`; everything else answers `STREAM_ERROR`. A decompressor that reports truncation only through a reworded message with no end-of-input error in the chain answers `STREAM_ERROR` here where the phone may say `TRUNCATED`, and a corrupted but complete stream can answer `TRUNCATED` where the phone says `STREAM_ERROR`; the archive is refused either way. A tar without its end blocks is not refused here because the phone accepts it.
- **The trainer never runs a file it has not checked.** Its checks are built and unit-tested with fakes (`tests/unit/server/training`).
  - Every base-model and recipe file is checked against its pin first.
  - The checkpoint's pickle is scanned before torch opens it, and is loaded only with `weights_only=True`. A source test fails on any `torch.load` without it and on any `pickle.load`.
  - The trainer gets none of the service's secrets: it is a different container with a different user, no network and no database volume (see Isolation).
  - Error bodies are fixed strings.
- **For the model size confirmed in Phase 13, a training run completes on the CPU path; if it cannot, training uses the GPU through Local Inference (D26, R27).** Not measured yet (ADR-051 J).

## Owns
Per-user voice phrase model training (CPU; GPU via Local Inference).

## Public Interface
TrainingApi: the Ktor routes of the six training operations, `GET /health` and the internal `POST /internal/v1/account-erase`, installed with `TrainingApi.install(app)`. The entry point is `dev.breaker.server.training.TrainingServerKt` (`main`).

## Depends On
- server (registered in modules.toml)
- shared_api_contracts (registered in modules.toml): the training types and `training/TrainingContract` limits and header names

## Does Not Own
- Sample recording (android/training-client)
- Model hosting (web-fe)
- The token store (sync-api); this module only asks its internal check routes.

## Test Locations
- Unit (Kotlin): `server/modules/training/src/test/kotlin/`. Run: `./gradlew :server:modules:training:test`
- Unit (Python, the trainer, the runner, its asset fetch and the image recipes; standard library only): `tests/unit/server/training/`. Run: `python3 -m unittest discover -s tests/unit/server/training`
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
- A slow trainer runner can make the first account erase answer 503: the cancel waits for the runner longer than the call waits for the job. A later call answers 200.
- The runner answers and beats only after its scratch folder is cleared. A new write of `.alive` in the runner must keep that rule, because the service reads it as "no clips left".
- The rows of an erased account are gone before the job has stopped. The worker ends such a job quietly: a finish of a job whose row is gone writes nothing.
- The store and `TrainingWorker` read no wall clock; the only clock is the rate limiter's, injected for tests.
- The trainer's base model has no published checksum: GitHub records no digest for the 2024 release asset, and neither the release nor icefall publishes one. Its sha256 pins come from the first download (2026-12-06), whose size matched the GitHub API's.
- The trainer exports with the pinned icefall's `export-onnx-streaming.py`, which is newer than the export behind the shipped `kws-gigaspeech-3m`. Its files load and run in onnxruntime and carry the zipformer2 metadata sherpa-onnx reads; whether sherpa-onnx or the phone loads them is not tried.
- `phrases.py` in the trainer is a third copy of the phone's file names and phrase tokens (after the phone and `ArchiveCheck`). `test_trainer_sources.py` fails when it drifts from either.
- The step count, learning rate and batch size are taken from the recipe or chosen, not measured on real recordings.
