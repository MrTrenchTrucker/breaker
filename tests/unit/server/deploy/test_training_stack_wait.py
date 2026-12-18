"""Tests of the job poll's ride-out (item 1).

wait_job must ride out the answers a busy server gives (429, 503, a dropped request) until its
deadline, honour Retry-After in whole seconds capped by RETRY_AFTER_CAP_S, and keep another
non-200 as unreadable at once. A poll that ends on a ride-out status names that status.
Runs in process against prove_training_stack_lib with a scripted net; no socket.
"""

import json
import sys
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
BASE = HERE.parents[3]
SCRIPTS = BASE / "server/modules/deploy/scripts"
sys.path.insert(0, str(SCRIPTS))
sys.path.insert(0, str(HERE))
import prove_training_stack_lib as lib  # noqa: E402
import prove_training_stack_wait as wait  # noqa: E402
from training_stack_fake import FakeTrainingServer  # noqa: E402

USER = "tok-user"
OTHER = "tok-other"
DONE = {"job_id": "job-1", "state": "done"}


class ScriptedNet:
    """A net that answers each scripted (status, headers, body) in order, then the last one every time.
    A scripted RequestFailed raises it, as the real net does on a dropped request."""

    def __init__(self, answers):
        self.answers = answers
        self.calls = 0

    def request(self, method, path, token=None, body=None):
        self.calls += 1
        answer = self.answers[min(self.calls, len(self.answers)) - 1]
        if answer is lib.RequestFailed:
            raise lib.RequestFailed()
        code, headers, raw = answer
        return code, headers, raw if isinstance(raw, bytes) else json.dumps(raw).encode()


def _ctx(timeout=1.0, interval=0.01):
    return {"user": USER, "other": "tok-other", "interval": interval, "timeout": timeout}


def _wait(answers, timeout=1.0, interval=0.01):
    net = ScriptedNet(answers)
    return wait.wait_job(net, _ctx(timeout, interval), "job-1"), net


