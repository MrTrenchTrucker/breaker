"""The website check of install.sh, update.sh and rollback.sh when the web key
list holds no key.

An installed list and an incoming list that both hold no key leave nothing to
check a signature against: the scripts go on by themselves and say so in one
line. A key on either side keeps the whole check, also for an emptied incoming
list. Each class drives the real script through the stubs of its
neighbour file (imported, not edited). Key material is generated at run time
and never printed.
"""
import hashlib
import os
import shutil
import unittest

import test_install as ti
import test_rollback as rb
import test_update as tu
from web_deploy_fixture import MANIFEST_VERSION, SERVED_ROOT

NO_KEY_SHA = hashlib.sha256(b"").hexdigest()
INSTALLED_VERSION = "1.2.3.3"
LINE = ("this release and the installed one name no key for the website, "
        "so the website files are used without a signature check")
EMPTY_REFUSAL = "the web update key file is empty"
VERSION_REFUSAL = "is not four numeric parts"
UNSEEN_REFUSAL = "the installed web state file cannot be read"
CHANGED_REFUSAL = "differs from the installed one"
WEB_FILES = ("web-manifest.txt", "web-manifest.sig")


def adopt(target, harness):
    """Give TARGET the harness setUp, tearDown and helpers, never its tests."""
    for name, value in vars(harness).items():
        if callable(value) and not name.startswith("test"):
            setattr(target, name, value)


