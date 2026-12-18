"""Tests that the training fake answers as the real server answers.

Two behaviours, each measured against the real code:
the model route of a not-done job answers 409 (TrainingStore.kt:252 -> TrainingRoutes.kt:122),
and an upload of an existing id reports the stored size and the current count (TrainingStore.kt:76-80).
Runs against FakeTrainingServer over a real socket; no token or body is printed.
"""

import json
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
BASE = HERE.parents[3]
SCRIPTS = BASE / "server/modules/deploy/scripts"
sys.path.insert(0, str(SCRIPTS))
sys.path.insert(0, str(HERE))
import prove_training_stack_lib as lib  # noqa: E402
from training_stack_fake import FakeTrainingServer  # noqa: E402

USER = "tok-user"
OTHER = "tok-other"


class ModelRouteFidelity(unittest.TestCase):
    """The model route of a not-done job answers 409, the conflict of TrainingRoutes.kt:122."""

    longMessage = False

    def _serve(self):
        server = FakeTrainingServer(USER, OTHER)
        self.addCleanup(server.stop)
        server.start()
        return server

    def _start_queued_job(self, server):
        code, _, raw = lib.Net(server.base).request("POST", "/v1/training/jobs", USER)
        self.assertEqual(code, 202)
        return json.loads(raw)["job_id"]

    def test_model_route_of_a_queued_job_answers_409_not_404(self):
        """Catches the fake answering 404 for a not-done job: the real store checks the state first."""
        server = self._serve()
        jid = self._start_queued_job(server)
        code, _, raw = lib.Net(server.base).request("GET", "/v1/training/jobs/%s/model" % jid, USER)
        self.assertEqual(code, 409, "training fake fidelity: the model route of a queued job must answer 409")
        self.assertEqual(json.loads(raw), {"error": "conflict", "message": "The training job is not done"})

    def test_model_route_of_a_failed_job_answers_409_not_404(self):
        """Catches the fake answering 404 for a failed job: any non-done job is the 409 conflict."""
        server = self._serve()
        jid = self._start_queued_job(server)  # no samples: the job can only end failed
        net = lib.Net(server.base)
        for _ in range(4):  # poll until the job ends failed
            code, _, raw = net.request("GET", "/v1/training/jobs/" + jid, USER)
            if code == 200 and json.loads(raw).get("state") == "failed":
                break
        code, _, raw = net.request("GET", "/v1/training/jobs/%s/model" % jid, USER)
        self.assertEqual(code, 409, "training fake fidelity: the model route of a failed job must answer 409")

    def test_model_route_of_an_unknown_job_answers_404(self):
        """Catches the fake answering 409 for a job it never issued: the real store answers not found first."""
        server = self._serve()
        code, _, raw = lib.Net(server.base).request("GET", "/v1/training/jobs/no-such-job/model", USER)
        self.assertEqual(code, 404, "training fake fidelity: the model route of an unknown job must answer 404")
        self.assertEqual(json.loads(raw), {"error": "not_found", "message": "Training job not found"})


    def test_model_route_of_a_done_job_with_its_model_still_answers_200(self):
        """Guards the done-job path: a done job with its model row answers 200, not the 409."""
        server = self._serve()
        for kind in ("wake", "send"):
            for n in range(10):
                server.seed_sample(kind, "%s-%02d" % (kind, n))
        net = lib.Net(server.base)
        jid = self._start_queued_job(server)
        for _ in range(6):  # poll until the job is done
            code, _, raw = net.request("GET", "/v1/training/jobs/" + jid, USER)
            if code == 200 and json.loads(raw).get("state") == "done":
                break
        code, _, _ = net.request("GET", "/v1/training/jobs/%s/model" % jid, USER)
        self.assertEqual(code, 200, "training fake fidelity: a done job must serve its model")


class UploadFidelity(unittest.TestCase):
    """An upload of an existing id reports the stored size and the current count, as the real store does."""

    longMessage = False

    def _serve(self):
        server = FakeTrainingServer(USER, OTHER)
        self.addCleanup(server.stop)
        server.start()
        return server

    def test_re_upload_of_an_existing_id_reports_the_stored_size_and_count(self):
        """Catches the fake reporting the new size: the real store answers the stored size, no overwrite."""
        server = self._serve()
        net = lib.Net(server.base)
        first = net.request("PUT", "/v1/training/samples/wake/s1", USER, b"a" * 5)
        self.assertEqual((first[0], json.loads(first[2])["size_bytes"]), (200, 5))
        second = net.request("PUT", "/v1/training/samples/wake/s1", USER, b"b" * 9)
        answer = json.loads(second[2])
        self.assertEqual(second[0], 200)
        self.assertEqual(answer["size_bytes"], 5, "training fake fidelity: a re-upload must report the stored size")
        self.assertEqual(answer["count"], 1, "training fake fidelity: a re-upload must report the current count")

    def test_a_re_upload_does_not_overwrite_the_stored_size(self):
        """Catches the fake overwriting the stored size: a third upload of the id reports the first size."""
        server = self._serve()
        net = lib.Net(server.base)
        net.request("PUT", "/v1/training/samples/wake/s1", USER, b"a" * 5)
        net.request("PUT", "/v1/training/samples/wake/s1", USER, b"b" * 9)
        third = net.request("PUT", "/v1/training/samples/wake/s1", USER, b"c" * 3)
        self.assertEqual(json.loads(third[2])["size_bytes"], 5, "training fake fidelity: the stored size must not change")


if __name__ == "__main__":
    unittest.main()
