#!/usr/bin/env python3
"""fetch-release-apk.py - the download and zip steps of fetch-release-apk.sh.

    fetch-release-apk.py keys    --keys FILE
    fetch-release-apk.py fetch   --url URL --name NAME --apk OUT --sums OUT
                                 [--max-bytes N] [--seconds N]
    fetch-release-apk.py probe   --url URL --name NAME [--seconds N]
    fetch-release-apk.py stamp   --apk FILE --keys FILE [--address URL]
    fetch-release-apk.py compare --before FILE --after FILE

keys     the key list is one the app reads: at least one key, and every line that is not
         blank and not a comment is canonical base64 of 32 bytes.
fetch    downloads URL/SHA256SUMS and URL/NAME and checks the SHA-256 of NAME.
probe    asks for the same two files and reads neither.
stamp    refuses an APK that is stamped, signed, or holds a name twice, then writes the
         key list into it as the stored entry assets/update_keys.txt and, with --address,
         the address of this server as assets/server_address.txt. They go where the list
         of entries begins and that list is written again after them, so every other entry
         keeps its bytes and its place. The address is http or https, a host and an
         optional port, at most 255 bytes; any other value is a usage error.
compare  AFTER holds the same entries as BEFORE, in the same order, with the same method,
         flags and bytes, and every stored entry sits on its place.

Exit: 0 ok, 1 refused (a set reason on stderr, no input echoed), 2 usage error, 4 the
release or one of its two files is not there. Nothing is deleted. Only the standard library.
"""
import argparse
import base64
import collections
import hashlib
import http.client
import os
import re
import signal
import struct
import sys
import urllib.error
import urllib.parse
import urllib.request
import zlib

ME = "fetch-release-apk.sh"
ASSETS = (b"assets/update_keys.txt", b"assets/server_address.txt")
HELD = ("the APK holds an update key list", "the APK holds a server address")
MAX_ADDRESS = 255  # the app reads at most 256 bytes
# The form of deploy_public_url_base in deploy-common.sh.
ADDRESS = re.compile(r"https?://(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*)(:([0-9]{1,5}))?")
MAX_APK = 268435456  # the most the app downloads
MAX_SMALL = 65536
SECONDS = 900
STALL_SECONDS = 30
CHUNK = 65536
PAGE = 4096
LARGE_PAGE = 16384
SUMS_LINE = re.compile(r"([0-9a-f]{64})  ([!-~]+)")
SIGNATURE_NAME = re.compile(rb"META-INF/[^/]*\.(RSA|DSA|EC|SF)", re.IGNORECASE)
BLOCK_MAGIC = b"APK Sig Block 42"
NOT_A_ZIP = "the APK is not a readable zip archive"
DIFFERS = "the aligned APK does not match the stamped APK"

Entry = collections.namedtuple("Entry", "method crc size digest flags start")
Archive = collections.namedtuple("Archive", "entries listing listing_start comment signed")


class Refused(Exception):
    def __init__(self, reason, code=1):
        super().__init__(reason)
        self.code = code


class TookLong(Exception):
    pass


# ---- the key list ---------------------------------------------------------
def read_keys(path):
    """The bytes of the key file, when the app's reader takes at least one key from them."""
    bad = Refused("the key file is not a list of update keys")
    with open(path, "rb") as fh:
        data = fh.read(MAX_SMALL + 1)
    if len(data) > MAX_SMALL:
        raise bad
    try:
        lines = [line.strip(" \t\r\v\f") for line in data.decode("utf-8").split("\n")]
        keys = [line for line in lines if line and not line.startswith("#")]
        for line in keys:
            key = base64.b64decode(line.encode("ascii"), validate=True)
            if len(key) != 32 or base64.b64encode(key).decode("ascii") != line:
                raise bad
    except ValueError:
        raise bad from None
    if not keys:
        raise bad
    return data


def address_bytes(text):
    """The address as it goes into the APK: ASCII, no line end."""
    match = ADDRESS.fullmatch(text)
    port = match and match.group(4)
    if match is None or len(text) > MAX_ADDRESS or (port and not 0 < int(port) <= 65535):
        raise Refused("the server address is not a plain http or https address", 2)
    return text.encode("ascii")


