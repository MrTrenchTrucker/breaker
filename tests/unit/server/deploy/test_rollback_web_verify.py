"""Rollback verifies the website manifest before the swap and records the
installed anchor after it.

The harness is the rollback harness of test_rollback.py, bound here the way
test_service_key_rules.py binds its harnesses: its setUp (which builds the web
fixture), its helpers and its stubs. Every key is generated at run time; no
key value is printed or stored.
"""
import base64
import os
import subprocess
import unittest

import test_rollback as rb
from web_deploy_fixture import MANIFEST_VERSION, SERVED_ROOT, with_web_cases

OLDER_THAN_MANIFEST = "1.2.3.5"
# Canonical base64 of 64 bytes that no listed key signed: the right shape, a bad signature.
UNSIGNED_LINE = base64.b64encode(b"\x01" * 64).decode("ascii") + "\n"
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


class RollbackWebVerifyTest(unittest.TestCase):
    """Each test drives the real rollback.sh through the stubs of test_rollback.py."""

    def up_ran(self):
        return "up -d" in self.log_text()

    def state_lines(self):
        return self.web.state_file.read_text(encoding="ascii").splitlines()

    def write_default(self, name, text):
        (self.bin / name).write_text(text, encoding="ascii")

    def served(self, rel):
        return self.web.image_root / SERVED_ROOT.lstrip("/") / rel

    def assert_refused_before_swap(self, r, *fragments):
        out = r.stdout + r.stderr
        self.assertNotEqual(r.returncode, 0, out)
        self.assertFalse(self.up_ran(), "a refused rollback must not swap: " + self.log_text())
        for fragment in fragments:
            self.assertIn(fragment, out)

    def sign_with(self, priv, message):
        result = subprocess.run(
            ["sh", str(rb.SCRIPTS / "sign-manifest.sh"), "--key-file", str(priv),
             "--message-file", str(message)],
            capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        return result.stdout

    def other_key(self):
        """A second Ed25519 pair made at run time: (private key path, key-file text)."""
        keys = self.tmp / "other-keys"
        keys.mkdir()
        os.chmod(str(keys), 0o700)
        priv = keys / "priv.pem"
        pub = keys / "pub.pem"
        subprocess.run(["openssl", "genpkey", "-algorithm", "ED25519", "-out", str(priv)],
                       check=True, capture_output=True)
        os.chmod(str(priv), 0o600)
        subprocess.run(["openssl", "pkey", "-in", str(priv), "-pubout", "-out", str(pub)],
                       check=True, capture_output=True)
        der = base64.b64decode(b"".join(
            line for line in pub.read_bytes().splitlines() if not line.startswith(b"-----")))
        return priv, base64.b64encode(der[-32:]).decode("ascii") + "\n"

    # -- a good release, and a release older than the installed one -------------

    def test_a_signed_release_swaps_and_records_its_version_and_key(self):
        r = self.run_ok()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertTrue(self.up_ran(), self.log_text())
        self.assertEqual(self.state_lines(), [MANIFEST_VERSION, self.web.key_sha()])

    def test_an_older_signed_release_swaps_and_lowers_the_anchor(self):
        self.web.write_state(version=OLDER_THAN_MANIFEST)
        r = self.run_ok()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertTrue(self.up_ran(), self.log_text())
        self.assertEqual(self.state_lines(), [MANIFEST_VERSION, self.web.key_sha()])

    # -- the signature ---------------------------------------------------------

    def test_a_wrong_signature_refuses_before_the_swap_and_keeps_the_anchor(self):
        self.write_default("default-web-manifest.sig", UNSIGNED_LINE)
        before = self.web.state_file.read_bytes()
        r = self.run_ok()
        self.assert_refused_before_swap(r, "signature")
        self.assertEqual(self.web.state_file.read_bytes(), before)
        self.assertNotIn(UNSIGNED_LINE.strip(), r.stdout + r.stderr)

    def signature_refused(self, text):
        self.write_default("default-web-manifest.sig", text)
        r = self.run_ok()
        self.assert_refused_before_swap(r, "canonical base64 line of 64 bytes")

    def test_a_signature_of_the_wrong_length_is_refused(self):
        self.signature_refused(base64.b64encode(b"\x01" * 63).decode("ascii") + "\n")

    def test_an_empty_signature_file_is_refused(self):
        self.signature_refused("")

    def test_a_signature_that_is_not_base64_is_refused(self):
        self.signature_refused("!" * 88 + "\n")

    # -- the manifest and the served set ---------------------------------------

    def test_an_empty_manifest_is_refused_by_its_signature(self):
        self.write_default("default-web-manifest.txt", "")
        r = self.run_ok()
        self.assert_refused_before_swap(r, "signature")

    def test_a_served_file_with_a_changed_hash_is_refused(self):
        self.served("index.html").write_bytes(b"changed\n")
        r = self.run_ok()
        self.assert_refused_before_swap(r, "does not match its manifest hash", "index.html")

    def test_a_file_the_manifest_lists_but_the_image_lacks_is_refused(self):
        self.served("signin.html").unlink()
        r = self.run_ok()
        self.assert_refused_before_swap(r, "is not in the image", "signin.html")

    def test_an_extra_file_in_the_image_is_refused(self):
        self.served("50x.html").write_bytes(b"<h1>50x</h1>\n")
        r = self.run_ok()
        self.assert_refused_before_swap(r, "does not list", "50x.html")

    # -- the key list ----------------------------------------------------------

    def test_a_missing_key_list_is_refused(self):
        (self.bin / "default-web-update-keys.txt").unlink()
        r = self.run_ok()
        self.assert_refused_before_swap(r, "keys file is missing")

    def test_an_empty_key_list_is_refused(self):
        self.write_default("default-web-update-keys.txt", "")
        r = self.run_ok()
        self.assert_refused_before_swap(r, "web update key file is empty")

    def test_a_key_list_whose_keys_do_not_verify_the_signature_is_refused(self):
        _priv, key_text = self.other_key()
        self.write_default("default-web-update-keys.txt", key_text)
        r = self.run_ok()
        self.assert_refused_before_swap(r, "signature")

    def test_a_swapped_key_list_is_refused_against_the_installed_key(self):
        priv, key_text = self.other_key()
        self.write_default("default-web-update-keys.txt", key_text)
        self.write_default("default-web-manifest.sig", self.sign_with(priv, self.web.manifest))
        r = self.run_ok()
        self.assert_refused_before_swap(r, "differs from the installed one")

    # -- the installed anchor --------------------------------------------------

    def test_no_state_file_refuses_and_prints_no_key(self):
        os.unlink(str(self.web.state_file))
        r = self.run_ok()
        self.assert_refused_before_swap(r, "no installed web state file")
        self.assertNotIn(self.web.key_file.read_text(encoding="ascii").strip(),
                         r.stdout + r.stderr)

    def test_an_unreadable_state_file_refuses(self):
        os.unlink(str(self.web.state_file))
        self.web.state_file.mkdir()
        r = self.run_ok()
        self.assert_refused_before_swap(r, "cannot be read")

    def test_a_malformed_state_file_refuses(self):
        self.web.state_file.write_text("not-a-version\nnot-a-sha\n", encoding="ascii")
        r = self.run_ok()
        self.assert_refused_before_swap(r, "cannot be read")

    # -- a tag from before signed web manifests --------------------------------

    def test_a_tag_without_a_signed_manifest_refuses_loudly_and_keeps_the_stack(self):
        (self.bin / "default-web-manifest.txt").unlink()
        (self.bin / "default-web-manifest.sig").unlink()
        r = self.run_ok()
        self.assert_refused_before_swap(r, "missing or not a regular file", "did not verify")
        self.assertNotIn(" stop", self.log_text())

    # -- the recovery arm ------------------------------------------------------

    def test_the_recovery_arm_verifies_and_passes_on_an_equal_version(self):
        self.web.write_state(version=MANIFEST_VERSION)
        r = self.run_ok(extra=["--recovery", "--tag", "v1.0.0"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertTrue(self.up_ran(), self.log_text())
        self.assertEqual(self.state_lines(), [MANIFEST_VERSION, self.web.key_sha()])

    def test_the_recovery_arm_refuses_a_wrong_signature_before_the_swap(self):
        self.write_default("default-web-manifest.sig", UNSIGNED_LINE)
        r = self.run_ok(extra=["--recovery", "--tag", "v1.0.0"])
        self.assert_refused_before_swap(r, "signature")

    # -- the image the check reads ---------------------------------------------

    def test_the_verify_names_the_image_of_the_tag_being_rolled_back(self):
        create_log = self.tmp / "create.log"
        head, rest = with_web_cases(rb.STUB_DOCKER).split("\n", 1)
        (self.bin / "docker").write_text(head + "\n" + CREATE_LOG_CASE + rest, encoding="utf-8")
        os.chmod(str(self.bin / "docker"), 0o755)
        self.env["STUB_CREATE_LOG"] = str(create_log)
        r = self.run_ok()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(create_log.read_text(encoding="utf-8").split(),
                         ["breaker/web-fe:v1.0.0"])


adopt(RollbackWebVerifyTest, rb.RollbackTest)


if __name__ == "__main__":
    unittest.main()
