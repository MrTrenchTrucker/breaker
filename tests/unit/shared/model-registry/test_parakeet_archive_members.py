"""The parakeet archive: layout, member names and the three limits, checked against the registry entry.

archive_problems checks what the extractor relies on (ModelExtractor.kt, the entry rules and the
top-directory rule):
- every entry sits under ONE top directory; an entry outside it, or a second top directory, is a problem;
- each files_* name of the entry is a regular file at <top>/<name> (two segments, the path the extractor takes);
- no unsafe name (absolute, '.', '..', empty segment), no duplicate name, depth at most limit_depth;
- the entry count (directories included) is at most limit_entries;
- every regular file is at most limit_entry_bytes; the regular files together are at most limit_written_bytes;
- the archive file itself is at most limit_stream_bytes;
- the top name is pinned to REAL_TOP by default (expected_top); pass None to accept any single top name;
- an entry that is neither a regular file nor a directory (a symlink, for example) is refused.

Test data: fixtures/parakeet-archive-listing.txt is the upstream listing, one 'name size' line per tar
entry (the real archive is not in the repo). The synthetic archives are built from that same
listing with tiny file sizes, so their names and layout are the real ones.

Script mode, for a real archive:  python3 test_parakeet_archive_members.py <archive.tar.bz2>
prints OK or the problems, exit 0 when it passes, 1 when it fails, 2 for a usage or read error.

Run tests: python3 -m unittest discover -s tests/unit/shared/model-registry
"""
import io
import os
import subprocess
import sys
import tarfile
import tempfile
import unittest

import model_registry_support as ts

HERE = os.path.dirname(os.path.abspath(__file__))
FIXTURE = os.path.join(HERE, "fixtures", "parakeet-archive-listing.txt")
FILE_KEYS = ("files_encoder", "files_decoder", "files_joiner", "files_tokens")
REAL_TOP = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
REAL_ARCHIVE_BYTES = 488251891
REAL_UNCOMPRESSED_TOTAL = 672489932


def read_listing(path):
    rows = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            name, size = line.rsplit(" ", 1)
            rows.append((name, int(size)))
    return rows


def listing_members(rows):
    return [(name, size, "dir" if name.endswith("/") else "file") for name, size in rows]


def archive_members(path):
    """(name, size, kind) for every entry of a tar archive; kind is dir, file or other."""
    with tarfile.open(path, "r:*") as tf:
        out = []
        for m in tf.getmembers():
            if m.isdir():
                out.append((m.name, 0, "dir"))
            elif m.isfile():
                out.append((m.name, m.size, "file"))
            else:
                out.append((m.name, m.size, "other"))
        return out


def archive_problems(members, archive_bytes, entry, expected_top=REAL_TOP):
    """members: (name, size, kind) for every entry, in archive order. Returns problems; [] when it passes.

    The top directory is taken from the archive, as the extractor takes it. expected_top pins the name the
    upstream archive uses; pass None to accept any single top name.
    """
    problems = []
    limits = entry["limits"]
    if len(members) > limits["limit_entries"]:
        problems.append(f"{len(members)} entries, over limit_entries {limits['limit_entries']}")
    tops = set()
    names = {}
    lower_seen = set()
    written = 0
    for name, size, kind in members:
        norm = name.rstrip("/")
        parts = norm.split("/")
        if kind == "other":
            problems.append(f"member {name} is not a regular file or directory")
        if norm.startswith("/") or any(p in ("", ".", "..") for p in parts):
            problems.append(f"unsafe member name {name}")
        if norm.lower() in lower_seen:
            problems.append(f"duplicate member name {name}")
        lower_seen.add(norm.lower())
        names[norm] = kind
        if len(parts) > limits["limit_depth"]:
            problems.append(f"member {name} is deeper than limit_depth {limits['limit_depth']}")
        if parts[0]:
            tops.add(parts[0])
        if kind == "file":
            written += size
            if size > limits["limit_entry_bytes"]:
                problems.append(
                    f"member {name} is {size} bytes, over limit_entry_bytes {limits['limit_entry_bytes']}")
            if len(parts) < 2:
                problems.append(f"member {name} is outside the top directory")
    if len(tops) > 1:
        problems.append("members sit under more than one top directory: " + ", ".join(sorted(tops)))
    top = next(iter(tops)) if len(tops) == 1 else None
    if top is not None and expected_top is not None and top != expected_top:
        problems.append(f"top directory is {top}, expected {expected_top}")
    if not members:
        problems.append("archive has no entries")
    for key in (FILE_KEYS if top is not None else ()):
        want = entry["files"][key]
        path = f"{top}/{want}"
        if names.get(path) != "file":
            problems.append(f"missing member {path} ({key})")
    if written > limits["limit_written_bytes"]:
        problems.append(f"{written} bytes written, over limit_written_bytes {limits['limit_written_bytes']}")
    if archive_bytes > limits["limit_stream_bytes"]:
        problems.append(f"archive is {archive_bytes} bytes, over limit_stream_bytes {limits['limit_stream_bytes']}")
    return problems


