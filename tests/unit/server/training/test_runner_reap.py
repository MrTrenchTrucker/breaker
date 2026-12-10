"""The bounded pid-1 reap and the exit code of an unreaped trainer.

Every waitpid under pid 1 is non-blocking. A (0, 0) answer means processes are still alive: the
loop calls on_tick, sleeps POLL_S, and gives up with pid1-stuck after REAP_BUDGET_S on the clock.
The fake clock advances only through the fake sleeper, so the budget takes no real time.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_reap.py
"""

import errno
import os
import unittest
from types import SimpleNamespace

import test_runner

runner = test_runner.runner


def _never_wait(*args, **kwargs):
    raise AssertionError("wait must not be called on this path")


class FakeTime:
    """A clock that moves only when the fake sleeper is called."""

    def __init__(self):
        self.now = 0.0
        self.sleeps = []

    def clock(self):
        return self.now

    def sleeper(self, seconds):
        self.sleeps.append(seconds)
        self.now += seconds


def _killers(events):
    def kill(pid, sig):
        events.append(("kill", pid, sig))

    def killpg(pgid, sig):
        events.append(("killpg", pgid, sig))

    return kill, killpg


class BoundedReapTest(unittest.TestCase):
    def test_pid1_with_survivors_gives_pid1_stuck_after_the_budget(self):
        fake = FakeTime()
        ticks = []
        events = []
        kill, killpg = _killers(events)

        def waitpid(pid, flags):
            if flags == 0:
                raise AssertionError("pid-1 reap must not block")
            return (0, 0)

        with self.assertLogs("breaker.runner", level="ERROR") as logs:
            branch, reaped = runner.kill_tree(
                SimpleNamespace(pid=999), getpid=lambda: 1, kill=kill, killpg=killpg, waitpid=waitpid,
                on_tick=lambda: ticks.append(fake.now), clock=fake.clock, sleeper=fake.sleeper,
            )
        self.assertEqual(branch, "pid1-stuck")
        self.assertEqual(reaped, {})
        self.assertGreaterEqual(len(ticks), 2)
        self.assertGreaterEqual(fake.now, runner.REAP_BUDGET_S)
        self.assertEqual(events, [("kill", -1, 9)])
        self.assertIn("still alive", logs.output[0])

    def test_pid1_reaps_with_wnohang_through_zero_answers_until_echild(self):
        fake = FakeTime()
        results = [(0, 0), (101, 0), (0, 0), (102, 256)]

        def waitpid(pid, flags):
            if flags != os.WNOHANG:
                raise AssertionError("pid-1 reap must pass WNOHANG, not block")
            if results:
                return results.pop(0)
            raise ChildProcessError(errno.ECHILD, "no children")

        events = []
        kill, killpg = _killers(events)
        with self.assertLogs("breaker.runner", level="WARNING") as logs:
            branch, reaped = runner.kill_tree(
                SimpleNamespace(pid=999), getpid=lambda: 1, kill=kill, killpg=killpg, waitpid=waitpid,
                clock=fake.clock, sleeper=fake.sleeper,
            )
        self.assertEqual(branch, "pid1")
        self.assertEqual(reaped, {101: 0, 102: 256})
        self.assertEqual(len(fake.sleeps), 2)
        self.assertEqual(
            [r.getMessage() for r in logs.records if r.getMessage().startswith("kill_tree: reaped: ECHILD")],
            ["kill_tree: reaped: ECHILD reached after 2 process(es)"],
        )


class ExitCodeTest(unittest.TestCase):
    def test_exit_code_of_a_live_unreaped_trainer_is_minus_nine_without_wait(self):
        proc = SimpleNamespace(pid=555, poll=lambda: None, wait=_never_wait)
        self.assertEqual(runner._exit_code(proc, {}), -9)

    def test_exit_code_uses_the_reaped_status_then_the_returncode_without_wait(self):
        exited = SimpleNamespace(pid=556, poll=lambda: 3, returncode=3, wait=_never_wait)
        self.assertEqual(runner._exit_code(exited, {}), 3)
        reaped = SimpleNamespace(pid=557, poll=lambda: None, wait=_never_wait)
        self.assertEqual(runner._exit_code(reaped, {557: 256}), 1)


if __name__ == "__main__":
    unittest.main()
