"""Tests for the dictation proof script (prove_dictation_e2e.py), run as a subprocess.
Each run goes against FakeDictationServer (dictation_fake.py). A broken check prints FAIL
with its fixed reason, its dependents print "not run", and none passes.
"""

import ast
import os
import socket
import stat
import subprocess
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))  # the fixture sits beside this file; a run under -I skips the script folder
from dictation_fake import FakeDictationServer  # noqa: E402

BASE = HERE.parents[3]
SCRIPT = BASE / "server/modules/deploy/scripts/prove_dictation_e2e.py"
LIB = BASE / "server/modules/deploy/scripts/prove_dictation_lib.py"
HELPER = BASE / "server/modules/deploy/scripts/prove_account_crypto.mjs"
PASSWORD = "pw-" + os.urandom(12).hex()
CHECKS = ["agent-submit", "job-poll", "result-text", "sealed-copy-opened", "wrong-token-refused"]
UNREACHABLE = "whisper-server: the transcription service is unreachable"
SECRET_WORDS = ("token", "password", "box_priv")
SKIP_NODE = "node 20.19 or newer is missing or too old; the dictation script runs need it"
NOT_RUN = "FAIL %s: not run: %s failed"


def _expect(over):
    """The five expected lines of a run: all PASS, with the given lines replaced."""
    lines = {n: "PASS " + n for n in CHECKS}
    lines.update(over)
    return lines


# Each break, with the prefix every check's line must start with (the fixed reasons).
BREAKS = {
    "submit_wrong_status": _expect({
        "agent-submit": "FAIL agent-submit: submit refused (HTTP 200)",
        "job-poll": NOT_RUN % ("job-poll", "agent-submit"),
        "result-text": NOT_RUN % ("result-text", "agent-submit"),
        "sealed-copy-opened": NOT_RUN % ("sealed-copy-opened", "agent-submit")}),
    "poll_never_done": _expect({
        "job-poll": "FAIL job-poll: timed out after ",
        "result-text": NOT_RUN % ("result-text", "job-poll"),
        "sealed-copy-opened": NOT_RUN % ("sealed-copy-opened", "job-poll")}),
    "result_no_text": _expect({
        "result-text": "FAIL result-text: result has no text member",
        "sealed-copy-opened": NOT_RUN % ("sealed-copy-opened", "result-text")}),
    "sealed_flipped": _expect({
        "sealed-copy-opened": "FAIL sealed-copy-opened: the owner could not open the sealed copy"}),
    "sealed_other_text": _expect({
        "sealed-copy-opened": "FAIL sealed-copy-opened: the opened text differs from the polled result"}),
    "wrong_token_accepted": _expect({
        "wrong-token-refused": "FAIL wrong-token-refused: POST answered HTTP "}),
}

# Runs the script with sockets forbidden: any socket creation ends the child with exit 3.
WRAPPER = """import os, runpy, socket, sys
def _deny(*args, **kwargs):
    sys.stderr.write("dictation proof: socket attempted in selftest\\n"); sys.stderr.flush(); os._exit(3)
class _NoSocket(socket.socket):
    def __init__(self, *args, **kwargs):
        _deny()
socket.socket = _NoSocket
socket.create_connection = _deny
sys.argv = sys.argv[1:]
sys.path.insert(0, os.path.dirname(sys.argv[0]))
runpy.run_path(sys.argv[0], run_name="__main__")
"""


def _node_ok():
    try:
        ver = subprocess.run(["node", "--version"], capture_output=True, text=True, timeout=30).stdout
        return tuple(int(x) for x in ver.strip().lstrip("v").split(".")[:2]) >= (20, 19)
    except (OSError, ValueError, subprocess.SubprocessError):
        return False


NODE_OK = _node_ok()


def _run(base, *extra, helper=True, node=None):
    argv = [sys.executable, "-B", str(SCRIPT), base] + (["--crypto-helper", str(HELPER)] if helper else [])
    argv += (["--node", node] if node else []) + ["--interval", "0.05", "--timeout", "5"] + list(extra)
    env = dict(os.environ, PROVE_ACCOUNT_PASSWORD=PASSWORD)
    return subprocess.run(argv, capture_output=True, text=True, timeout=300, env=env)