def build_archive(directory, rows, file_size=10):
    """A tar.bz2 with the listing's names and layout; directories as directories, files of file_size bytes."""
    path = os.path.join(directory, "synthetic.tar.bz2")
    with tarfile.open(path, "w:bz2") as tf:
        for name, _ in rows:
            if name.endswith("/"):
                info = tarfile.TarInfo(name.rstrip("/"))
                info.type = tarfile.DIRTYPE
                info.mode = 0o755
                tf.addfile(info)
            else:
                data = b"x" * file_size
                info = tarfile.TarInfo(name)
                info.size = len(data)
                tf.addfile(info, io.BytesIO(data))
    return path


def raw_archive(directory, items):
    """items: (TarInfo, data) pairs written as given; data None for entries without content."""
    path = os.path.join(directory, "raw.tar.bz2")
    with tarfile.open(path, "w:bz2") as tf:
        for info, data in items:
            if data is None:
                tf.addfile(info)
            else:
                info.size = len(data)
                tf.addfile(info, io.BytesIO(data))
    return path


def with_rows_renamed(rows, old_suffix, new_suffix):
    return [((n[: -len(old_suffix)] + new_suffix) if n.endswith(old_suffix) else n, s) for n, s in rows]


def with_size(rows, name, size):
    return [(n, size if n == name else s) for n, s in rows]


