"""Archive verdict parity: archive.check must refuse exactly the archives the phone refuses.

The shared case file lists each archive by its spec. The spec is written out here as a bzip2 tar
(the same meaning as the Kotlin builder in ArchiveParityTest.kt), and archive.check must give the
phone's verdict on it. Reasons are not compared: the server gives its own refusal reasons.

Gaps the test has traced are named in KNOWN_SERVER_GAPS. A gap that starts to agree with the
phone fails the test, and so does any new disagreement, so the list cannot go stale quietly.

The token table this test writes numbers the trainer's phrase tokens in sorted order. The Kotlin test's
fixture helper numbers the same token set in the iteration order of its own set, so the two tables
differ in bytes. The token set is the same and the verdicts agree; the verdict is what this test compares.

Run: python3 -B -m unittest discover -s tests/unit/server/training -p test_trainer_archive_parity.py
"""

import bz2
import json
import re
import tarfile
import tempfile
import unittest
from pathlib import Path

import trainer_support as ts
from breaker_trainer import archive, phrases

CASES_FILE = (
    ts.REPO_ROOT / "server" / "modules" / "training" / "src" / "test" / "resources"
    / "archive_parity_cases.json"
)
KOTLIN_CHECK = (
    ts.REPO_ROOT / "server" / "modules" / "training" / "src" / "main" / "kotlin"
    / "dev" / "breaker" / "server" / "training" / "model" / "ArchiveCheck.kt"
)
CASE_COUNT = 34
REFUSED_COUNT = 30
BLOCK = 512
NAME_FIELD = 100
FLAGS = {"file": "0", "dir": "5", "symlink": "2", "hardlink": "1"}
TOKEN_TABLE = "".join(f"{t} {i}\n" for i, t in enumerate(sorted(phrases.PHRASE_TOKENS)))
CARD = "training module card: server/modules/training/AGENTS.md (Invariants, phone rules)"

# Cases where archive.check's verdict differs from the phone's, with the difference in plain words.
# Only one remains: a known difference that is recorded and kept, not changed. Every other case must agree.
KNOWN_SERVER_GAPS = {
    "leading ./ is accepted": (
        "known difference, kept as it is: the server refuses the . segment of a leading ./ in _bad_name; "
        "were that rule gone, the model files would still fail the one-folder-deep condition in check "
        "(their path has three parts, not two), so the archive would still be refused as missing a file; "
        "the phone drops one leading ./ before its own name check and takes the name"
    ),
}


def load_cases():
    return json.loads(CASES_FILE.read_text(encoding="utf-8"))


def _octal(value, width):
    return format(value, "o").zfill(width).encode("ascii")


def _padded(data):
    return data + b"\0" * ((-len(data)) % BLOCK)


def _header(name, link, flag, size, corrupt=False):
    """One 512-byte ustar header; the checksum is over the block with its own field as spaces."""
    h = bytearray(BLOCK)

    def put(at, raw, width):
        raw = raw[:width]
        h[at:at + len(raw)] = raw

    put(0, name, NAME_FIELD)
    put(100, b"0000644", 7)
    put(108, b"0000000", 7)
    put(116, b"0000000", 7)
    put(124, _octal(size, 11), 11)
    put(136, b"0" * 11, 11)
    h[148:156] = b" " * 8
    h[156] = ord(flag)
    put(157, link, NAME_FIELD)
    put(257, b"ustar", 5)
    put(263, b"00", 2)
    total = sum(h) + (1 if corrupt else 0)
    put(148, _octal(total, 6), 6)
    h[154] = 0
    h[155] = ord(" ")
    return bytes(h)


def _entry_data(entry):
    if entry.get("size_bytes") is not None:
        return bytes(entry["size_bytes"])
    content = entry.get("content")
    if content == "@phrase_tokens":
        return TOKEN_TABLE.encode("utf-8")
    return (content or "").encode("utf-8")


def _entry_bytes(entry, corrupt=False):
    path = entry["path"] + "a" * entry.get("path_pad", 0) + entry.get("path_suffix", "")
    kind = entry["type"]
    flag = entry["typeflag"] if kind == "other" else FLAGS[kind]
    data = _entry_data(entry)
    raw = path.encode("utf-8")
    out = b""
    if len(raw) > NAME_FIELD:
        # A GNU long-name record carries the whole name when it is longer than the header field.
        payload = raw + b"\0"
        out += _header(b"././@LongLink", b"", "L", len(payload)) + _padded(payload)
    link = entry.get("link", "").encode("utf-8")
    return out + _header(raw, link, flag, len(data), corrupt) + _padded(data)


def materialise(spec):
    """The archive bytes a case spec describes, built the same way as the Kotlin builder."""
    if "raw" in spec:
        return spec["raw"].encode("utf-8")
    tar = bytearray()
    for index, entry in enumerate(spec["entries"]):
        tar += _entry_bytes(entry, corrupt=bool(spec.get("corrupt_checksum")) and index == 0)
    for n in range(spec.get("extra_files", 0)):
        tar += _entry_bytes({"path": f"user-kws/extra{n}", "type": "file", "content": "x"})
    tar += bytes(2 * BLOCK)
    stream = bz2.compress(bytes(tar))
    trailing = spec.get("trailing")
    if trailing == "junk_bytes":
        stream += b"junk"
    elif trailing == "second_stream":
        stream += bz2.compress(b"second")
    cut = spec.get("truncate_bytes", 0)
    if cut >= len(stream):
        raise ValueError("truncate_bytes is not shorter than the compressed stream")
    return stream[:len(stream) - cut]


