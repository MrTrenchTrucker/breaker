"""The archive the trainer writes: the phone's user keyword layout, checked before it is kept.

Run: python3 -m unittest discover -s tests/unit/server/training
"""

import bz2
import io
import os
import stat
import tarfile
import tempfile
import unittest
from pathlib import Path

import trainer_support as ts
from breaker_trainer import archive, phrases


def _files(root, tokens=None):
    out = {}
    for name in phrases.MODEL_FILES:
        p = Path(root) / name
        p.write_bytes(b"x" * 64 if name != phrases.TOKENS else (tokens or ts.tokens_text()).encode())
        out[name] = p
    return out


def _tar_bz2(path, members):
    """members: [(name, bytes or None for a folder, kind)]"""
    raw = io.BytesIO()
    with tarfile.open(fileobj=raw, mode="w", format=tarfile.GNU_FORMAT) as tar:
        for name, data, kind in members:
            info = tarfile.TarInfo(name)
            if kind == "dir":
                info.type = tarfile.DIRTYPE
                tar.addfile(info)
            elif kind == "link":
                info.type = tarfile.SYMTYPE
                info.linkname = "/etc/passwd"
                tar.addfile(info)
            else:
                info.size = len(data)
                tar.addfile(info, io.BytesIO(data))
    Path(path).write_bytes(bz2.compress(raw.getvalue()))
    return path


class ArchiveTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def good(self):
        return [("user-kws", None, "dir")] + [
            (f"user-kws/{n}", b"y" * 8 if n != phrases.TOKENS else ts.tokens_text().encode(), "file")
            for n in phrases.MODEL_FILES
        ]

    def test_the_written_archive_has_the_phone_layout(self):
        out = self.root / "model.tar.bz2"
        archive.write(_files(self.root), out)
        with tarfile.open(out, "r:bz2") as tar:
            names = tar.getnames()
            regs = [m for m in tar.getmembers() if m.isreg()]
        self.assertEqual(["user-kws"] + [f"user-kws/{n}" for n in phrases.MODEL_FILES], names)
        self.assertTrue(all(m.mode == 0o644 and m.uid == 0 and m.mtime == 0 for m in regs))
        self.assertEqual([], [p.name for p in self.root.iterdir() if p.name.startswith(".partial-")])

    def test_the_archive_file_is_published_with_mode_0640(self):
        out = self.root / "model.tar.bz2"
        archive.write(_files(self.root), out)
        self.assertEqual(stat.S_IMODE(os.stat(out).st_mode), 0o640)

    def test_the_archive_file_grants_nothing_to_other_users(self):
        out = self.root / "model.tar.bz2"
        archive.write(_files(self.root), out)
        self.assertEqual(os.stat(out).st_mode & 0o007, 0)

    def test_writing_twice_gives_the_same_bytes(self):
        files = _files(self.root)
        archive.write(files, self.root / "a.tar.bz2")
        archive.write(files, self.root / "b.tar.bz2")
        self.assertEqual((self.root / "a.tar.bz2").read_bytes(), (self.root / "b.tar.bz2").read_bytes())

    def test_tokens_without_a_phrase_token_are_refused_and_nothing_is_left(self):
        out = self.root / "model.tar.bz2"
        files = _files(self.root, tokens=ts.tokens_text(drop="NE"))
        with self.assertRaises(archive.ArchiveError) as caught:
            archive.write(files, out)
        self.assertIn("phrase token", str(caught.exception))
        self.assertFalse(out.exists())
        self.assertEqual([], [p.name for p in self.root.iterdir() if p.name.startswith(".partial-")])

    def test_a_wrong_set_of_files_is_refused(self):
        files = _files(self.root)
        del files[phrases.JOINER]
        with self.assertRaises(archive.ArchiveError):
            archive.write(files, self.root / "model.tar.bz2")

    def test_check_accepts_the_good_layout(self):
        archive.check(_tar_bz2(self.root / "ok.tar.bz2", self.good()))

    def test_check_refuses_what_the_phone_would_refuse(self):
        enc = f"user-kws/{phrases.ENCODER}"
        cases = {
            "missing": [m for m in self.good() if m[0] != enc],
            "one folder deep": [m if m[0] != enc else (f"a/b/{phrases.ENCODER}", m[1], "file") for m in self.good()],
            "the top": [m if m[0] != enc else (phrases.ENCODER, m[1], "file") for m in self.good()],
            "link": self.good() + [("user-kws/extra", None, "link")],
            "name": self.good() + [("user-kws/../escape", b"z", "file")],
            "absolute": self.good() + [("/abs", b"z", "file")],
            "empty": [m if m[0] != enc else (enc, b"", "file") for m in self.good()],
            "twice": self.good() + [(enc, b"q", "file")],
            "too many": self.good() + [(f"user-kws/x{i}", b"z", "file") for i in range(phrases.MAX_ENTRIES)],
        }
        for label, members in cases.items():
            with self.subTest(label=label):
                with self.assertRaises(archive.ArchiveError):
                    archive.check(_tar_bz2(self.root / f"{label}.tar.bz2", members))

    def test_check_refuses_a_file_that_is_not_bzip2_tar(self):
        bad = self.root / "bad.tar.bz2"
        bad.write_bytes(b"not an archive")
        with self.assertRaises(archive.ArchiveError):
            archive.check(bad)


if __name__ == "__main__":
    unittest.main()
