# STEPS_A: build steps for bug 1 (model sources: the owner's server or GitHub). Written 2026-12-24 against Breaker main 5beb3222.

Base: Breaker main 5beb3222. Read first, in this order: `docs/round2/RULINGS.md` (Bug 1),
`decisions/ADR-068-models-come-from-the-owners-server.md` (with its Amendment), `server/modules/model-mirror/AGENTS.md`,
`shared/modules/model-registry/AGENTS.md` ("Hosting" and "Fields added and changed in round 2"),
`android/modules/stt-ondevice/AGENTS.md` ("Model sources"), the sync-api card (the model route and rate limit bullets),
the deploy card (`images/model-mirror/` and "Server address stamp"), and the android/app card ("Decided, not built:
round 2 bug 1").

The owner, typed 2026-12-24: "Yes model downloads working without Sign in by design is how it currently works just to
get the user going with or without a server." The project leader's rulings R1 to R10 are in RULINGS.md, bug 1.

One module per work order, one work order per PR (root AGENTS.md section 6). Every test is watched failing first
(break the behaviour, see the test fail and say why, restore). Tests wait on signals, never on a clock; they pass on
one core (`--max-workers=1`, 1 CPU, 2 GB) and in parallel. No test reaches the internet. After any test or build, its
trees, build copies and containers are deleted the same day.

Order: M1 (registry data) -> M2 (model-mirror), M3 (sync-api routes) and M5 (stt-ondevice) in parallel -> M4 (deploy:
service, image, install lists, APK address stamp) -> M6 (app wiring, words, version). M5 tests against a fake server
and a fake GitHub, so it needs only M1.

Versions of this round: the app is versionCode 101, versionName `1.0.0.1` (M6, `android/app/build.gradle.kts` lines
`versionCode = 100` and `versionName = "1.0.0.0"` today); the server is `1.0.1`. No tag is made by any step: release
tag names are the owner's word at release time.

---

## M1. shared/modules/model-registry: `release`, `hosted`, keyword engine fields, limit headroom

- **DO:** in `models.yaml`: (a) add `release:` to every entry (`asr-models` for small, tiny, base, medium, parakeet;
  `kws-models` for kws-gigaspeech-3m); (b) `hosted: true` on `small`, `parakeet`, `kws-gigaspeech-3m`, and delete the
  note sentence "hosted stays false: the model is not served from the Breaker container." from the keyword entry's
  notes; (c) on `kws-gigaspeech-3m` add the four `files_*` and five `limit_*` lines with the values of the card
  ("Fields added and changed in round 2"), which equal `ExtractionProfiles.kt` `KEYWORD` at 5beb3222; (d) the new
  limits: `parakeet` `limit_entry_bytes: 805306368`, `limit_written_bytes: 855638016`, `limit_stream_bytes: 855638016`;
  `small` `limit_entry_bytes: 335544320`. In `tools/gen_model_registry.py`: require and check `release` (rule
  `^[a-z0-9][a-z0-9._-]{0,63}$`), refuse an `archive_name` that is not unique across both lists, accept `files_*` and
  `limit_*` on a keyword entry with the speech rules (other engine fields still refused there), emit
  `val release: String` right after `archiveName` in `ModelEntry` and `files`/`limits` for a keyword entry. Commit
  `tests/unit/shared/model-registry/fixtures/small-archive-listing.txt` (name and size columns of `tar -tvjf` of the
  archive with the pinned sha256). Regenerate `ModelRegistry.kt`. The `credit` field of STEPS_C is a separate step of
  this module; together with it these are the only registry changes of round 2.
- **FILES:** `shared/modules/model-registry/models.yaml`, `tools/gen_model_registry.py`, the generated `ModelRegistry.kt`,
  `src/test/kotlin/.../ModelRegistryTest.kt` (its `hosted == false` assertion), `src/test/kotlin/.../KeywordRegistryTest.kt`
  (same), new `tests/unit/shared/model-registry/test_release_field.py`, `test_keyword_engine_fields.py`,
  `test_limit_headroom.py`, the small listing fixture.
- **NEEDS:** nothing.
- **DONE-WHEN:** tests: every entry has a valid `release`, and each refusal (missing, empty, malformed) names the
  entry; two entries with one `archive_name` are refused; the hosted set is exactly {small, parakeet,
  kws-gigaspeech-3m}; the keyword entry's files and limits equal the `KEYWORD` values at 5beb3222 (literal values in
  the test); every limit of parakeet and small is at least `ceil(1.2 x measured)` from the two listing fixtures (the
  parakeet test is red against today's 671088640 - the red-first proof of R7); the contract test (generated Kotlin
  equals the generator output) passes. Red first: `test_release_field.py` before the yaml edit fails naming all six
  entries.

