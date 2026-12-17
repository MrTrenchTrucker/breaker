"""Tests that the dictation proof can catch a broken check of its own.
Each test works on a COPY of the script files in a temporary folder. A check function is
replaced by a body that always answers, and the run must show that the proof notices.
"""

import ast
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))  # the fixtures sit beside this file; a run under -I skips the script folder
import test_dictation_e2e_script as base  # noqa: E402

SCRIPTS = base.SCRIPT.parent
VECTORS = base.BASE / "shared/modules/api-contracts/examples/sealed_copy_vector.json"
COPIED = ["prove_dictation_e2e.py", "prove_dictation_lib.py", "prove_account_lib.py"]
FUNCTION = {name: "check_" + name.replace("-", "_") for name in base.CHECKS}
# The line of the sealed-copy check that leaves out the copies listed before the submit.
BEFORE_FILTER = ('r.get("id") not in ctx["before"]]', 'r.get("id") is not None]')
BREAK_OF = {"agent-submit": "submit_wrong_status", "job-poll": "poll_never_done",
            "result-text": "result_no_text", "sealed-copy-opened": "sealed_flipped",
            "wrong-token-refused": "wrong_token_accepted"}


def _replace_body(source, function, answer):
    """Source text with the whole body of one top-level function replaced by `return <answer>`."""
    tree = ast.parse(source)
    node = [n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == function]
    if len(node) != 1:
        return None
    lines = source.splitlines()
    first, last = node[0].body[0].lineno, node[0].end_lineno
    if first <= node[0].lineno:
        return None  # a one-line function has no body line of its own to replace
    return "\n".join(lines[:first - 1] + ["    return " + answer] + lines[last:]) + "\n"


