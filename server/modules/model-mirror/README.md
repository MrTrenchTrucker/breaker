# model-mirror — README

Keeps the owner's server's own verified copy of each speech and keyword model the phone downloads.
A phone with this server's address downloads its models from here; a phone without one, or whose
server does not answer or has no copy yet, takes the model from GitHub by itself (ADR-068 and its
Amendment).

Once a day the job looks up each mirrored archive by its file name in the k2-fsa/sherpa-onnx GitHub
release (`asr-models` for speech, `kws-models` for the keyword model), downloads it when upstream
changed it, and checks it: the size and the sha256 that GitHub publishes for the file (or our own
registry pin when GitHub publishes none), then a read-through of the archive that must hold the files
the model registry names, within the registry's limits. A copy that passes is published in the
`breaker_models` volume with a `manifest.json`; a copy that fails is thrown away, the old copy stays
served, and one plain line is logged. The model's quality is never tested (owner's ruling).

The mirrored archives are the registry entries marked `hosted: true` (`small`, `parakeet` and the
keyword model). sync-api serves the manifest and the archives with no sign-in, rate limited per
address, read-only. While a download runs the manifest lists it under `fetching`, so phones wait for it.
After a run the job checks again in 1 hour while a model has no copy, else in 24 hours. The job has no
route and no published port.

Status: built, unit-tested against a stand-in for GitHub, not run on a real server.

Full module card, including the manifest fields, the reasons, the schedule and how to run its tests:
`AGENTS.md` in this folder.