---

## M2. server/modules/model-mirror (new module; card: its AGENTS.md)

Sub-modules (one sub-agent each, one plan file each). The module is a Kotlin JVM application: Gradle plugins
`kotlin("jvm")` and `application`, `application { mainClass.set("dev.breaker.server.modelmirror.MainKt") }`, so
`./gradlew :server:modules:model-mirror:installDist` makes `build/install/model-mirror/`, which the image copies (M4).

### M2.1 GitHub listing client
- **DO:** `ReleaseLister` - list one release's assets by `entry.release` (card section 3, step 1): the tag call, then
  the paginated assets call, at most 20 pages, stop on a page under 100 items; parse `id`, `name`, `size`, `digest`,
  `updated_at`, `state`; map failures to `UPSTREAM_UNREACHABLE`, `UPSTREAM_RATE_LIMITED` (403, 429),
  `UPSTREAM_BAD_ANSWER` (shape, page limit).
- **FILES:** `server/modules/model-mirror/src/main/kotlin/dev/breaker/server/modelmirror/upstream/ReleaseLister.kt`
  and its test.
- **NEEDS:** M1 (`entry.release`); a loopback fake GitHub (test fixture `FakeGitHub.kt`) serving canned JSON from
  `src/test/resources/`, one fixture the real 2026-12-24 `asr-models` shape cut down to the registry names.
- **DONE-WHEN:** tests: two pages joined; the 20-page cap; 403 and 429; a missing `assets` member; a `digest: null`
  asset. Red first: the page-join test with only the first page read.

### M2.2 Selection, expected digest, same or reverted bytes
- **DO:** `AssetChoice` - find by `archiveName` among `state == "uploaded"` assets (`UPSTREAM_NAME_MISSING`,
  `UPSTREAM_NAME_AMBIGUOUS`); step 3 `UNCHANGED`; step 4 expected digest (`github` or `registry_pin`; a no-digest
  asset whose size differs from `entry.sizeBytes` is `SIZE_MISMATCH`; any other digest form
  `UPSTREAM_DIGEST_UNUSABLE`); step 5 size (`UPSTREAM_TOO_LARGE`); step 5b (expected sha256 equals `current`:
  `UNCHANGED`, nothing written; equals `previous`: swap, nothing downloaded, nothing deleted).
- **FILES:** `.../modelmirror/AssetChoice.kt` and test.
- **NEEDS:** `shared/modules/model-registry` (Gradle edge `project(":shared:modules:model-registry")`).
- **DONE-WHEN:** RED-FIRST TEST (the bug itself): a fixture where asset 877710225 is gone and
  `sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2` is asset 935169431 with digest `sha256:daf34ca3...e8` and size
  488343609 -> the choice is asset 935169431 with `digest_source = github`; watch it fail first against a stub that
  looks the asset up by `ModelRegistry.PARAKEET.assetId`. Also: a `digest: null` asset with the pinned size is
  accepted with `registry_pin`, with another size `SIZE_MISMATCH`; `md5:...` refused; two assets of one name refused;
  a new asset id with the current sha256 is `UNCHANGED`; one with the previous sha256 swaps.

