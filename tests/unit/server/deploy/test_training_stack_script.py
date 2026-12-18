"""Tests for the training stack proof script (prove_training_e2e_stack.py).

Runs go against FakeTrainingServer. A broken check prints FAIL with its exact reason, its dependents
print "not run", and no other check passes with it.
"""

import ast
import contextlib
import io
import os
import secrets
import stat
import subprocess
import sys
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))  # the fixture sits beside this file
from training_stack_fake import MODEL_BYTES, FakeTrainingServer  # noqa: E402

BASE = HERE.parents[3]
SCRIPTS = BASE / "server/modules/deploy/scripts"
SCRIPT = SCRIPTS / "prove_training_e2e_stack.py"
LIB = SCRIPTS / "prove_training_stack_lib.py"
sys.path.insert(0, str(SCRIPTS))
import prove_training_e2e_stack as prove  # noqa: E402
CHECKS = ["upload", "start-poll", "model", "refusal", "stop-by-delete"]
USER_TOKEN = "tok-user-" + secrets.token_urlsafe(24)
OTHER_TOKEN = "tok-other-" + secrets.token_urlsafe(24)
PLANTED = [USER_TOKEN, OTHER_TOKEN, MODEL_BYTES.decode("ascii")]
SECRET_WORDS = ("token", "password", "model_bytes", "body")
NOT_RUN = "FAIL %s: not run: %s failed"  # <blamed> is the name of the root check that failed

# The exact reasons, as the script's check functions print them (lib check_* bodies).
R_UPLOAD = "FAIL upload: a sample is refused"
R_UPLOAD_COUNT = "FAIL upload: the stored count does not match the upload"
R_DELETE = "FAIL upload: the samples could not be cleared before the upload"
R_NEVER_DONE = "FAIL start-poll: the job did not finish in time"
R_JOB_FAILS = "FAIL start-poll: the job failed"
R_SHA = "FAIL model: the archive checksum does not match its header"
R_SIZE = "FAIL model: the archive size does not match its header"
R_EMPTY = "FAIL model: the archive is empty or over the limit"
R_READS_JOB = "FAIL refusal: another account could read the job"
R_READS_MODEL = "FAIL refusal: another account could read the model"
R_UNKNOWN = "FAIL refusal: an unknown job and another account's job are answered differently"
R_BLIND = "FAIL refusal: the job is not answered as not found"
R_NO_TOKEN = "FAIL refusal: a request without a token is not refused"
R_NO_TOKEN_DIFF = "FAIL refusal: a request without a token is answered differently for an unknown job"
R_STOP_NOT_204 = "FAIL stop-by-delete: the samples were not deleted"
R_STOP_SURVIVES = "FAIL stop-by-delete: the job did not end failed after the sample delete"
R_STOP_FAILURE = "FAIL stop-by-delete: the job failure is not too_few_samples"
R_MODEL_SURVIVES = "FAIL stop-by-delete: the model is still served after its delete"


def _expect(over):
    """The expected check lines of a run: all PASS, with the given lines replaced."""
    return {**{n: "PASS " + n for n in CHECKS}, **over}


def _after_upload(line):
    """The upload line, and every later check blamed on upload."""
    blamed = {n: NOT_RUN % (n, "upload") for n in CHECKS[1:]}
    return _expect({**blamed, "upload": line})


def _after_start_poll(line):
    """The start-poll line, and the checks that depend on it (all blame start-poll)."""
    blamed = {n: NOT_RUN % (n, "start-poll") for n in ("model", "refusal", "stop-by-delete")}
    return _expect({**blamed, "start-poll": line})


