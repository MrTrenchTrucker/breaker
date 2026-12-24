# training — README

The per-user voice phrase training service. The phone uploads the user's recorded samples, and this service trains a small wake/send phrase model for that user. It publishes the model with a checksum that the phone verifies before installing it. It runs on the CPU by default, and can use a GPU through Local Inference if the model needs it.

**What is built (unit-tested; one phrase training ran end to end between a phone and a real server):**
- the Kotlin/Ktor service with the six `/v1/training/*` operations of `openapi.yaml`;
- the per-account sample and model store;
- the job worker;
- the internal account erase that sync-api calls when an admin deletes an account (ADR-066); after a delete for good no table names the account;
- the check every model archive passes before it is offered;
- the Python trainer in `trainer/` (ADR-057, proposed): its input, pin, checkpoint and archive checks are unit-tested with fake training steps;
- the trainer runner in `runner/`: it runs the trainer in its own container, away from the service, and talks to the service only through two shared folders (see Isolation in `AGENTS.md`).

**Images:** `server/modules/deploy/images/training/` (the service) and `server/modules/deploy/images/trainer-runner/` (the trainer and its runner). The old single image was smoke-tested on a separate build host (a job trained end to end in 12 s); both images were built without cache and the runner image passed the box proof; the service image was run end to end against the runner image in test runs that passed; someone other than the author made those runs and the author did not reproduce them.

**Not built or not run:**
- a measurement of a training run on real recordings. The measured runs used synthetic clips only: three runs, measured 2026-12-10 in the runner image `breaker/trainer-runner:test-89e27550-nocache` (the longest, at the maximum input, took 159 s with a peak of 1,063,395,328 B), and once on a separate build host (2 steps, 11 s); the models of those measured runs load in onnxruntime and are not tried in sherpa-onnx or on a phone. Without the two spool folders, a job with enough samples ends as `training_error`.

Full module card, including the configuration and how to run its tests: `AGENTS.md` in this folder.