### M2.3 Download
- **DO:** `AssetDownload` - step 7: the manifest gets this name in `fetching` first; API asset route with `Accept:
  application/octet-stream`, redirects by hand to `release-assets.githubusercontent.com` only (max 5), https and port
  443 only, timeouts 15 s / 60 s / 2 h, body capped at the asset size, written to `.staging/<archive_name>.part`;
  delete the part on any failure and remove the `fetching` item. Free-space check first (step 6, `NO_SPACE`,
  injectable `usableSpace`).
- **FILES:** `.../modelmirror/upstream/AssetDownload.kt` and test.
- **NEEDS:** M2.1's fake.
- **DONE-WHEN:** tests: redirect to another host refused; a sixth redirect refused; a body longer than the size cut
  off and refused; a 429 on the download is `UPSTREAM_RATE_LIMITED`; the part file is gone and `fetching` is empty
  after each failure; while the body streams, the manifest on disk lists the name in `fetching`. Red first: the
  foreign-redirect test with the host check removed.

### M2.4 Integrity and read-through check
- **DO:** `ArchiveCheck` - step 8 (size, then sha256) and step 9 (the read-only bzip2 tar walk with the entry's
  `files` and `limits` for every entry, the keyword entry included, plus `MAX_PATH_LENGTH = 128`). Nothing is
  written to disk.
- **FILES:** `.../modelmirror/ArchiveCheck.kt`, tests; a test helper that writes small tar.bz2 archives in memory
  (the pattern of stt-ondevice `TarFixtures`).
- **NEEDS:** `commons-compress` from `gradle/libs.versions.toml` (no new version).
- **DONE-WHEN:** one test per refusal of step 9 (second top folder, link, `..`, absolute path, a name over 128
  characters, depth, entry count, entry size, stream size, a missing named file, an empty named file, written total,
  no end marker, trailing data) and one pass on a parakeet-shaped archive and one on a keyword-shaped archive; a size
  mismatch is refused before any hashing (count reads with a wrapping stream). Red first: each refusal test watched
  failing with its rule commented out.

### M2.5 Store, manifest, schedule, main
- **DO:** `MirrorStore` - step 10 (rename into `archives/<sha256>.tar.bz2`, write `manifest.json` by temp file +
  rename with fsyncs, remove the `fetching` item in the same write, then delete every archive named neither as a
  current nor a previous copy); `ManifestWriter` - the exact member order of card section 5, `fetching` last;
  `MirrorRun` - one run over the mirror set, one log line per entry (section 7); `MirrorSchedule` - first run after
  `FIRST_DELAY` (2 min), next after `RETRY_INTERVAL` (1 h) while any mirror-set entry has no copy, else `INTERVAL`
  (24 h), measured from the end of a run, injectable pause; at start the staging sweep and `fetching: []`; `Main.kt`
  reading `BREAKER_MODEL_MIRROR_DIR` (default `/var/lib/breaker/models`).
- **FILES:** `.../modelmirror/MirrorStore.kt`, `ManifestWriter.kt`, `MirrorRun.kt`, `MirrorSchedule.kt`, `Main.kt`,
  tests; `server/modules/model-mirror/build.gradle.kts` (plugins `kotlin("jvm")` and `application`, `mainClass`
  `dev.breaker.server.modelmirror.MainKt`); the `include(":server:modules:model-mirror")` line in
  `settings.gradle.kts`.
- **NEEDS:** M2.1 to M2.4.
- **DONE-WHEN:** tests: a failed check leaves the manifest's `models` byte-identical and both archives in place
  (`KEPT_OLD`); first copy `ADDED` with `previous_sha256: null`; a third version deletes the first file; a revert
  deletes nothing; the manifest names only files that exist; a start with a stale `fetching` item rewrites it empty;
  the next run is 1 h away while one entry has no copy and 24 h once all have one; the log line holds no `/` other
  than inside the archive name; a run that throws still schedules the next run (recording pause). Red first: the
  KEPT_OLD test with the manifest write moved before the check.

### M2.6 Contract test
- **DO:** `tests/contract/test_model_mirror_contract.py`: the manifest member names and order in the card (with
  `fetching`) equal the writer's constants; `MAX_PATH_LENGTH` equals stt-ondevice `ExtractionProfiles`'s; the module
  names no release tag of its own (it reads `entry.release`); the module declares no route.
