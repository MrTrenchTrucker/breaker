"""Host-runnable checks of the real-trainer test's import probe, skip reasons and child-run check.

They run on every host: none needs torch. They exercise the helpers of test_trainer_real_steps.py.
"""

import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import test_trainer_real_steps as rs


def _host_env(python):
    return {**dict.fromkeys(rs.REQUIRED_VARS, "unused"), rs.FLAG: "1", rs.PYTHON_VAR: python}


def _fake_python_missing(root, module):
    path = Path(root) / "fake-python"
    path.write_text(f"#!/bin/sh\necho '{rs.PROBE_MARK}{module}'\n")
    path.chmod(0o755)
    return str(path)


class ProbeAndChildRunTest(unittest.TestCase):
    """Checks the import probe, the skip reasons and the child-run check; these run on every host."""

    def test_the_default_probe_covers_torch_onnxruntime_k2_and_lhotse(self):
        """Catches an import probe that stops checking one of the modules the real run needs."""
        self.assertEqual({"torch", "onnxruntime", "k2", "lhotse"}, set(rs.PROBE_MODULES), "the probe must check all four")

    def test_a_missing_module_is_reported_by_name(self):
        """Catches an import probe that does not report a module the interpreter cannot import."""
        missing = "no_such_module_for_import_probe_check"
        found = rs.probe_missing(sys.executable, ("json", missing))
        self.assertEqual([missing], found, "the import probe did not report the missing module by name")

    def test_a_missing_module_fails_the_host_check_naming_the_interpreter_and_module(self):
        """Catches a host check that drops the interpreter path or the missing module's name."""
        missing = "no_such_module_for_import_probe_check"
        failure = rs._host_failure(_host_env(sys.executable), ("json", missing))
        self.assertIsNotNone(failure, "a flag-set host with a missing module must fail, not skip")
        self.assertIn(sys.executable, failure, "the failure does not name the interpreter path")
        self.assertIn(missing, failure, "the failure does not name the missing module")

    def test_with_the_flag_set_a_python_lacking_a_module_is_never_skipped(self):
        """Catches a flag-set run that is skipped instead of failed when the interpreter lacks a module."""
        with tempfile.TemporaryDirectory() as d:
            with mock.patch.dict(os.environ, _host_env(_fake_python_missing(d, "torch"))):
                reason = rs._skip_reason()
        self.assertIsNone(reason, f"the flag-set run was skipped instead of failed: {reason}")

    def test_with_the_flag_set_a_missing_variable_fails_naming_it(self):
        """Catches a flag-set host with no interpreter variable that passes the check."""
        failure = rs._host_failure({rs.FLAG: "1"})
        self.assertIsNotNone(failure, "a flag-set host with no interpreter variable must fail")
        self.assertIn(rs.PYTHON_VAR, failure, "the failure does not name the interpreter variable")

    def test_an_interpreter_that_cannot_run_is_refused_with_its_path(self):
        """Catches a probe that treats an interpreter it cannot start as a clean import check."""
        fake = "/no/such/interpreter/for/import/probe/check"
        with self.assertRaises(rs.ProbeError) as caught:
            rs.probe_missing(fake)
        self.assertIn(fake, str(caught.exception), "the probe error does not name the interpreter path")

    def test_the_flag_unset_skip_reason_names_the_flag_and_the_interpreter_variable(self):
        """Catches a whole-class skip reason that does not say which flag and interpreter variable to set."""
        reason = rs._skip_reason({})
        self.assertIsNotNone(reason, "the real tests must be skipped without the flag")
        self.assertIn(rs.FLAG, reason, "the skip reason does not name the flag")
        self.assertIn(rs.PYTHON_VAR, reason, "the skip reason does not name the interpreter variable")

    def test_both_real_test_classes_fail_their_setup_on_a_flag_set_host_missing_a_module(self):
        """Catches a real-test class whose setup starts, or skips, on a flag-set host lacking a module."""
        for cls in (rs.RealTrainerRunTest, rs.TorchCheckpointSuiteTest):
            with self.subTest(cls=cls.__name__), tempfile.TemporaryDirectory() as d:
                with mock.patch.dict(os.environ, _host_env(_fake_python_missing(d, "torch"))):
                    self.assertRaisesRegex(AssertionError, "torch", cls.setUpClass)

    def test_a_child_run_that_exits_nonzero_is_refused_with_its_stderr_tail(self):
        """Catches a read of a child run's outputs that skips the exit-code check or drops the stderr tail."""
        failed = subprocess.CompletedProcess(["train.py"], 3, "", "trainer boom: no clips")
        with self.assertRaises(AssertionError) as caught:
            rs._exited_zero(failed)
        self.assertIn("exited 3", str(caught.exception))
        self.assertIn("trainer boom: no clips", str(caught.exception))

    def test_a_child_run_that_exits_zero_is_returned_unchanged(self):
        """Catches an exit-code check that refuses a clean child run."""
        clean = subprocess.CompletedProcess(["train.py"], 0, "", "")
        self.assertIs(clean, rs._exited_zero(clean))


if __name__ == "__main__":
    unittest.main()