# Each break: the exact line every check must print.
BREAKS = {
    "BREAK_UPLOAD": _after_upload(R_UPLOAD),
    "BREAK_UPLOAD_COUNT": _after_upload(R_UPLOAD_COUNT),
    "BREAK_NEVER_DONE": _after_start_poll(R_NEVER_DONE),
    "BREAK_JOB_FAILS": _after_start_poll(R_JOB_FAILS),
    "BREAK_MODEL_SHA": _expect({"model": R_SHA}),
    "BREAK_MODEL_SIZE": _expect({"model": R_SIZE}),
    "BREAK_MODEL_EMPTY": _expect({"model": R_EMPTY}),
    "BREAK_REFUSAL_READS_JOB": _expect({"refusal": R_READS_JOB}),
    "BREAK_REFUSAL_READS_MODEL": _expect({"refusal": R_READS_MODEL}),
    "BREAK_REFUSAL_UNKNOWN_DIFFERS": _expect({"refusal": R_UNKNOWN}),
    "BREAK_REFUSAL_BLIND": _expect({"refusal": R_BLIND}),
    "BREAK_NO_TOKEN_OK": _expect({"refusal": R_NO_TOKEN}),
    "BREAK_STOP_NOT_204": _expect({"stop-by-delete": R_STOP_NOT_204}),
    "BREAK_STOP_JOB_SURVIVES": _expect({"stop-by-delete": R_STOP_SURVIVES}),
    "BREAK_STOP_WRONG_FAILURE": _expect({"stop-by-delete": R_STOP_FAILURE}),
    "BREAK_MODEL_SURVIVES": _expect({"stop-by-delete": R_MODEL_SURVIVES}),
    "BREAK_NO_TOKEN_JOB_DIFFERS": _expect({"refusal": R_NO_TOKEN_DIFF}),
    "BREAK_DELETE_SAMPLES_REFUSED": _after_upload(R_DELETE),
    "BREAK_DELETE_SAMPLES_200": _after_upload(R_DELETE),
}


def _run(base, *extra, drop=()):
    """The script against a base URL, with both tokens in the environment except the dropped names."""
    env = dict(os.environ, PROVE_USER_TOKEN=USER_TOKEN, PROVE_OTHER_TOKEN=OTHER_TOKEN)
    for name in drop:
        env.pop(name, None)
    argv = [sys.executable, "-B", str(SCRIPT), base, "--interval", "0.05", "--timeout", "2"] + list(extra)
    return subprocess.run(argv, capture_output=True, text=True, timeout=300, env=env)


def _check_lines(proc):
    """The check lines of the checks. The selftest's own selftest- lines are left out."""
    return [x for x in proc.stdout.splitlines()
            if x[:5] in ("PASS ", "FAIL ", "SKIP ") and not x[5:].startswith("selftest-")]


def _by_name(proc):
    """Check lines keyed by check name, the whole line as the value."""
    return {line[5:].split(":")[0]: line for line in _check_lines(proc)}


def _last(proc):
    return (proc.stdout.splitlines() or ["no output"])[-1]


SKIP_ENTRY = ("planted", lambda net, ctx: ("SKIP", "planted"), None)
FAIL_ENTRY = ("planted", lambda net, ctx: ("FAIL", "planted"), None)


def planted_run(entry):
    """Run main in process against a fake, plus an optional check (None adds none). Returns (rc, lines)."""
    server = FakeTrainingServer(USER_TOKEN, OTHER_TOKEN)
    server.start()
    out, plan = io.StringIO(), prove.PLAN + ((entry,) if entry else ())
    env = {"PROVE_USER_TOKEN": USER_TOKEN, "PROVE_OTHER_TOKEN": OTHER_TOKEN}
    try:
        with mock.patch.dict(os.environ, env), mock.patch.object(prove, "PLAN", plan), contextlib.redirect_stdout(out):
            rc = prove.main([server.base, "--interval", "0.05", "--timeout", "2"])
    finally:
        server.stop()
    return rc, out.getvalue().splitlines()


def assert_skip_run(case, rc, lines):
    """A planted SKIP is printed on its own line, and the run ends RESULT INCOMPLETE with exit 2."""
    case.assertIn("SKIP planted: planted", lines)
    case.assertEqual((rc, lines[-1]), (2, "RESULT INCOMPLETE"))
    case.assertIn("cleanup: ok", lines, "the cleanup line prints before the RESULT on a planted SKIP")
    case.assertLess(lines.index("cleanup: ok"), lines.index("RESULT INCOMPLETE"))