class Common:
    """What the three scripts share. `me` is the script's log prefix."""

    def release_file(self, name):
        return self.bin / ("default-" + name)

    def incoming(self, key_list, with_manifest=True):
        self.release_file("web-update-keys.txt").write_text(key_list, encoding="ascii")
        if not with_manifest:
            for name in WEB_FILES:
                self.release_file(name).unlink()

    def installed(self, sha, version=INSTALLED_VERSION):
        self.web.state_file.write_text("%s\n%s\n" % (version, sha), encoding="ascii")

    def go_afresh(self):
        """One more run in the same test: git-pull.sh wants an empty checkout."""
        shutil.rmtree(str(self.staging), ignore_errors=True)
        return self.go()

    def state(self):
        return self.web.state_file.read_text(encoding="ascii").splitlines()

    def assert_went_on(self, r, version, sha=NO_KEY_SHA):
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 0, out)
        self.assertEqual(r.stdout.splitlines().count("%s: %s" % (self.me, LINE)), 1, out)
        self.assertIn(" up -d", self.log_text(), out)
        self.assertEqual(self.state(), [version, sha], out)

    def assert_refused(self, r, fragment):
        out = r.stdout + r.stderr
        self.assertNotEqual(r.returncode, 0, out)
        self.assertIn(fragment, out)
        self.assertNotIn(LINE, out)
        self.assertNotIn(" up -d", self.log_text(), out)

    # -- no key on either side -------------------------------------------------

    def test_no_key_on_either_side_goes_on_with_one_line(self):
        self.installed(NO_KEY_SHA)
        self.incoming("")
        self.assert_went_on(self.go(), MANIFEST_VERSION)

    def test_a_release_without_a_web_manifest_goes_on_and_keeps_the_installed_version(self):
        self.installed(NO_KEY_SHA)
        self.incoming("", with_manifest=False)
        self.assert_went_on(self.go(), INSTALLED_VERSION)

    def test_a_list_of_blank_lines_holds_no_key(self):
        blank = " \n\n"
        sha = hashlib.sha256(blank.encode("ascii")).hexdigest()
        self.installed(sha)
        self.incoming(blank)
        self.assert_went_on(self.go(), MANIFEST_VERSION)

    def test_a_blank_line_in_an_empty_list_is_no_key_change(self):
        self.installed(NO_KEY_SHA)
        self.incoming("\n")
        self.assert_went_on(self.go(), MANIFEST_VERSION)

    def test_a_blank_line_in_an_empty_list_without_a_manifest_is_no_key_change(self):
        self.installed(NO_KEY_SHA)
        self.incoming("\n", with_manifest=False)
        self.assert_went_on(self.go(), INSTALLED_VERSION)

    def test_a_version_line_the_state_file_cannot_take_is_refused(self):
        manifest = self.release_file("web-manifest.txt")
        rest = manifest.read_text(encoding="ascii").split("\n", 1)[1]
        for line in ("garbage", "", "1..2", "1.2.3", "1.2.3.4.5", "1.2.3.4 "):
            with self.subTest(line=line):
                self.installed(NO_KEY_SHA)
                self.incoming("")
                manifest.write_text(line + "\n" + rest, encoding="ascii")
                r = self.go_afresh()
                out = r.stdout + r.stderr
                self.assertNotEqual(r.returncode, 0, out)
                self.assertRegex(out, "version line is malformed|" + VERSION_REFUSAL)
                self.assertNotIn(" up -d", self.log_text(), out)
                self.assertEqual(self.state(), [INSTALLED_VERSION, NO_KEY_SHA], out)

    def test_a_manifest_that_is_there_is_compared_with_the_image(self):
        self.installed(NO_KEY_SHA)
        self.incoming("")
        (self.web.image_root / SERVED_ROOT.lstrip("/") / "index.html").write_bytes(b"changed\n")
        r = self.go()
        out = r.stdout + r.stderr
        self.assertNotEqual(r.returncode, 0, out)
        self.assertIn("does not match its manifest hash", out)
        self.assertNotIn(" up -d", self.log_text())

    def one_web_file_missing(self, name):
        self.installed(NO_KEY_SHA)
        self.incoming("")
        self.release_file(name).unlink()
        r = self.go()
        out = r.stdout + r.stderr
        self.assertNotEqual(r.returncode, 0, out)
        self.assertIn("missing or not a regular file", out)
        self.assertNotIn(" up -d", self.log_text(), out)

    def test_a_signature_file_without_its_manifest_is_refused(self):
        self.one_web_file_missing("web-manifest.txt")

    def test_a_manifest_without_its_signature_file_is_refused(self):
        self.one_web_file_missing("web-manifest.sig")

    # -- a key on either side --------------------------------------------------

    def test_an_emptied_list_is_refused_when_a_key_is_installed(self):
        self.installed(self.web.key_sha())
        self.incoming("")
        self.assert_refused(self.go(), EMPTY_REFUSAL)
        self.assertEqual(self.state(), [INSTALLED_VERSION, self.web.key_sha()])

    def test_an_emptied_list_without_a_manifest_is_refused_when_a_key_is_installed(self):
        self.installed(self.web.key_sha())
        self.incoming("", with_manifest=False)
        self.assert_refused(self.go(), "missing or not a regular file")

    def test_a_first_key_is_a_key_change_when_no_key_is_installed(self):
        self.installed(NO_KEY_SHA)
        self.assert_refused(self.go(), CHANGED_REFUSAL)
        self.assertEqual(self.state(), [INSTALLED_VERSION, NO_KEY_SHA])

    def test_the_same_key_on_both_sides_keeps_the_check(self):
        self.installed(self.web.key_sha())
        r = self.go()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn(LINE, r.stdout + r.stderr)
        self.assertIn("files verified", r.stdout)

    def test_a_missing_list_is_refused(self):
        self.installed(NO_KEY_SHA)
        self.release_file("web-update-keys.txt").unlink()
        self.assert_refused(self.go(), "keys file is missing")