def _checks(proc):
    found = {}
    for line in proc.stdout.splitlines():
        if line[:5] in ("PASS ", "FAIL ", "SKIP "):
            found[line[5:].split(":")[0]] = line
    return found


def _line(proc, name):
    return _checks(proc).get(name, "missing: no line for " + name)


def _last(proc):
    return (proc.stdout.splitlines() or ["no output"])[-1]


def _where(proc):
    return "dictation proof: exit %s, stdout %r, stderr %r" % (proc.returncode, proc.stdout, proc.stderr)


@unittest.skipUnless(NODE_OK, SKIP_NODE)
class DictationScriptRuns(unittest.TestCase):
    longMessage = False

    def _serve(self, **knobs):
        server = FakeDictationServer(PASSWORD, str(HELPER), "node")
        self.addCleanup(server.stop)
        for name, value in knobs.items():
            setattr(server, name, value)
        server.start()
        return server

    def test_green_run_prints_five_passes_in_order(self):
        """Catches a script that skips or reorders a check, prints a SKIP on a healthy stack, or ends without RESULT PASS."""
        proc = _run(self._serve().base)
        lines = proc.stdout.splitlines()
        self.assertEqual(proc.returncode, 0, _where(proc))
        checks = [x for x in lines if x[:5] in ("PASS ", "FAIL ", "SKIP ")]
        self.assertEqual(checks, ["PASS " + n for n in CHECKS], _where(proc))
        self.assertFalse(any(x.startswith("SKIPPED") for x in lines), _where(proc))
        self.assertIn("NOTE agent-token-revoked", lines, _where(proc))
        self.assertEqual(_last(proc), "RESULT PASS", _where(proc))

    def test_each_break_fails_its_check_and_no_dependent_passes(self):
        """Catches a broken check that still reads PASS, or a dependent that reads PASS after its input failed."""
        for name, expected in BREAKS.items():
            with self.subTest(case=name):
                proc = _run(self._serve(breaks={name}).base)
                self.assertEqual(proc.returncode, 1, _where(proc))
                self.assertEqual(_last(proc), "RESULT FAIL", _where(proc))
                for check, prefix in expected.items():
                    self.assertTrue(_line(proc, check).startswith(prefix),
                                    "dictation proof: break %s, expected %r: %s" % (name, prefix, _where(proc)))

    def test_unreachable_service_skips_and_still_passes(self):
        """Catches a SKIP that fails the run, a missing SKIPPED summary, or a SKIP that is read as a PASS."""
        proc = _run(self._serve(service="unreachable").base)
        self.assertEqual(proc.returncode, 0, _where(proc))
        expect = _expect({"result-text": "SKIP result-text: " + UNREACHABLE,
                          "sealed-copy-opened": "SKIP sealed-copy-opened: " + UNREACHABLE})
        for check, line in expect.items():
            self.assertEqual(_line(proc, check), line, _where(proc))
        self.assertIn("SKIPPED result-text sealed-copy-opened", proc.stdout.splitlines(), _where(proc))
        self.assertEqual(_last(proc), "RESULT PASS", _where(proc))

    def test_timed_out_and_request_failed_are_failures_not_skips(self):
        """Catches a whisper timeout or request error read as an unreachable service, which would skip and pass."""
        for service in ("timed_out", "request_failed"):
            with self.subTest(service=service):
                proc = _run(self._serve(service=service).base)
                self.assertEqual(proc.returncode, 1, _where(proc))
                self.assertEqual(_line(proc, "job-poll"), "FAIL job-poll: job failed (not unreachable)", _where(proc))
                self.assertEqual(_line(proc, "result-text"), NOT_RUN % ("result-text", "job-poll"), _where(proc))
                self.assertEqual(_last(proc), "RESULT FAIL", _where(proc))

    def test_a_skip_never_hides_a_failure(self):
        """Catches a run that reads RESULT PASS because two checks were skipped while wrong-token-refused failed."""
        proc = _run(self._serve(service="unreachable", breaks={"wrong_token_accepted"}).base)
        self.assertEqual(proc.returncode, 1, _where(proc))
        self.assertEqual(_line(proc, "result-text"), "SKIP result-text: " + UNREACHABLE, _where(proc))
        self.assertTrue(_line(proc, "wrong-token-refused").startswith("FAIL wrong-token-refused: POST"), _where(proc))
        self.assertEqual(_last(proc), "RESULT FAIL", _where(proc))

    def test_keyed_account_needs_the_reset_flag(self):
        """Catches a keyed account reset without the flag, a token minted on that refused run, or a reset out of order."""
        server = self._serve(keyed=True)
        proc = _run(server.base)
        self.assertEqual(proc.returncode, 1, _where(proc))
        self.assertEqual(_line(proc, "agent-submit"),
                         "FAIL agent-submit: the account already has keys; run again with --allow-account-reset",
                         _where(proc))
        self.assertNotIn(("POST", "/v1/admin/agent-tokens"), server.requests, _where(proc))
        self.assertEqual(_last(proc), "RESULT FAIL", _where(proc))
        server = self._serve(keyed=True)
        proc = _run(server.base, "--allow-account-reset")
        self.assertEqual(proc.returncode, 0, _where(proc))
        self.assertEqual(_last(proc), "RESULT PASS", _where(proc))
        order = [("POST", "/v1/admin/reset-account"), ("POST", "/v1/auth/complete-reset"), ("POST", "/v1/auth/keys")]
        spots = [server.requests.index(x) if x in server.requests else -1 for x in order]
        self.assertTrue(min(spots) >= 0 and spots == sorted(spots),
                        "dictation proof: reset order was %r" % (server.requests,))

    def test_sealed_copy_count_and_wait(self):
        """Catches two new sealed copies read as one, a late copy that is not waited for, or a missing copy that still passes."""
        proc = _run(self._serve(extra_sealed=True).base)
        self.assertEqual(proc.returncode, 1, _where(proc))
        self.assertEqual(_line(proc, "sealed-copy-opened"),
                         "FAIL sealed-copy-opened: more than one new sealed copy", _where(proc))
        proc = _run(self._serve(sealed_delay_polls=3).base)
        self.assertEqual(proc.returncode, 0, _where(proc))
        self.assertEqual(_last(proc), "RESULT PASS", _where(proc))
        proc = _run(self._serve(sealed_delay_polls=10 ** 6).base)
        self.assertEqual(proc.returncode, 1, _where(proc))
        self.assertTrue(_line(proc, "sealed-copy-opened").startswith(
            "FAIL sealed-copy-opened: no sealed copy arrived within "), _where(proc))

    def test_planted_secrets_never_reach_output(self):
        """Catches the password, an issued token or the stored result text appearing in stdout or stderr of any run."""
        scenarios = [((), {}), (("--allow-account-reset",), {"keyed": True}),
                     ((), {"breaks": {"sealed_other_text"}}), ((), {"service": "unreachable"})]
        for extra, knobs in scenarios:
            with self.subTest(knobs=sorted(knobs)):
                server = self._serve(**knobs)
                proc = _run(server.base, *extra)
                self.assertTrue(server.user_tokens, "dictation proof: no token was issued, so none is in play")
                planted = [PASSWORD, "Dictation proof result."] + sorted(server.user_tokens)
                planted += [rec["secret"] for rec in server.agents.values()]
                for secret in planted:
                    self.assertNotIn(secret, proc.stdout + proc.stderr, "dictation proof: a planted secret appeared in output")

    def test_gate_node_stops_before_any_request(self):
        """Catches a run that sends a request when node cannot be started."""
        server = self._serve()
        proc = _run(server.base, node=str(HERE / "no-such-node-binary"))
        self.assertEqual(proc.returncode, 1, _where(proc))
        self.assertTrue(_line(proc, "gate-node").startswith("FAIL gate-node: "), _where(proc))
        self.assertEqual(_last(proc), "RESULT FAIL", _where(proc))
        self.assertEqual(server.requests, [], "dictation proof: a request was sent before the node gate")

    def test_gate_helper_needs_a_crypto_helper(self):
        """Catches a run with no --crypto-helper that does not stop at gate-helper before any request."""
        server = self._serve()
        proc = _run(server.base, helper=False)
        self.assertEqual(proc.returncode, 1, _where(proc))
        self.assertIn("FAIL gate-helper: no --crypto-helper given", proc.stdout.splitlines(), _where(proc))
        self.assertEqual(_last(proc), "RESULT FAIL", _where(proc))
        self.assertEqual(server.requests, [], "dictation proof: a request was sent without a helper")

    def test_request_error_is_a_failure_with_no_traceback(self):
        """Catches a dead server that ends the run with a traceback, or a request error read as a skip or a pass."""
        probe = socket.socket()
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]
        probe.close()
        proc = _run("http://127.0.0.1:%d" % port)
        self.assertEqual(proc.returncode, 1, _where(proc))
        self.assertEqual(_line(proc, "agent-submit"), "FAIL agent-submit: request failed", _where(proc))
        self.assertEqual(_line(proc, "wrong-token-refused"), "FAIL wrong-token-refused: request failed", _where(proc))
        self.assertNotIn("Traceback", proc.stdout + proc.stderr, _where(proc))
        self.assertEqual(_last(proc), "RESULT FAIL", _where(proc))

    def test_selftest_runs_five_passes_with_no_socket(self):
        """Catches a selftest that opens any socket, or that prints other check lines than the five passes."""
        argv = [sys.executable, "-B", "-c", WRAPPER, str(SCRIPT), "--selftest", "--crypto-helper", str(HELPER)]
        proc = subprocess.run(argv, capture_output=True, text=True, timeout=300)
        self.assertEqual(proc.returncode, 0, _where(proc))
        self.assertNotIn("socket attempted", proc.stderr, _where(proc))
        checks = [x for x in proc.stdout.splitlines() if x[:5] in ("PASS ", "FAIL ", "SKIP ")]
        self.assertEqual(checks, ["PASS " + n for n in CHECKS], _where(proc))
        self.assertEqual(_last(proc), "RESULT PASS", _where(proc))


