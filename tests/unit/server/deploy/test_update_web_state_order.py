"""The web state anchor is written only after the new release verifies AND
passes its health check. Recovery verifies against the anchor that was on
disk before the update.

Drives the real update.sh through the stubs of test_update.py (imported, not
edited). A health stub records which anchor the health check saw, and a
rollback wrapper records which anchor the recovery saw before it runs the
real rollback.sh. Key material is generated at run time and never printed.
"""
import base64
import unittest

import test_update as tu
from web_deploy_fixture import MANIFEST_VERSION, WebFixture

ROLLBACK_SRC = tu.SCRIPTS / "rollback.sh"
UNSIGNED_LINE = base64.b64encode(b"\x01" * 64).decode("ascii") + "\n"
NOT_WRITTEN = ("the swap succeeded but the web update state file "
               "could not be written")

# Health stub: records the anchor it saw; fails while the test says so.
# STUB_CURL_FAIL_UNTIL_RECOVERY fails every health probe until a second swap
# (the recovery's own `up -d`) has been logged.
CURL_PROBE = r"""#!/bin/sh
printf 'curl %s\n' "$*" >> "$STUB_LOG"
_probe=absent
if [ -f "$STUB_STATE_FILE" ]; then
    _probe=other
    if grep -q "$STUB_NEW_SHA" "$STUB_STATE_FILE"; then _probe=new; fi
    if grep -q "$STUB_OLD_SHA" "$STUB_STATE_FILE"; then _probe=old; fi
fi
printf 'state-at-health: %s\n' "$_probe" >> "$STUB_LOG"
if [ "${STUB_CURL_RC:-0}" != 0 ]; then exit "$STUB_CURL_RC"; fi
if [ "${STUB_CURL_FAIL_UNTIL_RECOVERY:-0}" = 1 ]; then
    [ "$(grep -c ' up -d' "$STUB_LOG")" -ge 2 ] || exit 1
fi
printf '{"status":"ok"} %s\n' "${STUB_CURL_CODE:-200}"
exit 0
"""

# Git stub case: a checkout of the previous tag serves the previous release's
# files (its own key list), so the recovery verifies against the old anchor.
GIT_PREVIOUS_CASE = r"""
case "$*" in
    *"checkout -q --detach refs/tags/v1.0.0"*)
        _prev_dest=""
        _prev_arg=""
        for _a in "$@"; do
            [ "$_prev_arg" = "-C" ] && _prev_dest="$_a"
            _prev_arg="$_a"
        done
        if [ -n "$_prev_dest" ] && [ -n "${STUB_OLD_BIN:-}" ]; then
            _d="$_prev_dest/server/modules/deploy"
            cp "$STUB_OLD_BIN/default-web-manifest.txt" "$_d/web-manifest.txt"
            cp "$STUB_OLD_BIN/default-web-manifest.sig" "$_d/web-manifest.sig"
            cp "$STUB_OLD_BIN/default-web-update-keys.txt" "$_d/web-update-keys.txt"
        fi
        ;;
esac
"""

# Rollback wrapper: records the anchor the recovery sees, then runs the REAL
# rollback.sh against a fresh staging directory.
ROLLBACK_WRAPPER = r"""#!/bin/sh
printf 'rollback %s\n' "$*" >> "$STUB_LOG"
_sv=absent
if [ -f "$STUB_STATE_FILE" ]; then
    _sv=other
    if grep -q "$STUB_NEW_SHA" "$STUB_STATE_FILE"; then _sv=new; fi
    if grep -q "$STUB_OLD_SHA" "$STUB_STATE_FILE"; then _sv=old; fi
fi
printf 'state-at-recovery: %s\n' "$_sv" >> "$STUB_LOG"
exec sh "$STUB_REAL_ROLLBACK" "$@" --staging "$STUB_RECOVERY_STAGING"
"""


def with_case(stub, case):
    lines = stub.split("\n")
    return lines[0] + "\n" + case + "\n" + "\n".join(lines[1:])