class InstallWithoutKeyTest(Common, unittest.TestCase):
    me = "install"

    def release_file(self, name):
        return self.fixture / "server" / "modules" / "deploy" / name

    def go(self, *extra):
        return self.run_default(args=["--remote", ti.REMOTE, "--env-file", str(self.env_file),
                                      "--staging", str(self.staging)] + list(extra))

    def test_a_first_install_without_a_key_goes_on_and_records_the_empty_list(self):
        self.incoming("")
        self.assert_went_on(self.go(), MANIFEST_VERSION)

    def test_a_first_install_without_a_key_or_a_web_manifest_records_version_zero(self):
        self.incoming("", with_manifest=False)
        self.assert_went_on(self.go(), "0.0.0.0")

    def test_a_first_install_refuses_a_version_line_the_state_file_cannot_take(self):
        self.incoming("")
        manifest = self.release_file("web-manifest.txt")
        rest = manifest.read_text(encoding="ascii").split("\n", 1)[1]
        for line in ("garbage", "", "1..2", "1.2.3.4 "):
            with self.subTest(line=line):
                manifest.write_text(line + "\n" + rest, encoding="ascii")
                r = self.go()
                out = r.stdout + r.stderr
                self.assertNotEqual(r.returncode, 0, out)
                self.assertIn(VERSION_REFUSAL, out)
                self.assertNotIn(" up -d", self.log_text(), out)
                self.assertFalse(self.web.state_file.exists(), out)

    def test_a_state_file_that_is_a_link_to_nothing_is_refused(self):
        os.symlink(str(self.tmp / "nothing"), str(self.web.state_file))
        self.incoming("", with_manifest=False)
        self.assert_refused(self.go(), UNSEEN_REFUSAL)

    @unittest.skipIf(os.geteuid() == 0, "root may search every folder")
    def test_a_state_file_in_a_folder_that_cannot_be_searched_is_refused(self):
        folder = self.tmp / "closed"
        folder.mkdir()
        state = folder / "web-update-state"
        state.write_text("%s\n%s\n" % (INSTALLED_VERSION, self.web.key_sha()), encoding="ascii")
        self.env["BREAKER_WEB_STATE_FILE"] = str(state)
        self.incoming("", with_manifest=False)
        os.chmod(str(folder), 0o600)
        self.addCleanup(os.chmod, str(folder), 0o700)
        r = self.go()
        self.assert_refused(r, UNSEEN_REFUSAL)

    def test_a_first_install_with_a_key_keeps_the_check(self):
        r = self.go()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertNotIn(LINE, r.stdout + r.stderr)
        self.assertEqual(self.state(), [MANIFEST_VERSION, self.web.key_sha()])

    def test_the_key_change_flag_does_not_let_an_emptied_list_by(self):
        self.installed(self.web.key_sha())
        self.incoming("")
        self.assert_refused(self.go("--allow-web-key-change"), EMPTY_REFUSAL)


class UpdateWithoutKeyTest(Common, unittest.TestCase):
    me = "update"

    def go(self, *extra):
        return self.run_ok(extra=list(extra))

    def test_no_state_file_is_refused_with_an_empty_list_too(self):
        self.web.state_file.unlink()
        self.incoming("")
        self.assert_refused(self.go(), "no installed web state file; refusing")
        self.assertFalse(self.web.state_file.exists())

    def test_the_key_change_flag_does_not_let_an_emptied_list_by(self):
        self.installed(self.web.key_sha())
        self.incoming("")
        self.assert_refused(self.go("--allow-web-key-change"), EMPTY_REFUSAL)

    def test_the_key_change_flag_without_a_state_file_does_not_let_an_empty_list_by(self):
        self.web.state_file.unlink()
        self.incoming("")
        self.assert_refused(self.go("--allow-web-key-change"), EMPTY_REFUSAL)


class RollbackWithoutKeyTest(Common, unittest.TestCase):
    me = "rollback"

    def go(self):
        return self.run_ok()

    def test_no_state_file_is_refused_with_an_empty_list_too(self):
        self.web.state_file.unlink()
        self.incoming("")
        self.assert_refused(self.go(), "no installed web state file")

    def test_the_recovery_arm_goes_on_without_a_key(self):
        self.installed(NO_KEY_SHA)
        self.incoming("", with_manifest=False)
        self.assert_went_on(self.run_ok(extra=["--recovery", "--tag", "v1.0.0"]),
                            INSTALLED_VERSION)


class FirstInstallThenUpdateTest(unittest.TestCase):
    """A server set up from a tree without a signed list: no key in the list and
    neither web file. The update starts from the state file the install wrote."""

    def harness(self, case):
        one = case()
        one.setUp()
        self.addCleanup(one.tearDown)
        one.incoming("", with_manifest=False)
        return one

    def install_then_update(self, *flags):
        first = self.harness(InstallWithoutKeyTest)
        self.assertFalse(first.web.state_file.exists())
        first.assert_went_on(first.go(*flags), "0.0.0.0")
        following = self.harness(UpdateWithoutKeyTest)
        following.web.state_file.write_bytes(first.web.state_file.read_bytes())
        following.assert_went_on(following.go(*flags), "0.0.0.0")

    def test_without_a_flag_both_runs_end_well(self):
        self.install_then_update()

    def test_with_the_unsigned_flag_both_runs_end_well(self):
        self.install_then_update("--allow-unsigned-web")


adopt(InstallWithoutKeyTest, ti.InstallTest)
adopt(UpdateWithoutKeyTest, tu.UpdateTest)
adopt(RollbackWithoutKeyTest, rb.RollbackTest)


if __name__ == "__main__":
    unittest.main()
