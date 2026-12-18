"""Tests of the DELETE budget FAIL (item 2).

A DELETE the server answers with 429 is a real FAIL that names the status and says the DELETE
budget is spent, wait 60 seconds and run again. It is never a SKIP and never retried.
Runs in process against prove_training_stack_lib with a scripted net; no socket.
"""

import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
BASE = HERE.parents[3]
SCRIPTS = BASE / "server/modules/deploy/scripts"
sys.path.insert(0, str(SCRIPTS))
import prove_training_stack_lib as lib  # noqa: E402

USER = "tok-user"
BUDGET = "the DELETE budget is spent, wait 60 seconds and run again"
FAILED_JOB = b'{"job_id": "job-1", "state": "failed", "failure": "too_few_samples"}'


class DeleteNet:
    """A net whose DELETEs answer the scripted code for the samples path and for the model path.
    Every other request answers the scripted job body (done or failed)."""

    def __init__(self, samples=204, model=204, job=FAILED_JOB):
        self.codes = {"samples": samples, "model": model}
        self.job = job
        self.deletes = []

    def request(self, method, path, token=None, body=None):
        if method == "DELETE":
            what = "samples" if path.endswith("samples") else "model"
            self.deletes.append(what)
            return self.codes[what], {}, b""
        if method == "POST":
            return 202, {}, b'{"job_id": "job-1", "state": "queued"}'
        return 200, {}, self.job


def _ctx():
    return {"user": USER, "other": "tok-other", "interval": 0.01, "timeout": 1.0}


class DeleteBudget(unittest.TestCase):
    longMessage = False

    def test_upload_clear_on_429_is_a_fail_naming_the_status_and_the_budget(self):
        """Catches a 429 on the clear that prints a line with no status, or that retries."""
        net = DeleteNet(samples=429)
        status, reason = lib.check_upload(net, _ctx())
        self.assertEqual(status, "FAIL")
        self.assertIn("429", reason)
        self.assertIn(BUDGET, reason)
        self.assertEqual(net.deletes, ["samples"])  # a real FAIL, never retried

    def test_stop_samples_on_429_is_a_fail_naming_the_status_and_the_budget(self):
        """Catches a 429 on the stop-by-delete sample delete that prints a line with no status."""
        net = DeleteNet(samples=429)
        status, reason = lib.check_stop_by_delete(net, _ctx())
        self.assertEqual(status, "FAIL")
        self.assertIn("429", reason)
        self.assertIn(BUDGET, reason)

    def test_stop_model_on_429_is_a_fail_naming_the_status_and_the_budget(self):
        """Catches a 429 on the stop-by-delete model delete that prints a line with no status."""
        net = DeleteNet(model=429)
        status, reason = lib.check_stop_by_delete(net, _ctx())
        self.assertEqual(status, "FAIL")
        self.assertIn("429", reason)
        self.assertIn(BUDGET, reason)
        self.assertEqual(net.deletes, ["samples", "model"])

    def test_a_non_429_refusal_keeps_its_old_reason(self):
        """Catches a fix that changes the reason of a DELETE refused with another code."""
        net = DeleteNet(samples=500)
        status, reason = lib.check_upload(net, _ctx())
        self.assertEqual((status, reason), ("FAIL", "the samples could not be cleared before the upload"))

    def test_the_fail_line_never_names_a_token(self):
        """Catches a FAIL line that carries the account token."""
        net = DeleteNet(samples=429)
        status, reason = lib.check_upload(net, _ctx())
        self.assertNotIn(USER, reason)
        self.assertTrue(reason)


if __name__ == "__main__":
    unittest.main()