def _where(proc):
    return "training stack proof: exit %s, stdout %r, stderr %r" % (proc.returncode, proc.stdout, proc.stderr)


class TrainingStackScriptRuns(unittest.TestCase):
    longMessage = False

    def _serve(self, break_=None):
        server = FakeTrainingServer(USER_TOKEN, OTHER_TOKEN, break_)
        self.addCleanup(server.stop)
        server.start()
        return server

    def test_green_run_prints_five_passes_in_order(self):
        """Catches a script that skips or reorders a check, prints a SKIP on a healthy stack, or ends without RESULT PASS."""
        proc = _run(self._serve().base)
        self.assertEqual(proc.returncode, 0, _where(proc))
        self.assertEqual(_check_lines(proc), ["PASS " + n for n in CHECKS], _where(proc))
        self.assertFalse(any(x.startswith("SKIP") for x in proc.stdout.splitlines()), _where(proc))
        self.assertEqual(_last(proc), "RESULT PASS", _where(proc))

    def test_each_break_fails_its_check_and_no_dependent_passes(self):
        """Catches a broken check that still reads PASS, or a dependent that reads PASS after its input failed."""
        for name, expected in BREAKS.items():
            with self.subTest(case=name):
                proc = _run(self._serve(name).base)
                self.assertEqual(proc.returncode, 1, _where(proc))
                self.assertEqual(_last(proc), "RESULT FAIL", _where(proc))
                found = _by_name(proc)
                for check, prefix in expected.items():
                    self.assertTrue(found.get(check, "missing").startswith(prefix),
                                    "training stack proof: break %s, expected %r: %s" % (name, prefix, _where(proc)))

    def test_stop_by_delete_sends_nothing_after_a_failed_start_poll(self):
        """Catches a stop-by-delete that starts a second job or deletes the samples when start-poll failed."""
        for name in ("BREAK_NEVER_DONE", "BREAK_JOB_FAILS"):
            with self.subTest(case=name):
                server = self._serve(name)
                proc = _run(server.base)
                self.assertIn("FAIL stop-by-delete: not run: start-poll failed", proc.stdout.splitlines(), _where(proc))
                self.assertEqual(server.requests.count(("POST", "/v1/training/jobs")), 1, _where(proc))
                # the end of the request log is the run's cleanup deletes, so the check sent nothing after start-poll
                tail = [("DELETE", "/v1/training/samples"), ("DELETE", "/v1/training/model")]
                self.assertEqual(server.requests[-2:], tail, _where(proc))

    def test_failed_run_leaves_no_samples_behind(self):
        """Catches a failed run that leaves samples on the account, which the next upload would count."""
        for name in ("BREAK_NEVER_DONE", "BREAK_UPLOAD_COUNT"):
            with self.subTest(case=name):
                server = self._serve(name)
                proc = _run(server.base)
                self.assertEqual(proc.returncode, 1, _where(proc))
                self.assertEqual(server.samples_held("user"), 0, "training stack proof: samples left in break " + name)

    def test_leftover_samples_are_cleared_before_the_upload(self):
        """Catches an upload that keeps a leftover sample: each upload receipt must count from the first sample."""
        server = self._serve()
        for kind in ("wake", "send"):
            server.seed_sample(kind, "left-" + kind)
        proc = _run(server.base)
        want = ["PASS " + n for n in CHECKS]
        self.assertEqual((_check_lines(proc), _last(proc)), (want, "RESULT PASS"), _where(proc))

    def test_missing_token_is_a_gate_before_any_request(self):
        """Catches a run that sends a request without a token, or prints a PASS line with a token missing."""
        for var in ("PROVE_USER_TOKEN", "PROVE_OTHER_TOKEN"):
            with self.subTest(var=var):
                server = self._serve()
                proc = _run(server.base, drop=(var,))
                self.assertEqual(proc.returncode, 1, _where(proc))
                self.assertIn("FAIL gate-token: %s is not set" % var, proc.stdout.splitlines(), _where(proc))
                self.assertEqual(_last(proc), "RESULT FAIL", _where(proc))
                self.assertFalse(any(x.startswith("PASS") for x in proc.stdout.splitlines()), _where(proc))
                self.assertEqual(server.requests, [], "training stack proof: a request reached the fake before the token gate")

    def test_planted_values_never_reach_output(self):
        """Catches a token, a model byte or a response body appearing in stdout or stderr of any run."""
        for name in (None, "BREAK_MODEL_SHA", "BREAK_REFUSAL_READS_MODEL", "BREAK_STOP_WRONG_FAILURE"):
            with self.subTest(case=name):
                server = self._serve(name)
                proc = _run(server.base)
                self.assertTrue(server.requests, "training stack proof: no request reached the fake")
                output = proc.stdout + proc.stderr
                for secret in PLANTED:
                    self.assertNotIn(secret, output, "training stack proof: a planted value reached the output")

    def test_usage_error_exits_2(self):
        """Catches a bad option that is read as a run, which would exit 1 or 0 instead of 2."""
        for extra in (["--no-such-option"], ["--interval", "abc"]):
            with self.subTest(extra=extra):
                argv = [sys.executable, "-B", str(SCRIPT), "http://127.0.0.1:9"] + extra
                proc = subprocess.run(argv, capture_output=True, text=True, timeout=120)
                self.assertEqual(proc.returncode, 2, _where(proc))


