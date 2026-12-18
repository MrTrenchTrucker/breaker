"""Tests for the sync proof script as a process: the all-right runs, the secret rule,
the selftest and the gates that stop before any request.

The helpers below are imported by the other test_sync modules. Each class shares one
run of the script where its assertions allow it.
"""

import base64
import contextlib
import hashlib
import io
import os
import re
import secrets
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[3]
SCRIPTS = REPO / "server" / "modules" / "deploy" / "scripts"
SCRIPT = SCRIPTS / "prove_sync_e2e.py"
for _path in (str(HERE), str(SCRIPTS)):
    if _path not in sys.path:
        sys.path.insert(0, _path)

from sync_fake import FakeSyncServer  # noqa: E402
from sync_fake_core import PROBE_SALT_B64  # noqa: E402
from test_account_e2e_script import STUB_HELPER_SRC, _write_helper  # noqa: E402
import prove_sync_e2e as e2e  # noqa: E402


def _node_version():
    """The output of node --version, or None when node cannot be run (as in the crypto test)."""
    try:
        out = subprocess.run(
            ["node", "--version"], capture_output=True, text=True, timeout=10
        )
    except (OSError, subprocess.SubprocessError):
        return None
    return out.stdout.strip()


# A class or a test that drives the real Node helper skips when node cannot be run.
needs_node = unittest.skipUnless(_node_version() is not None, "node is not installed")

CHECK_NAMES = (
    "sync-push-stored", "sync-push-repeat-noop", "sync-push-lower-refused",
    "sync-push-above-refused", "sync-pull-first-page",
    "sync-second-device-sees-push", "sync-delete-applied",
    "sync-delete-repeat-noop", "sync-refusals", "sync-pull-cursor-walk",
    "sync-full-resync",
)
NOTE_LINE = "NOTE record-text-is-random-test-data-nothing-secret-is-printed"
PASSWORD = "pw-" + secrets.token_hex(12)
# The stub helper derives this verifier for any password, from the probe salt of the fake.
STUB_VERIFIER = base64.b64encode(
    hashlib.sha256(b"verifier" + base64.b64decode(PROBE_SALT_B64)).digest()).decode("ascii")
VERDICT = re.compile(r"(PASS|FAIL|SKIP) ([a-z0-9-]+)(?:: (.*))?")


def run_sync(base, helper, *, password=PASSWORD, extra=(), env_extra=None):
    """One run of the script as a process. The password goes in the environment only."""
    cmd = [sys.executable, "-B", str(SCRIPT)]
    if base is not None:
        cmd.append(base)
    if helper is not None:
        cmd += ["--crypto-helper", helper]
    cmd += list(extra)
    env = dict(os.environ)
    env.pop("PROVE_ACCOUNT_PASSWORD", None)
    if password is not None:
        env["PROVE_ACCOUNT_PASSWORD"] = password
    env.update(env_extra or {})
    return subprocess.run(cmd, capture_output=True, text=True, timeout=120,
                          stdin=subprocess.DEVNULL, env=env)


def verdict_rows(proc):
    """(status, check name, reason) for every verdict line of a run, in printed order."""
    rows = []
    for line in proc.stdout.splitlines():
        found = VERDICT.fullmatch(line)
        if found:
            rows.append((found.group(1), found.group(2), found.group(3) or ""))
    return rows


def last_line(proc):
    return proc.stdout.splitlines()[-1]


def secret_slices(value, size=8):
    return {value[i:i + size] for i in range(len(value) - size + 1)}


def secrets_of(server):
    """The secret values of one fake run: session tokens, the probe verifier, pushed frames."""
    probe = server.accounts["probe"]
    values = list(server.sessions) + [probe["verifier"]]
    values += [row["encrypted"] for row in probe["rows"]]
    return [value for value in values if value]


class AllRightMixin:
    key_version = 0

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")
        cls.server = FakeSyncServer(key_version=cls.key_version, probe_verifier=STUB_VERIFIER)
        base = cls.server.start()
        try:
            cls.proc = run_sync(base, cls.helper)
        finally:
            cls.server.stop()

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_exit_zero_result_pass_and_empty_stderr(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stdout + self.proc.stderr)
        self.assertEqual(last_line(self.proc), "RESULT PASS")
        self.assertEqual(self.proc.stderr, "")

    def test_the_check_names_in_order_all_pass(self):
        self.assertEqual(verdict_rows(self.proc), [("PASS", name, "") for name in CHECK_NAMES])

    def test_note_line_sits_just_before_the_result(self):
        self.assertEqual(self.proc.stdout.splitlines()[-2], NOTE_LINE)

    def test_bootstrap_only_when_the_account_is_unkeyed(self):
        posts = self.server.requests.count(("POST", "/v1/auth/keys"))
        self.assertEqual(posts, 1 if self.key_version == 0 else 0)
        self.assertEqual(self.server.accounts["probe"]["key_version"], max(1, self.key_version))