@unittest.skipUnless(base.NODE_OK, base.SKIP_NODE)
class DictationProofCatchesItsOwnBreaks(unittest.TestCase):
    longMessage = False

    def _copy(self, function=None, answer=None, text=None):
        """A temporary copy of the script files, with one check function replaced when asked."""
        for need in (base.SCRIPT, base.LIB):
            self.assertTrue(need.is_file() and need.stat().st_size > 0,
                            "dictation mutants: %s is missing or empty, nothing to copy" % need.name)
        root = Path(tempfile.mkdtemp(prefix="dictation-mutant-"))
        self.addCleanup(shutil.rmtree, root, True)
        folder = root / "server/modules/deploy/scripts"  # the script finds its default vectors file from its own place
        folder.mkdir(parents=True)
        for name in COPIED:
            shutil.copy(SCRIPTS / name, folder / name)
        if function:
            lib = folder / "prove_dictation_lib.py"
            changed = _replace_body(lib.read_text(), function, answer)
            self.assertIsNotNone(changed, "dictation mutants: no single top-level function %s in the lib" % function)
            lib.write_text(changed)
        if text:
            lib = folder / "prove_dictation_lib.py"
            source = lib.read_text()
            self.assertEqual(source.count(text[0]), 1, "dictation mutants: the text to change is not found once")
            lib.write_text(source.replace(text[0], text[1]))
        return folder / "prove_dictation_e2e.py"

    def _run(self, script, *argv, base_url=None):
        cmd = [sys.executable, "-B", str(script)] + ([base_url] if base_url else [])
        cmd += ["--crypto-helper", str(base.HELPER), "--interval", "0.05", "--timeout", "5"] + list(argv)
        env = dict(os.environ, PROVE_ACCOUNT_PASSWORD=base.PASSWORD)
        return subprocess.run(cmd, capture_output=True, text=True, timeout=300, env=env)

    def _serve(self, name):
        """A fresh fake server with the break of one check; a run keys the account, so each run needs its own."""
        server = base.FakeDictationServer(base.PASSWORD, str(base.HELPER), "node")
        self.addCleanup(server.stop)
        server.breaks = {BREAK_OF[name]}
        server.start()
        return server

    def _selftest(self, script):
        return self._run(script, "--selftest", "--vectors", str(VECTORS))

    def test_selftest_of_the_untouched_copy_is_five_passes(self):
        """Catches a selftest that prints a fixed answer, which would make every later break test meaningless."""
        proc = self._selftest(self._copy())
        self.assertEqual(proc.returncode, 0, base._where(proc))
        found = base._checks(proc)
        self.assertEqual([found.get(n) for n in base.CHECKS], ["PASS " + n for n in base.CHECKS], base._where(proc))
        self.assertEqual(base._last(proc), "RESULT PASS", base._where(proc))

    def test_selftest_runs_the_real_check_code(self):
        """Catches a selftest that does not call the real check functions: one broken check must print FAIL on its own line."""
        for name in base.CHECKS:
            with self.subTest(check=name):
                proc = self._selftest(self._copy(FUNCTION[name], '("FAIL", "mutant")'))
                self.assertEqual(base._line(proc, name), "FAIL %s: mutant" % name, base._where(proc))
                self.assertEqual(proc.returncode, 1, base._where(proc))
                self.assertEqual(base._last(proc), "RESULT FAIL", base._where(proc))

    def test_selftest_break_does_not_fail_other_independent_lines(self):
        """Catches a selftest that fails every line when one check is broken, hiding which check it was."""
        proc = self._selftest(self._copy(FUNCTION["wrong-token-refused"], '("FAIL", "mutant")'))
        for name in base.CHECKS[:-1]:
            self.assertEqual(base._line(proc, name), "PASS " + name, base._where(proc))

    def test_return_true_mutant_is_caught_by_its_break_run(self):
        """Catches a break test that cannot tell a check body replaced by return-True from the real check."""
        for name in base.CHECKS:
            prefix = base.BREAKS[BREAK_OF[name]][name]
            with self.subTest(check=name):
                real = self._run(base.SCRIPT, base_url=self._serve(name).base)
                self.assertTrue(base._line(real, name).startswith(prefix),
                                "dictation mutants: control, the real check on break %s: %s" % (BREAK_OF[name], base._where(real)))
                mutant = self._run(self._copy(FUNCTION[name], '("PASS", "")'), base_url=self._serve(name).base)
                self.assertNotIn("Traceback", mutant.stderr, base._where(mutant))
                self.assertTrue(base._last(mutant).startswith("RESULT "), base._where(mutant))
                if name in ("agent-submit", "job-poll"):  # the later checks miss what the mutant never set
                    self.assertEqual((mutant.returncode, base._last(mutant)), (1, "RESULT FAIL"), base._where(mutant))
                line = base._line(mutant, name)
                self.assertFalse(line.startswith(prefix),
                                 "dictation mutants: the return-True mutant of %s still printed the break's FAIL: %s" % (name, line))
                self.assertTrue(line.startswith("PASS " + name),
                                "dictation mutants: the return-True mutant of %s did not print PASS: %s" % (name, base._where(mutant)))

    def _fresh(self):
        server = base.FakeDictationServer(base.PASSWORD, str(base.HELPER), "node")
        self.addCleanup(server.stop)
        server.start()
        return server

    def test_a_second_run_on_one_server_passes_with_one_new_copy(self):
        """Catches a script that counts the copy of an earlier run as new, so a second run against one server fails."""
        server = self._fresh()
        first = self._run(base.SCRIPT, base_url=server.base)
        second = self._run(base.SCRIPT, "--allow-account-reset", base_url=server.base)
        for proc in (first, second):
            self.assertEqual((proc.returncode, base._last(proc)), (0, "RESULT PASS"), base._where(proc))
        self.assertEqual(len(server.copies), 2, "dictation mutants: control, the server holds one copy per run")

    def test_dropping_the_list_taken_before_the_submit_is_caught(self):
        """Catches a test set that cannot tell a script that forgot to leave out the copies listed before its submit."""
        server = self._fresh()
        self._run(base.SCRIPT, base_url=server.base)
        proc = self._run(self._copy(text=BEFORE_FILTER), "--allow-account-reset", base_url=server.base)
        self.assertEqual(base._line(proc, "sealed-copy-opened"),
                         "FAIL sealed-copy-opened: more than one new sealed copy", base._where(proc))


if __name__ == "__main__":
    unittest.main()
