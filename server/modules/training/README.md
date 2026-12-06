# training — README

The per-user voice phrase training service. The phone uploads the user's recorded samples, and this service trains a small wake/send phrase model for that user. It publishes the model with a checksum that the phone verifies before installing it. It runs on the CPU by default, and can use a GPU through Local Inference if the model needs it.

**What is built (unit-tested, not run on a real server):**
- the Kotlin/Ktor service with the six `/v1/training/*` operations of `openapi.yaml`;
- the per-account sample and model store;
- the job worker;
- the check every model archive passes before it is offered;
- the Python trainer in `trainer/` (ADR-057, proposed): its input, pin, checkpoint and archive checks are unit-tested with fake training steps.

**Image:** `server/modules/deploy/images/training/`. It is built and smoke-tested on the fleet VM: a job trained end to end in 12 s. It is not run on a real server.

**Not built or not run:**
- a training run on real recordings. The trainer has run once on synthetic clips (2 steps, 11 s); its model loads in onnxruntime but is not tried in sherpa-onnx or on a phone. Without `BREAKER_TRAINING_TRAINER`, a job with enough samples ends as `training_error`;
- the compose overlay.

Full module card, including the configuration and how to run its tests: `AGENTS.md` in this folder.