class WebStateOrderTest(unittest.TestCase):

    def setUp(self):
        tu.UpdateTest.setUp(self)
        self._write(self.bin / "curl", CURL_PROBE)
        self.old = None

    def tearDown(self):
        tu.UpdateTest.tearDown(self)

    def probe_env(self):
        old_sha = self.old.key_sha() if self.old else "unset-marker"
        return {"STUB_STATE_FILE": str(self.web.state_file),
                "STUB_NEW_SHA": self.web.key_sha(),
                "STUB_OLD_SHA": old_sha}

    def new_bytes(self):
        return ("%s\n%s\n" % (MANIFEST_VERSION, self.web.key_sha())).encode("ascii")

    def use_previous_release(self):
        """Install a previous release signed with its own key list, and put
        its anchor on disk: the anchor a key-changing update must start from."""
        old_dir = self.tmp / "old-release"
        old_dir.mkdir()
        self.old = WebFixture(old_dir)
        old_bin = self.tmp / "old-bin"
        old_bin.mkdir()
        self.old.defaults_into(old_bin)
        self._write(self.bin / "git", with_case(tu.STUB_GIT, GIT_PREVIOUS_CASE))
        self.env["STUB_OLD_BIN"] = str(old_bin)
        self.old_bytes = ("%s\n%s\n" % (MANIFEST_VERSION,
                                        self.old.key_sha())).encode("ascii")
        self.web.state_file.write_bytes(self.old_bytes)

    def use_real_rollback(self):
        self._write(self.run_dir / "rollback.sh", ROLLBACK_WRAPPER)
        self.env["STUB_REAL_ROLLBACK"] = str(ROLLBACK_SRC)
        self.env["STUB_RECOVERY_STAGING"] = str(self.tmp / "recovery-staging")

    def run_update(self, extra=(), env_extra=None):
        env = self.probe_env()
        env.update(env_extra or {})
        return self.run_ok(extra=list(extra), env_extra=env)

    def test_key_change_with_failing_health_recovers_to_the_previous_release(self):
        self.use_previous_release()
        self.use_real_rollback()
        r = self.run_update(extra=["--allow-web-key-change"],
                            env_extra={"STUB_CURL_FAIL_UNTIL_RECOVERY": "1"})
        out = r.stdout + r.stderr
        log = self.log_text()
        self.assertEqual(r.returncode, 1, out)
        self.assertIn("state-at-recovery: old", log, log)
        self.assertIn("update: recovery ok", r.stdout, out)
        self.assertNotIn("recovery failed", r.stdout, out)
        self.assertIn("update: running tag v1.0.0", r.stdout, out)
        self.assertEqual(self.web.state_file.read_bytes(), self.old_bytes)

    def test_key_change_with_passing_health_writes_the_new_anchor_after_the_check(self):
        self.use_previous_release()
        r = self.run_update(extra=["--allow-web-key-change"])
        out = r.stdout + r.stderr
        log = self.log_text()
        self.assertEqual(r.returncode, 0, out)
        self.assertIn("state-at-health: old", log, log)
        self.assertNotIn("state-at-health: new", log, log)
        self.assertEqual(self.web.state_file.read_bytes(), self.new_bytes())

    def test_same_key_with_failing_health_leaves_the_anchor_and_recovers_as_before(self):
        self.web.write_state()
        before = self.web.state_file.read_bytes()
        r = self.run_update(env_extra={"STUB_CURL_RC": "1"})
        log = self.log_text()
        self.assertEqual(r.returncode, 1, r.stdout + r.stderr)
        self.assertEqual(self.web.state_file.read_bytes(), before)
        self.assertEqual(
            [line for line in log.splitlines() if line.startswith("rollback --remote")],
            ["rollback --remote %s --env-file %s --timeout 5 --recovery --tag v1.0.0"
             % (tu.REMOTE, self.env_file)], log)

    def test_a_passing_release_whose_anchor_write_fails_stays_up_and_is_not_recovered(self):
        missing = self.tmp / "no-such-dir" / "web-update-state"
        r = self.run_update(extra=["--allow-web-key-change"],
                            env_extra={"BREAKER_WEB_STATE_FILE": str(missing)})
        out = r.stdout + r.stderr
        log = self.log_text()
        self.assertNotEqual(r.returncode, 0, out)
        self.assertIn(NOT_WRITTEN, r.stderr, out)
        self.assertIn("curl ", log, log)
        self.assertEqual(log.count(" up -d"), 1, log)
        self.assertNotIn("rollback --remote", log)

    def test_first_install_with_a_key_change_and_a_failing_health_has_no_anchor_to_recover_from(self):
        self.web.state_file.unlink()
        self.use_real_rollback()
        r = self.run_update(extra=["--allow-web-key-change"],
                            env_extra={"STUB_CURL_RC": "1"})
        out = r.stdout + r.stderr
        log = self.log_text()
        self.assertEqual(r.returncode, 1, out)
        self.assertIn("state-at-recovery: absent", log, log)
        self.assertIn("no installed web state file", r.stderr, out)
        self.assertIn("update: recovery failed", r.stdout, out)
        self.assertFalse(self.web.state_file.exists(), out)

    def test_a_release_that_does_not_verify_never_writes_the_anchor(self):
        before = self.web.state_file.read_bytes()
        self._write(self.bin / "default-web-manifest.sig", UNSIGNED_LINE)
        r = self.run_update(extra=["--allow-web-key-change"])
        out = r.stdout + r.stderr
        self.assertNotEqual(r.returncode, 0, out)
        self.assertIn("signature", out, out)
        self.assertEqual(self.web.state_file.read_bytes(), before)
        self.assertNotIn(" up -d", self.log_text())


for _name in ("_write", "write_key", "write_env", "write_database",
              "base_args", "invoke", "run_ok", "log_text", "log_lines"):
    setattr(WebStateOrderTest, _name, getattr(tu.UpdateTest, _name))


if __name__ == "__main__":
    unittest.main()
