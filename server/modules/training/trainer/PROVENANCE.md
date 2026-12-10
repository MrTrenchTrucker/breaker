# Trainer dependency and asset provenance

This card records where the trainer's pinned dependencies and outside assets come from, and the
two upstream defects that are known and cannot be fixed here. It exists so the trainer take-over
(#755, #757) can link to one factual source instead of re-deriving the stack. The security and
licensing conclusions are the maintainers' on-wheel security and licensing review, 2026-12-10;
they are reported here as that review's findings, not as this card's own measurements.

## Method

Everything below marked "verified" was checked against the files below, by their sha256,
read-only, with no build, no install and no execution of any wheel; the same bytes are on `main`. The two files that matter were
re-read rather than taken on trust:

- `requirements.txt` — sha256 `8cff21ba1ca59d091ed7a65d40381ef528ca3e56cc3ddac02cf91e3e10bb68e9` (verified).
- `fetch_assets.py` — sha256 `25f4797a8d1ac05c0df022ea228159792c799ebd2428a0ce2cd59d056d98de7c`, 127 lines (verified).

This pin set is unchanged across the trainer take-over pull requests (#755, #757); the later pull
request adds the asset fetcher (`fetch_assets.py`) and the training image on top of it.

## The pinned stack (verified)

- `requirements.txt` pins 35 packages and every one carries its own `sha256` hash.
- The stack is installed with `--require-hashes --no-deps`, so pip refuses any artifact whose bytes
  do not match a pinned hash, and it will not pull an unpinned transitive dependency.
- Target runtime: CPython 3.14, linux x86_64, CPU only. No GPU wheel is in the pin set.
- `torch` is `2.15.0+cpu`, taken from the official PyTorch CPU index; its byte hash is that index's.
- `k2` is a development wheel, taken from the wheel store that k2's own official CPU index links to.
  The maintainers' review passed it on security and licensing: it is Apache-2.0 and ships its LICENSE
  byte-identical to upstream. The only other compiled code is the header-only `ska_ordered`
  collection inside it (Boost-1.0), which arrives through PyTorch's own header; it is not MIT and no
  notice is owed by this wheel.

## Asset pinning (verified, with one honest caveat)

- `pins.toml` pins the trainer's outside files by byte size and sha256, and the trainer refuses to
  start until every pin is filled — an empty hash is a refusal, not a warning.
- The base model asset is UNVERIFIED-BY-UPSTREAM, by design. That release predates GitHub asset
  digests and publishes no checksum, so the file pins the size (read from the GitHub API) and a
  sha256 taken from the first download instead. This is recorded as UNVERIFIED, never as clean.

## Known gotchas (from the maintainers' on-wheel review)

These two defects are upstream properties of the pinned `k2` development wheel. They are recorded
so no one mistakes them for local breakage or tries to "fix" them here.

- **The wheel's RECORD does not verify.** 37 of the wheel's 38 recorded members match their hashes;
  the compiled extension module `_k2` does not. pip never verifies RECORD, so the gap cannot be
  caught at install time. It is not fixable here.
- **The wheel is not reproducible from upstream master.** It embeds the build commit it was compiled
  from, and that commit exists upstream but sits on no branch, has no pull request, and is absent from
  a full clone of master. The nearest reproducible build is the previous day's wheel, which is not the
  one this pin set names. Anyone trying to rebuild this exact wheel from upstream master will not get
  it.

## Mirrors (from the maintainers' review)

Every library in the pin set is also pulled to a mirror the project maintains, refreshed on a 24h
interval, including the two largest artifacts (torch and onnxruntime). A vanished upstream therefore
does not break the build; the mirror supplies the same bytes.

## What this card does not claim

It does not claim the `k2` wheel is reproducible, that the base model asset is upstream-verified, or
that the RECORD gap is fixed. Those are the known limits above, stated plainly so the take-over can
plan around them.