class TrainingStackScriptResult(unittest.TestCase):
    longMessage = False

    def test_skip_status_ends_incomplete_with_exit_2(self):
        """Catches a finish that reads a planted SKIP as a pass, or ends that run with RESULT PASS or RESULT FAIL."""
        rc, lines = planted_run(SKIP_ENTRY)
        assert_skip_run(self, rc, lines)

    def test_fail_status_ends_fail_and_all_pass_ends_pass(self):
        """Catches a finish that does not end a planted FAIL with RESULT FAIL, or an all-PASS run without RESULT PASS."""
        rc, lines = planted_run(FAIL_ENTRY)
        self.assertEqual((rc, "FAIL planted: planted" in lines, lines[-1]), (1, True, "RESULT FAIL"), str(lines))
        # The cleanup line prints before the RESULT line on every run, and RESULT is last.
        rc, lines = planted_run(None)
        self.assertEqual((rc, lines), (0, ["PASS " + n for n in CHECKS] + ["cleanup: ok"] + ["RESULT PASS"]), str(lines))

    def test_no_status_at_all_ends_incomplete_with_exit_2(self):
        """Catches a finish that reads an empty status list as a pass."""
        with contextlib.redirect_stdout(io.StringIO()) as out:
            rc = prove.finish([])
        self.assertEqual((rc, out.getvalue().splitlines()), (2, ["RESULT INCOMPLETE"]), "training stack proof: empty")


class TrainingStackScriptRules(unittest.TestCase):
    longMessage = False

    def test_script_files_follow_the_file_rules(self):
        """Catches a script file that breaks a file rule: mode, length, ASCII, newline, imports or a printed secret."""
        allowed = set(getattr(sys, "stdlib_module_names", ())) | {LIB.stem}
        for path in (SCRIPT, LIB):
            with self.subTest(file=path.name):
                msg = "training stack proof: %s breaks a file rule" % path.name
                self.assertTrue(path.exists(), "training stack proof: %s is missing" % path.name)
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
                    if isinstance(node, ast.Call) and (getattr(node.func, "id", None) == "print"
                                                       or getattr(node.func, "attr", None) == "format"):
                        for arg in list(node.args) + [k.value for k in node.keywords]:
                            leaks += [s.id for s in ast.walk(arg) if isinstance(s, ast.Name)
                                      and any(w in s.id.lower() for w in SECRET_WORDS)]
                self.assertEqual(leaks, [], msg)


if __name__ == "__main__":
    unittest.main()