class WaitRidesOut(unittest.TestCase):
    longMessage = False

    def test_one_503_then_done_passes(self):
        """Catches a poll that ends unreadable on the first 503 instead of reading again."""
        (state, failure), net = _wait([(503, {}, b""), (200, {}, DONE)])
        self.assertEqual((state, failure, net.calls >= 2), ("done", None, True))

    def test_429_with_retry_after_then_done_passes_and_honours_the_wait(self):
        """Catches a poll that ignores Retry-After: the read must not come before the seconds the header names."""
        started = time.monotonic()
        (state, failure), net = _wait([(429, {"retry-after": "1"}, b""), (200, {}, DONE)], timeout=5.0)
        waited = time.monotonic() - started
        self.assertEqual((state, failure), ("done", None))
        self.assertGreaterEqual(waited, 1.0)
        self.assertLessEqual(waited, wait.RETRY_AFTER_CAP_S + 1.0)

    def test_503_forever_ends_unreadable_naming_the_last_status(self):
        """Catches a poll that gives up before the deadline, or that ends without naming the status."""
        (state, failure), net = _wait([(503, {}, b"")], timeout=0.2)
        self.assertEqual(state, "unreadable")
        self.assertEqual(failure, 503)
        self.assertGreater(net.calls, 1)

    def test_one_dropped_request_then_done_passes(self):
        """Catches a poll that ends on a dropped request instead of reading again."""
        (state, failure), net = _wait([lib.RequestFailed, (200, {}, DONE)])
        self.assertEqual((state, failure, net.calls >= 2), ("done", None, True))

    def test_404_is_unreadable_at_once_with_one_read(self):
        """Catches a poll that retries an answer that is not a ride-out status."""
        (state, failure), net = _wait([(404, {}, {"error": "not_found"})])
        self.assertEqual((state, failure, net.calls), ("unreadable", None, 1))

    def test_retry_after_is_whole_seconds_capped_by_the_constant(self):
        """Catches a poll that sleeps a Retry-After over the cap, or sleeps the interval on a
        fractional, garbage or absent header instead of the default."""
        self.assertEqual(wait._retry_after({"retry-after": "3600"}, 5), wait.RETRY_AFTER_CAP_S)
        self.assertEqual(wait._retry_after({"retry-after": "3"}, 5), 3)
        self.assertEqual(wait._retry_after({"retry-after": "2.7"}, 5), wait.RETRY_AFTER_DEFAULT_S)
        self.assertEqual(wait._retry_after({"retry-after": "soon"}, 5), wait.RETRY_AFTER_DEFAULT_S)
        self.assertEqual(wait._retry_after({}, 5), wait.RETRY_AFTER_DEFAULT_S)

    def test_retry_after_absent_or_garbage_sleeps_the_default_not_the_interval(self):
        """Catches a poll that sleeps the 5 s poll interval on an absent or garbage Retry-After,
        instead of the 1 s default, or that crashes on one."""
        self.assertEqual(wait.RETRY_AFTER_DEFAULT_S, 1)
        for header in ({}, {"retry-after": "soon"}):
            with self.subTest(headers=header):
                started = time.monotonic()
                (state, _), _net = _wait([(429, header, b""), (200, {}, DONE)], timeout=5.0, interval=5.0)
                waited = time.monotonic() - started
                self.assertEqual(state, "done")
                self.assertGreaterEqual(waited, wait.RETRY_AFTER_DEFAULT_S)
                self.assertLess(waited, 5.0)  # the default, not the poll interval

    def test_negative_retry_after_takes_the_default_and_never_sleeps_negative(self):
        """Catches a poll that sleeps a negative Retry-After or crashes on one: the guard must
        answer the default, and a mutant that drops the guard turns this red."""
        self.assertEqual(wait._retry_after({"retry-after": "-3"}, 5), wait.RETRY_AFTER_DEFAULT_S)
        started = time.monotonic()
        (state, _), _net = _wait([(429, {"retry-after": "-3"}, b""), (200, {}, DONE)], timeout=5.0)
        waited = time.monotonic() - started
        self.assertEqual(state, "done")
        self.assertGreaterEqual(waited, wait.RETRY_AFTER_DEFAULT_S)
        self.assertLess(waited, 5.0)

    def test_mixed_429_then_503_until_the_deadline_names_the_last_ride_out(self):
        """Catches a poll that names the first ride-out status (429) instead of the last (503)
        when the deadline ends the poll."""
        (state, failure), net = _wait([(429, {}, b""), (503, {}, b"")], timeout=0.5)
        self.assertEqual(state, "unreadable")
        self.assertEqual(failure, 503)
        self.assertEqual(net.calls, 2)  # one 429 ride-out, then the 503 that ends the poll

    def test_retry_after_cap_is_ten(self):
        """Catches the cap constant losing its ruled value."""
        self.assertEqual(wait.RETRY_AFTER_CAP_S, 10)

    def test_the_deadline_ends_a_poll_that_never_answers(self):
        """Catches a poll that never ends: the deadline must stop every ride-out path."""
        for answers in ([(503, {}, b"")], [lib.RequestFailed]):
            with self.subTest(answers=answers):
                started = time.monotonic()
                (state, _), net = _wait(answers, timeout=0.2)
                self.assertEqual(state, "unreadable")
                self.assertLess(time.monotonic() - started, 5.0)
                self.assertGreater(net.calls, 1)

    def test_the_ride_out_sleep_is_clamped_to_the_time_left(self):
        """Catches a poll whose ride-out sleep runs past the deadline: the wait must end near the
        timeout, not near the Retry-After the server named."""
        started = time.monotonic()
        (state, failure), _net = _wait([(429, {"retry-after": "3"}, b"")], timeout=0.2)
        waited = time.monotonic() - started
        self.assertEqual(state, "unreadable")
        self.assertEqual(failure, 429)
        self.assertLess(waited, 1.0)

    def test_the_queued_sleep_is_clamped_to_the_time_left(self):
        """Catches a poll whose queued-state sleep runs past the deadline: the wait must end near the timeout."""

        class Queued:
            def request(self, method, path, token=None, body=None):
                return 200, {}, b'{"state": "running"}'

        started = time.monotonic()
        self.assertEqual(wait.wait_job(Queued(), _ctx(timeout=0.2, interval=5.0), "job-1"), (None, None))
        self.assertLess(time.monotonic() - started, 1.0)


class WaitAgainstFake(unittest.TestCase):
    """The read knobs of the fake over a real socket: the poll rides out what a busy server answers."""

    longMessage = False

    def _poll(self, break_):
        server = FakeTrainingServer(USER, OTHER, break_)
        self.addCleanup(server.stop)
        server.start()
        for kind in ("wake", "send"):  # enough clips for the job to reach done
            for n in range(10):
                server.seed_sample(kind, "%s-%02d" % (kind, n))
        net = lib.Net(server.base)
        code, _, raw = net.request("POST", "/v1/training/jobs", USER)
        jid = json.loads(raw)["job_id"]
        return wait.wait_job(net, {"user": USER, "interval": 0.05, "timeout": 10.0}, jid)

    def test_the_fake_answering_503_once_then_done_passes(self):
        """Catches a poll that ends unreadable on the fake's first 503 instead of reading again."""
        self.assertEqual(self._poll("BREAK_JOB_UNAVAILABLE_ONCE"), ("done", None))

    def test_the_fake_answering_429_once_then_done_passes(self):
        """Catches a poll that ends unreadable on the fake's first 429 instead of reading again."""
        self.assertEqual(self._poll("BREAK_JOB_RATE_LIMITED_ONCE"), ("done", None))

    def test_the_fake_dropping_the_first_read_then_done_passes(self):
        """Catches a poll that ends unreadable on the fake's first dropped read instead of reading again."""
        self.assertEqual(self._poll("BREAK_JOB_DROP_ONCE"), ("done", None))


if __name__ == "__main__":
    unittest.main()
