"""Staging tests: the ancestor rule, the real default-path seam, and
the wiring of the default helper in install, update and rollback.

Each test sources the REAL deploy-common.sh in a fresh sh process. Nothing
here touches the real /var/tmp: every base is a temp directory of the test.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_staging_r3.py'
"""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = REPO_ROOT / "server" / "modules" / "deploy" / "scripts"
COMMON = SCRIPTS / "deploy-common.sh"


class StagingAncestorTest(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.tmp = Path(self._td.name)
        os.chmod(str(self.tmp), 0o700)
        self.env = dict(os.environ)

    def tearDown(self):
        self._td.cleanup()

    def mkdir(self, path, mode):
        path.mkdir(parents=True, exist_ok=True)
        os.chmod(str(path), mode)
        return path

    def writable_rc(self, directory):
        r = subprocess.run(
            ["sh", "-c", '. "$1"; deploy_dir_writable "$2"; echo "rc=$?"', "sh",
             str(COMMON), str(directory)],
            env=self.env, capture_output=True, text=True, timeout=30)
        self.assertIn("rc=", r.stdout, r.stderr)
        return int(r.stdout.strip().rsplit("rc=", 1)[1])

    def test_a_staging_parent_under_a_world_writable_dir_without_sticky_is_refused(self):
        open_dir = self.mkdir(self.tmp / "open", 0o777)
        child = self.mkdir(open_dir / "breaker", 0o700)
        self.assertEqual(self.writable_rc(child), 1,
                         "an ancestor that is world-writable without sticky must refuse")

    def test_a_staging_parent_under_a_group_writable_dir_without_sticky_is_refused(self):
        group_dir = self.mkdir(self.tmp / "group", 0o770)
        child = self.mkdir(group_dir / "breaker", 0o700)
        self.assertEqual(self.writable_rc(child), 1,
                         "an ancestor that is group-writable without sticky must refuse")

    def test_the_ancestor_rule_walks_past_more_than_one_level(self):
        open_dir = self.mkdir(self.tmp / "deep-open", 0o777)
        middle = self.mkdir(open_dir / "middle", 0o700)
        child = self.mkdir(middle / "breaker", 0o700)
        self.assertEqual(self.writable_rc(child), 1,
                         "a writable ancestor two levels up must refuse")

    def test_a_staging_parent_under_a_sticky_world_writable_dir_is_accepted(self):
        sticky = self.mkdir(self.tmp / "sticky", 0o1777)
        child = self.mkdir(sticky / "breaker", 0o700)
        self.assertEqual(self.writable_rc(child), 0,
                         "a sticky world-writable ancestor is the /var/tmp shape and stays allowed")


class DefaultSeamRealPathTest(unittest.TestCase):
    def setUp(self):
        self._td = tempfile.TemporaryDirectory()
        self.tmp = Path(self._td.name)
        os.chmod(str(self.tmp), 0o700)
        self.env = dict(os.environ)

    def tearDown(self):
        self._td.cleanup()

    def run_helper(self, base):
        env = dict(self.env)
        env["BREAKER_STAGING_BASE"] = str(base)
        r = subprocess.run(
            ["sh", "-c", '. "$1"; deploy_staging_default', "sh", str(COMMON)],
            env=env, capture_output=True, text=True, timeout=30)
        self.assertEqual(r.returncode, 0, r.stderr)
        return r.stdout.strip()

    def test_a_pre_created_breaker_deploy_dir_mode_777_is_refused_as_a_staging_parent(self):
        # The predictable-name shape a local user could pre-create under the seam base.
        base = self.tmp / "var-tmp"
        base.mkdir()
        os.chmod(str(base), 0o1777)
        pre = base / "breaker-deploy"
        pre.mkdir()
        os.chmod(str(pre), 0o777)
        stage_parent = pre / "run-stamp-1"
        stage_parent.mkdir()
        os.chmod(str(stage_parent), 0o700)
        r = subprocess.run(
            ["sh", "-c", '. "$1"; deploy_dir_writable "$2"; echo "rc=$?"', "sh",
             str(COMMON), str(stage_parent)],
            env=self.env, capture_output=True, text=True, timeout=30)
        self.assertEqual(r.stdout.strip(), "rc=1",
                         "a staging parent under a mode 777 breaker-deploy dir must be refused")

    def test_the_default_staging_never_lands_in_a_pre_created_breaker_deploy_dir(self):
        base = self.tmp / "var-tmp-default"
        base.mkdir()
        os.chmod(str(base), 0o1777)
        pre = base / "breaker-deploy"
        pre.mkdir()
        os.chmod(str(pre), 0o777)
        staging = self.run_helper(base)
        self.assertFalse(staging.startswith(str(pre) + "/"), staging)
        self.assertTrue(staging.startswith(str(base) + "/"), staging)


class DefaultHelperWiringTest(unittest.TestCase):
    """Each script uses the default helper only when STAGING is not given, and
    checks STAGING_PARENT (the default's or an operator's) with the stricter rule."""

    def script_text(self, name):
        return (SCRIPTS / name).read_text(encoding="utf-8")

    def assert_wired(self, name, fail_word):
        text = self.script_text(name)
        lines = text.splitlines()
        call = [i for i, l in enumerate(lines) if l.strip() == 'STAGING=$(deploy_staging_default) || {']
        self.assertEqual(len(call), 1, name + ": the default helper must be called exactly once")
        guard = [i for i, l in enumerate(lines) if l.strip() == 'if [ -z "$STAGING" ]; then']
        self.assertTrue(any(g < call[0] <= g + 2 for g in guard),
                        name + ": the helper call must sit inside the STAGING-not-given guard")
        self.assertIn('deploy_dir_writable "$STAGING_PARENT"', text,
                      name + ": STAGING_PARENT (default or operator) must pass deploy_dir_writable")
        self.assertNotIn("STAGING=/var/tmp/breaker-deploy", text,
                         name + ": the predictable breaker-deploy parent must not be the default")

    def test_install_wires_the_default_helper_and_checks_the_parent(self):
        self.assert_wired("install.sh", "install_fail")

    def test_update_wires_the_default_helper_and_checks_the_parent(self):
        self.assert_wired("update.sh", "update_fail")

    def test_rollback_wires_the_default_helper_and_checks_the_parent(self):
        self.assert_wired("rollback.sh", "deploy_fail")


if __name__ == "__main__":
    unittest.main()
