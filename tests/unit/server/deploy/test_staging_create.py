"""Unit tests for the staging folder the deploy scripts create themselves.

install.sh, update.sh and rollback.sh each run for real through the stub PATH
of their own test module. A wrapper around one stub plants a name, or makes
mkdir fail, at the moment under test. The helper cases source the real
deploy-common.sh in a fresh sh process.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_staging_create.py'
"""
import os
import shutil
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

import test_install
import test_rollback
import test_update

REPO_ROOT = Path(__file__).resolve().parents[4]
COMMON = REPO_ROOT / "server" / "modules" / "deploy" / "scripts" / "deploy-common.sh"

# The scripts create the staging folder with `mkdir -m ...`; every other mkdir
# call goes straight to the real binary.
MKDIR_WRAPPER = """#!/bin/sh
if [ "$1" = -m ]; then
    %s
fi
exec "%s" "$@"
"""

# `docker compose version` is the first call after the staging check.
DOCKER_WRAPPER = """#!/bin/sh
case "$*" in
    "compose version"*) %s ;;
esac
exec "%s" "$@"
"""


def mode_of(path):
    return stat.S_IMODE(os.lstat(str(path)).st_mode)


class _ScriptCases:
    """The cases every script must pass; a subclass names the harness."""

    def setUp(self):
        self.h = self.new_harness()
        self.h.setUp()
        self.addCleanup(self.h.tearDown)
        self.tmp = self.h.tmp
        self.target = self.tmp / "planted-target"
        self.target.mkdir()

    def run_with(self, staging, umask=0o022, env=None):
        previous = os.umask(umask)
        try:
            return self.run_script(staging, env)
        finally:
            os.umask(previous)

    def wrap(self, tool, template, action):
        real = self.h.bin / (tool + ".real")
        os.rename(str(self.h.bin / tool), str(real))
        self.h._write(self.h.bin / tool, template % (action, real))

    def plant_commands(self, name):
        return {
            "link": '%s -s -T "%s" "%s"' % (shutil.which("ln"), self.target, name),
            "folder": '%s -m 0755 "%s"' % (shutil.which("mkdir"), name),
        }

    def assert_stopped_before_the_pull(self, r):
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertIn("--staging", r.stderr)
        self.assertNotIn(" clone ", self.h.log_text())
        self.assertNotIn("gradlew", self.h.log_text())

    def check_created_private(self, umask):
        staging = self.tmp / "absent"
        r = self.run_with(staging, umask)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(oct(mode_of(staging)), oct(0o700))

    def test_an_absent_staging_is_created_private_under_an_open_umask(self):
        self.check_created_private(0o000)

    def test_an_absent_staging_is_created_private_under_a_private_umask(self):
        self.check_created_private(0o077)

    def test_an_absent_staging_with_a_trailing_slash_is_created_private(self):
        staging = self.tmp / "slashed"
        r = self.run_with(str(staging) + "/")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(oct(mode_of(staging)), oct(0o700))

    def check_dot_spelling(self, suffix):
        staging = self.tmp / "dotted"
        r = self.run_with(str(staging) + suffix)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(oct(mode_of(staging)), oct(0o700))

    def test_an_absent_staging_with_a_trailing_dot_is_created_private(self):
        self.check_dot_spelling("/.")

    def test_an_absent_staging_with_dots_and_slashes_is_created_private(self):
        self.check_dot_spelling("/.//./")

    def test_a_name_that_reads_as_an_option_creates_nothing(self):
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(str(self.tmp))
        r = self.run_with("-x")
        self.assertEqual(r.returncode, 2, r.stderr)
        self.assertIn("--staging must be an absolute path", r.stderr)
        self.assertFalse((self.tmp / "-x").exists())

    def test_the_default_staging_child_is_created_private(self):
        base = self.tmp / "base"
        base.mkdir()
        r = self.run_with(None, env={"BREAKER_STAGING_BASE": str(base)})
        self.assertEqual(r.returncode, 0, r.stderr)
        stages = list(base.glob("*/stage"))
        self.assertEqual(len(stages), 1, stages)
        self.assertEqual(oct(mode_of(stages[0])), oct(0o700))

    def test_a_link_planted_right_after_the_check_stops_the_run(self):
        staging = self.tmp / "late"
        self.wrap("mkdir", MKDIR_WRAPPER, self.plant_commands(staging)["link"])
        self.assert_stopped_before_the_pull(self.run_with(staging))
        self.assertTrue(staging.is_symlink())
        self.assertEqual(list(self.target.iterdir()), [])

    def test_a_folder_planted_right_after_the_check_stops_the_run(self):
        staging = self.tmp / "late"
        self.wrap("mkdir", MKDIR_WRAPPER, self.plant_commands(staging)["folder"])
        self.assert_stopped_before_the_pull(self.run_with(staging))
        self.assertEqual(list(staging.iterdir()), [])

    def check_name_taken_before_the_pull(self, kind):
        staging = self.tmp / "during"
        self.wrap("docker", DOCKER_WRAPPER,
                  self.plant_commands(staging)[kind] + " 2>/dev/null")
        r = self.run_with(staging)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(list(self.target.iterdir()), [])
        self.assertFalse(staging.is_symlink())
        self.assertEqual(oct(mode_of(staging)), oct(0o700))

    def test_a_link_planted_before_the_pull_finds_the_name_taken(self):
        self.check_name_taken_before_the_pull("link")

    def test_a_folder_planted_before_the_pull_finds_the_name_taken(self):
        self.check_name_taken_before_the_pull("folder")

    def test_a_failing_mkdir_stops_the_run_before_the_pull(self):
        staging = self.tmp / "refused"
        self.wrap("mkdir", MKDIR_WRAPPER, "exit 1")
        self.assert_stopped_before_the_pull(self.run_with(staging))
        self.assertFalse(staging.exists())

    def test_an_absent_parent_works_under_a_group_writable_umask(self):
        staging = self.tmp / "parent" / "stage"
        r = self.run_with(staging, 0o002)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(oct(mode_of(staging.parent)), oct(0o755))
        self.assertEqual(oct(mode_of(staging)), oct(0o700))

    def test_a_refused_parent_leaves_no_staging_behind(self):
        parent = self.tmp / "open-parent"
        parent.mkdir()
        os.chmod(str(parent), 0o777)
        r = self.run_with(parent / "stage")
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertEqual(list(parent.iterdir()), [])


