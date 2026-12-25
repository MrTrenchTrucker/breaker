# ADR-068: Phones download speech and keyword models from the owner's own server when one is set, else from GitHub by archive name; the server checks upstream once a day

**Status:** accepted, amended 2026-12-24 (owner's later answers: no sign-in for model downloads, a phone works with or without a server; decisions 1 and 6 replaced, see the Amendment)
**Date:** 2026-12-24
**Approved by:** the owner (typed 2026-12-24: "How do we fix that deterministic? If it has movement on their end and getting better then I want it but we need to make this part painless." and "The server should not have to test the new parakeet model every time thst is too much un expected overhead it should just assume it's better. That's up to the parakeet team to maintain but it should check once a day and have it ready for the phone.").

## Context

Measured 2026-12-24 at main 5beb3222:

- `shared/modules/model-registry` pins every model to one GitHub release asset id of k2-fsa/sherpa-onnx plus a sha256 and a size (`ModelRegistry.kt`, e.g. PARAKEET: asset 877710225, sha256 a2bc5086..., 488251891 bytes).
- Upstream re-uploaded `sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2` on 2026-12-24 15:10Z as asset 935169431 with different bytes (488343609 bytes, GitHub digest sha256:daf34ca3...). The pinned asset answers 404. The app could not download Parakeet: the owner's third such failure.
- A new link alone would still fail the pinned sha256: the bytes changed.

## Decision

1. ~~Phones download every model (speech and keyword) ONLY from the owner's Breaker server, never from GitHub.~~ REPLACED by the Amendment 2026-12-24 (A2: two sources).
2. A new server part (`server_model_mirror`) checks the upstream release once a day BY ARCHIVE NAME (the archive names the registry already holds), downloads a changed archive, checks its integrity (GitHub's published sha256 digest of the asset, and that it unpacks with the files the registry names, inside the registry's limits), and keeps the verified copy with a manifest (archive name, sha256, size, upstream date). The server serves the copy and the manifest to phones (with no sign-in since the Amendment, A1).
3. No quality test of a new upstream model (owner's ruling): a model that passes the integrity check is assumed better and is ready for phones at once.
4. A failed check keeps the copy the server already has and logs one plain line. The phone's integrity check uses the sha256 in the server's manifest.
5. Where GitHub publishes no sha256 digest for an asset (measured 2026-12-24: true for five of the six registry archives, all uploaded before GitHub added digests; the new Parakeet upload has one), the server accepts only the bytes the registry already pins (sha256 + size). A newer upload carries GitHub's digest and is taken automatically. (the project leader's ruling on the design, within the owner's intent: no quality test, no human step.)
6. ~~The server serves the copies from sync-api (`GET /v1/models/manifest.json`, `GET /v1/models/files/{sha256}`) to any caller sync-api authenticates; models already installed on a phone keep loading under the pin they were installed with.~~ REPLACED by the Amendment 2026-12-24 (A1: no token, a per-address rate limit; A4: the loader trusts the install stamp).
7. The first copy of each hosted model (`small`, `parakeet`, the keyword model) is fetched by the same job at the first start of the stack, so a fresh install needs no manual step. (Amendment A2: until the server has a copy, a phone takes the model from GitHub.)

## Consequences

- An upstream re-upload can no longer break a phone; it changes what the server has ready the next day.
- The owner's server needs outbound access to github.com for the daily check (it already fetches images and updates).
- For a new download the phone checks the server's manifest, not the registry pin. The registry keeps the archive names, file lists and limits; its sha256 and size stay binding for models installed before this change and as the server's expectation when GitHub gives no digest (decision 5); its url and asset id become provenance only.
- ARCHITECTURE.md, the registry card, the on-device speech card, the app card (android/app), the sync-api card, the model-mirror card, the website card and the deploy card change in the same work.

## Rules out

- ~~Phones fetching models from GitHub or any third party.~~ Replaced by the Amendment: a phone fetches from GitHub (k2-fsa/sherpa-onnx, by archive name, checked against GitHub's published digest) when no server is set or the server does not answer; never from any other third party.
- A quality or accuracy test run by the server before a new model is used.

## Amendment 2026-12-24 (owner's later answers)

**Source.** The owner, typed 2026-12-24: "Yes model downloads working without Sign in by design is how it currently works
just to get the user going with or without a server." His answers the same day: a fresh phone's first-time setup must
stay painless (he leans against adding a server-address step); when the server gets a newer speech model, no prompt and
no automatic update on the phone, the existing Check for updates covers it; the copy installed on a phone must keep
working when the server moves on. The project leader's rulings A1 to A10 below put that into the design. Decisions 1 and
6 above are replaced; decisions 2, 3, 4, 5 and 7 stay, and the mirror itself (the daily check by archive name, integrity
only, no quality test, the decision 5 no-digest rule) is unchanged.

- **A1. Public model routes.** `GET /v1/models/manifest.json` and `GET /v1/models/files/{sha256}` on sync-api answer
  WITHOUT a token. Each is rate limited per client address (the address rule of the existing limits, behind the trusted
  proxy): route `models-manifest` 30 per address and 600 from all addresses together, route `models-file` 6 per address
  and 60 together, in the existing fixed 60 second window; past it 429 with `Retry-After` (whole seconds, 1 to 60) and
  the existing fixed body `{"error":"rate_limited","message":"Too many requests."}`; under the existing admin switch.
- **A2. Two sources on the phone, one resolved pin.** Every download first resolves a
  `ResolvedPin(url, sha256, sizeBytes, source)` with `source` `SERVER` or `GITHUB`, and the installer, the fetcher's
  cap and the integrity check use that pin. A server address is set (saved in Settings, or seeded once from the APK,
  A3): the server's manifest. No address: GitHub. GitHub means ONE call,
  `GET https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/<release>` (a new registry field `release`) read
  with a 2 MiB byte cap, the asset whose `name` equals the entry's `archive_name`, and GitHub's published digest of
  that asset. When GitHub gives no digest, only the known asset is accepted (the same asset id AND size as the registry
  pin, with the registry sha256); any other is refused with "GitHub gives no checksum for this file, so Breaker won't
  install it". An asset larger than the registry size x 5/4 is refused. The server does not answer, answers 404 (too
  old, or it has no copy and no download running), or answers 5xx: GitHub the same way, with one line naming the source.
  The server says the model is `fetching` (a download is running now): the phone waits and never falls back. The
  allowed hosts stay `api.github.com` and `release-assets.githubusercontent.com`, plus the configured server. GitHub
  answers 403 or 429 with `X-RateLimit-Remaining: 0`: "GitHub is busy. Try again in N minutes." (N from
  `X-RateLimit-Reset`), and the partial download is kept for resume.
- **A3. The served APK carries its server's address.** When the server stamps its update keys into the APK it serves,
  it also stamps its own phone address as a second stored asset, `assets/server_address.txt`, before signing (no
  address for a loopback or wildcard bind; stamped and signed again when `BREAKER_PUBLIC_URL` changes). The app seeds its
  server address list from that asset ONCE, at its first start, only when the list is empty; a saved address always
  wins; with no asset the first run keeps today's "Add your server in Settings" with Later.
- **A4. The installed copy keeps working.** The loader trusts the install stamp's own archive digest (written after a
  verified install) instead of the registry pin; the registry pin is used only when there is no stamp (installs from
  older app versions). A pin change never deletes an installed model.
- **A5. No automatic model update and no prompt.** Check for updates (About) also offers a newer copy on the server;
  the keyword model takes the same path as the speech model.
- **A6.** The keyword model's file names and limits move from the app's code into the registry, so the name lookup and
  the unpack check work the same for every model.
- **A7. Unpack limits with headroom:** each limit at least 20% above the largest measured entry or total of the current
  archive (measured from the three archives, sha256 verified): `parakeet` `limit_entry_bytes` 805,306,368 (768 MiB),
  `limit_written_bytes` and `limit_stream_bytes` 855,638,016 (816 MiB); `small` `limit_entry_bytes` 335,544,320
  (320 MiB). Every other limit already has that headroom and stays.
- **A8. An update never leaves no model.** The new copy is downloaded, verified, unpacked and stamped beside the old
  one; the old copy stays usable until then; the swap is two renames, and a crash between them is healed at the next
  load or install (stt-ondevice card).
- **A9. The model page names the source:** "From your server" or "From GitHub (k2-fsa/sherpa-onnx)"; after a fall back:
  "Your server didn't answer, so the model came from GitHub (k2-fsa/sherpa-onnx)."
- **A10. Out of scope:** signing the model manifest, an admin "go back" button, a GitHub token for the server.

Also ruled with the amendment (the project leader, from the measured design review): `fetching` in the manifest means a
download is running now; the mirror tries again 1 hour after a run while any mirrored model has no copy, else 24 hours.

**Consequences of the amendment.** The manifest and the archives are public data on the server's address, bounded by
the rate limit. Without a server a phone trusts GitHub's published digest for the bytes (who uploaded them is upstream's
matter, as for the server), and for an asset without a digest only the bytes the registry pins. The keyword model and
every speech model follow one path. The registry's `url` stays provenance; `asset_id`, `sha256` and `size_bytes` keep
binding for the no-digest rule and for installs without a stamp.
After Update model the old copy is removed once the new one is whole and verified; if an upstream file passes the checks but the engine cannot open it, the model is gone until the next good upload.

Amended 2026-12-24: the line after a fall back reads
"Your server could not give this model, so it came from GitHub (k2-fsa/sherpa-onnx)."
It is shown when the server cannot be reached, answers with a server error (5xx), is too old for the route or has no copy yet.