@needs_node
class AllRightKeyZero(AllRightMixin, unittest.TestCase):
    key_version = 0


@needs_node
class AllRightKeyTwo(AllRightMixin, unittest.TestCase):
    key_version = 2


@needs_node
class SecretsStayOut(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")
        cls.helper_log = os.path.join(cls.tmp.name, "helper.log")
        cls.runs = {}
        for label, break_check in (("clean", None), ("broken", "sync-push-stored")):
            server = FakeSyncServer(break_check=break_check, probe_verifier=STUB_VERIFIER)
            base = server.start()
            try:
                proc = run_sync(base, cls.helper, env_extra={"HELPER_LOG": cls.helper_log})
            finally:
                server.stop()
            cls.runs[label] = (server, proc)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_password_tokens_verifier_and_frames_stay_out_of_output(self):
        for label, (server, proc) in self.runs.items():
            with self.subTest(run=label):
                text = proc.stdout + proc.stderr
                self.assertFalse(PASSWORD in text, "the password is printed")
                for value in secrets_of(server):
                    self.assertFalse(value in text, "a token, verifier or frame is printed")

    def test_the_password_reaches_the_helper(self):
        with open(self.helper_log, encoding="utf-8") as handle:
            self.assertIn(PASSWORD, handle.read())

    def test_a_refused_check_reason_carries_codes_only(self):
        _, proc = self.runs["broken"]
        self.assertEqual(verdict_rows(proc)[0],
                         ("FAIL", "sync-push-stored", "push answered HTTP 200, want 204"))


class SelftestRuns(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_selftest_passes_from_the_command_line(self):
        proc = run_sync(None, self.helper, extra=("--selftest",))
        self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
        self.assertEqual(verdict_rows(proc), [("PASS", name, "") for name in CHECK_NAMES])
        self.assertEqual(last_line(proc), "RESULT PASS")

    def test_selftest_fails_when_a_break_is_set(self):
        buffer = io.StringIO()
        with contextlib.redirect_stdout(buffer):
            code = e2e.selftest(self.helper, break_check="sync-push-stored")
        lines = buffer.getvalue().splitlines()
        self.assertEqual(code, 1)
        self.assertIn("FAIL sync-push-stored: push answered HTTP 200, want 204", lines)
        self.assertEqual(lines[-1], "RESULT FAIL")


class GatesStopBeforeAnyRequest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def setUp(self):
        self.server = FakeSyncServer()
        self.base = self.server.start()
        self.addCleanup(self.server.stop)

    def assert_refused(self, proc, reason):
        self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
        self.assertEqual(proc.stdout.splitlines(), ["FAIL setup: " + reason, NOTE_LINE, "RESULT FAIL"])
        self.assertEqual(self.server.requests, [])

    @needs_node
    def test_missing_password(self):
        self.assert_refused(run_sync(self.base, self.helper, password=None),
                            "no password in the environment")

    def test_no_crypto_helper(self):
        self.assert_refused(run_sync(self.base, None), "no --crypto-helper given")

    @needs_node
    def test_base_url_with_a_space(self):
        self.assert_refused(run_sync(self.base + " ", self.helper),
                            "the base URL holds characters it cannot have")

    @needs_node
    def test_base_url_that_is_not_http(self):
        self.assert_refused(run_sync("ftp://127.0.0.1:9", self.helper),
                            "the base URL is not an http or https URL")

    @needs_node
    def test_unparseable_base_url_fails_every_check_without_a_request(self):
        proc = run_sync("http://[bad", self.helper)
        self.assertEqual(proc.returncode, 1, proc.stdout + proc.stderr)
        self.assertEqual(verdict_rows(proc),
                         [("FAIL", name, "setup: error: ValueError") for name in CHECK_NAMES])
        self.assertEqual(last_line(proc), "RESULT FAIL")
        self.assertEqual(self.server.requests, [])


@needs_node
class RateLimitRun(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.helper = _write_helper(Path(cls.tmp.name), STUB_HELPER_SRC, "helper.py")
        cls.server = FakeSyncServer(rate_limit=5, probe_verifier=STUB_VERIFIER)
        base = cls.server.start()
        try:
            cls.proc = run_sync(base, cls.helper)
        finally:
            cls.server.stop()

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def test_a_rate_limit_answer_fails_each_check_it_reaches_with_the_code(self):
        self.assertEqual(self.proc.returncode, 1, self.proc.stdout + self.proc.stderr)
        self.assertEqual(last_line(self.proc), "RESULT FAIL")
        failing = {name: reason for status, name, reason in verdict_rows(self.proc)
                   if status == "FAIL"}
        self.assertEqual(sorted(failing), ["sync-delete-applied", "sync-pull-cursor-walk",
                                           "sync-refusals"])
        for name, reason in failing.items():
            with self.subTest(check=name):
                self.assertEqual(reason, "HTTP 429, not retried")


if __name__ == "__main__":
    unittest.main()