- **DONE-WHEN:** each pin watched failing on a planted change.

---

## M3. server/modules/sync-api: the two public model routes with a per-address limit

- **DO:** `ModelFilesRoute.kt` with `GET /v1/models/manifest.json` and `GET /v1/models/files/{sha256}`, NO token
  check (an `Authorization` header is ignored), the rate limit first (`checkPair` with route names `models-manifest`
  30 / 600 and `models-file` 6 / 60 in the existing 60 s window, the existing 429 body and `Retry-After` 1 to 60, the
  existing admin switch, go on and count nothing when the counter check fails), then the closed status list of the
  card (manifest: 200, 404 `not_found` when absent, 503 `models_unavailable` when unreadable or over 65,536 bytes;
  files: 200, 206, 404, 416), single open `Range` with `If-Range`, streaming in 64 KiB chunks; config
  `BREAKER_SYNC_API_MODELS_DIR` (default `/var/lib/breaker/models`); install the route in `syncApiModule` with the
  shared counter store.
- **FILES:** `server/modules/sync-api/src/main/kotlin/dev/breaker/server/syncapi/models/ModelFilesRoute.kt`, the
  config reader, the module install line, tests; `shared/modules/api-contracts/openapi.yaml` (the two operations
  with `security: []`, the 404, 416, 429 and 503 answers, and a schema `ModelManifest` with the members and order of
  the model-mirror card section 5, `fetching` included; the pattern of `UpdateManifest`), in its own PR first if the
  contract test demands it.
- **NEEDS:** nothing from M2 (tests use a fake folder).
- **DONE-WHEN:** tests: no token and a garbage token both 200; 404 for a missing manifest and a missing folder; 503
  for an unreadable one; 404 for a bad or missing sha256; 206 with the right `Content-Range`; 416; If-Range mismatch
  gives 200; `../` refused; nothing outside `archives/` read; the 31st manifest read and the 7th file request from one
  address in a window are 429 with the fixed body; the global caps; another address unaffected; switch off lifts it;
  a failing counter store lets the request through. Red first: the 429 test with the limit call removed; the 206 test
  against an off-by-one range end.
- **Drift list:** the two routes are now installed, so the "Planned, not built" markers on the two sync-api card
  bullets and any `UNBUILT` entries for them in `ALLOW_LIST` of
  `tests/unit/shared/api-contracts/test_route_spec_drift.py` are removed in this PR.

---

## M4. server/modules/deploy: image, service, volume, install lists, APK address stamp

