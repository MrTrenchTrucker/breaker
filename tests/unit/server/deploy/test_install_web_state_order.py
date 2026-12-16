"""install.sh writes the web state anchor only after its health check passes.

Drives the real install.sh through the stubs of test_install.py (imported,
not edited). A health stub records whether the web state file exists, and
which version it holds, at the moment the health check runs. Key material is
generated at run time and never printed.
"""
import base64
import os
import unittest

import test_install as ti
from web_deploy_fixture import MANIFEST_VERSION

NOT_WRITTEN = ("the swap succeeded but the web update state file "
               "could not be written")
UNSIGNED_LINE = base64.b64encode(b"\x01" * 64).decode("ascii") + "\n"
OLD_VERSION = "1.2.3.3"

# Health stub: logs the state file it sees, then answers as the probe says.
PROBE_CURL = r"""#!/bin/sh
printf 'curl %s\n' "$*" >> "$STUB_LOG"
if [ -f "$BREAKER_WEB_STATE_FILE" ]; then
    printf 'state-at-health: present version=%s\n' "$(sed -n '1p' "$BREAKER_WEB_STATE_FILE")" >> "$STUB_LOG"
else
    printf 'state-at-health: absent\n' >> "$STUB_LOG"
fi
if [ "${STUB_CURL_RC:-0}" != 0 ]; then exit "$STUB_CURL_RC"; fi
printf '{"status":"ok"} 200\n'
exit 0
"""


class WebStateOrderInstallTest(unittest.TestCase):
    """The harness (setUp, tearDown, helpers) is adopted from InstallTest below;
    its tearDown removes the temp tree on every test."""

    def _use_probe(self):
        self._write(self.bin / "curl", PROBE_CURL)

    def test_a_passing_install_sees_no_state_at_health_and_writes_the_new_state_after_it(self):
        self._use_probe()
        r = self.run_default()
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 0, out)
        self.assertIn("state-at-health: absent", self.log_text(), out)
        lines = self.web.state_file.read_text(encoding="ascii").splitlines()
        self.assertEqual(lines, [MANIFEST_VERSION, self.web.key_sha()], out)
        self.assertEqual(os.stat(str(self.web.state_file)).st_mode & 0o777, 0o600)

    def test_a_failing_health_check_leaves_the_state_absent_and_exits_1(self):
        self._use_probe()
        r = self.run_default(extra={"STUB_CURL_RC": "1"})
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 1, out)
        self.assertIn("health check failed", out)
        self.assertIn("state-at-health: absent", self.log_text(), out)
        self.assertFalse(self.web.state_file.exists(), out)

    def test_a_passing_health_check_then_a_failed_state_write_names_the_write_and_exits_1(self):
        self._use_probe()
        missing = self.tmp / "no-such-dir" / "web-update-state"
        r = self.run_default(extra={"BREAKER_WEB_STATE_FILE": str(missing)})
        out = r.stdout + r.stderr
        log = self.log_text()
        self.assertEqual(r.returncode, 1, out)
        self.assertIn(NOT_WRITTEN, out)
        self.assertIn("curl ", log, log)
        self.assertFalse(missing.exists(), out)

    def test_a_release_that_does_not_verify_never_writes_the_state(self):
        self._write(self.fixture / "server" / "modules" / "deploy" / "web-manifest.sig",
                    UNSIGNED_LINE)
        self._use_probe()
        r = self.run_default()
        out = r.stdout + r.stderr
        self.assertNotEqual(r.returncode, 0, out)
        self.assertIn("signature", out, out)
        self.assertFalse(self.web.state_file.exists(), out)
        self.assertNotIn("up -d", self.log_text())

    def test_a_reinstall_whose_health_check_fails_leaves_the_old_state_byte_for_byte(self):
        self.web.write_state(version=OLD_VERSION)
        before = self.web.state_file.read_bytes()
        self._use_probe()
        r = self.run_default(extra={"STUB_CURL_RC": "1"})
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 1, out)
        self.assertIn("state-at-health: present version=%s" % OLD_VERSION,
                      self.log_text(), out)
        self.assertEqual(self.web.state_file.read_bytes(), before, out)


def _adopt_install_harness(target):
    """Copy the InstallTest harness (setUp, tearDown and helpers) onto target.
    Test methods are not copied, so only this file's tests run."""
    for name, value in vars(ti.InstallTest).items():
        if callable(value) and not name.startswith("test_"):
            setattr(target, name, value)


_adopt_install_harness(WebStateOrderInstallTest)


if __name__ == "__main__":
    unittest.main()
