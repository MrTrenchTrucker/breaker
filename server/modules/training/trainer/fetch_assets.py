"""Fetches the trainer's pinned outside files for the image build: `fetch_assets.py <recipe-dir> <base-dir>`.

Run once at image build time, as root, before the venv is used by anything. Standard library
only. Everything it writes is named in pins.toml and checked there:
- each icefall recipe file, from raw.githubusercontent.com at the pinned commit, by size and
  SHA-256, into <recipe-dir>/<path>;
- the base model archive, by its size and SHA-256, then only the files pins.toml names are
  taken out of it (regular files, nothing else), into <base-dir>/<path>, and checked by their
  own pins.

A download is never read past its pinned size, and a file is never overwritten. Any mismatch
exits non-zero, so the image build fails instead of shipping an unchecked file. The
trainer checks every one of these files again before each run (breaker_trainer.pins).
"""

import hashlib
import io
import os
import sys
import tarfile
import tomllib
import urllib.request
from pathlib import Path, PurePosixPath

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

from breaker_trainer import pins  # noqa: E402

RAW = "https://raw.githubusercontent.com"
CHUNK = 1 << 20
TIMEOUT_S = 120


class FetchError(Exception):
    pass


def http_get(url, limit):
    """The body of `url`, refusing anything over `limit` bytes. Only https."""
    if not url.startswith("https://"):
        raise FetchError("only https downloads are allowed")
    with urllib.request.urlopen(url, timeout=TIMEOUT_S) as r:
        out = io.BytesIO()
        while True:
            chunk = r.read(CHUNK)
            if not chunk:
                break
            out.write(chunk)
            if out.tell() > limit:
                raise FetchError("a download is larger than its pin")
        return out.getvalue()


def _checked(data, size, sha256, what):
    if len(data) != size:
        raise FetchError(f"{what} is {len(data)} bytes, the pin says {size}")
    if hashlib.sha256(data).hexdigest() != sha256:
        raise FetchError(f"{what} does not match its sha256 pin")
    return data


def _write(root, rel, data):
    path = Path(root) / rel
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "xb") as f:  # never overwrite, never follow a planted file
        f.write(data)


def recipe_url(icefall, entry):
    upstream = entry.get("from") or f"{icefall['upstream_folder']}/{PurePosixPath(entry['path']).name}"
    repo = icefall["repository"].removeprefix("https://github.com/")
    return f"{RAW}/{repo}/{icefall['commit']}/{upstream}"


def fetch(pins_path, recipe_dir, base_dir, get=http_get):
    """Fetches and checks every pinned file; raises FetchError or pins.PinError."""
    pinned = pins.load(pins_path)  # refuses empty or malformed pins first
    with open(pins_path, "rb") as f:
        data = tomllib.load(f)
    icefall, base = data["icefall"], data["base_model"]

    for entry, pin in zip(icefall["files"], pinned.icefall_files):
        body = _checked(get(recipe_url(icefall, entry), pin.size), pin.size, pin.sha256, pin.name)
        _write(recipe_dir, pin.name, body)

    size, sha = base.get("archive_size"), base.get("archive_sha256", "")
    if not isinstance(size, int) or len(sha) != 64:
        raise FetchError("the base model archive has no size or sha256 pin")
    archive = _checked(get(base["url"], size), size, sha, "the base model archive")
    wanted = {e["from"]: p for e, p in zip(base["files"], pinned.base_files)}
    found = {}
    with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as tar:
        for member in tar:
            parts = member.name.split("/")
            inner = "/".join(parts[1:])  # the archive holds one top folder
            if inner not in wanted:
                continue
            if not member.isreg() or inner in found:
                raise FetchError(f"{inner} in the base model archive is not one regular file")
            pin = wanted[inner]
            found[inner] = _checked(tar.extractfile(member).read(pin.size + 1), pin.size, pin.sha256, pin.name)
    missing = sorted(set(wanted) - set(found))
    if missing:
        raise FetchError("the base model archive lacks " + ", ".join(missing))
    for inner, body in found.items():
        _write(base_dir, wanted[inner].name, body)

    pins.verify_all(recipe_dir, pinned.icefall_files)
    pins.verify_all(base_dir, pinned.base_files)


def main(argv):
    if len(argv) != 3:
        print("usage: fetch_assets.py <recipe-dir> <base-dir>", file=sys.stderr)
        return 2
    try:
        fetch(HERE / "pins.toml", argv[1], argv[2])
    except (FetchError, pins.PinError, OSError, tarfile.TarError) as e:
        print(f"fetch_assets: refused: {e}", file=sys.stderr)
        return 1
    print("fetch_assets: every pinned file fetched and checked", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