class EntryAndRealListingTest(unittest.TestCase):
    def setUp(self):
        self.entry = ts.entry("parakeet")
        self.rows = read_listing(FIXTURE)

    def test_the_entry_pins_the_measured_archive(self):
        self.assertEqual(REAL_ARCHIVE_BYTES, self.entry["size_bytes"])
        self.assertTrue(self.entry["url"].endswith("/" + str(self.entry["asset_id"])))

    def test_the_listing_is_the_measured_archive(self):
        self.assertEqual(12, len(self.rows))
        self.assertEqual(REAL_TOP + "/", self.rows[0][0])
        sizes = dict(self.rows)
        self.assertEqual(REAL_UNCOMPRESSED_TOTAL,
                         sum(s for n, s in self.rows if not n.endswith("/")))
        self.assertEqual(653312901, sizes[f"{REAL_TOP}/encoder.int8.onnx"])
        self.assertEqual(760228, sum(s for n, s in self.rows if "/test_wavs/" in n and n.endswith(".wav")))

    def test_the_real_listing_passes_the_checker(self):
        self.assertEqual([], archive_problems(listing_members(self.rows), REAL_ARCHIVE_BYTES, self.entry))

    def test_the_real_sizes_fit_the_three_limits(self):
        limits = self.entry["limits"]
        sizes = dict(self.rows)
        self.assertLessEqual(sizes[f"{REAL_TOP}/encoder.int8.onnx"], limits["limit_entry_bytes"])
        self.assertLessEqual(REAL_UNCOMPRESSED_TOTAL, limits["limit_written_bytes"])
        self.assertLessEqual(REAL_ARCHIVE_BYTES, limits["limit_stream_bytes"])

    def test_a_renamed_member_is_red(self):
        rows = with_rows_renamed(self.rows, "/encoder.int8.onnx", "/encoder.int8.onnx.bak")
        problems = archive_problems(listing_members(rows), REAL_ARCHIVE_BYTES, self.entry)
        self.assertIn(f"missing member {REAL_TOP}/encoder.int8.onnx (files_encoder)", problems)

    def test_a_missing_member_is_red(self):
        rows = [r for r in self.rows if not r[0].endswith("/tokens.txt")]
        problems = archive_problems(listing_members(rows), REAL_ARCHIVE_BYTES, self.entry)
        self.assertIn(f"missing member {REAL_TOP}/tokens.txt (files_tokens)", problems)

    def test_an_oversized_member_is_red(self):
        limit = self.entry["limits"]["limit_entry_bytes"]
        rows = with_size(self.rows, f"{REAL_TOP}/encoder.int8.onnx", limit + 1)
        problems = archive_problems(listing_members(rows), REAL_ARCHIVE_BYTES, self.entry)
        self.assertTrue(any("encoder.int8.onnx" in p and "over limit_entry_bytes" in p for p in problems), problems)

    def test_a_second_top_directory_is_red(self):
        rows = [(n.replace(f"{REAL_TOP}/decoder", "other-top/decoder"), s) for n, s in self.rows]
        problems = archive_problems(listing_members(rows), REAL_ARCHIVE_BYTES, self.entry)
        self.assertIn("members sit under more than one top directory: other-top, " + REAL_TOP, problems)

    def test_every_member_under_another_top_is_red_against_the_pinned_name(self):
        rows = [(n.replace(REAL_TOP, "renamed-top"), s) for n, s in self.rows]
        problems = archive_problems(listing_members(rows), REAL_ARCHIVE_BYTES, self.entry)
        self.assertEqual([f"top directory is renamed-top, expected {REAL_TOP}"], problems)

    def test_a_single_top_name_is_accepted_when_no_name_is_pinned(self):
        rows = [(n.replace(REAL_TOP, "renamed-top"), s) for n, s in self.rows]
        self.assertEqual([], archive_problems(listing_members(rows), REAL_ARCHIVE_BYTES, self.entry, None))

    def test_a_file_outside_the_top_directory_is_red(self):
        rows = self.rows + [("README.md", 4905)]
        problems = archive_problems(listing_members(rows), REAL_ARCHIVE_BYTES, self.entry)
        self.assertIn("member README.md is outside the top directory", problems)


