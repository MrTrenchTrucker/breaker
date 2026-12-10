"""Writes the user keyword model archive in the layout the phone installs, then checks it.

The layout: a tar inside bzip2, holding `user-kws/` and the four model files directly in it,
regular files only. The check mirrors the training service's ArchiveCheck (and so the phone's
rules); the service checks again before it publishes, and the phone checks again on install.
"""

import bz2
import os
import tarfile
import tempfile
from pathlib import Path

from . import phrases


class ArchiveError(Exception):
    """The archive could not be written, or would be refused by the phone."""


def _info(name, size):
    info = tarfile.TarInfo(name)
    info.size = size
    info.mode = 0o644
    info.uid = info.gid = 0
    info.uname = info.gname = ""
    info.mtime = 0
    info.type = tarfile.REGTYPE
    return info


def write(files, output):
    """Writes {file name: path} for the four model files to `output` (.tar.bz2), atomically.

    The archive is written next to `output` and renamed into place only once it passes
    `check`, so a refused archive never appears under the output name.
    """
    if sorted(files) != sorted(phrases.MODEL_FILES):
        raise ArchiveError("the archive needs exactly the four model files")
    output = Path(output)
    fd, tmp = tempfile.mkstemp(prefix=".partial-", dir=output.parent)
    os.fchmod(fd, 0o640)  # mkstemp makes 0600; the runner's group must be able to read the archive
    try:
        with os.fdopen(fd, "wb") as raw, bz2.BZ2File(raw, "wb") as packed, tarfile.open(
            fileobj=packed, mode="w", format=tarfile.USTAR_FORMAT
        ) as tar:
            folder = tarfile.TarInfo(phrases.ARCHIVE_FOLDER)
            folder.type = tarfile.DIRTYPE
            folder.mode = 0o755
            folder.mtime = 0
            tar.addfile(folder)
            for name in phrases.MODEL_FILES:
                path = Path(files[name])
                with open(path, "rb") as f:
                    tar.addfile(_info(f"{phrases.ARCHIVE_FOLDER}/{name}", os.fstat(f.fileno()).st_size), f)
        check(tmp)
        os.replace(tmp, output)
    except BaseException:
        try:
            os.unlink(tmp)
        except FileNotFoundError:
            pass
        raise


def _bad_name(name):
    if not name or len(name) > phrases.MAX_PATH_LENGTH or name.startswith("/"):
        return True
    parts = name.rstrip("/").split("/")
    return len(parts) > phrases.MAX_DEPTH or any(p in ("", ".", "..") for p in parts)


def check(path):
    """Raises ArchiveError unless the phone would install the archive at `path`."""
    size = os.path.getsize(path)
    if size == 0 or size > phrases.MAX_MODEL_BYTES:
        raise ArchiveError("the archive is empty or larger than the model cap")
    found = {}
    tokens_text = None
    stream_bytes = 0
    entries = 0
    try:
        with bz2.open(path, "rb") as packed, tarfile.open(fileobj=packed, mode="r|") as tar:
            for member in tar:
                entries += 1
                if entries > phrases.MAX_ENTRIES:
                    raise ArchiveError("the archive has too many entries")
                if _bad_name(member.name):
                    raise ArchiveError("an entry name is not one the phone accepts")
                if not (member.isreg() or member.isdir()):
                    raise ArchiveError("the archive holds a link or a special file")
                if member.size > phrases.MAX_ENTRY_BYTES:
                    raise ArchiveError("an entry is larger than the phone accepts")
                stream_bytes += member.size
                if stream_bytes > phrases.MAX_STREAM_BYTES:
                    raise ArchiveError("the archive unpacks to more than the phone accepts")
                parts = member.name.split("/")
                leaf = parts[-1]
                if member.isreg() and len(parts) == 2 and leaf in phrases.MODEL_FILES:
                    if member.size == 0:
                        raise ArchiveError(f"{leaf} is empty")
                    if leaf in found:
                        raise ArchiveError(f"{leaf} is in the archive twice")
                    found[leaf] = member.size
                    if leaf == phrases.TOKENS:
                        tokens_text = tar.extractfile(member).read().decode("utf-8", "replace")
    except (tarfile.TarError, OSError, EOFError) as e:
        raise ArchiveError("the archive cannot be read") from e
    missing = [n for n in phrases.MODEL_FILES if n not in found]
    if missing:
        raise ArchiveError("the archive is missing " + ", ".join(missing))
    if sum(found.values()) > phrases.MAX_WRITTEN_BYTES:
        raise ArchiveError("the four model files are larger than the phone writes")
    if not phrases.PHRASE_TOKENS <= phrases.tokens_of(tokens_text or ""):
        raise ArchiveError("tokens.txt does not hold every phrase token")
