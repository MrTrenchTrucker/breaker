"""Tests that the training stack proof catches a broken check of its own.

Each test works on a COPY of the prove files in a temporary folder. A check function is replaced
by a body that always answers PASS. The break run of the real script must then show the mutant:
the mutant must not print the break's FAIL line, and it must print PASS for that check.
"""

import ast
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))  # the fixtures sit beside this file
import test_training_stack_script as base  # noqa: E402

FUNCTION = {name: "check_" + name.replace("-", "_") for name in base.CHECKS}  # the lib's check_* functions
BREAK_OF = {"upload": "BREAK_UPLOAD", "start-poll": "BREAK_NEVER_DONE", "model": "BREAK_MODEL_SHA",
            "refusal": "BREAK_REFUSAL_READS_JOB", "stop-by-delete": "BREAK_STOP_NOT_204"}
# (check, break) pairs: each check with its break; refusal also on the blind and no-token answers, and
# upload on the refused delete. Each extra answer is seen only by its own line, so only its pair kills that mutant.
CASES = [(name, BREAK_OF[name]) for name in base.CHECKS] + [
    ("refusal", "BREAK_REFUSAL_BLIND"), ("refusal", "BREAK_NO_TOKEN_JOB_DIFFERS"),
    ("upload", "BREAK_DELETE_SAMPLES_REFUSED"), ("upload", "BREAK_DELETE_SAMPLES_200")]


def old_finish(statuses):
    """The earlier rule, which reads a SKIP as a pass: any FAIL fails, everything else passes."""
    ok = "FAIL" not in statuses
    print("RESULT " + ("PASS" if ok else "FAIL"))
    return 0 if ok else 1


def replace_body(source, function, answer):
    """Source text with the whole body of a top-level function replaced by 'return <answer>', or None."""
    tree = ast.parse(source)
    node = [n for n in tree.body if isinstance(n, ast.FunctionDef) and n.name == function]
    if len(node) != 1:
        return None
    lines = source.splitlines()
    first, last = node[0].body[0].lineno, node[0].end_lineno
    if first <= node[0].lineno:
        return None  # a body on the def line has no line of its own to replace
    return "\n".join(lines[:first - 1] + ["    return " + answer] + lines[last:]) + "\n"


def copy_scripts(function=None, answer=None):
    """A temporary copy of the prove files, with a check function replaced when asked.
    Returns (copied script path, temporary root); the caller removes the root."""
    for need in (base.SCRIPT, base.LIB):
        if not (need.is_file() and need.stat().st_size > 0):
            raise AssertionError("training mutants: %s is missing or empty, nothing to copy" % need.name)
    root = Path(tempfile.mkdtemp(prefix="training-mutant-"))
    folder = root / "server/modules/deploy/scripts"  # the script finds its helpers from its own folder
    folder.mkdir(parents=True)
    for src in base.SCRIPTS.glob("prove_*.py"):
        shutil.copy(src, folder / src.name)
    if function:
        for path in sorted(folder.glob("prove_*.py")):
            changed = replace_body(path.read_text(), function, answer)
            if changed is not None:
                path.write_text(changed)
                return folder / base.SCRIPT.name, root
        raise AssertionError("training mutants: no top-level function %s in the copied scripts" % function)
    return folder / base.SCRIPT.name, root


class TrainingStackMutants(unittest.TestCase):
    longMessage = False

    def _serve(self, break_):
        server = base.FakeTrainingServer(base.USER_TOKEN, base.OTHER_TOKEN, break_)
        self.addCleanup(server.stop)
        server.start()
        return server

    def _run(self, script, base_url):
        argv = [sys.executable, "-B", str(script), base_url, "--interval", "0.05", "--timeout", "2"]
        env = dict(os.environ, PROVE_USER_TOKEN=base.USER_TOKEN, PROVE_OTHER_TOKEN=base.OTHER_TOKEN)
        return subprocess.run(argv, capture_output=True, text=True, timeout=300, env=env)

    def _pass_mutant(self, name):
        script, root = copy_scripts(FUNCTION[name], '("PASS", "")')
        self.addCleanup(shutil.rmtree, root, True)
        return script

    def test_control_real_check_on_its_break_prints_its_prefix(self):
        """Catches a break run whose real check does not print the FAIL the mutant test expects."""
        for name, break_ in CASES:
            with self.subTest(check=name, case=break_):
                prefix = base.BREAKS[break_][name]
                proc = self._run(base.SCRIPT, self._serve(break_).base)
                self.assertTrue(base._by_name(proc).get(name, "missing").startswith(prefix),
                                "training mutants: control, the real check on break %s: %s"
                                % (break_, base._where(proc)))

    def test_skip_mutant_finish_turns_the_skip_test_red(self):
        """Catches a finish that reads a planted SKIP as a pass: the SKIP test's own expectations must fail on it."""
        with mock.patch.object(base.prove, "finish", old_finish):
            rc, lines = base.planted_run(base.SKIP_ENTRY)
        with self.assertRaises(AssertionError):
            base.assert_skip_run(self, rc, lines)

    def test_pass_mutant_is_caught_by_its_break_run(self):
        """Catches a break test that cannot tell a check body replaced by an always-PASS from the real check."""
        for name, break_ in CASES:
            with self.subTest(check=name, case=break_):
                prefix = base.BREAKS[break_][name]
                mutant = self._run(self._pass_mutant(name), self._serve(break_).base)
                self.assertNotIn("Traceback", mutant.stderr, base._where(mutant))
                self.assertTrue(base._last(mutant).startswith("RESULT "), base._where(mutant))
                if name in ("upload", "start-poll"):  # the later checks miss what the mutant never set
                    self.assertEqual((mutant.returncode, base._last(mutant)), (1, "RESULT FAIL"),
                                     base._where(mutant))
                line = base._by_name(mutant).get(name, "missing")
                self.assertFalse(line.startswith(prefix),
                                 "training mutants: the PASS mutant of %s still printed the break's FAIL: %s"
                                 % (name, line))
                self.assertTrue(line.startswith("PASS " + name),
                                "training mutants: the PASS mutant of %s did not print PASS: %s"
                                % (name, base._where(mutant)))


if __name__ == "__main__":
    unittest.main()
