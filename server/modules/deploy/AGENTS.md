# AGENTS.md — server/modules/deploy/

## Purpose

Git-pull deploy, docker-compose, APK signing, VPN bind, volumes, NOTICE. Wire Breaker's own containers (whisper-server, sync-api, web-fe, training) to Local Server, securely —
and ship updates. One port is published, the proxy's (ADR-055, proposed): the phone and the browser use one address.

**Status on main:** the scripts listed under Public Interface and their tests are built; the six image recipes, the one compose file and the env example are built; the sync-api, whisper-server and web-fe recipes, the compose file and the env example were run on the gate owner's builder; the secrets gate is built, its tests run in the Python tier; the rest of the module is not. `scripts/health-check.sh` makes one GET per URL it is given and prints `URL ok`, `bad-status N`, `bad-body` or `unreachable` (ok means HTTP 200 and a body with `"status":"ok"` anywhere in it; the body is never printed, no redirect is followed, exit 0 / 1 / 2). The deploy retry lives in `deploy-common.sh` `deploy_check_health`: it calls `health-check.sh` again every `HEALTH_STEP` seconds (default 2) until it passes or `HEALTH_WAIT` seconds (default 60) are spent; both are env-injectable and there is no CLI flag. `scripts/release-tags.sh latest|previous` picks a release tag from a tag list on stdin or `--tags-file`: only `MAJOR.MINOR.PATCH` with an optional leading `v` counts, the order is numeric, anything else is ignored (exit 0, 3 for none, 2 for usage). `scripts/backup-data.py` makes a consistent online backup of the sync-api and whisper-server SQLite files with the sqlite3 backup API into `OUT/<UTC stamp>/` (files 0600, directories 0700), checks each copy (integrity and the tables the server needs), never overwrites a stamp and refuses an `--out` inside a data directory; `--verify DIR` re-checks a backup directory and looks only at `*.bak` files (a `.bak.FAILED` or `.bak.partial` file is ignored). The deploy backup scrubs the whisper-server copy it makes: queued and processing jobs are removed from that copy, and the audio and result text of every job are erased. A copy that cannot be scrubbed is not kept. So queued jobs are not restorable from a backup. The sync-api copy is not scrubbed. `scripts/vpn-bind.sh --vpn-addr ADDR [--vpn-addr ADDR...] --ports P1,P2 [--allow-private]` checks where the given ports listen and changes nothing (it reads `ss -ltnH`, or the file named by `VPN_BIND_LISTENERS_FILE` in tests, and makes no network call): it prints one line `PORT STATUS ADDRESS` per port, with STATUS `pass`, `loopback`, `exposed` or `not-listening`, the worst of that port's listener rows. A wildcard address (`0.0.0.0`, `*`, `::`) or a public address is always `exposed`, even when listed; loopback always passes; a private address (10/8, 172.16/12, 192.168/16, 100.64/10, 169.254/16, and for IPv6 the unique local range fc00::/7 and the link-local range fe80::/10) passes when it is listed with `--vpn-addr` or when `--allow-private` is given, and is `exposed` otherwise. An IPv6 address is classed by its first group as `ss` writes it: unique local is a first group of exactly four hex digits, `fc` or `fd` and two more; link-local is `fe8x` to `febx`, four digits. A short form such as `fc::5` or `fe8::1` is a different address and is public, and so is the deprecated site-local range fec0::/10: the check fails closed. An empty `--vpn-addr` or `--ports` value is a usage error. Exit 0 when every port passes, 1 when any is exposed, 3 when none is exposed but a port has no listener, 2 for a usage error. It does not bind anything and changes nothing: it reports where the ports listen and whether each is exposed (ADR-042). The install, update and rollback steps run it after the health check and stop the stack when a port is exposed. The deploy preflight accepts only a private or loopback `BREAKER_BIND_ADDR` (`deploy_preflight` in `deploy-common.sh`). `scripts/git-pull.sh --remote REMOTE --dest DIR [--tag TAG | --previous]` pulls the latest (default), the second-latest or a named release tag from a git remote into DIR as a detached checkout of the tag's commit (it lists the remote's tags, chooses with `release-tags.sh`, and only then clones with `--no-checkout` and checks the tag out); the remote is never printed and nothing is removed, and exit is 0 (the tag is printed), 1 for a list, clone or checkout failure (a partial DIR is left as found), 2 for a usage error, 3 when no release tag is chosen (none on the remote, only one for `--previous`, or the named one absent). This is the pull step only; it accepts plain release tags, so it does not make a checkout of an app tag (see the Release runbook). The deploy steps install, update and rollback run them; they are also tools to run by hand or from a cron. Restoring is a manual copy of a `.bak` over the database with the server stopped; that is not built and not tested. The release pipeline is built as five scripts, each with a test file that runs the real script in a temp directory (see Components and the Release runbook): `sign-manifest.sh`, `write-manifest.sh`, `build-apk.sh`, `sign-apk.sh` and `serve-release.sh`; `install.sh` also prints the first-admin install code once (see Known Gotchas). Run for real by the gate owner on 2026-11-18 (outside this repo's tests): `sign-manifest.sh` with a real key, its signature checked by an independent Ed25519 verifier; `sign-apk.sh` in the real builder image on a toy APK and a throwaway keystore, where `apksigner verify` reported Verifies; `write-manifest.sh` then `serve-release.sh` end to end; the `/releases/` location in a real nginx. NOT verified: any real Gradle build (the tests of `build-apk.sh` and `sign-apk.sh` use a stub for docker; the tests of `sign-manifest.sh` and `write-manifest.sh` run the real script with the real `openssl` and `python3`), so the unsigned APK path in `build-apk.sh` (a fixed glob under `android/app/build/outputs/apk/release/`) is not verified on a real build; the builder image has no recipe in this repo (`build-apk.sh` takes the image name, default `breaker-android-builder:jdk25-api36-1`, and only rebuilds it when given a recipe directory). Not built: `apk-signing/`, `auth/`, the rotation slice. The rest of this card (the other Components, Persistence, Signing key custody, the Update pipeline, the sherpa-onnx placement and the Invariants) is the target design, planned, not built. The decisions already made are that Breaker has no certificate handling and serves plain HTTP on the Local Server (ADR-034).

**Components:**
- `images/proxy/` - BUILT (ADR-055, proposed; tested in the Python tier, see Deploy facts for what has run): the stack's one published port. nginx-light forwards `/v1/audio/transcriptions` and `/v1/jobs/` to whisper-server, `/v1/training/` to training when the training switch is on (`BREAKER_PROXY_TRAINING=on`; else a fixed 503 in JSON, no upstream connected), every other `/v1/` path to sync-api's public port, and everything else to web-fe. It never forwards `/internal/` (404). `/health` is its own answer, and `/health/sync-api`, `/health/whisper-server` and `/health/web-fe` reach each service. It replaces X-Forwarded-For with the peer it saw (a forged header never reaches a service), and sync-api trusts the proxy's address (`BREAKER_TRUSTED_PROXIES`). The access log holds no query string, header or body. The entrypoint refuses a malformed `IPv4:PORT` upstream, or a listening port outside 1025-65535, before nginx starts. As the one published port it runs with a read-only root: its only writable place is `/var/lib/nginx`, a 64 MB tmpfs (nosuid, nodev, noexec) owned by its user (uid 10001), holding the rendered config, the pid file and the temp folders nginx makes there at start; memory plus swap equal to memory (256 MB, idle about 7 MB) and a pids limit of 128 (`test_compose.py`; started read-only with these flags by plain `docker run`, not yet in a compose run).
- `scripts/vpn-bind.sh` - BUILT, verify only: checks that the given ports listen on a listed VPN address, a private-network address (with `--allow-private`) or loopback, never a wildcard or a public address (ADR-042). It does not bind.
- `tls/` — no longer planned: no certificate handling in Breaker; TLS is the admin's choice through any reverse proxy (ADR-034).
- `auth/` — none exists as a directory; the sync-api service key is generated inline by
  install.sh:428-433 into a 0600 env/secret file (uid 10001), never in git. Its rotation
  is `scripts/rotate-service-key.sh`, which never deletes the key file; the script is built and tested against a fake docker and has not been run on a real stack; see the sync-api card section Rotation.
  The whisper-server key comes from its environment. The scripts keep the env line
  `BREAKER_WHISPER_SYNC_API_SERVICE_KEY` matching the release in `COMPOSE_FILE`:
  `deploy_whisper_key_line` in `deploy-common.sh` fills it from the key file for a release
  whose compose file names it (every release today) and removes it for a release that no
  longer does, and it refuses a set value that differs from the file. The value is read by
  awk with getline, never put in an argument, and never printed.
- `apk-signing/` — (a) the Android APK signing certificate: what Android checks
  when an update installs over an installed app; none exists yet, no release-signed
  APK exists (debug builds only), and the key must exist before the first public
  release APK. (b) the Ed25519 update-manifest key: the app verifies it itself;
  android/modules/updater SignatureCheck pins a list of raw 32-byte public keys.
  Procedure in the Release keys subsection below.
- `git-pull.sh` - PULL step BUILT: pulls the latest (default), second-latest
  (`--previous`) or a named (`--tag`) release tag from a git remote into a
  directory, detached at the tag (usage in the file's header). Building, signing and serving
  are the separate release scripts below, and git-pull.sh does not make a checkout of an app tag. Rollback = deploy the previous of the remote latest
  release tag by default (`--previous`), or an explicitly named tag with `--tag TAG`; giving both is a
  usage error. `--tag` is what `update.sh` passes when it recovers a failed update, because the release
  that was running is not necessarily the previous one; no restore and no down-migration of data volumes.
  The recovery rebuild overwrites the local image of that tag; accepted, because rollback.sh rebuilds
  with `--no-cache`, so a reused tag cannot serve a stale image.
- `NOTICE` — the licensing notice at the repository root (sherpa-onnx, OpenWhispr, the bundled libraries and the model terms); this module owns its text and keeps no copy.
- `scripts/` - install, update, rollback, health-check and the release pipeline. Built: `health-check.sh`, `release-tags.sh`, `backup-data.py`, `vpn-bind.sh`, `git-pull.sh`, `install.sh`, `update.sh` and `rollback.sh`, with the shared `deploy-common.sh` helpers (see Status on main), and the release pipeline scripts `sign-manifest.sh`, `write-manifest.sh`, `build-apk.sh`, `sign-apk.sh`, `serve-release.sh`, `write-web-manifest.py` and `verify-web-manifest.sh` (see the Release runbook). Backups keep the N most recent stamp directories in total, this run's own stamp included: `--keep N` (default 5) on `backup-data.py`, and the same option on `install.sh`, `update.sh` and `rollback.sh`, which pass it on.
- **Release pipeline scripts (built and tested; no real Gradle build has run):**
  `sign-manifest.sh` signs `breaker-update-v1`, a line feed, the version, a line feed, the lowercase SHA-256 and a line feed with an Ed25519 PKCS#8 key file (mode exactly 600), checks the signature before printing it, and prints only the 88-character base64 signature. Its second, additive mode `--message-file FILE` signs the exact bytes of FILE with no prefix and no added line feed, for the website manifest, whose version line is therefore inside the signed text; the two modes are mutually exclusive (combining `--message-file` with `--version` or `--sha256` is a usage error), a missing or empty message file is refused, and the key path may come from `BREAKER_MANIFEST_KEY_FILE` when `--key-file` is absent. Only a key path is ever read; a key value is never taken from an argument or the environment. `write-web-manifest.py` writes the signed website manifest (one version line, then `<path> <sha256>` per served file) and `verify-web-manifest.sh` checks a pulled web-fe image against it BEFORE the swap: the signature first (the canonical base64 line `sign-manifest.sh` prints), then no older version than the installed one, then no key change, then the image's whole served set (a missing, extra, changed or linked file refuses, naming it); `install.sh` (step 7b) and `update.sh` (step 6b) run it through `deploy_verify_web`, so a release that does not verify never reaches `docker compose up`. The trust anchor is `/etc/breaker/web-update-state` (mode 0600, outside the checkout, `BREAKER_WEB_STATE_FILE` overrides it), written only after the new release verifies and passes its health check: an update with no state file refuses and prints the incoming key file's sha256 unless `--allow-web-key-change` is given, and `--allow-unsigned-web` (source and development installs only) skips the signature with a warning every run. If the health check fails and no recovery runs, the new release keeps running with the previous web key record, so the next update that changes the key list needs --allow-web-key-change again. A first install whose health check fails records nothing. Proven on a built web-fe image with a throwaway key; not run on a real server.
  `write-manifest.sh` writes the one-line, six-member, ASCII manifest (mode 0644, written atomically, never over an existing file) and calls `sign-manifest.sh`.
  `build-apk.sh` builds the unsigned release APK of a checkout whose HEAD has an exact tag `app-vA.B.C.D` in the builder container; the signing keystore is never mounted and nothing in `android/app` is edited. It requires `--update-keys FILE` (the owner's list of public update keys, one base64 raw 32-byte key per line): the file is mounted read-only at `/keys/update-keys` and passed to Gradle as `-PbreakerUpdateKeysFile=/keys/update-keys` (the app build reads that property: the updater wiring in android/app copies the list into the release assets and the release build fails when the property names a bad file; without it the APK pins no key; built, not tried on a phone); the script refuses before any container starts when the file is missing, a symlink or empty, and it never copies or prints the list. The build container runs with the test-box caps by default (`--memory 8g --memory-swap 8g --cpus 4 --cpu-shares 2 --pids-limit 2048`, `nice -n 19` inside, Gradle `--max-workers=2` with `-Xmx3g` and a Kotlin daemon `-Xmx2g`), changeable only through `--memory`, `--cpus` and `--pids-limit`.
  `sign-apk.sh` signs that APK with `apksigner` in the builder container (password only as a file mount) and verifies the result in a second container with no keystore; both containers run with `--memory 512m --memory-swap 512m --pids-limit 256`.
  `serve-release.sh` copies the APK and manifest into `releases/<name>-<code>/` of the `breaker_releases` volume, writes `breaker.apk.sha256`, swaps the relative symlink `current` atomically, and keeps the previous release directory. Compose mounts the volume read-only into sync-api (`/var/lib/breaker/releases`, with `BREAKER_SYNC_API_MANIFEST_FILE=/var/lib/breaker/releases/current/latest.json`) and into web-fe (`/srv/breaker/releases`); the web-fe nginx template has a `location ^~ /releases/` for GET and HEAD only, with no directory listing.
- The training switch - BUILT (tested in the Python tier, not run on a real server): the
  `training` and `trainer-runner` services are defined once, in `docker-compose.yml`, with the
  hardening of the trainer isolation (read-only roots, noexec tmpfs, no capabilities, the spool
  volumes). They sit in the profiles `training-service` and `training`, which a plain `up` never
  selects. `BREAKER_TRAINING=on` in the env file (no line, empty or `off` is off; anything else is
  refused) makes every compose call of install, update and rollback go through `deploy_compose`
  with `--profile training-service --profile training`; a `COMPOSE_PROFILES` in the caller's
  environment is dropped and a `COMPOSE_PROFILES` line in the env file is refused, so the switch
  is the only one. With it on, the host build adds `:server:modules:training:installDist` and
  `deploy_training_images` builds `breaker/training` and `breaker/trainer-runner` from their own
  recipes at the release tag (`docker build --no-cache --pull=false`), before anything starts; a
  failed build stops the run and nothing is pulled (every start is `up -d --pull never`). The
  training service publishes no port, keeps its data in `breaker_training_data`, reads the
  shared service key file read-only and has a curl health check on its own address and port.
  The proxy reads the same switch (`BREAKER_PROXY_TRAINING`, written `${BREAKER_TRAINING:-off}`,
  the second defaulted variable the compose file admits): on forwards `/v1/training/` to
  training's address and port; off answers a fixed 503 and connects to nothing. The deploy
  health URLs include `/health/training` only when the training switch is on, and the backup does not cover the training volume (samples and models are not backed up; a restore means recording and training again).
- **Persistence (F31):** all server data (DB, models, config, signing key)
  lives on **docker volumes / disk** — nothing in ephemeral container layers, so
  recovery via an admin-scoped token is always possible.
- **Signing key custody:** keep an offline copy of the APK signing key (a) above
  (lost key = unsigned updates).

**Update pipeline (F20/F21):** tagged release -> build APK (`build-apk.sh`) -> sign (`sign-apk.sh`) ->
write and sign the release manifest file that `/v1/updates/latest.json` reads
(`write-manifest.sh`, built; ADR-011 amendment of 2026-11-10) -> put both where
the stack serves them (`serve-release.sh`, built: web-fe serves the APK under
`/releases/` and sync-api reads the manifest from the same volume, mounted read-only) ->
clients notified on their daily check (or admin force-check). The scripts are built and tested
with stubs; the chain has not been run end to end on a real build. The app's daily
check and install wiring is built in android/app and has not been tried on a phone.

**sherpa-onnx placement (Security Review mitigation 3) [2]:** sherpa-onnx stays **OFF
Local Server's network-exposed path** — server transcription uses the existing
Whisper X container, so the transducer OOB write (issue #3983) is not reachable
from server audio in the current design [2]. All containers remain
network-isolated (VPN-only bind).

**Build phase:** Phase 14 (APK serving) and Phase 15 (the git-pull deploy pipeline).

## Release keys

Two release keys exist by design, never one:

(a) The Android APK signing certificate - what Android checks when an update installs over an installed app. None exists yet; no release-signed APK exists (debug builds only); the key must exist before the first public release APK.

(b) The Ed25519 update-manifest key - the app verifies it itself; android/modules/updater SignatureCheck pins a list of raw 32-byte public keys (the app wiring that supplies the list is built in android/app, not tried on a phone; the key itself is owner-supplied and never committed; the website key list is committed at server/modules/deploy/web-update-keys.txt, and the app's pinned keys are a separate list that changes only with a new app; rotation later means an app that carries two). The public key is to be built into the app, never served by the manifest; the manifest carries only the digest and the signature.

Custody of the real keys is the project owner's call; nothing in the repo names a secrets store. Keys are generated once, out of band, by the project owner; the build host never holds a private key; a signing step takes the key as a temporary file from the owner's vault and wipes it.

Rotation: (b) ship an app that pins both the current and the next key, then sign with the new one; retire the old key in a later app; a key-id field in the manifest comes in the rotation slice, not the first. (a) lineage (apksigner rotate) is the supported path; reinstall is the fallback. No app key rotation is built: the manifest has no key-id field.

The release tool that writes and signs the manifest is built (`write-manifest.sh` with `sign-manifest.sh`; it reads a key file by path and never prints it). The service-key rotation script `scripts/rotate-service-key.sh` is built and tested against a fake docker; it has not been run on a real stack. It refuses to run while the training switch is on (`BREAKER_TRAINING=on`). The manifest-key rotation is not built, and the real release run is not done. The not-built list stays explicit: the rotation slice (the app wiring that pins the key is built in android/app, not tried on a phone). The manifest schema is shared/modules/api-contracts/openapi.yaml, UpdateManifest, pinned by tests/unit/shared/api-contracts/test_updates_contract.py and tests/unit/server/deploy/test_manifest_schema_text.py. The dev signing key lives outside the repository with the gate owner (a development key while we build) and is never committed; before release a fresh key only the project owner holds replaces it, which costs one phone uninstall and reinstall, done before others install (the Android same-key rule).

A change of the website update key list (`web-update-keys.txt`) is a step-by-step procedure in `docs/10-release-checklist.md`, section "Rotating the manifest key"; a rollback cannot cross that key change, because `rollback.sh` refuses the release whose key list differs from the installed one.

## Manifest fields

`write-manifest.sh` writes (and `sign-manifest.sh` signs) a manifest of exactly six members in this order, as one line of ASCII JSON of at most 65,536 bytes. The sync-api route and the app's decoder read the same six.

| member | type | rule | writer | reader |
|---|---|---|---|---|
| `version` | string | four numeric parts `A.B.C.D`, each 1 to 9 digits; not blank, no control character | `write-manifest.sh --version-name` | route, app |
| `version_code` | number | whole number of 1 to 18 digits, no leading zero, at least 1; strictly greater than the current manifest's | `write-manifest.sh --version-code` | route, app |
| `apk_url` | string | absolute http(s) URL ending in `/releases/<version>-<version_code>/breaker.apk`; the app refuses a different host or a relative URL | `write-manifest.sh --apk-url` | app download |
| `sha256` | string | 64 lowercase hex digits of the APK bytes | computed by `write-manifest.sh` from `--apk` | app, signer |
| `signature` | string | canonical base64 of 64 bytes (88 characters) over the version and the sha256 only | `sign-manifest.sh` | app |
| `notes` | string | not blank (tighter than the route, which allows an empty string) | `write-manifest.sh --notes-file` | app |

- The rollback marker is NOT a member: the route rebuilds its answer from the six fields, so an extra member would never reach a phone. `--rollback-offer` is a writer flag and changes nothing in the file.
- The four-part name rule is tighter than the app decoder on purpose: the app accepts any non-blank version string without a control character; the tool writes only `A.B.C.D`.
- A rollback offer = a higher `version_code` AND a strictly lower four-part name than the manifest being replaced. It is made from a bump commit on the older source (both version literals raised, a new tag) by the project owner; the tool never edits `android/app`. Without `--rollback-offer` a lower name is refused; with it the tool requires `--current-manifest` and refuses an equal or higher name. On the phone a re-offer is an ordinary update (decided 2026-11-18: the phone has no undo action); the updater change is built.

## Release runbook

Built as scripts; the Gradle build step has not run on a real build (see Status on main). The whole release, from the bump to the Phase 0 smoke test, is `docs/10-release-checklist.md`. In order:

1. The operator makes a checkout of an app tag with plain git (a clone and a checkout of the tag `app-vA.B.C.D`). `git-pull.sh` accepts only plain release tags and so does not make one.
2. `scripts/build-apk.sh --src DIR --out-dir OUT --update-keys FILE` (FILE is the owner's public update key list) - a heavy job: it needs the gate owner's BOX GO and is never run from 09:55 to 10:20Z.
3. `scripts/sign-apk.sh --in OUT/breaker-A.B.C.D-unsigned.apk --keystore P12 --alias NAME --pass-file F --out-dir OUT`.
4. `scripts/write-manifest.sh --apk OUT/breaker-A.B.C.D.apk --version-name A.B.C.D --version-code N --apk-url URL --notes-file F --key-file KEY --out FILE`, passing `--current-manifest` with the manifest now served (without it no check against the served release happens); add `--rollback-offer` for a re-offer of an older name (the phone takes it as an ordinary update: the updater change is built).
5. `scripts/serve-release.sh --apk OUT/breaker-A.B.C.D.apk --manifest FILE (--root DIR | --volume NAME)`.

## Deploy facts (built and run)

Containers always run on the server. Images are built normally on the server host; while the project owner's big model is loaded they are built on the build box for testing (`--no-cache`, its own cpu, done by the gate owner). One compose file brings the containers up and down: six services in all. Four start by default: sync-api, whisper-server, web-fe and the proxy (ADR-055). The `trainer-runner` service sits in the `training` profile and the `training` service in its own profile, `training-service`; compose profiles are the only switch for them, and there is no second compose file for training. Only the proxy publishes a port, `${BREAKER_BIND_ADDR}:${BREAKER_PROXY_PORT}`. The other services are reached on the compose network, so install, update and rollback check the health URLs through that one port (`deploy_health_urls BIND PROXY_PORT`) and run `vpn-bind.sh --ports PROXY_PORT`. Proxy run (2026-12-06, rootless podman 5 with the Docker Compose 5.8.1 provider, not a real server, before training moved into this file behind its profiles; loopback bind): `compose config` OK, the four default services up, sync-api, whisper-server and the proxy healthy. Through the one port: `/health` and the three `/health/<service>` 200, `health-check.sh` ok on the four URLs, `vpn-bind.sh` pass. `/v1/status` and `/v1/transcriptions` gave sync-api's 401, `/v1/auth/salt` its 404, `/v1/audio/transcriptions` and `/v1/jobs/x` whisper-server's 401, `/v1/training/model` the 503 (training off), `/internal/v1/token/peek` and a `../` path to it 404, `/signin.html` 200 from web-fe. The three service ports refused connections from the host. Not run: a real server, Docker rootful, a phone, the training profiles through the proxy.

Built and run on the gate owner's builder: three of the six image recipes (`images/sync-api`, `images/whisper-server`, `images/web-fe`), the one compose file and the env example. The proxy, training and trainer-runner recipes were not part of that run (see the deploy facts above). The secrets gate is built; its tests run in the Python tier. The stack came up with a generated key file (43 chars, 0600, owner uid 10001); `compose config` OK, three builds OK, sync-api and whisper-server healthy in 45 s, web-fe up, `/health` 200 on all three, `cap_drop ALL` + `no-new-privileges` + `unless-stopped` confirmed and the `:ro` key mount working.

`scripts/prove_account_e2e.py BASE_URL` checks the ten account steps of the 1.0 plan (section A.3) over HTTP against a running stack. The key work runs in the Node helper `scripts/prove_account_crypto.mjs` (Node 20.19 or newer), which must reproduce the crypto vectors before any request is sent. It prints PASS or FAIL for each step and a final RESULT line, never prints a password, token, key or install code, and does not verify the APK signature (it prints NOTE signature-not-verified). Its unit tests run it against a strict fake account server (`account_fake.py`).

`scripts/prove_dictation_e2e.py BASE_URL --crypto-helper scripts/prove_account_crypto.mjs` runs the dictation proof against a stack that is already up, through its one published port; it never starts or stops a container. It needs Node 20.19 or newer, an admin account, and the account password in the environment variable `PROVE_ACCOUNT_PASSWORD`. It prints one line per check, in this order: `agent-submit` (sign in, make an agent token, send a short silent WAV), `job-poll` (poll the job to its end), `result-text` (the result holds a text member), `sealed-copy-opened` (the one new sealed copy opens with the owner's box key and equals the polled result, byte for byte) and `wrong-token-refused` (a random token gets 401 on the submit and on the poll), as `PASS name`, `FAIL name: reason` or `SKIP name: reason`, then a `SKIPPED` line when something was skipped and a last `RESULT PASS` or `RESULT FAIL` line. The exit code is 0 only on RESULT PASS, which needs no FAIL and a PASS for `agent-submit` and `wrong-token-refused`; a skip alone never passes. When the transcription service is unreachable the job fails with that fixed text, `job-poll` passes and the two checks after it are skipped with the same text; a timeout or a request error is a FAIL. The poll interval is 2 seconds and the default timeout 120 seconds (`--timeout`, `--interval`). The agent token lasts one hour and is revoked at the end. Each run leaves one unconverted sealed copy in the account (the cap is 100 per account; a reset or a key store clears them). An account that already has keys needs `--allow-account-reset`, which resets that account and loses its old keys: use a throw-away account. `--selftest` runs the same check code against an in-process model of the server that serves the shared sealed copy vector, opens no socket, and prints the same lines. Nothing it prints holds a token, key, password, install code or transcript text. Its unit tests run it against a strict fake server (`dictation_fake.py`).

Trainer runner (built; the current layout was proven in box runs of 2026-12-10 on image `breaker/trainer-runner:test-1334aa77-nocache` (sha256:067a5bf1), made by the box operator and not reproduced by the author; the earlier layout's proof on `test-89e27550` is kept there marked superseded; see the Proof in `server/modules/training/AGENTS.md`). The `trainer-runner` service has no network: `network_mode` must be the bare word `none`, and the compose pins refuse any other value, quoted or defaulted text, and a missing key. Its root filesystem is read-only; its `/tmp` tmpfs is 512 MiB, `noexec`, `nosuid`, `nodev` and `mode=0777`; the supervisor is PID 1, runs as root with exactly SETUID, SETGID and KILL (every other capability is dropped) and refuses new privileges; it caps its process count (`pids_limit`), publishes no port, has no database volume, and writes json-file logs capped at 10 MB in 3 files. Its only mounts are the two spool volumes, and `in` is read-only to it. `training` mounts the same two spool volumes and nothing else; the service never starts or stops the trainer. The hardening pins cover the runner as well as the four default services. Its memory limit is the one defaulted variable the compose pins admit: `TRAINER_RUNNER_MEM_LIMIT`, default 1600m, set from a peak measured 2026-12-10 (1,063,395,328 B on image `breaker/trainer-runner:test-89e27550-nocache` at the maximum input, 20+20 clips of 4 s; who measured it and where the logs are: `server/modules/training/AGENTS.md`; synthetic tones, not speech; the peak is the container's high-water mark; x1.5 rounded up to the next 100 MiB). That first figure was measured with the trainer's work folder on the output volume; it was measured again with the scratch folder on the `/tmp` tmpfs, which counts against this limit: 1,105,952,768 B at the same maximum input, so 1600m stands (details in `server/modules/training/AGENTS.md`). It is overridable with `TRAINER_RUNNER_MEM_LIMIT`. Its health check only marks the container healthy or unhealthy (the supervisor's `.alive` file must be under 30 s old); restart is on exit alone; the swap limit (`memswap_limit`) equals the memory limit. The end-to-end harness `scripts/prove_training_e2e.sh` was run on 2026-12-10 against this runner (service image `breaker/training:test-2bb5f996-nocache`, sha256:2e3484be) and passed; what it checked is in the Proof in `server/modules/training/AGENTS.md`.

Service key file rules (`ServiceKeyFile.kt:18` for the 43-character length and `:70-81` for the owner-only mode): exactly 43 characters of the URL-safe alphabet `A-Z a-z 0-9 _ -` with at most one trailing newline, owner-only mode 0600, owned by uid 10001 (the uid is checked by install.sh, update.sh and rollback.sh, not by ServiceKeyFile.kt, which checks the mode only), and it must exist before `up`. The same value goes in the whisper environment variable `BREAKER_WHISPER_SYNC_API_SERVICE_KEY`.

web-fe serves `GET /health` (HTTP 200, `{"status":"ok"}`); the host probe is `http://${BREAKER_BIND_ADDR}:${BREAKER_PROXY_PORT}/health/web-fe` through the proxy. web-fe has no compose healthcheck (its image carries no curl); the proxy has one (curl on its own `/health`).

The whisper service key enters whisper-server as an environment VALUE, so `docker inspect` shows it to anyone in the docker group on the host. This is an accepted risk for 1.0; the key-file route (sync-api) is not visible that way.

No secrets in the code base, not even the dev signing key; the key lives outside the repo. The CI "Secret scan" job runs gitleaks with `.github/gitleaks.toml` (default rules plus exact-value allowlists), and the Python-tier secrets gate (`tests/unit/server/deploy/test_secrets_gate.py`) fails on a tracked secret-looking basename, a private-key block header, Java keystore magic bytes, or a gitleaks config that drops the defaults or allowlists key material.

The base images are pinned by digest and the apt packages on top are deliberately not version-pinned: the digest fixes the release, apt adds that release's current security fixes; a per-line version would break the build whenever Debian drops a superseded version, and a dated snapshot would freeze the security fixes out.

Still unconfirmed: the BuildKit build-context listing (no buildx on the builder yet); no script checks it yet; the first server-host build is the planned check.

## Invariants
- Port scan from non-VPN interface shows nothing (VPN-only bind, T3).
- Exactly one host port is published, the proxy's; the proxy never forwards `/internal/` and never names sync-api's internal port as an upstream (ADR-055; `test_compose.py`, `test_proxy_routes.py`).
- No API key, signing key, or secrets in logs/env dumps/git history (T2, T12).
- whisper-server's optional settings (`BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN`, `BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN`, `BREAKER_WHISPER_RESULT_TTL_S`, `BREAKER_WHISPER_WORD_TIMESTAMPS`, `BREAKER_WHISPER_WORKERS` (jobs transcribed at once, 1 to 16; 1 when unset)) are listed bare, with no value: compose passes each only when the env file sets it, so an unset one keeps its default. An empty default would reach whisper-server as a blank value, which it refuses (`test_compose.py`, G23).
- Signed APK + SHA-256 verify path tested; tampered APK refused (T11).
- Every Breaker endpoint answers only on the VPN interface or a private-network address, never a public one (ADR-042; `scripts/vpn-bind.sh` checks it, and the install, update and rollback steps run it).

## Owns
Git-pull deploy, docker-compose, the one-port proxy (ADR-055), APK signing, VPN bind, volumes, NOTICE.

## Public Interface
The training switch `BREAKER_TRAINING` (an uncommented `BREAKER_TRAINING=off` line in `.env.example`; the training services are defined once, in `docker-compose.yml`, behind their profiles). Command-line scripts under `scripts/`: `health-check.sh`, `release-tags.sh`, `backup-data.py`, `vpn-bind.sh`, `git-pull.sh`, `install.sh`, `update.sh`, `rollback.sh`, `sign-manifest.sh`, `write-manifest.sh`, `build-apk.sh`, `sign-apk.sh`, `serve-release.sh`, `write-web-manifest.py`, `verify-web-manifest.sh`, `make-manifest-key.sh`, `rotate-service-key.sh`, `prove_trainer_runner.sh`, `prove_training_e2e.sh`, `prove_account_e2e.py`, `prove_account_lib.py` and `prove_account_crypto.mjs` (usage in each file's header), with the sourced `deploy-common.sh`. No code of another module imports them. `DeployScripts` stays the planned name of the whole set when the rest exists.

## Depends On
- server (registered in modules.toml)

## Does Not Own
- Application logic of other server modules
- TLS and certificates: Breaker serves plain HTTP; an admin who wants https puts a reverse proxy in front (ADR-034).

## Test Locations
- Unit (Python): `tests/unit/server/deploy/` (every `test_*.py` file in the folder, among them `test_compose.py`, `test_images.py`, `test_proxy_routes.py` (runs the real proxy entrypoint and resolves every openapi path and server route literal against the rendered config; needs `sh` and `envsubst`), `test_health_check.py`, `test_release_tags.py`, `test_backup_data.py`, `test_git_pull.py`, `test_sign_manifest.py`, `test_write_manifest.py`, `test_build_apk.py`, `test_sign_apk.py`, `test_serve_release.py`, `test_install_code.py`, `test_env_optional.py`, `test_training_compose_hardening.py`, `test_manifest_schema_text.py`; `web_deploy_fixture.py` is a shared helper, not a test). Run: `python3 -m unittest discover -s tests/unit/server/deploy`
- Contract: `tests/contract/test_deploy_contract.py`. Run: `python3 -m unittest discover -s tests/contract -t tests/contract -p test_deploy_contract.py`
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
- Keep an offline copy of the APK signing key — loss = unsigned updates.
- Built (approved 2026-11-18, ADR-043; tested in `test_install_code.py`, not run on a real server): `scripts/install.sh` has a step 12, `install code`, that runs after the vpn-bind step. It prints the first-admin install code once, as one line telling the admin to enter it on the Create account screen, and only when stdout is a terminal and shell tracing is off; otherwise it prints a note naming where to read the `install-code` file in the data volume. The file must be a regular file, not a symlink, mode 0600, with 43 characters of `A-Z a-z 0-9 _ -` and at most one trailing newline; anything else prints a refusal note with no content. The code is read with the shell builtin `read`, never put in an argument, an environment variable or a file; the step never changes install's exit code; `update.sh` and `rollback.sh` never print it. This is an exception to the Invariant above (no API key or secret in logs or env dumps) for this one printed value; the sync-api itself still never writes the code to a log.