### M4.1 Service, image, volume, build link
- **DO:** `images/model-mirror/Dockerfile` (the sync-api base and pattern; copies the `installDist` output; `RUN mkdir
  -p /var/lib/breaker/models && chown 10001:10001 /var/lib/breaker/models` as `images/sync-api/Dockerfile` does for its
  data folder; user 10001); the `model-mirror` service and the `breaker_models` volume in `docker-compose.yml` as the
  card says (no `ports`, NO fixed `ipv4_address`, no env line of its own, read-only root, `/tmp` tmpfs, `cap_drop:
  ALL`, `no-new-privileges`, memory 512m = swap, pids 128, logs 10 MB x 3); the sync-api volume line `:ro` and its env
  line `BREAKER_SYNC_API_MODELS_DIR: /var/lib/breaker/models`; the build link: sync-api's `installDist` depends on
  `:server:modules:model-mirror:installDist` (`server/modules/sync-api/build.gradle.kts`, one `dependsOn` with the reason
  beside it, no use of the mirror's code), because the `update.sh` and `rollback.sh` of release 1.0.0 name three modules
  only and build this release too, and `rollback.sh` also builds releases without the mirror; the Gradle line of
  `scripts/install.sh`, `scripts/update.sh` and `scripts/rollback.sh` stays, and a comment above it says where the mirror
  is built; the README base-image row (there); the proxy route test lines. No `.env.example` line and no `install.sh`
  env write (no fixed address: nothing connects to the mirror).
- **FILES:** `server/modules/deploy/images/model-mirror/Dockerfile` and `Dockerfile.dockerignore`, `docker-compose.yml`,
  `scripts/install.sh`, `scripts/update.sh`, `scripts/rollback.sh` (a comment each),
  `server/modules/sync-api/build.gradle.kts` (the link),
  `tests/unit/server/deploy/test_model_mirror_compose.py` (new), `test_model_mirror_build_link.py` (new),
  `test_proxy_routes.py`, `test_images.py`, `test_compose.py`, `test_training_compose_hardening.py`.
- **NEEDS:** M2 (the image builds its distribution), M3 (the sync-api mount is used).
- **DONE-WHEN:** compose pins: no `ports` and no `ipv4_address` on `model-mirror`; read-only root; `cap_drop: ALL`;
  `breaker_models` read-write only in `model-mirror` and `:ro` in sync-api; the proxy sends `/v1/models/` to sync-api;
  the Dockerfile chowns the mount point to 10001; sync-api's `installDist` depends on the mirror's, sync-api never uses
  the mirror's code, and each of the three scripts names three modules and says where the mirror is built. Red first: the
  no-port pin with a port planted; the link pin with the `dependsOn` line removed. Image builds follow the build doctrine
  (`--no-cache`, base pulled first).

### M4.2 The server's address in the served APK (ruling R3)
- **DO:** `scripts/fetch-release-apk.py`: `stamp --apk FILE --keys FILE [--address URL]` writes the list
  `ASSETS = (b"assets/update_keys.txt", b"assets/server_address.txt")` exactly as the card's "Server address stamp"
  says (stored, 4-aligned, refuse either name already present, read back and compare digests; address rule; exit
  codes). `scripts/fetch-release-apk.sh` at its stamp line: the `addr=$(deploy_phone_base ...) || addr=''` line, no
  address for a wildcard or loopback bind without `BREAKER_PUBLIC_URL`, `${addr:+--address "$addr"}`.
  `deploy-common.sh` `deploy_publish_own`: when the served app is this server's own and its
  `assets/server_address.txt` differs from the address the stamp would write now, publish the same version again
  (fetch, stamp, sign, write-manifest, serve); one line and no failure when the release cannot be fetched.
- **FILES:** `scripts/fetch-release-apk.py`, `scripts/fetch-release-apk.sh`, `scripts/deploy-common.sh`,
  `tests/unit/server/deploy/test_fetch_release_apk.py`, `test_publish_own.py`.
- **NEEDS:** nothing (stub docker as today).
- **DONE-WHEN:** tests: `stamp --address` writes both stored, aligned entries and refuses an APK that already holds
  either; a bad address writes nothing; a loopback or wildcard bind with no public URL writes no address; the signed
  APK's `server_address.txt` equals the stamped bytes; a changed `BREAKER_PUBLIC_URL` re-stamps and re-signs the
  served APK and the manifest's sha256 follows; the same address publishes nothing. Red first: the both-entries test
  against today's one-asset stamp.

---

## M5. android/modules/stt-ondevice: two sources, the installed stamp, the update order (card: "Model sources")

### M5.1 Source resolver
- **DO:** `ServerModelEndpoint`, `PinSource`, `ResolvedPin` (+ `applyTo`), `SourceReason`, `SourceResult`,
  `ModelSource` (`resolve` steps 1 to 6 and G1 to G6, `newerOnServer`), internal `ModelManifestJson` and
  `GitHubReleaseJson` (strict, hand-written, no library), exactly as the card says.
- **FILES:** `src/main/kotlin/dev/breaker/dictation/stt/ondevice/ModelSource.kt`, `ResolvedPin.kt`,
  `ModelManifestJson.kt`, `GitHubReleaseJson.kt`; tests with a scripted `HttpOpener`.
- **NEEDS:** M1 (`entry.release`).
- **DONE-WHEN:** `ModelSourceTest`: with a server, the server's pin is used; with no address, the GitHub listing is
  matched by name and its digest used; server unreachable, 404 or 5xx -> GitHub with `fellBack`; `fetching` -> no fall
  back and no GitHub request; 429 -> `SERVER_BUSY` with minutes; no digest: the known asset (same id and size) takes
  the registry sha256, any other `GITHUB_NO_CHECKSUM`; over the 5/4 ceiling `GITHUB_TOO_LARGE`; a listing over 2 MiB
  `GITHUB_BAD_ANSWER`; 403 with `X-RateLimit-Remaining: 0` -> `GITHUB_BUSY` with minutes from `X-RateLimit-Reset`;
  `NOT_HOSTED` makes no request (the opener counts zero calls); the keyword entry takes the same path; `newerOnServer`
  never asks GitHub. RED-FIRST TEST (the bug): for `ModelRegistry.PARAKEET` with no server and a GitHub listing in
  which the archive name is asset 935169431 with digest `daf34ca3...e8` and size 488343609, `resolve` answers a pin
  with url `.../releases/assets/935169431`, that sha256 and size; watch it fail first against a resolver that returns
  the registry entry unchanged (its url is the 404 asset `.../assets/877710225`).

### M5.2 Fetcher: server rule beside the GitHub rule, busy result
- **DO:** the `HttpModelFetcher(endpoint, limits, cancelled)` constructor; the origin choice (server rule: own origin,
  http only when configured, no redirect, no `Authorization`; else today's GitHub rule); `ModelFetcher.Result.Busy`
  for GitHub 403/429 and server 429, keeping the partial and sidecar; rewrite `DownloadPolicyContractTest` (card,
  Known Gotchas round 2 bullet).
- **FILES:** `HttpModelFetcher.kt`, `HttpFetch.kt`, `DownloadLimits.kt`, `ModelFetcher.kt`, their tests,
  `DownloadLimitsSchemeTest`, `JdkHttpOpenerLoopbackTest` (still loopback only).
- **DONE-WHEN:** tests: an address of a third origin refused before any open; `http://` accepted only for the
  endpoint's own `http` origin; a 302 from the server refused; GitHub redirects still followed to the asset host only;
  no `Authorization` header on any request; `HttpModelFetcherTest`: a 403 with `X-RateLimit-Remaining: 0` gives `Busy`
  with the wait time and keeps the partial and sidecar. Red first: the server 302 test with redirects still followed.

### M5.3 Loader trusts the stamp; update order; keyword profile from the registry
- **DO:** `UnpackedStamp.isFor(names)` (no pin); `ModelLoader` step 4 as the card says (stamp trusted; no stamp:
  registry pin, then the `.verified` digest, then delete); `ModelInstaller` steps 1 to 8 of the card (build in
  `.staging/<id>.next/`, `STAMP_WRITE_FAILED`, `SOURCE_BUSY`, two-rename swap, `LocalModelStore.recoverSwap`), the old
  `.backup` re-install path removed; `ExtractionProfiles.forEntry` builds the keyword profile from the registry and the
  `KEYWORD` constant goes; `ModelMessages` gets the card's sentences.
- **FILES:** `UnpackedStamp.kt`, `ModelLoader.kt`, `ModelInstaller.kt`, `InstallSupport.kt`, `LocalModelStore.kt`,
  `ExtractionProfiles.kt`, `ModelMessages.kt`, tests.
- **NEEDS:** M1 (keyword files and limits in the registry).
- **DONE-WHEN:** `ModelLoaderStampTrustTest`: a model installed from a pin different from the registry's loads and is
  not deleted (RED FIRST: fails today at `ModelLoader.kt:165` and `:180`, which re-hash against the registry pin and
  delete); with no stamp the registry pin is used; no stamp + registry mismatch + matching `.verified` keeps it; a
  model matching neither is deleted. `ModelInstallerUpdateTest`: a failed fetch, verify, unpack or stamp write leaves
  the old model loading (RED FIRST: fails today, `refuseUnpack` deletes the model); the swap; each crash point between
  the renames healed by `recoverSwap`; the space check does not count the old copy as free. A keyword-profile test: the
  profile built from the registry equals the old constant's values.

---

## M6. android/app (+ the ui words): wiring, seeded address, texts, version (card: "Decided, not built: round 2 bug 1")

- **DO:** `wiring/ServerAddressSeed.kt` (`seedServerAddress`, called from `BreakerApp.onCreate`), the ui's public
  `acceptServerAddress`; the resolve on the model background before the metered ask, with the resolved size in the
  ask, the downloading line and the progress total (`wiring/ModelSupport.kt`, `wiring/ModelInstallPort.kt`
  `modelInstallPortFor`, `wiring/KeywordDownload.kt`); `ServerModelEndpoint` over `BreakerCompositionRoot.serverUrl`
  (`android/app/src/main/kotlin/dev/breaker/dictation/BreakerCompositionRoot.kt`); the keyword path's quiet refusal;
  the source line and the fall back line on the first-run model page and the Settings speech-model section; the About
  check's model rows ("A newer copy ... is on your server" + "Update model"); `ModelSupport.kt`'s downloading line by
  source; the source sentence of `android/ui/src/main/kotlin/dev/breaker/dictation/ui/screen/onboarding/SetupTexts.kt`;
  `versionCode = 101` and `versionName = "1.0.0.1"` in `android/app/build.gradle.kts`.
- **FILES:** `android/app/src/main/kotlin/dev/breaker/dictation/BreakerApp.kt`, `.../wiring/ServerAddressSeed.kt` (new),
  `.../wiring/ModelSupport.kt`, `.../wiring/ModelInstallPort.kt`, `.../wiring/KeywordDownload.kt`,
  `.../wiring/InfoScreensWiring.kt` (the About check), `BreakerCompositionRoot.kt`, `android/app/build.gradle.kts`,
  `android/ui/.../screen/onboarding/SetupTexts.kt`, the ui first-run model step and Settings model rows, their tests.
- **NEEDS:** M5.
- **DONE-WHEN:** `ServerAddressSeedTest` (an empty list plus the asset seeds once; a saved address untouched; an
  invalid asset ignored; no asset leaves the Later path), `ModelResolveFirstTest`, `ModelSourceLineTest`,
  `KeywordResolveQuietTest`, `AboutModelUpdateRowTest` (each as the app card lists), and a gate that no user sentence
  says a model comes "only" from one source. Red first: the no-server test (no address -> GitHub pin -> installs)
  against today's wiring, which goes to the pinned, dead asset.
- **NOTICE:** `NOTICE` item 11's "(sherpa-onnx packaging: k2-fsa/sherpa-onnx release asset)" is reworded in STEPS_B
  step B1 (which already edits item 11 and keeps the app's copy byte-equal), not here.
- **Device check owed (not a unit test):** on the owner's phone, a fresh install from his server's APK seeds the
  address and Parakeet downloads from his server and transcribes one known clip; with the address deleted, it
  downloads from GitHub and says so; the voice phrase model downloads the same way.

---

## Builder: contract and data edits

- `shared/modules/api-contracts/openapi.yaml`: the two operations of M3, public (`security: []`), and a schema
  `ModelManifest` with the members and order of the model-mirror card section 5 (`fetching` included), so the phone's
  decoder and the route are held to one contract (the pattern of `UpdateManifest`, deploy card).
- Registry data: M1 above is the whole list (with STEPS_C's `credit`).
- `[module.server_model_mirror]` is already in modules.toml (`tools/check_repo.py` passes). The registry-wide contract
  checks in `tests/contract/contract_support.py` fail until M2 adds `include(":server:modules:model-mirror")` in
  `settings.gradle.kts` (with `server/modules/model-mirror/build.gradle.kts`) and
  `tests/contract/test_model_mirror_contract.py` (the card's Test Locations names it).
- `.env.example` has no model-mirror line, and none is added (no fixed address).
- `test_proxy_routes.py` gains the `/v1/models/manifest.json` and `/v1/models/files/<64 hex>` -> sync-api lines (M4.1).
