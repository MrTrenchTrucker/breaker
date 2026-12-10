"""The trainer's pins (pins.toml): the base model files and the icefall recipe files.

Every file the trainer loads or imports from outside this package is named here with its
SHA-256 and byte size, and is checked before it is used (AGENTS.md rule 7: models are
untrusted). An empty or malformed pin is a refusal, never a skip: a pin that was not filled
in yet must not let an unchecked file through.
"""

import hashlib
import os
import re
import stat
import tomllib
from pathlib import Path, PurePosixPath

_SHA256 = re.compile(r"^[0-9a-f]{64}$")
_COMMIT = re.compile(r"^[0-9a-f]{40}$")
_CHUNK = 1 << 20


class PinError(Exception):
    """A pin is missing, malformed, or a file does not match it."""


class FilePin:
    __slots__ = ("name", "sha256", "size")

    def __init__(self, name, sha256, size):
        self.name = name
        self.sha256 = sha256
        self.size = size


class Pins:
    __slots__ = ("base_files", "icefall_commit", "icefall_files")

    def __init__(self, base_files, icefall_commit, icefall_files):
        self.base_files = base_files
        self.icefall_commit = icefall_commit
        self.icefall_files = icefall_files


def _relative(name, where):
    p = PurePosixPath(name)
    if not name or p.is_absolute() or any(part in ("", ".", "..") for part in name.split("/")):
        raise PinError(f"{where}: '{name}' is not a plain relative path")
    return name


def _file_pin(entry, where):
    if not isinstance(entry, dict):
        raise PinError(f"{where}: not a table")
    name = entry.get("path")
    sha = entry.get("sha256")
    size = entry.get("size")
    if not isinstance(name, str):
        raise PinError(f"{where}: no path")
    _relative(name, where)
    if not isinstance(sha, str) or not _SHA256.match(sha):
        raise PinError(f"{where}: {name} has no sha256 pin yet")
    if not isinstance(size, int) or isinstance(size, bool) or size <= 0:
        raise PinError(f"{where}: {name} has no byte size pin")
    return FilePin(name, sha, size)


def load(path):
    """Pins from a pins.toml, or PinError."""
    try:
        with open(path, "rb") as f:
            data = tomllib.load(f)
    except (OSError, tomllib.TOMLDecodeError) as e:
        raise PinError("pins.toml cannot be read") from e
    base = data.get("base_model", {}).get("files")
    ice = data.get("icefall", {})
    commit = ice.get("commit")
    if not isinstance(base, list) or not base:
        raise PinError("pins.toml: base_model.files is missing")
    if not isinstance(commit, str) or not _COMMIT.match(commit):
        raise PinError("pins.toml: icefall.commit is not a full commit id")
    files = ice.get("files")
    if not isinstance(files, list) or not files:
        raise PinError("pins.toml: icefall.files is missing")
    base_pins = [_file_pin(e, "base_model.files") for e in base]
    ice_pins = [_file_pin(e, "icefall.files") for e in files]
    for group in (base_pins, ice_pins):
        names = [p.name for p in group]
        if len(names) != len(set(names)):
            raise PinError("pins.toml names a file twice")
    return Pins(base_pins, commit, ice_pins)


def verify(root, pin):
    """The path of `pin` under `root` once its size and SHA-256 match, or PinError.

    The size is checked before any byte is read, and a link or special file is refused, so a
    swapped file is never hashed at length or followed out of `root`.
    """
    path = Path(root) / pin.name
    try:
        st = os.lstat(path)
    except OSError as e:
        raise PinError(f"{pin.name} is missing") from e
    if not stat.S_ISREG(st.st_mode):
        raise PinError(f"{pin.name} is not a regular file")
    for parent in PurePosixPath(pin.name).parents:
        if str(parent) != "." and os.path.islink(Path(root) / str(parent)):
            raise PinError(f"{pin.name} is reached through a link")
    if st.st_size != pin.size:
        raise PinError(f"{pin.name} is {st.st_size} bytes, the pin says {pin.size}")
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(_CHUNK)
            if not chunk:
                break
            digest.update(chunk)
    if digest.hexdigest() != pin.sha256:
        raise PinError(f"{pin.name} does not match its sha256 pin")
    return path


def verify_all(root, pins):
    """{name: path} for every pin under root, or PinError at the first mismatch."""
    return {p.name: verify(root, p) for p in pins}
