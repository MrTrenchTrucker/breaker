# deploy — README

Fifteen scripts are built (`scripts/health-check.sh`, `scripts/release-tags.sh`, `scripts/backup-data.py`, `scripts/vpn-bind.sh`, `scripts/git-pull.sh`, `scripts/install.sh`, `scripts/update.sh`, `scripts/rollback.sh`, and the release pipeline `scripts/build-apk.sh`, `scripts/sign-apk.sh`, `scripts/sign-manifest.sh`, `scripts/write-manifest.sh`, `scripts/serve-release.sh`, and the website manifest scripts `scripts/write-web-manifest.py` and `scripts/verify-web-manifest.sh`) with their shared helpers `scripts/deploy-common.sh` and the schema-record helper, and tests; the seven image recipes, the one compose file, the env example and the secrets gate are built; the release pipeline scripts are tested with stubs for docker and have not been run against a real Gradle or `apksigner` build; the scripts `scripts/server-keys.sh` and `scripts/fetch-release-apk.sh` (with `scripts/fetch-release-apk.py`) and the signer image recipe `images/apk-signer/` are built and tested with a stub docker, not run on a real server: with them `install.sh` and `update.sh` make this server's own release keys once, fetch the unsigned app release, sign it and serve it (ADR-063, proposed); the owner's update-manifest key script make-manifest-key.sh is built; the service-key rotation script rotate-service-key.sh is built and tested against a fake docker, not yet run on a real stack; the manifest key rotation is not built (see the deploy card, Release keys); the app wiring that pins the manifest key is built (`android/app/build.gradle.kts:132-165`, not tried on a phone).

Wires Breaker's own containers (whisper-server, sync-api, web-fe, training) onto the self-hosted server securely, and ships updates. One port is published, the proxy's (`images/proxy/`, ADR-055, proposed): the phone and the browser use one address, and the proxy forwards each path to the right service. One address can have at most 4 model downloads open at the proxy: the fifth gets 429, and the phone then says that the server is busy (the model manifest has no such limit). It covers binding to the VPN interface only, plain HTTP on Local Server, API keys kept out of git, APK signing, and a git-pull deploy of tagged releases with rollback. No certificate handling in Breaker; TLS is the admin's choice through any reverse proxy (ADR-034). Training is defined once in the compose file behind two profiles, selected only with `BREAKER_TRAINING=on` in the env file. Built and tested, not run on a real server: the last line of the install script names the address to open and says that the first account made there becomes the admin (ADR-064).

Full module card, including how to run its tests: `AGENTS.md` in this folder.

## Deleting an account

An admin deletes an account on the website. Three things to know:

- A backup made before the delete still holds the account. A backup put back by hand brings deleted accounts back, and an id can then be used again. After putting one back, delete those accounts again and restart all servers.
- If a delete fails, the account can be signed out with part of its data already removed. Press Delete again to finish it.
- With training switched off, the delete works only when the server never had recordings. The deploy scripts find this out before each start. Run them from a folder that holds the newest release, and switch training on only through them.
- A training server that you start by hand is asked once at each delete: it removes the recordings, or the delete is refused. After you stop it, a delete goes through, and the recordings made in that time stay on it.

## Base images

| Service | Base image |
|---|---|
| sync-api | eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a |
| whisper-server | eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a |
| web-fe | debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0 |
| proxy | debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0 |
| model-mirror | eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a |
| training | eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c (older digest, separate change) |
| trainer-runner | python:3.14-slim-trixie@sha256:f57c4c23b985d95deea5bc5249e2f9c8a512b4cc9d5d3fd31900cbd2f5f0a604 |
| apk-signer (signing tools, no service) | debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0 |

Two JRE digests on purpose: sync-api, whisper-server and model-mirror follow the digest of the `eclipse-temurin:25-jre` tag as it stood when they were pinned, and training keeps its older pinned digest. Bumping training is its own change, because that image is gated separately.

To bump a base, read the index digest of its tag from the registry (the `Docker-Content-Digest` header of the tag's manifest), change the `FROM` line and the matching reference in `tests/unit/server/deploy/test_images.py` (or the trainer-runner test) together, and re-run the deploy unit tests.

Packages installed with `apt-get` on top of a base are not version-pinned: a base digest fixes the archive's starting point only.
