"""Tests of the training stack proof's --selftest.

The selftest runs the same check code against an in-process model of the routes, with no socket.
A broken check must print its FAIL on its own line, and only its dependents may print not run.
"""

import os
import shutil
import subprocess
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))  # the fixtures sit beside this file
import test_training_stack_mutants as mut  # noqa: E402
import test_training_stack_script as base  # noqa: E402

DUMMY_BASE = "http://127.0.0.1:9"  # the selftest makes no request; the socket guard proves it
# Runs the script with sockets forbidden: any socket creation ends the child with exit 3.
WRAPPER = """import os, runpy, socket, sys
def _deny(*args, **kwargs):
    sys.stderr.write("training stack proof: socket attempted in selftest\\n"); sys.stderr.flush(); os._exit(3)
class _NoSocket(socket.socket):
    def __init__(self, *args, **kwargs):
        _deny()
socket.socket = _NoSocket
socket.create_connection = _deny
sys.argv = sys.argv[1:]
sys.path.insert(0, os.path.dirname(sys.argv[0]))
runpy.run_path(sys.argv[0], run_name="__main__")
"""
# The checks that cannot run when this one fails: the script's PLAN, transitively, blaming the failed check.
DEPENDENTS = {"upload": tuple(base.CHECKS[1:]),
              "start-poll": ("model", "refusal", "stop-by-delete")}
# The planted failures of the script's selftest, each on its own "PASS <name>: caught" line.
SELFTEST_PLANTED = ["selftest-upload", "selftest-job-failed", "selftest-model-sha", "selftest-refusal-leak"]


class TrainingStackSelftest(unittest.TestCase):
    longMessage = False

    def test_selftest_runs_five_passes_with_no_socket(self):
        """Catches a selftest that opens any socket, or that prints check lines other than the PASS lines."""
        argv = [sys.executable, "-B", "-c", WRAPPER, str(base.SCRIPT), "--selftest", DUMMY_BASE]
        proc = subprocess.run(argv, capture_output=True, text=True, timeout=300)
        self.assertEqual(proc.returncode, 0, base._where(proc))
        self.assertNotIn("socket attempted", proc.stderr, base._where(proc))
        self.assertEqual(base._check_lines(proc), ["PASS " + n for n in base.CHECKS], base._where(proc))
        self.assertEqual(base._last(proc), "RESULT PASS", base._where(proc))

    def test_selftest_runs_the_real_check_code(self):
        """Catches a selftest that does not call the real check functions: a broken check prints its FAIL,
        its dependents print not run, and every other check still prints PASS."""
        for name in base.CHECKS:
            with self.subTest(check=name):
                script, root = mut.copy_scripts(mut.FUNCTION[name], '("FAIL", "mutant")')
                self.addCleanup(shutil.rmtree, root, True)
                env = dict(os.environ, PROVE_USER_TOKEN=base.USER_TOKEN, PROVE_OTHER_TOKEN=base.OTHER_TOKEN)
                proc = subprocess.run([sys.executable, "-B", str(script), DUMMY_BASE, "--selftest"],
                                      capture_output=True, text=True, timeout=300, env=env)
                self.assertEqual(base._by_name(proc).get(name), "FAIL %s: mutant" % name, base._where(proc))
                self.assertEqual(proc.returncode, 1, base._where(proc))
                self.assertEqual(base._last(proc), "RESULT FAIL", base._where(proc))
                for other in base.CHECKS:
                    if other == name:
                        continue
                    want = base.NOT_RUN % (other, name) if other in DEPENDENTS.get(name, ()) else "PASS " + other
                    self.assertEqual(base._by_name(proc).get(other), want, base._where(proc))

    def test_each_planted_failure_is_caught_on_its_own_line(self):
        """Catches a planted failure that the selftest does not report as caught, or a planted case this file does not list."""
        argv = [sys.executable, "-B", "-c", WRAPPER, str(base.SCRIPT), "--selftest", DUMMY_BASE]
        proc = subprocess.run(argv, capture_output=True, text=True, timeout=300)
        lines = proc.stdout.splitlines()
        for name in SELFTEST_PLANTED:
            self.assertIn("PASS %s: caught" % name, lines, base._where(proc))
        planted_lines = [x for x in lines if x.startswith(("PASS selftest-", "FAIL selftest-"))]
        self.assertEqual(planted_lines, ["PASS %s: caught" % n for n in SELFTEST_PLANTED], base._where(proc))


if __name__ == "__main__":
    unittest.main()