class InstallStagingCreateTest(_ScriptCases, unittest.TestCase):
    def new_harness(self):
        return test_install.InstallTest("log_text")

    def run_script(self, staging, env):
        args = ["--remote", test_install.REMOTE, "--env-file", str(self.h.env_file)]
        if staging is not None:
            args += ["--staging", str(staging)]
        return self.h.run_default(args=args, extra=env)


class _BaseArgsCases(_ScriptCases):
    def run_script(self, staging, env):
        args = self.h.base_args(staging=staging)
        if staging is None:
            at = args.index("--staging")
            del args[at:at + 2]
        return self.h.invoke(args, env)


class UpdateStagingCreateTest(_BaseArgsCases, unittest.TestCase):
    def new_harness(self):
        return test_update.UpdateTest("log_text")


class RollbackStagingCreateTest(_BaseArgsCases, unittest.TestCase):
    def new_harness(self):
        return test_rollback.RollbackTest("log_text")


class StagingHelperTest(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.addCleanup(self._td.cleanup)
        self.tmp = Path(self._td.name)

    def call(self, command, argument):
        r = subprocess.run(
            ["sh", "-c", '. "$1"; %s "$2"; echo "rc=$?"' % command, "sh",
             str(COMMON), str(argument)],
            capture_output=True, text=True, timeout=30, cwd=str(self.tmp))
        self.assertIn("rc=", r.stdout, r.stderr)
        return int(r.stdout.strip().rsplit("rc=", 1)[1])

    def test_an_own_folder_is_kept_as_it_is(self):
        own = self.tmp / "own"
        own.mkdir()
        os.chmod(str(own), 0o755)
        self.assertEqual(self.call("deploy_staging_make", own), 0)
        self.assertEqual(oct(mode_of(own)), oct(0o755))

    def test_a_missing_parent_is_not_created(self):
        self.assertEqual(self.call("deploy_staging_make", self.tmp / "none" / "stage"), 1)
        self.assertFalse((self.tmp / "none").exists())

    def test_a_refused_name_is_not_created(self):
        link = self.tmp / "dangling"
        os.symlink(str(self.tmp / "nowhere"), str(link))
        for suffix in ("", "/"):
            with self.subTest(suffix=suffix):
                self.assertEqual(self.call("deploy_staging_make", str(link) + suffix), 1)
                self.assertFalse((self.tmp / "nowhere").exists())

    def test_a_short_mode_is_padded_before_it_is_judged(self):
        unsafe, safe = 0, 1
        for mode, verdict in (("77", unsafe), ("70", unsafe), ("7", unsafe),
                              ("2", unsafe), ("0", safe), ("5", safe), ("55", safe),
                              ("777", unsafe), ("755", safe), ("1777", safe)):
            with self.subTest(mode=mode):
                self.assertEqual(self.call("deploy_mode_unsafe", mode), verdict)


if __name__ == "__main__":
    unittest.main()