def server_verdict(path):
    """(refused, raised): refused when archive.check raises ArchiveError; raised names any other class."""
    try:
        archive.check(path)
    except archive.ArchiveError:
        return True, None
    except Exception as e:  # not a verdict: the test fails and names the exception class
        return False, type(e).__name__
    return False, None


def _case(name):
    return next(c for c in load_cases() if c["name"] == name)


def _members(path):
    with tarfile.open(str(path), "r:bz2") as tar:
        return [(m.name, m.isreg(), m.isdir()) for m in tar]


def _spec_with_entries(total):
    """The phone layout spec, padded with one-byte files to exactly total entries."""
    base = _case("phone layout passes")["spec"]["entries"]
    return {"entries": base, "extra_files": total - len(base)}


def _refusal_text(path):
    """The message of the ArchiveError that archive.check raises for path, or None when it accepts the archive."""
    try:
        archive.check(path)
    except archive.ArchiveError as e:
        return str(e)
    return None


class ArchiveParityTest(unittest.TestCase):
    def test_the_case_file_has_the_pinned_shape(self):
        """Catches a change to the shared case file that alters its size or its phone verdict split."""
        cases = load_cases()
        refused = sum(1 for c in cases if c["refused_by_phone"])
        self.assertEqual(CASE_COUNT, len(cases), f"case file size changed ({CARD})")
        self.assertEqual(REFUSED_COUNT, refused, f"phone refusals in the case file changed ({CARD})")

    def test_every_case_gives_the_phone_verdict_or_a_known_gap(self):
        """Catches an archive verdict that differs from the phone's on a shared case, and a known gap that changes."""
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "case.tar.bz2"
            for case in load_cases():
                with self.subTest(case=case["name"]):
                    path.write_bytes(materialise(case["spec"]))
                    refused, raised = server_verdict(path)
                    self.assertIsNone(raised, f"archive.check raised {raised} instead of ArchiveError ({CARD})")
                    phone = case["refused_by_phone"]
                    if case["name"] in KNOWN_SERVER_GAPS:
                        self.assertNotEqual(
                            phone, refused,
                            "known gap now agrees with the phone: remove it from KNOWN_SERVER_GAPS in this test",
                        )
                    else:
                        self.assertEqual(phone, refused, f"server verdict differs from the phone ({CARD})")

    def test_every_known_gap_names_a_case_in_the_file(self):
        """Catches a known-gap entry whose case was renamed or removed, which would stop it being checked."""
        names = {c["name"] for c in load_cases()}
        self.assertEqual(set(), set(KNOWN_SERVER_GAPS) - names, "known gap names no case in the shared case file")

    def test_a_materialised_phone_layout_reads_back_with_its_entries(self):
        """Catches a materialiser that writes the phone layout with the wrong names or entry types."""
        spec = _case("phone layout passes")["spec"]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "layout.tar.bz2"
            path.write_bytes(materialise(spec))
            members = _members(path)
        expected = [("user-kws", False, True)] + [
            (f"user-kws/{name}", True, False)
            for name in (phrases.ENCODER, phrases.DECODER, phrases.JOINER, phrases.TOKENS)
        ]
        self.assertEqual(expected, members, f"materialised layout differs from the phone layout ({CARD})")

    def test_a_long_name_reads_back_at_its_full_length(self):
        """Catches a materialiser that drops the long-name record, which would cut the name to the header width."""
        spec = _case("name longer than 128 characters is refused")["spec"]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "long.tar.bz2"
            path.write_bytes(materialise(spec))
            names = [name for name, _, _ in _members(path)]
        self.assertIn(129, [len(name) for name in names], "a 129-character name did not read back whole")

    def test_an_archive_at_the_entry_limit_is_accepted(self):
        """Catches an entry check that refuses an archive holding exactly the maximum number of entries."""
        spec = _spec_with_entries(phrases.MAX_ENTRIES)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "at_limit.tar.bz2"
            path.write_bytes(materialise(spec))
            built = len(_members(path))
            refusal = _refusal_text(path)
        self.assertEqual(phrases.MAX_ENTRIES, built, f"the fixture does not hold exactly the entry limit ({CARD})")
        self.assertIsNone(refusal, f"an archive at the entry limit was refused: {refusal} ({CARD})")

    def test_an_archive_one_entry_over_the_limit_is_refused_as_too_many_entries(self):
        """Catches an entry check that lets one entry more than the limit through."""
        spec = _spec_with_entries(phrases.MAX_ENTRIES + 1)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "over_limit.tar.bz2"
            path.write_bytes(materialise(spec))
            built = len(_members(path))
            refusal = _refusal_text(path)
        self.assertEqual(phrases.MAX_ENTRIES + 1, built, f"the fixture does not hold one entry over the limit ({CARD})")
        self.assertIsNotNone(refusal, f"an archive one entry over the limit was accepted ({CARD})")
        self.assertIn(
            "too many entries", refusal,
            f"an archive over the entry limit was refused for another reason: {refusal} ({CARD})",
        )

    def test_the_entry_limit_is_the_number_the_kotlin_check_declares(self):
        """Catches a change to the entry limit on one side only, so the server check and the phone-side copy drift apart."""
        match = re.search(r"private const val MAX_ENTRIES = (\d+)", KOTLIN_CHECK.read_text(encoding="utf-8"))
        self.assertIsNotNone(match, f"the Kotlin check no longer declares MAX_ENTRIES as a plain number ({CARD})")
        self.assertEqual(int(match.group(1)), phrases.MAX_ENTRIES, f"phrases.MAX_ENTRIES differs from the Kotlin check ({CARD})")


if __name__ == "__main__":
    unittest.main()
