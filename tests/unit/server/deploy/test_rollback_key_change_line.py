"""Rollback names the update step, and only on a key-change refusal.

The harness is the rollback harness of test_rollback.py, bound here the way
test_rollback_web_verify.py binds it: its setUp, its helpers and its stubs.
Every key is generated at run time; no key value is printed or stored.
"""
import base64
import hashlib
import os
import subprocess
import unittest

import test_rollback as rb

KEY_CHANGE_LINE = (
    "rollback: this release was signed for a different key list; "
    "a rollback cannot cross a key change. "
    "Use update.sh --allow-web-key-change to install it."
)
REMEDY_PHRASE = "cannot cross a key change"
VERIFIER_KEY_CHANGE_TEXT = "differs from the installed one"
# Canonical base64 of 64 bytes that no listed key signed: the right shape, a bad signature.
UNSIGNED_LINE = base64.b64encode(b"\x01" * 64).decode("ascii") + "\n"


def label_absent(script_text):
    """The pin: rollback.sh has no case label for the update step's flag."""
    return "--allow-web-key-change)" not in script_text


def adopt(target, harness):
    """Give TARGET the harness setUp, tearDown and helper methods, never its test methods."""
    for name, value in vars(harness).items():
        if callable(value) and not name.startswith("test"):
            setattr(target, name, value)
    return target


class RollbackKeyChangeLineTest(unittest.TestCase):
    """Each test drives the real rollback.sh through the stubs of test_rollback.py."""

    def up_ran(self):
        return "up -d" in self.log_text()

    def write_default(self, name, text):
        (self.bin / name).write_text(text, encoding="ascii")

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

    def swap_key_list(self):
        """A key list that differs from the installed one, with a signature that verifies under it."""
        priv, key_text = self.other_key()
        self.write_default("default-web-update-keys.txt", key_text)
        self.write_default("default-web-manifest.sig", self.sign_with(priv, self.web.manifest))
        return key_text

    # -- the key-change refusal prints the remedy line, after the verifier's text

    def test_a_key_change_refusal_is_followed_by_the_update_remedy_line(self):
        self.swap_key_list()
        r = self.run_ok()
        self.assert_refused_before_swap(r, VERIFIER_KEY_CHANGE_TEXT)
        self.assertIn(KEY_CHANGE_LINE, r.stderr.splitlines(), r.stderr)
        self.assertNotIn(KEY_CHANGE_LINE, r.stdout)

    def test_the_remedy_line_is_printed_once_after_the_verifier_text_and_carries_no_key_or_hash(self):
        key_text = self.swap_key_list()
        incoming = (self.bin / "default-web-update-keys.txt").read_bytes()
        r = self.run_ok()
        self.assert_refused_before_swap(r, VERIFIER_KEY_CHANGE_TEXT)
        err = r.stderr
        self.assertEqual(err.splitlines().count(KEY_CHANGE_LINE), 1, err)
        self.assertEqual(err.count(REMEDY_PHRASE), 1, err)
        self.assertLess(err.index(VERIFIER_KEY_CHANGE_TEXT), err.index(KEY_CHANGE_LINE), err)
        for secret in (key_text.strip(), hashlib.sha256(incoming).hexdigest(),
                       self.web.key_sha()):
            self.assertNotIn(secret, KEY_CHANGE_LINE)

    # -- every other refusal and the good rollback print no remedy line

    def test_a_bad_signature_with_the_same_key_list_prints_no_remedy_line(self):
        self.write_default("default-web-manifest.sig", UNSIGNED_LINE)
        r = self.run_ok()
        self.assert_refused_before_swap(r, "signature")
        self.assertNotIn(REMEDY_PHRASE, r.stdout + r.stderr)

    def test_a_refusal_for_no_state_file_prints_no_remedy_line(self):
        os.unlink(str(self.web.state_file))
        r = self.run_ok()
        self.assert_refused_before_swap(r, "no installed web state file")
        self.assertNotIn(REMEDY_PHRASE, r.stdout + r.stderr)

    def test_a_good_rollback_prints_no_remedy_line(self):
        r = self.run_ok()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertTrue(self.up_ran(), self.log_text())
        self.assertNotIn(REMEDY_PHRASE, r.stdout + r.stderr)

    def test_a_good_rollback_still_prints_the_verifier_count_line_on_stdout(self):
        r = self.run_ok()
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        counts = [line for line in r.stdout.splitlines()
                  if line.endswith(" files verified") and line.split(" ")[0].isdigit()]
        self.assertEqual(len(counts), 1, r.stdout)

    # -- rollback.sh has no option of its own for the update step's flag

    def test_rollback_refuses_the_update_flag_as_an_unknown_option(self):
        r = self.invoke(self.base_args() + ["--allow-web-key-change"])
        self.assertEqual(r.returncode, 2, r.stdout + r.stderr)
        self.assertIn("unknown option --allow-web-key-change", r.stderr)
        self.assertEqual(self.log_text(), "")

    def test_the_rollback_source_has_no_key_change_case_label(self):
        real = rb.ROLLBACK_SRC.read_text(encoding="utf-8")
        self.assertTrue(label_absent(real), "rollback.sh carries the update flag as a case label")

    def test_the_key_change_label_pin_accepts_the_real_script_and_rejects_two_broken_samples(self):
        real = rb.ROLLBACK_SRC.read_text(encoding="utf-8")
        loop_anchor = "        --recovery)\n"
        case_anchor = "        --previous)\n"
        self.assertIn(loop_anchor, real)
        self.assertIn(case_anchor, real)
        broken_loop = real.replace(
            loop_anchor, "        --allow-web-key-change) shift ;;\n" + loop_anchor, 1)
        broken_case = real.replace(
            case_anchor, case_anchor + "        --allow-web-key-change)\n", 1)
        self.assertNotEqual(broken_loop, real)
        self.assertNotEqual(broken_case, real)
        self.assertTrue(label_absent(real))
        self.assertFalse(label_absent(broken_loop))
        self.assertFalse(label_absent(broken_case))


adopt(RollbackKeyChangeLineTest, rb.RollbackTest)


if __name__ == "__main__":
    unittest.main()
