"""The website image a deploy script verifies is the image of the release tag
that script exports, not whatever tag the operator's env file names.

update.sh and install.sh export BREAKER_IMAGE_TAG from the release they run,
and the verify step must name that same tag. Each test drives the real script
through the harness of its own test file, bound the way test_service_key_rules.py
binds them. The env file is written as an operator's copy of the example is:
the BREAKER_IMAGE_TAG line empty, or holding a different tag. The docker stub
logs the image argument of `docker create`, so each test reads the image that
was verified.
"""
import os
import unittest

import test_install as install_tests
import test_update as update_tests
from web_deploy_fixture import with_web_cases

# The release each default harness runs: the latest tag of its tag list.
UPDATE_IMAGE = "breaker/web-fe:v1.2.0"
INSTALL_IMAGE = "breaker/web-fe:v1.10.0"
# A tag an env file may hold that is not the release being run.
OTHER_TAG = "v1.0.0"

# Records the image argument of docker create; the stub's own cases follow it.
CREATE_LOG_CASE = r"""case " $* " in
    *" create "*) printf '%s\n' "$2" >> "$STUB_CREATE_LOG" ;;
esac
"""


def adopt(target, harness):
    """Give TARGET the harness setUp, tearDown and helper methods, never its test methods."""
    for name, value in vars(harness).items():
        if callable(value) and not name.startswith("test"):
            setattr(target, name, value)
    return target


def arm_create_log(test, stub):
    """Rebuild the docker stub of TEST with the create logging case placed first.

    The shebang stays on the first line. The logging case follows it, then the
    verify cases and the rest of the stub, as test_rollback_web_verify.py does.
    """
    head, rest = with_web_cases(stub).split("\n", 1)
    path = test.bin / "docker"
    path.write_text(head + "\n" + CREATE_LOG_CASE + rest, encoding="utf-8")
    os.chmod(str(path), 0o755)
    test.env["STUB_CREATE_LOG"] = str(test.tmp / "create.log")


def created_images(test):
    """The image arguments that docker create received, in order."""
    path = test.tmp / "create.log"
    if not path.exists():
        return []
    return path.read_text(encoding="utf-8").splitlines()


class UpdateWebImageTag(unittest.TestCase):
    """update.sh, through the test_update.py harness."""

    def test_an_empty_tag_line_verifies_the_release_tag_the_script_exports(self):
        arm_create_log(self, update_tests.STUB_DOCKER)
        r = self.run_ok()
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 0, out)
        self.assertIn("up -d", self.log_text(), out)
        self.assertEqual(created_images(self), [UPDATE_IMAGE], out)

    def test_a_tag_line_naming_another_tag_does_not_change_the_verified_image(self):
        arm_create_log(self, update_tests.STUB_DOCKER)
        self.write_env(overrides={"BREAKER_IMAGE_TAG": OTHER_TAG})
        r = self.run_ok()
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 0, out)
        self.assertIn("up -d", self.log_text(), out)
        self.assertEqual(created_images(self), [UPDATE_IMAGE], out)


class InstallWebImageTag(unittest.TestCase):
    """install.sh, through the test_install.py harness."""

    def test_an_empty_tag_line_verifies_the_release_tag_the_script_exports(self):
        arm_create_log(self, install_tests.STUB_DOCKER)
        r = self.run_default()
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 0, out)
        self.assertIn("up -d", self.log_text(), out)
        self.assertEqual(created_images(self), [INSTALL_IMAGE], out)

    def test_a_tag_line_naming_another_tag_does_not_change_the_verified_image(self):
        arm_create_log(self, install_tests.STUB_DOCKER)
        self.write_env(overrides={"BREAKER_IMAGE_TAG": OTHER_TAG})
        r = self.run_default()
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 0, out)
        self.assertIn("up -d", self.log_text(), out)
        self.assertEqual(created_images(self), [INSTALL_IMAGE], out)


adopt(UpdateWebImageTag, update_tests.UpdateTest)
adopt(InstallWebImageTag, install_tests.InstallTest)


if __name__ == "__main__":
    unittest.main()
