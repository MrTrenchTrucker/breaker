"""Unit tests for the staging-directory safety rule in scripts/deploy-common.sh.

The tests source the REAL deploy-common.sh in a fresh sh process. Owner
uid cannot be changed without root, so a foreign owner is faked with a stub
`stat` on PATH that answers only for the one path under test (`-c %a %u`);
every other stat call goes to the real binary.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_staging_safety.py'
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
COMMON = REPO_ROOT / "server" / "modules" / "deploy" / "scripts" / "deploy-common.sh"

FAKE_STAT = """#!/bin/sh
for a; do last=$a; done
case " $* " in
    *" -c %a %u "*)
        if [ "$last" = "$STUB_FAKE_PATH" ]; then
            printf '%s %s\\n' "$STUB_FAKE_MODE" "$STUB_FAKE_UID"
            exit 0
        fi
        ;;
esac
exec "$STUB_REAL_STAT" "$@"
"""


class StagingSafetyTest(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.tmp = Path(self._td.name)
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        real_stat = shutil.which("stat")
        stub = self.bin / "stat"
        stub.write_text(FAKE_STAT, encoding="utf-8")
        os.chmod(str(stub), 0o755)
        self.env = dict(os.environ)
        self.env.update({
            "PATH": "%s:%s" % (self.bin, os.environ.get("PATH", "")),
            "STUB_REAL_STAT": str(real_stat),
            "STUB_FAKE_PATH": "",
            "STUB_FAKE_MODE": "700",
            "STUB_FAKE_UID": str(os.getuid()),
        })

    def tearDown(self):
        self._td.cleanup()

    def writable_rc(self, directory, fake_mode=None, fake_uid=None):
        env = dict(self.env)
        if fake_mode is not None:
            env["STUB_FAKE_PATH"] = str(directory)
            env["STUB_FAKE_MODE"] = fake_mode
            env["STUB_FAKE_UID"] = str(fake_uid if fake_uid is not None else os.getuid())
        r = subprocess.run(
            ["sh", "-c", '. "$1"; deploy_dir_writable "$2"; echo "rc=$?"', "sh",
             str(COMMON), str(directory)],
            env=env, capture_output=True, text=True, timeout=30)
        self.assertIn("rc=", r.stdout, r.stderr)
        return int(r.stdout.strip().rsplit("rc=", 1)[1])

    def make_dir(self, name):
        d = self.tmp / name
        d.mkdir()
        os.chmod(str(d), 0o700)
        return d

    # -- the operator-given / pre-created parent ---------------------------

    def test_a_directory_owned_by_another_uid_is_refused(self):
        d = self.make_dir("foreign-owner")
        rc = self.writable_rc(d, fake_mode="700", fake_uid=os.getuid() + 1)
        self.assertEqual(rc, 1, "a directory owned by another uid must be refused")

    def test_a_world_writable_directory_without_sticky_is_refused(self):
        d = self.make_dir("world-writable")
        rc = self.writable_rc(d, fake_mode="777")
        self.assertEqual(rc, 1, "mode 777 without the sticky bit must be refused")

    def test_a_group_writable_directory_without_sticky_is_refused(self):
        d = self.make_dir("group-writable")
        rc = self.writable_rc(d, fake_mode="770")
        self.assertEqual(rc, 1, "mode 770 without the sticky bit must be refused")

    def test_a_sticky_world_writable_directory_is_accepted(self):
        d = self.make_dir("sticky")
        rc = self.writable_rc(d, fake_mode="1777")
        self.assertEqual(rc, 0, "a sticky world-writable directory owned by us is allowed")

    def test_an_owner_only_directory_of_our_own_still_works(self):
        d = self.make_dir("normal")
        self.assertEqual(self.writable_rc(d), 0)

    # -- the staging folder itself -----------------------------------------

    def staging_rc(self, name, fake_mode=None, fake_uid=None):
        env = dict(self.env)
        if fake_mode is not None:
            env["STUB_FAKE_PATH"] = str(name)
            env["STUB_FAKE_MODE"] = fake_mode
            env["STUB_FAKE_UID"] = str(fake_uid if fake_uid is not None else os.getuid())
        r = subprocess.run(
            ["sh", "-c", '. "$1"; deploy_staging_ok "$2"; echo "rc=$?"', "sh",
             str(COMMON), str(name)],
            env=env, capture_output=True, text=True, timeout=30, cwd=str(self.tmp))
        self.assertIn("rc=", r.stdout, r.stderr)
        return int(r.stdout.strip().rsplit("rc=", 1)[1])

    def make_link(self, name, target):
        link = self.tmp / name
        os.symlink(str(target), str(link))
        return link

    def test_a_staging_link_to_a_good_folder_is_refused(self):
        link = self.make_link("link", self.make_dir("target"))
        self.assertEqual(self.staging_rc(link, fake_mode="700"), 1)

    def test_a_staging_link_written_with_trailing_slashes_is_refused(self):
        link = self.make_link("link", self.make_dir("target"))
        for suffix in ("/", "//", "/.", "/./"):
            with self.subTest(suffix=suffix):
                self.assertEqual(self.staging_rc(str(link) + suffix), 1)

    def test_a_staging_name_ending_in_dot_dot_is_refused(self):
        link = self.make_link("link", self.make_dir("target"))
        for name in (str(link) + "/..", str(link) + "/../", ".."):
            with self.subTest(name=name):
                self.assertEqual(self.staging_rc(name), 1)

    def test_an_empty_staging_name_is_refused(self):
        self.assertEqual(self.staging_rc(""), 1)

    def test_a_dangling_staging_link_is_refused(self):
        link = self.make_link("dangling", self.tmp / "nowhere")
        for suffix in ("", "/"):
            with self.subTest(suffix=suffix):
                self.assertEqual(self.staging_rc(str(link) + suffix), 1)

    def test_a_plain_file_as_staging_is_refused(self):
        plain = self.tmp / "plain"
        plain.write_text("x", encoding="utf-8")
        os.chmod(str(plain), 0o600)
        self.assertEqual(self.staging_rc(plain), 1)

    def staging_mode_rc(self, mode):
        d = self.make_dir("staging")
        os.chmod(str(d), mode)
        return self.staging_rc(d)

    def test_a_group_writable_staging_is_refused(self):
        self.assertEqual(self.staging_mode_rc(0o770), 1)

    def test_a_world_writable_staging_is_refused(self):
        self.assertEqual(self.staging_mode_rc(0o707), 1)

    def test_a_sticky_world_writable_staging_is_refused(self):
        self.assertEqual(self.staging_mode_rc(0o1777), 1)

    def test_a_short_stat_mode_with_group_write_is_refused(self):
        d = self.make_dir("short-mode")
        for mode in ("70", "2"):
            with self.subTest(mode=mode):
                self.assertEqual(self.staging_rc(d, fake_mode=mode), 1)

    def test_a_staging_folder_of_another_uid_is_refused(self):
        d = self.make_dir("foreign-staging")
        self.assertEqual(self.staging_rc(d, fake_mode="700", fake_uid=os.getuid() + 1), 1)

    def test_a_staging_folder_that_stat_cannot_read_is_refused(self):
        d = self.make_dir("unreadable")
        (self.bin / "stat").write_text("#!/bin/sh\nexit 1\n", encoding="utf-8")
        self.assertEqual(self.staging_rc(d), 1)

    def test_an_own_private_or_world_readable_staging_folder_is_accepted(self):
        d = self.make_dir("own")
        for mode in (0o700, 0o755):
            with self.subTest(mode=oct(mode)):
                os.chmod(str(d), mode)
                self.assertEqual(self.staging_rc(d), 0)
                self.assertEqual(self.staging_rc(str(d) + "/"), 0)

    def test_an_absent_staging_path_is_accepted(self):
        for name in (str(self.tmp / "absent"), str(self.tmp / "absent") + "/"):
            with self.subTest(name=name):
                self.assertEqual(self.staging_rc(name), 0)

    # -- the default staging directory -------------------------------------

    def default_staging(self, base):
        env = dict(self.env)
        env["BREAKER_STAGING_BASE"] = str(base)
        r = subprocess.run(
            ["sh", "-c", '. "$1"; deploy_staging_default', "sh", str(COMMON)],
            env=env, capture_output=True, text=True, timeout=30)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.strip()

    def test_the_default_staging_is_fresh_on_every_run(self):
        base = self.make_dir("base")
        first = self.default_staging(base)
        second = self.default_staging(base)
        self.assertNotEqual(first, second, "two runs must not share a staging name")

    def test_the_default_staging_is_not_a_constant_parent_name(self):
        base = self.make_dir("base-named")
        staging = self.default_staging(base)
        self.assertFalse(staging.startswith("/var/tmp/breaker-deploy/"), staging)
        self.assertTrue(staging.startswith(str(base) + "/"), staging)

    def test_the_default_staging_parent_is_private_and_passes_the_check(self):
        base = self.make_dir("base-private")
        staging = self.default_staging(base)
        parent = Path(staging).parent
        self.assertTrue(parent.is_dir())
        self.assertEqual(parent.stat().st_mode & 0o777, 0o700)
        self.assertEqual(self.writable_rc(parent), 0)


if __name__ == "__main__":
    unittest.main()
