"""Publish reads the trainer's archive through a descriptor of the scratch out folder.

A trainer that runs as the trainer uid can rename the scratch folders and put links in their place.
The supervisor takes a descriptor on the out folder before the trainer starts, so the archive is read
from the folder it made, not from whatever the path names after the trainer ran.

(a) the trainer swaps the out folder for a link to a folder outside the job: nothing outside is read;
(a1) the same swap after the trainer wrote its own archive: that archive is the one published;
(a2) control: a link planted as the archive member itself is refused;
(b) control: a job folder renamed and replaced by a link after its out descriptor is taken: the
    scrub removes the link and nothing outside it;
(c) control: a normal publish writes the same archive bytes with mode 0640.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_fd_held.py
"""

import json
import os
import stat
import tempfile
import time
import unittest
from pathlib import Path

import test_runner
from test_runner import PopenShim, make_job, scratch_harness, write_trainer

runner = test_runner.runner
SECRET = b"OUTSIDE-SECRET-ARCHIVE"
GOOD = b"control-archive-bytes-0123456789"


class FdHeldTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp(prefix="runner-fd-held-", dir=os.environ.get("TMPDIR") or None))
        self.in_dir = self.root / "in"
        self.out_dir = self.root / "out"
        self.outside = self.root / "outside"
        for folder in (self.in_dir, self.out_dir, self.outside):
            folder.mkdir()
        self.scratch_root, self.chgrp_calls = scratch_harness(self, self.root)

    def run_job(self, job_id, command):
        return runner.run_job(
            job_id, str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep,
            popen=PopenShim(),
        )

    def status(self, job_id):
        return json.loads((self.out_dir / job_id / "status").read_text(encoding="utf-8"))

    def test_a_trainer_that_swaps_the_out_folder_for_a_link_gets_no_outside_archive(self):
        make_job(self.in_dir, "swap")
        secret = self.outside / runner.ARCHIVE
        secret.write_bytes(SECRET)
        # Written by the trainer, and only when both mv and ln work: the link target, then the
        # first byte of the archive as the trainer reads it through "$2".
        marker = self.root / "swap-marker"
        command = write_trainer(
            self.root,
            'd=$(dirname "$2")\n'
            f'mv "$d" "$d.away" && ln -s "{self.outside}" "$d" '
            f'&& readlink "$d" > "{marker}" && head -c 1 "$2" >> "{marker}"\n'
            "exit 0\n",
        )
        state = self.run_job("swap", command)
        out_job = self.out_dir / "swap"
        self.assertTrue(marker.is_file(), "the swap did not happen")
        self.assertEqual(
            marker.read_bytes(), os.fsencode(self.outside) + b"\n" + SECRET[:1], "the swap did not happen"
        )
        self.assertEqual(state, "failed", "publish read the archive through the swapped out link")
        self.assertEqual(self.status("swap"), {"state": "failed", "exit": 0})
        self.assertFalse(os.path.lexists(out_job / runner.ARCHIVE))
        self.assertFalse(os.path.lexists(out_job / runner.PARTIAL))
        self.assertEqual(secret.read_bytes(), SECRET)
        self.assertEqual(sorted(p.name for p in self.outside.iterdir()), [runner.ARCHIVE])

    def test_a_trainer_that_writes_its_archive_and_then_swaps_the_out_folder_publishes_its_own_bytes(self):
        make_job(self.in_dir, "wrote-swap")
        secret = self.outside / runner.ARCHIVE
        secret.write_bytes(SECRET)
        # The held folder has an archive here, so publish gets past its stat and reaches its open.
        marker = self.root / "wrote-swap-marker"
        command = write_trainer(
            self.root,
            f'printf "%s" "{GOOD.decode()}" > "$2"\n'
            'd=$(dirname "$2")\n'
            f'mv "$d" "$d.away" && ln -s "{self.outside}" "$d" '
            f'&& readlink "$d" > "{marker}" && head -c 1 "$2" >> "{marker}"\n'
            "exit 0\n",
        )
        state = self.run_job("wrote-swap", command)
        out_job = self.out_dir / "wrote-swap"
        self.assertTrue(marker.is_file(), "the swap did not happen")
        self.assertEqual(
            marker.read_bytes(), os.fsencode(self.outside) + b"\n" + SECRET[:1], "the swap did not happen"
        )
        self.assertEqual(state, "done")
        self.assertEqual((out_job / runner.ARCHIVE).read_bytes(), GOOD, "publish read the outside archive")
        self.assertFalse(os.path.lexists(out_job / runner.PARTIAL))
        self.assertEqual(secret.read_bytes(), SECRET)
        self.assertEqual(sorted(p.name for p in self.outside.iterdir()), [runner.ARCHIVE])

    def test_a_trainer_that_links_the_archive_member_gets_nothing(self):
        make_job(self.in_dir, "member")
        secret = self.outside / runner.ARCHIVE
        secret.write_bytes(SECRET)
        marker = self.root / "member-marker"
        command = write_trainer(self.root, f'ln -s "{secret}" "$2" && readlink "$2" > "{marker}"\nexit 0\n')
        state = self.run_job("member", command)
        self.assertTrue(marker.is_file(), "the trainer did not plant the link")
        self.assertEqual(marker.read_bytes(), os.fsencode(secret) + b"\n", "the trainer did not plant the link")
        self.assertEqual(state, "failed")
        self.assertEqual(self.status("member"), {"state": "failed", "exit": 0})
        self.assertFalse(os.path.lexists(self.out_dir / "member" / runner.ARCHIVE))
        self.assertEqual(secret.read_bytes(), SECRET)

    def test_a_job_folder_renamed_and_replaced_by_a_link_is_scrubbed_without_touching_outside(self):
        path = runner.make_scratch("renamed")
        out_fd = os.open(os.path.join(path, "out"), os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC)
        try:
            os.rename(path, path + ".moved")
            victim = self.outside / "victim.txt"
            victim.write_bytes(b"VICTIM")
            os.symlink(self.outside, path)
            self.assertTrue(runner.scrub_scratch(path, PopenShim()))
        finally:
            os.close(out_fd)
        self.assertEqual(victim.read_bytes(), b"VICTIM")
        self.assertEqual(sorted(p.name for p in self.outside.iterdir()), ["victim.txt"])

    def test_a_normal_publish_still_writes_the_same_archive_bytes_with_mode_0640(self):
        make_job(self.in_dir, "normal")
        command = write_trainer(self.root, f'printf "%s" "{GOOD.decode()}" > "$2"\nexit 0\n')
        self.assertEqual(self.run_job("normal", command), "done")
        out_job = self.out_dir / "normal"
        archive = out_job / runner.ARCHIVE
        self.assertEqual(archive.read_bytes(), GOOD)
        self.assertEqual(stat.S_IMODE(os.stat(archive).st_mode), 0o640)
        self.assertFalse(os.path.lexists(out_job / runner.PARTIAL))


if __name__ == "__main__":
    unittest.main()