class SyntheticArchiveTest(unittest.TestCase):
    def setUp(self):
        self.entry = ts.entry("parakeet")
        self.rows = read_listing(FIXTURE)
        self.tmp = tempfile.TemporaryDirectory()

    def tearDown(self):
        self.tmp.cleanup()

    def check(self, rows):
        path = build_archive(self.tmp.name, rows)
        return archive_problems(archive_members(path), os.path.getsize(path), self.entry), path

    def test_the_nested_synthetic_archive_has_the_real_names_and_passes(self):
        problems, path = self.check(self.rows)
        self.assertEqual([], problems)
        self.assertEqual(
            [n for n, _ in self.rows],
            [m[0] + ("/" if m[2] == "dir" else "") for m in archive_members(path)],
        )

    def test_a_renamed_member_in_the_archive_is_red(self):
        problems, _ = self.check(with_rows_renamed(self.rows, "/decoder.int8.onnx", "/decoder.v2.onnx"))
        self.assertIn(f"missing member {REAL_TOP}/decoder.int8.onnx (files_decoder)", problems)

    def test_a_duplicate_member_in_the_archive_is_red(self):
        problems, _ = self.check(self.rows + [(f"{REAL_TOP}/tokens.txt", 10)])
        self.assertIn(f"duplicate member name {REAL_TOP}/tokens.txt", problems)

    def test_an_absolute_member_name_in_the_archive_is_red(self):
        problems, _ = self.check(self.rows + [(f"/{REAL_TOP}/abs.bin", 10)])
        self.assertIn(f"unsafe member name /{REAL_TOP}/abs.bin", problems)

    def test_a_parent_directory_member_name_in_the_archive_is_red(self):
        problems, _ = self.check(self.rows + [(f"{REAL_TOP}/../escape.bin", 10)])
        self.assertIn(f"unsafe member name {REAL_TOP}/../escape.bin", problems)

    def test_a_dot_segment_member_name_in_the_archive_is_red(self):
        problems, _ = self.check(self.rows + [(f"{REAL_TOP}/./extra.bin", 10)])
        self.assertIn(f"unsafe member name {REAL_TOP}/./extra.bin", problems)

    def test_an_absolute_member_name_adds_no_empty_top_to_the_message(self):
        problems, _ = self.check(self.rows + [(f"/{REAL_TOP}/abs.bin", 10)])
        self.assertFalse(any(p.startswith("members sit under more than one top directory") for p in problems), problems)

    def test_an_absolute_only_archive_reports_no_empty_archive(self):
        problems, _ = self.check([(f"/{REAL_TOP}/abs.bin", 10)])
        self.assertNotIn("archive has no entries", problems)

    def test_a_symlink_member_in_the_archive_is_red(self):
        items = []
        for name, _ in self.rows:
            if name.endswith("/"):
                info = tarfile.TarInfo(name.rstrip("/"))
                info.type = tarfile.DIRTYPE
                items.append((info, None))
            else:
                items.append((tarfile.TarInfo(name), b"x" * 10))
        link = tarfile.TarInfo(f"{REAL_TOP}/link.onnx")
        link.type = tarfile.SYMTYPE
        link.linkname = "tokens.txt"
        items.append((link, None))
        path = raw_archive(self.tmp.name, items)
        problems = archive_problems(archive_members(path), os.path.getsize(path), self.entry)
        self.assertIn(f"member {REAL_TOP}/link.onnx is not a regular file or directory", problems)

    def test_an_empty_archive_is_red(self):
        path = raw_archive(self.tmp.name, [])
        problems = archive_problems(archive_members(path), os.path.getsize(path), self.entry)
        self.assertIn("archive has no entries", problems)

    def test_a_missing_member_in_the_archive_is_red(self):
        problems, _ = self.check([r for r in self.rows if not r[0].endswith("/joiner.int8.onnx")])
        self.assertIn(f"missing member {REAL_TOP}/joiner.int8.onnx (files_joiner)", problems)

    def test_a_different_top_in_the_archive_is_red(self):
        rows = [(n.replace(f"{REAL_TOP}/bpe", "other-top/bpe"), s) for n, s in self.rows]
        problems, _ = self.check(rows)
        self.assertTrue(any("more than one top directory" in p for p in problems), problems)

    def test_the_script_mode_passes_on_the_synthetic_archive(self):
        _, path = self.check(self.rows)
        run = subprocess.run([sys.executable, os.path.abspath(__file__), path],
                             capture_output=True, text=True)
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)
        self.assertIn("OK", run.stdout)

    def test_the_script_mode_is_red_on_a_renamed_archive(self):
        _, path = self.check(with_rows_renamed(self.rows, "/tokens.txt", "/tokens.bak"))
        run = subprocess.run([sys.executable, os.path.abspath(__file__), path],
                             capture_output=True, text=True)
        self.assertEqual(1, run.returncode, run.stdout + run.stderr)
        self.assertIn(f"missing member {REAL_TOP}/tokens.txt (files_tokens)", run.stdout)

    def test_the_script_mode_refuses_a_missing_file(self):
        run = subprocess.run([sys.executable, os.path.abspath(__file__), os.path.join(self.tmp.name, "none.tar.bz2")],
                             capture_output=True, text=True)
        self.assertEqual(2, run.returncode)


def script_main(argv):
    if len(argv) != 2:
        print("usage: python3 test_parakeet_archive_members.py <archive.tar.bz2>", file=sys.stderr)
        return 2
    path = argv[1]
    if not os.path.isfile(path):
        print(f"not a file: {path}", file=sys.stderr)
        return 2
    try:
        members = archive_members(path)
    except (tarfile.TarError, OSError) as err:
        print(f"cannot read {path}: {err}", file=sys.stderr)
        return 2
    problems = archive_problems(members, os.path.getsize(path), ts.entry("parakeet"))
    if problems:
        print(f"FAIL {path}")
        for p in problems:
            print("  " + p)
        return 1
    tops = sorted({m[0].rstrip("/").split("/")[0] for m in members})
    print(f"OK {path}: {len(members)} entries, top directory {tops[0]}, {os.path.getsize(path)} archive bytes")
    return 0


if __name__ == "__main__":
    if len(sys.argv) > 1:
        sys.exit(script_main(sys.argv))
    unittest.main()