# ---- the download ---------------------------------------------------------
class SafeRedirect(urllib.request.HTTPRedirectHandler):
    """Follows a redirect to https, or from http to the same host and port."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        here = urllib.parse.urlsplit(req.full_url)
        there = urllib.parse.urlsplit(newurl)
        same = here.scheme == there.scheme == "http" and here.netloc == there.netloc
        if there.scheme != "https" and not same:
            raise Refused("the download leads to an address that is not allowed")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def download(url, path, limit):
    """Writes the body of url to path, a new file, and returns its SHA-256."""
    digest = hashlib.sha256()
    total = 0
    opener = urllib.request.build_opener(SafeRedirect)
    with opener.open(url, timeout=STALL_SECONDS) as answer:
        length = answer.headers.get("Content-Length")
        wanted = int(length) if length is not None else None
        if wanted is not None and wanted > limit:
            raise Refused("the download is too large")
        with open(path, "xb") as out:
            while True:
                chunk = answer.read1(CHUNK)
                if not chunk:
                    break
                total += len(chunk)
                if total > limit:
                    raise Refused("the download is too large")
                digest.update(chunk)
                out.write(chunk)
    if wanted is not None and total != wanted:
        raise Refused("the download failed")
    return digest.hexdigest()


def wanted_digest(path, name):
    with open(path, "rb") as fh:
        text = fh.read().decode("ascii", "replace")
    found = []
    for line in text.splitlines():
        match = SUMS_LINE.fullmatch(line)
        if match is None:
            raise Refused("SHA256SUMS is not a list of checksums")
        if match.group(2) == name:
            found.append(match.group(1))
    if not found:
        raise Refused("no checksum line for the release file")
    if len(found) > 1:
        raise Refused("more than one checksum line for the release file")
    return found[0]


def fetch(args):
    def ring(signum, frame):
        raise TookLong()

    signal.signal(signal.SIGALRM, ring)
    signal.alarm(args.seconds)
    try:
        if args.step == "probe":
            for name in ("SHA256SUMS", args.name):
                with urllib.request.build_opener(SafeRedirect).open(args.url + "/" + name, timeout=STALL_SECONDS):
                    pass
            return
        download(args.url + "/SHA256SUMS", args.sums, MAX_SMALL)
        digest = download(args.url + "/" + args.name, args.apk, args.max_bytes)
    except urllib.error.HTTPError as err:
        if err.code == 404:
            raise Refused("the release or one of its two files is not there", 4) from None
        if 300 <= err.code < 400:
            raise Refused("the download leads to an address that is not allowed") from None
        raise Refused("the download failed") from None
    except (TookLong, TimeoutError):
        raise Refused("the download took too long") from None
    except (OSError, ValueError, http.client.HTTPException) as err:
        if isinstance(getattr(err, "reason", None), TimeoutError):
            raise Refused("the download took too long") from None
        raise Refused("the download failed") from None
    finally:
        signal.alarm(0)
    if digest != wanted_digest(args.sums, args.name):
        raise Refused("the checksum does not match")


# ---- the zip archive ------------------------------------------------------
def read_at(fh, start, size):
    fh.seek(start)
    data = fh.read(size)
    if len(data) != size:
        raise Refused(NOT_A_ZIP)
    return data


def digest_at(fh, start, size):
    digest = hashlib.sha256()
    fh.seek(start)
    while size:
        chunk = fh.read(min(size, CHUNK))
        if not chunk:
            raise Refused(NOT_A_ZIP)
        digest.update(chunk)
        size -= len(chunk)
    return digest.digest()


def read_archive(path):
    """Every entry of the zip at path. A zip64 file, or one with bytes before or after it, is refused."""
    bad = Refused(NOT_A_ZIP)
    with open(path, "rb") as fh:
        size = os.fstat(fh.fileno()).st_size
        if size < 22 or read_at(fh, 0, 4) != b"PK\x03\x04":
            raise bad
        tail_size = min(size, 22 + 65535)
        tail = read_at(fh, size - tail_size, tail_size)
        end = tail.rfind(b"PK\x05\x06")
        if end < 0 or len(tail) - end < 22:
            raise bad
        disk, disk2, here, count, listing_size, listing_start, comment_size = struct.unpack(
            "<4H2LH", tail[end + 4:end + 22])
        comment = tail[end + 22:]
        end_at = size - tail_size + end
        if (disk or disk2 or here != count or count >= 0xFFFE or len(comment) != comment_size
                or listing_start + listing_size != end_at):
            raise bad
        listing = read_at(fh, listing_start, listing_size)
        signed = listing_start >= 16 and read_at(fh, listing_start - 16, 16) == BLOCK_MAGIC
        entries = {}
        spans = []
        at = 0
        for _ in range(count):
            if listing[at:at + 4] != b"PK\x01\x02" or len(listing) < at + 46:
                raise bad
            flags, method = struct.unpack("<2H", listing[at + 8:at + 12])
            crc, packed, full, name_size, extra_size, note_size = struct.unpack("<3L3H", listing[at + 16:at + 34])
            header = struct.unpack("<L", listing[at + 42:at + 46])[0]
            name = listing[at + 46:at + 46 + name_size]
            at += 46 + name_size + extra_size + note_size
            local = read_at(fh, header, 30)
            local_name_size, local_extra_size = struct.unpack("<2H", local[26:30])
            start = header + 30 + local_name_size + local_extra_size
            if (flags & 1 or local[:4] != b"PK\x03\x04" or struct.unpack("<H", local[8:10])[0] != method
                    or read_at(fh, header + 30, local_name_size) != name or start + packed > listing_start
                    or (method == 0 and packed != full)):
                raise bad
            if name in entries:
                raise Refused("the APK holds one name twice")
            spans.append((header, start + packed))
            entries[name] = Entry(method, crc, full, digest_at(fh, start, packed), flags, start)
        spans.sort()
        if at != len(listing) or any(one[1] > two[0] for one, two in zip(spans, spans[1:])):
            raise bad
    return Archive(entries, listing, listing_start, comment, signed)


def all_in_place(entries):
    """Stored entries sit on 4 bytes, and stored .so files on a page."""
    return all(entry.start % (PAGE if name.endswith(b".so") else 4) == 0
               for name, entry in entries.items() if entry.method == 0)


def same_content(before, after):
    return list(before) == list(after) and all(before[n][:5] == after[n][:5] for n in before)


def stamp(args):
    wanted = [(ASSETS[0], read_keys(args.keys))]
    if args.address is not None:
        wanted.append((ASSETS[1], address_bytes(args.address)))
    plain = read_archive(args.apk)
    for name, reason in zip(ASSETS, HELD):
        if name in plain.entries:
            raise Refused(reason)
    if plain.signed or any(SIGNATURE_NAME.fullmatch(name) for name in plain.entries):
        raise Refused("the APK is signed")
    if not all_in_place(plain.entries):
        raise Refused("a stored entry of the APK is not aligned")
    body = b""
    listing = plain.listing
    for name, data in wanted:
        at = plain.listing_start + len(body)
        pad = -(at + 30 + len(name)) % 4
        # version 1.0, no flags, stored, 1980-01-01 00:00
        common = struct.pack("<5H3LH", 10, 0, 0, 0, 0x21, zlib.crc32(data), len(data), len(data), len(name))
        body += b"PK\x03\x04" + common + struct.pack("<H", pad) + name + b"\0" * pad + data
        listing += (b"PK\x01\x02" + struct.pack("<H", 10) + common
                    + struct.pack("<4H2L", 0, 0, 0, 0, 0, at) + name)
    listing_start = plain.listing_start + len(body)
    count = len(plain.entries) + len(wanted)
    if listing_start + len(listing) >= 0xFFFFFFFF:
        raise Refused(NOT_A_ZIP)
    with open(args.apk, "r+b") as fh:
        fh.seek(plain.listing_start)
        fh.write(body + listing + b"PK\x05\x06"
                 + struct.pack("<4H2LH", 0, 0, count, count, len(listing), listing_start, len(plain.comment))
                 + plain.comment)
    # the file on disk, read again: the same entries on the same places, and what was added
    new = read_archive(args.apk).entries
    added = [(new.pop(name, None), hashlib.sha256(data).digest()) for name, data in wanted]
    if new != plain.entries or any(entry is None or entry.start % 4 or entry.digest != digest
                                   for entry, digest in added):
        raise Refused("the key list or the server address could not be put into the APK")


def compare(args):
    before = read_archive(args.before).entries
    try:
        after = read_archive(args.after).entries
    except Refused:
        raise Refused(DIFFERS) from None
    if not same_content(before, after) or not all_in_place(after):
        raise Refused(DIFFERS)
    for name, entry in before.items():
        if (name.endswith(b".so") and entry.method == 0
                and entry.start % LARGE_PAGE == 0 and after[name].start % LARGE_PAGE):
            raise Refused(DIFFERS)


def parse(argv):
    parser = argparse.ArgumentParser(prog="fetch-release-apk.py", allow_abbrev=False)
    steps = parser.add_subparsers(dest="step", required=True)
    for step, names in (("keys", ["keys"]), ("fetch", ["url", "name", "apk", "sums"]),
                        ("probe", ["url", "name"]),
                        ("stamp", ["apk", "keys"]), ("compare", ["before", "after"])):
        sub = steps.add_parser(step, allow_abbrev=False)
        for name in names:
            sub.add_argument("--" + name, required=True)
        if step == "stamp":
            sub.add_argument("--address")
        if step == "fetch":
            sub.add_argument("--max-bytes", type=int, default=MAX_APK)
        if step in ("fetch", "probe"):
            sub.add_argument("--seconds", type=int, default=SECONDS)
    return parser.parse_args(argv)


def main(argv):
    args = parse(argv)
    work = {"keys": lambda a: read_keys(a.keys), "fetch": fetch, "probe": fetch, "stamp": stamp, "compare": compare}
    try:
        work[args.step](args)
    except Refused as err:
        print("%s: refused: %s" % (ME, err), file=sys.stderr)
        return err.code
    except Exception:
        print("%s: refused: a file could not be read or written" % ME, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
