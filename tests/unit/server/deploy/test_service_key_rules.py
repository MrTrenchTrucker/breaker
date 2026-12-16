"""Unit tests for the service key rule: deploy_service_key_ok in
scripts/deploy-common.sh, and the install.sh and update.sh key steps that call it.

The helper runs through a shell driver that sources the real deploy-common.sh.
The install and update entry tests reuse the harness of test_install.py and
test_update.py (bound below), so the real scripts run against stubs. Every key
is built at run time; no key value is printed.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_service_key_rules.py'
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import test_install as install_tests
import test_update as update_tests

REPO_ROOT = Path(__file__).resolve().parents[4]
COMMON = REPO_ROOT / "server" / "modules" / "deploy" / "scripts" / "deploy-common.sh"

# 43 characters that use every class of the URL-safe alphabet.
ALPHA43 = ("AZaz09_-" * 5) + "_-A"
WRONG43 = ("A" * 42) + "+"
INSTALL_REFUSAL = "the key file is not 43 characters of A-Z a-z 0-9 _ -"
UPDATE_REFUSAL = "BREAKER_SYNC_API_SERVICE_KEY_HOST is not 43 characters of A-Z a-z 0-9 _ -"


def run_helper(path):
    """Source the real deploy-common.sh and call the helper with one file path."""
    return subprocess.run(
        ["sh", "-c", '. "$1"; deploy_service_key_ok "$2"', "driver", str(COMMON), str(path)],
        capture_output=True, text=True, timeout=30)


def adopt(target, harness):
    """Give TARGET the harness setUp, tearDown and helper methods, never its test methods."""
    for name, value in vars(harness).items():
        if callable(value) and not name.startswith("test"):
            setattr(target, name, value)
    return target


class DeployServiceKeyOk(unittest.TestCase):
    """The helper alone: accept and refuse by file content."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix="breaker-service-key-rules-"))
        self.key = self.tmp / "key"

    def tearDown(self):
        shutil.rmtree(str(self.tmp), ignore_errors=True)

    def verdict(self, data):
        self.key.write_bytes(data)
        os.chmod(str(self.key), 0o600)
        return run_helper(self.key)

    def test_accepts_43_characters_with_or_without_one_newline(self):
        for label, text in (("43 characters", "A" * 43),
                            ("43 characters and one newline", ALPHA43 + "\n"),
                            ("43 characters of every class", ALPHA43)):
            with self.subTest(label):
                r = self.verdict(text.encode("utf-8"))
                self.assertEqual((r.returncode, r.stdout, r.stderr), (0, "", ""), label)

    def test_refuses_every_wrong_shape_and_prints_nothing(self):
        bad = (("42 characters", "A" * 42),
               ("44 characters, no newline", "A" * 44),
               ("43 characters and two newlines", "A" * 43 + "\n\n"),
               ("42 and a plus", "A" * 42 + "+"),
               ("42 and an equals sign", "A" * 42 + "="),
               ("42 and a space", "A" * 42 + " "),
               ("42 and a tab", "A" * 42 + "\t"),
               ("43 characters, one multi-byte letter (44 bytes)", "A" * 42 + "é"),
               ("43 characters and a plus, then a newline", "A" * 43 + "+\n"),
               ("42 and a newline", "A" * 42 + "\n"),
               ("empty file", ""))
        for label, text in bad:
            with self.subTest(label):
                r = self.verdict(text.encode("utf-8"))
                self.assertEqual((r.returncode, r.stdout, r.stderr), (1, "", ""), label)

    def test_refuses_a_link_to_a_valid_key(self):
        self.key.write_bytes(ALPHA43.encode("utf-8"))
        os.chmod(str(self.key), 0o600)
        link = self.tmp / "link"
        os.symlink(str(self.key), str(link))
        self.assertEqual(run_helper(self.key).returncode, 0)
        r = run_helper(link)
        self.assertEqual((r.returncode, r.stdout, r.stderr), (1, "", ""))

    def test_refuses_a_missing_file(self):
        r = run_helper(self.tmp / "absent")
        self.assertEqual((r.returncode, r.stdout, r.stderr), (1, "", ""))


class InstallKeyRules(unittest.TestCase):
    """install.sh existing-key branch, through the test_install.py harness."""

    def use_key(self, text):
        self.key_file.write_text(text + "\n", encoding="utf-8")
        os.chmod(str(self.key_file), 0o600)
        self.write_env(whisper=text)

    def test_a_valid_alphabet_key_is_accepted(self):
        self.use_key(ALPHA43)
        r = self.run_default()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("up -d", self.log_text())

    def test_a_wrong_alphabet_key_is_refused_before_anything_starts(self):
        self.use_key(WRONG43)
        r = self.run_default()
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn(INSTALL_REFUSAL, r.stderr)
        self.assertNotIn("up -d", self.log_text())
        self.assertNotIn(WRONG43, r.stdout + r.stderr + self.log_text())


class UpdateKeyRules(unittest.TestCase):
    """update.sh key block, through the test_update.py harness."""

    def use_key(self, text):
        self.write_key(content=text)
        self.write_env(overrides={"BREAKER_WHISPER_SYNC_API_SERVICE_KEY": text})

    def test_a_valid_alphabet_key_is_accepted(self):
        self.use_key(ALPHA43)
        r = self.run_ok()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("up -d", self.log_text())

    def test_a_42_character_key_is_refused_before_the_swap(self):
        self.use_key("A" * 42)
        r = self.run_ok()
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn(UPDATE_REFUSAL, r.stderr)
        self.assertNotIn("up -d", self.log_text())

    def test_a_wrong_alphabet_key_is_refused_before_the_swap(self):
        self.use_key(WRONG43)
        r = self.run_ok()
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn(UPDATE_REFUSAL, r.stderr)
        self.assertNotIn("up -d", self.log_text())
        self.assertNotIn(WRONG43, r.stdout + r.stderr + self.log_text())


adopt(InstallKeyRules, install_tests.InstallTest)
adopt(UpdateKeyRules, update_tests.UpdateTest)


if __name__ == "__main__":
    unittest.main()