class DictationScriptRules(unittest.TestCase):
    longMessage = False

    def test_script_files_follow_the_file_rules(self):
        """Catches a script file that is missing, not mode 0755, over 300 lines, not ASCII, not newline-ended, imports outside the standard library, or prints a secret name."""
        allowed = set(getattr(sys, "stdlib_module_names", ())) | {"prove_account_lib", "prove_dictation_lib"}
        for path in (SCRIPT, LIB):
            with self.subTest(file=path.name):
                msg = "dictation proof: %s breaks a file rule" % path.name
                self.assertTrue(path.exists(), "dictation proof: %s is missing" % path.name)
                text = path.read_text()
                self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o755, msg)
                self.assertLessEqual(len(text.splitlines()), 300, msg)
                self.assertTrue(text.endswith("\n"), msg)
                self.assertTrue(text.isascii(), msg)
                self.assertFalse(any(x != x.rstrip() for x in text.splitlines()), msg)
                tree = ast.parse(text)
                names = []
                for node in ast.walk(tree):
                    if isinstance(node, ast.Import):
                        names += [a.name.split(".")[0] for a in node.names]
                    elif isinstance(node, ast.ImportFrom):
                        names.append("." if node.level else node.module.split(".")[0])
                self.assertEqual(sorted(set(names) - allowed), [], msg)
                leaks = []
                for node in ast.walk(tree):
                    if isinstance(node, ast.Call) and getattr(node.func, "id", None) == "print" or \
                            isinstance(node, ast.Call) and getattr(node.func, "attr", None) == "format":
                        for arg in list(node.args) + [k.value for k in node.keywords]:
                            leaks += [s.id for s in ast.walk(arg) if isinstance(s, ast.Name)
                                      and any(w in s.id.lower() for w in SECRET_WORDS)]
                self.assertEqual(leaks, [], msg)


if __name__ == "__main__":
    unittest.main()
