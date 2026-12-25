# AGENTS.md — server/modules/model-mirror/

## Purpose

The owner's server keeps its own verified copy of every speech and keyword model the phone may
download, and a phone with that server's address set downloads its models from it (ADR-068 and its
Amendment of 2026-12-24; the owner: "it should check once a day and have it ready for the phone"). A
phone with no server address, or whose server does not answer or has no copy, takes the model from
GitHub itself (stt-ondevice card, "Model sources"); that fallback is not this module's. This module is
the job that keeps the server's copies.
Once a day it looks up each mirrored archive BY ITS FILE NAME in the upstream GitHub release of
k2-fsa/sherpa-onnx, downloads a new version when upstream changed it, checks its integrity, and
publishes it with a manifest in the `breaker_models` volume. It never tests model quality (owner's
ruling: "it should just assume it's better"). A failed check keeps the old copy and logs one plain line.

Why (measured 2026-12-24): the app pinned GitHub release asset 877710225 for Parakeet
(`ModelRegistry.kt:140` at 5beb3222). Upstream re-uploaded the same file name on 2026-12-24T15:10:48Z
as asset 935169431 with other bytes (488,343,609 B, GitHub digest
`sha256:daf34ca320386195087cf4a8fe1080b50cc3da2a5648a6a06291f69be5ca18e8`; the pin is 488,251,891 B,
`a2bc5086...`, `ModelRegistry.kt:141,147`). The old asset id answers 404, so no phone could download
Parakeet. With this module an upstream change reaches the server once, is checked once, and every
phone that uses this server takes the server's copy.

Status: built, unit-tested against a stand-in for GitHub, not run on a real server. Build phase: 1.0.

GitHub publishes no sha256 digest for five of the six archives in the registry (measured 2026-12-24),
so for those the mirror expects the registry's own pin instead (section 3, step 4). Without that rule
the mirror could never publish `small` or the keyword model. The project lead confirmed this rule on
2026-12-24: it is ADR-068 decision 5.

