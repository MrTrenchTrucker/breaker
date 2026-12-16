"""Unit tests for the service key check in scripts/rollback.sh.

Drives the REAL rollback.sh through the harness of test_rollback.py. The
harness methods are bound onto this class with adopt(), the way
test_service_key_rules.py binds test_install and test_update; no stub is
copied here. Every key text is built at run time and no key value is printed.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_rollback_key_rules.py
"""
import os
import unittest

import test_rollback as rollback_tests

ALPHA43 = ("AZaz09_-" * 5) + "_-A"
MESSAGE = ("deploy: BREAKER_SYNC_API_SERVICE_KEY_HOST is not 43 characters "
           "of A-Z a-z 0-9 _ -")


def adopt(target, harness):
    """Give TARGET the harness setUp, tearDown and helper methods, never its test methods."""
    for name, value in vars(harness).items():
        if callable(value) and not name.startswith("test"):
            setattr(target, name, value)
    return target


class RollbackKeyRules(unittest.TestCase):
    """rollback.sh key block, through the test_rollback.py harness."""

    WHISPER = rollback_tests.RollbackTest.WHISPER

    def key_case(self, raw):
        """Write RAW as the key file and run rollback.sh on the file layout."""
        self.key_file.write_bytes(raw)
        os.chmod(str(self.key_file), 0o600)
        self._use_file_layout()
        return self.run_ok(use_compose=False)

    def assert_refused_before_build(self, r, secret):
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn(MESSAGE, r.stderr.splitlines())
        log = self.log_text()
        for banned in ("gradlew", "build --no-cache", "up -d", "docker build "):
            self.assertNotIn(banned, log)
        out = r.stdout + r.stderr + log
        if secret:
            self.assertNotIn(secret, out)

    def test_refuses_a_key_one_character_short(self):
        raw = ("A" * 42 + "\n").encode("ascii")
        r = self.key_case(raw)
        self.assert_refused_before_build(r, "A" * 42)

    def test_refuses_a_key_one_character_long_with_no_newline(self):
        raw = ("A" * 44).encode("ascii")
        r = self.key_case(raw)
        self.assert_refused_before_build(r, "A" * 44)

    def test_refuses_a_key_with_two_trailing_newlines(self):
        raw = ("A" * 43 + "\n\n").encode("ascii")
        r = self.key_case(raw)
        self.assert_refused_before_build(r, "A" * 43)

    def test_refuses_a_plus_sign_in_place_of_the_last_character(self):
        raw = ("A" * 42 + "+\n").encode("ascii")
        r = self.key_case(raw)
        self.assert_refused_before_build(r, "A" * 42)

    def test_refuses_an_equals_sign_in_place_of_the_last_character(self):
        raw = ("A" * 42 + "=\n").encode("ascii")
        r = self.key_case(raw)
        self.assert_refused_before_build(r, "A" * 42)

    def test_refuses_a_space_in_place_of_the_last_character(self):
        raw = ("A" * 42 + " \n").encode("ascii")
        r = self.key_case(raw)
        self.assert_refused_before_build(r, "A" * 42)

    def test_refuses_a_multi_byte_letter_in_place_of_the_last_character(self):
        raw = ("A" * 42 + "é\n").encode("utf-8")
        r = self.key_case(raw)
        self.assert_refused_before_build(r, "A" * 42)

    def test_refuses_an_empty_key_file(self):
        r = self.key_case(b"")
        self.assert_refused_before_build(r, None)

    def test_refuses_a_symlink_to_a_valid_key(self):
        target = self.tmp / "real-service-key"
        target.write_bytes((ALPHA43 + "\n").encode("ascii"))
        os.chmod(str(target), 0o600)
        link = self.tmp / "linked-service-key"
        os.symlink(str(target), str(link))
        self.write_env(overrides={"BREAKER_SYNC_API_SERVICE_KEY_HOST": str(link)})
        self._use_file_layout()
        r = self.run_ok(use_compose=False)
        self.assertEqual(r.returncode, 1, r.stderr)
        self.assertIn("BREAKER_SYNC_API_SERVICE_KEY_HOST", r.stderr)
        log = self.log_text()
        for banned in ("gradlew", "build --no-cache", "up -d", "docker build "):
            self.assertNotIn(banned, log)
        self.assertNotIn(ALPHA43, r.stdout + r.stderr + log)

    def test_accepts_43_characters_with_one_trailing_newline(self):
        r = self.key_case((ALPHA43 + "\n").encode("ascii"))
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn("up -d", self.log_text())
        self.assertNotIn(MESSAGE, r.stderr.splitlines())


adopt(RollbackKeyRules, rollback_tests.RollbackTest)




if __name__ == "__main__":
    unittest.main()