**Language and image.** Kotlin on the JVM, like sync-api (server modules are Kotlin, ADR-017). Image
recipe `server/modules/deploy/images/model-mirror/` on the same base as sync-api
(`eclipse-temurin:25-jre@sha256:daac5882...`, the deploy README's base-image table). It reads the generated registry
constants (`ModelRegistry`), never `models.yaml` (ADR-016). It unpacks nothing to disk: the archive
check reads the bzip2 tar as a stream with `commons-compress` at the version in
`gradle/libs.versions.toml` (the library stt-ondevice already uses, stt-ondevice card "Known Gotchas").

## Owns

The daily upstream check by archive name, the download, the integrity check, the `breaker_models`
volume's layout and its `manifest.json`, and the one log line per archive per run.

## Does Not Own

- Serving the files to phones: sync-api's routes `GET /v1/models/manifest.json` and
  `GET /v1/models/files/{sha256}` (no token, rate limited per address) read this module's volume
  read-only (see Public Interface, Consumers).
- The phone's GitHub fallback (stt-ondevice, "Model sources").
- The model catalog: `shared/modules/model-registry` (which archives, their file names and limits).
- The phone's download, verify and unpack: `android/modules/stt-ondevice`.
- The compose service, the volume declaration, the image recipe and the deploy scripts:
  `server/modules/deploy`.
- Any test of model quality (owner's ruling: none).

## Depends On

- server (registered in modules.toml)
- shared_model_registry (registered in modules.toml): the Gradle edge
  `project(":shared:modules:model-registry")`, because `ModelEntry` appears in this module's code
  (model-registry card "Known Gotchas", the Gradle boundary bullet, names the same rule for its other consumers).

## Public Interface

The interface is the volume, the manifest and the log line. The module has NO network route, NO
published port, and no other module imports its code.

### 1. The mirror set

The archives mirrored are the registry entries with `hosted == true`, in this order:
`ModelRegistry.ALL` filtered on `hosted`, then `ModelRegistry.KEYWORD_MODELS` filtered on `hosted`.
These are `small`, `parakeet` (speech) and `kws-gigaspeech-3m`
(keyword). `tiny`, `base` and `medium` stay `hosted: false` and are not mirrored (they are not offered).

The upstream release of an entry is its registry field `release` (`entry.release`, model-registry
card, the `release` field): `asr-models` for the speech entries, `kws-models` for the keyword entry.
The repository is the constant `UPSTREAM_REPO = "k2-fsa/sherpa-onnx"`. Entries that share a `release`
share one listing per run.

The archive check of an entry uses `entry.files` (four names) and `entry.limits` for EVERY entry, the
keyword entry included (its names and limits stand in the registry, ruling R6: encoder `encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx`,
decoder `decoder-epoch-12-avg-2-chunk-16-left-64.onnx`, joiner `joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx`,
tokens `tokens.txt`, maxEntries 32, maxEntryBytes 16 MiB, maxWrittenBytes 8 MiB, maxStreamBytes 32 MiB,
maxDepth 4), plus one constant of this module, `MAX_PATH_LENGTH = 128` (the longest entry name in
characters; the registry holds no path length, and stt-ondevice's `ExtractionProfiles` holds the same
128). A contract test pins that this constant equals stt-ondevice's, so the mirror's check and the
phone's unpack refuse the same archives.

### 2. The schedule

| step | when |
|---|---|
| first run | `FIRST_DELAY` = 2 minutes after the process starts |
| next run, while any mirror-set entry has no published copy | `RETRY_INTERVAL` = 1 hour after the END of the previous run |
| next run, when every mirror-set entry has a published copy | `INTERVAL` = 24 hours after the END of the previous run |
| one run | the entries one at a time, in mirror-set order; never two downloads at once |

All three are `java.time.Duration` constants with an injectable pause, the pattern of sync-api's sweeps
(`SessionPurgeSweep.kt:14-36`, `ExpiryScheduler.kt:17-18`), so no test waits a real clock. There is
no cron and no admin button. A run that throws is logged as one line
(`model-mirror run FAILED <exception class name>`) and the next run is still scheduled.

### 3. One run, per entry (the order is part of the contract)

1. **List.** `GET https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/<tag>` gives the
   release `id`. Then `GET https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/<id>/assets?per_page=100&page=N`
   for N = 1, 2, ... until a page holds fewer than 100 items; at most `MAX_PAGES` = 20 pages. Headers:
   `Accept: application/vnd.github+json`, `X-GitHub-Api-Version: 2022-11-28`,
   `User-Agent: breaker-model-mirror`. No token. One listing is made per release per run and shared by
   the entries of that release. (Measured 2026-12-24: `asr-models` holds 571 assets over 6 pages;
   the release object itself listed 570.) A listing answer is read up to 4 MiB, with a connect timeout of 15 s and a
   read timeout of 60 s; an entry with no release is `UPSTREAM_NAME_MISSING` without a request.
2. **Find by name.** The assets whose `name` equals `entry.archiveName` and whose `state` is
   `uploaded`. None: `UPSTREAM_NAME_MISSING`. More than one: `UPSTREAM_NAME_AMBIGUOUS`.
3. **Same as now?** A published copy counts only when its archive is there with `size_bytes` bytes; one that is gone or
   has another size is no copy in any step and is fetched again (see also the last paragraph of this section). When the manifest already holds this archive name with the same
   `upstream_asset_id`, `size_bytes` and `upstream_updated_at`, the outcome is `UNCHANGED` and
   nothing is downloaded.
4. **Expected digest.** When the asset's `digest` is `sha256:` followed by 64 hex digits, the expected
   sha256 is those digits (lower-cased) and `digest_source` is `github`. When `digest` is null, the
   expected sha256 is the registry pin `entry.sha256`, the asset `size` must equal `entry.sizeBytes`
   (else `SIZE_MISMATCH`, nothing downloaded), and `digest_source` is `registry_pin` (so an asset with no
   GitHub digest is accepted only when it is the pinned bytes). Any other value: `UPSTREAM_DIGEST_UNUSABLE`. (Measured 2026-12-24: GitHub
   publishes a digest for the new Parakeet asset and for none of the other five archives in the registry;
   132 of 570 `asr-models` assets have no digest.)
5. **Size.** The asset `size` must be above 0 and at most the entry's stream limit
   (`limits.maxStreamBytes`, the keyword entry's too; the generator already refuses a
   stream limit below the pinned size, model-registry card "Format"). Otherwise `UPSTREAM_TOO_LARGE`.
5b. **Same or reverted bytes.** When the expected sha256 equals the `sha256` of this archive name's
   `current` copy: outcome `UNCHANGED`, nothing downloaded, nothing written. When it equals the
   `sha256` of its `previous` copy (upstream went back) and that archive is there with the asset's `size`: the
   manifest is rewritten (as in step 10) with
   `current` and `previous` swapped, nothing is downloaded and NOTHING is deleted; outcome `UPDATED`. When it is not, it
   is downloaded like a new version; outcome `UPDATED`.
5c. **Refused before.** An upload (asset id, `size` and `updated_at`) that this process downloaded and refused in step 8
   or 9 is not downloaded again before 24 hours after that refusal: the entry ends with the same outcome and reason. A
   new upload is downloaded at once. The record is in memory only; a failed download and a read error (`STORE_FAILED`)
   are not remembered.
5d. **Still on the volume.** When `archives/<expected sha256>.tar.bz2` is there with the asset's `size` and no counted
   copy names it (after a lost manifest or a crash in step 10), it is checked as in steps 8 and 9 and published as in
   step 10 without a download and without the space check. When it fails the check, the run goes on with step 6.
6. **Space.** The volume's usable space must be at least `size` + 64 MiB. Otherwise `NO_SPACE`.
7. **Download.** First the manifest is rewritten (temp file + rename, as in step 10) with this archive
   name added to `fetching` (section 5); when no `manifest.json` exists yet, it is created with
   `models: []`. Then `GET https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/assets/<asset id>`
   with `Accept: application/octet-stream` (without it the route answers JSON, model-registry
   card "Known Gotchas"). Redirects are followed by hand, at most 5, only to `release-assets.githubusercontent.com`
   (the redirect host stt-ondevice measured, `DownloadLimits.kt`), https only, port 443 only.
   Connect timeout 15 s, read timeout 60 s, whole download 2 hours. The body is written to
   `/var/lib/breaker/models/.staging/<archive_name>.part`; a body longer than `size` is cut off and
   refused. Any failure: `DOWNLOAD_FAILED`; a 403 or 429 anywhere in steps 1 and 7: `UPSTREAM_RATE_LIMITED`;
   a listing that cannot be read: `UPSTREAM_UNREACHABLE` (no answer) or `UPSTREAM_BAD_ANSWER`
   (not the JSON shape, any other status, or more than `MAX_PAGES` pages). A body that ends before its declared
   length is `DOWNLOAD_FAILED`.
8. **Integrity.** The file length must equal the asset `size` (`SIZE_MISMATCH`), then its sha256 must
   equal the expected sha256 (`DIGEST_MISMATCH`). Size first, then the hash. A volume that cannot be read here is
   `STORE_FAILED`.
9. **Unpack check (read only, nothing written).** The archive is read as bzip2 tar from start to end:
   exactly one top folder; every entry a regular file or a folder (no link, no device, no sparse
   entry); no absolute path, no `..` segment, no empty or `.` segment, no backslash and no character outside
   printable ASCII, no name longer than `MAX_PATH_LENGTH` (128) characters (one leading `./` is allowed and counts),
   path depth at most `maxDepth`; at most `maxEntries`
   entries; no entry over `maxEntryBytes`; no folder that carries data, no damaged header checksum, no name twice (upper
   and lower case are one); the decompressed stream at most `maxStreamBytes`; the four
   named files present once each, directly under the top folder, each at least 1 byte, and together at
   most `maxWrittenBytes`; after the last entry at least two zero blocks and nothing else, and no byte behind the
   one bzip2 stream. Any breach:
   `UNPACK_REFUSED`. These are the rules of the phone's extractor (stt-ondevice card, "Unpack side"), so an
   archive the mirror publishes is one the phone can unpack.
10. **Publish.** Rename the `.part` file to `/var/lib/breaker/models/archives/<sha256>.tar.bz2`
    (same file system, one rename; fsync the file before and the folder after). Write the new
    manifest to `manifest.json.tmp`, fsync it, rename it over `manifest.json`, fsync the folder.
    The same write removes this archive name from `fetching`. Then delete the files under `archives/` that the manifest
    before this write names and the new one does not, so the manifest names at most two copies of one archive name. A file
    that no manifest names is never deleted: it can be the last copy of a model whose manifest was lost. When the replaced
    copy itself is gone or has another size, the copy before it stays the `previous` one. A failure
    in this step: `STORE_FAILED`, and the manifest's `models` are not changed.

Any failure in steps 1 to 10 deletes the `.part` file, leaves the manifest's `models` and both kept
archives as they were, and ends that entry with one log line; when step 7 had added the name to
`fetching`, the manifest is rewritten once more with it removed. The next entry still runs.

At process start and at the start of each run: every `.staging/*.part` is deleted, and when `manifest.json`
exists with a non-empty `fetching`, it is rewritten with `fetching: []` (no download runs then, so
a name left there by a crash is never served as `fetching`). A `manifest.json` that is there and cannot be read (not
this format, or a later one) is renamed to `manifest.json.unreadable`, over an older one, and an empty manifest takes its
place, so phones take GitHub at once. Every item of `models` whose archive is gone or has another size is taken out, with
the name of its previous copy; no archive is deleted for it. When that write fails, the old manifest stays and the next
run tries again. An archive whose size cannot be read is not taken for a gone one.

### 4. The volume `breaker_models` (mounted at `/var/lib/breaker/models`)

| path | written by | what |
|---|---|---|
| `manifest.json` | this module, atomic rename | the manifest below; absent until the first download starts (sync-api answers 404 while it is absent: no copy, no download running) |
| `manifest.json.unreadable` | this module, rename | the newest manifest that could not be read; nobody serves it |
| `archives/<sha256>.tar.bz2` | this module, rename | a verified archive, named by its own lowercase sha256 |
| `.staging/<archive_name>.part` | this module | a download in progress; deleted on failure; swept at process start and at the start of each run |

The folder and every file are mode 0755/0644, owner uid 10001. Nothing else writes the volume.
sync-api mounts it read-only.

### 5. `manifest.json`

One JSON object, UTF-8, ASCII only, at most 65,536 bytes, written with the members in this order:

| member | type | rule |
|---|---|---|
| `format` | number | always `1` |
| `generated_at` | string | UTC time the file was written, `YYYY-MM-DDTHH:MM:SSZ` |
| `models` | array | one object per published archive, sorted by `archive_name`; an archive never verified is absent |
| `fetching` | array | the downloads running NOW, one object `{"archive_name": <string>, "started_at": <YYYY-MM-DDTHH:MM:SSZ>}` each, members in that order, sorted by `archive_name`; empty when none runs. A phone that finds its archive name here waits; one that finds it neither here nor in `models` takes GitHub (stt-ondevice card, "Model sources") |

Each object in `models`, members in this order:

| member | type | rule |
|---|---|---|
| `archive_name` | string | the upstream file name; equals the registry's `archiveName` of exactly one hosted entry |
| `sha256` | string | 64 lowercase hex digits of the archive bytes |
| `size_bytes` | number | the archive's byte length, whole number, at least 1 |
| `path` | string | `/v1/models/files/<sha256>`, the route a phone downloads it from |
| `previous_sha256` | string or null | the sha256 of the copy this one replaced, kept on disk until the next replacement; null for the first copy |
| `digest_source` | string | `github` or `registry_pin` (step 4) |
| `upstream_release` | string | `asr-models` or `kws-models` |
| `upstream_asset_id` | number | the GitHub asset id the bytes came from |
| `upstream_updated_at` | string | the asset's `updated_at` as GitHub gave it |
| `fetched_at` | string | UTC time this copy was published, `YYYY-MM-DDTHH:MM:SSZ` |

Example (values from the 2026-12-24 measurement; the `small` sha256 is its registry pin):

```json
{"format":1,"generated_at":"2026-12-25T03:00:00Z","models":[
{"archive_name":"sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2","sha256":"daf34ca320386195087cf4a8fe1080b50cc3da2a5648a6a06291f69be5ca18e8","size_bytes":488343609,"path":"/v1/models/files/daf34ca320386195087cf4a8fe1080b50cc3da2a5648a6a06291f69be5ca18e8","previous_sha256":null,"digest_source":"github","upstream_release":"asr-models","upstream_asset_id":935169431,"upstream_updated_at":"2026-12-24T15:10:48Z","fetched_at":"2026-12-25T03:00:00Z"},
{"archive_name":"sherpa-onnx-streaming-zipformer-en-2023-06-21-mobile.tar.bz2","sha256":"b97e7ff75a27136f4dd33c99bb7d5f493094397501be4739578c6cd95ea7f422","size_bytes":365748162,"path":"/v1/models/files/b97e7ff75a27136f4dd33c99bb7d5f493094397501be4739578c6cd95ea7f422","previous_sha256":null,"digest_source":"registry_pin","upstream_release":"asr-models","upstream_asset_id":191972150,"upstream_updated_at":"2024-09-11T13:45:12Z","fetched_at":"2026-12-25T03:00:00Z"}],
"fetching":[]}
```

(The real file is one line; it is broken here for reading. The keyword entry is left out of the
example for length.)

The manifest is not signed (signing is out of scope, ADR-068 Amendment A10) and is served with no
sign-in. Its integrity rests on the phone's path to the server whose address it holds (the same trust
the phone already gives that server for transcription and sync); the archive is checked by the phone
against the manifest's sha256 and size.

### 6. Outcomes and reasons (closed lists)

Outcome of one entry in one run:

| outcome | meaning |
|---|---|
| `UNCHANGED` | upstream asset is the one already published (step 3) |
| `ADDED` | a verified copy was published and no copy counted before it: the first one, or one in the place of a copy that was gone, had another size or was lost with its manifest |
| `UPDATED` | a new verified copy replaced the current one, or upstream went back to the `previous` copy (step 5b) |
| `KEPT_OLD` | the check failed; the current copy stays served |
| `NONE_YET` | the check failed and no copy of this archive name counts |

Reason (only with `KEPT_OLD` and `NONE_YET`), exactly one of:
`UPSTREAM_UNREACHABLE`, `UPSTREAM_RATE_LIMITED`, `UPSTREAM_BAD_ANSWER`, `UPSTREAM_NAME_MISSING`,
`UPSTREAM_NAME_AMBIGUOUS`, `UPSTREAM_DIGEST_UNUSABLE`, `UPSTREAM_TOO_LARGE`, `NO_SPACE`,
`DOWNLOAD_FAILED`, `SIZE_MISMATCH`, `DIGEST_MISMATCH`, `UNPACK_REFUSED`, `STORE_FAILED`.

### 7. The log line

Exactly one line per entry per run, on standard output, ASCII:

`model-mirror <archive_name> <OUTCOME>` or `model-mirror <archive_name> <OUTCOME> <REASON>`

Examples: `model-mirror sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2 UPDATED`,
`model-mirror sherpa-onnx-streaming-zipformer-en-2023-06-21-mobile.tar.bz2 KEPT_OLD UPSTREAM_RATE_LIMITED`.
No URL, no header, no exception text, no path. One more line is written when a manifest is set aside:
`model-mirror manifest.json UNREADABLE: kept as manifest.json.unreadable, no archive is deleted`; and one when a run
throws (section 2).

### 8. Lifecycle of one archive name

| from | event | to |
|---|---|---|
| no copy | run, check passes | `current` = new copy (`ADDED`) |
| no copy | run, check fails | no copy (`NONE_YET`) |
| `current` = A | run, upstream unchanged | `current` = A (`UNCHANGED`) |
| `current` = A | run, check of B passes | `current` = B, `previous` = A (`UPDATED`) |
| `current` = B, `previous` = A | run, check of C passes | `current` = C, `previous` = B, A deleted (`UPDATED`) |
| `current` = B, `previous` = A | run, upstream sha256 equals A | `current` = A, `previous` = B, nothing downloaded, nothing deleted (`UPDATED`) |
| `current` = A | run, upstream sha256 equals A (new asset id, same bytes) | unchanged, nothing written (`UNCHANGED`) |
| `current` = A (any `previous`) | run, check fails | unchanged (`KEPT_OLD`) |

### Consumers

- sync-api serves `manifest.json` and `archives/<sha256>.tar.bz2` with no token, rate limited per
  address (the routes are in sync-api's card); a missing `manifest.json` is its 404.
- stt-ondevice and the app read the manifest through that route (stt-ondevice card, "Model sources").

## Invariants

- A file under `archives/` is only ever one that passed steps 8 and 9 of its run.
- `manifest.json` names only files that exist under `archives/`; it is replaced only by one rename.
- A failed run of an entry never changes the manifest's `models` or deletes a kept archive (only its
  own `fetching` item is added and removed); an item leaves `models` only when its own archive is gone or has another
  size, whether the run succeeds or fails.
- `fetching` names only downloads running in this process; it is emptied at process start and at the start of each run.
- No quality test: nothing decodes audio with a model.
- The manifest names at most two archives per archive name (`current`, `previous`).
- The module never writes outside `/var/lib/breaker/models` and `/tmp`.
- The log line carries no URL, path, header or exception text.

## Test Locations

- Unit (Kotlin): `server/modules/model-mirror/src/test/kotlin/`, created with the module's first code.
  Run: `./gradlew :server:modules:model-mirror:test`. Every test runs against a fake GitHub (an
  in-process HTTP server on the loopback address, or a scripted opener) and archives written in memory;
  no test reaches the internet.
- Contract: `tests/contract/test_model_mirror_contract.py`. Run:
  `python3 -m unittest discover -s tests/contract -t tests/contract -p test_model_mirror_contract.py`.
  It pins: the manifest member order and names in this card (with `fetching`) against the writer's
  constants; `MAX_PATH_LENGTH` against stt-ondevice `ExtractionProfiles`; that the module reads the
  release from `entry.release` and names no release tag of its own; that the module has no route and no
  published port in the compose file.
- Every run must report more than 0 tests. A mistyped path or pattern runs nothing and still prints OK.

## Test Requirement

Every test added or touched for this module must be proven to fail loudly: break the protected
behavior on purpose, confirm the test fails and says why, then restore the code. A test that only
ever passes proves nothing. This applies to every tier and invariant listed above, not only the ones
that seem fragile.

## How This Module Is Built

One engineer owns this module and delivers it as one pull request, working on one module at a time.
The owner does not write the module's code. The owner splits the work into sub-modules and has
sub-agents write each one, code and tests; coordinates them, checks every piece, and sends back
anything that is wrong until it is right; convenes a small council of sub-agents to advise on design,
risks and tests; and hands the finished, checked module to the reviewer as a single pull request.
The build is split as: the GitHub listing client, the asset choice and expected digest, the download, the archive check, the store with the manifest and the schedule, and the contract test.

This is how the project's own team builds modules. It is recommended for AI agents, not required: an
outside contributor may write the code themselves (`.github/CONTRIBUTING.md`).

## Known Gotchas

- GitHub publishes an asset `digest` only for some assets (the new Parakeet upload has one; `small`,
  `tiny`, `base`, `medium` and the keyword archive have none, measured 2026-12-24). For those the
  registry pin is the only expected digest, so if upstream ever re-uploads one of them without a
  digest, the mirror refuses it (`DIGEST_MISMATCH`) until a person re-pins the registry.
- Unauthenticated GitHub API calls are rate limited per address (the limit was not measured here). A
  run makes about 10 listing calls plus one download per changed archive; a 403 or 429 is
  `UPSTREAM_RATE_LIMITED` and the next day's run tries again.
- The redirect host of a release download is the one stt-ondevice measured; if GitHub moves it, every
  download fails closed with `DOWNLOAD_FAILED` until the set is updated.
- The container needs outbound https to `api.github.com` and `release-assets.githubusercontent.com`.
  The compose network `breaker` is not `internal` (the `networks` block of docker-compose.yml), so it has that;
  making the network internal later would stop the mirror.
- A first install has no models until the first run ends (2 minutes after start plus the download
  time, about 850 MB for the three archives). Before the first download starts the manifest is absent
  (404), so a phone takes GitHub; while a download runs the phone sees `fetching` and waits; an archive
  that failed and has no copy is in neither list, so a phone takes GitHub, and the mirror tries again
  after 1 hour.
- Disk: the manifest names at most two copies per archive name, about 1.7 GB for the three archives. An archive that no
  manifest names stays beside them until somebody deletes it (docs/06, "The model copies on your server"): up to about
  0.87 GB for each time a manifest is lost. It counts as used space for `NO_SPACE`.
- The volume is looked over at the start and before each run, so up to 24 hours can pass between two looks. In that time a
  phone can find the name of an archive that is gone.
- The previous copy of a lost one keeps its file and loses its name. It is used again when upstream goes back to it; else
  no manifest names it.
- A wrong archive on the volume is read again at every run while its upload cannot be downloaded (no space, no answer):
  only an upload that was downloaded and refused is remembered.
- Bytes that changed while the size stayed are not seen by a run; the phone's digest check refuses them.
- The manifest is read by phones through sync-api: a change of a member name or order is a change of
  the phone's decoder too (stt-ondevice `ModelManifestJson`).
