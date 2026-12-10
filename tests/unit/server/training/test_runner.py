"""Unit tests for the trainer runner (server/modules/training/runner/runner.py).

Standard library only. The real child processes are short /bin/sh trainers: at most two of
them (the trainer and one child) are alive at once, each run has a timeout of at most three
seconds. The pid-1 kill branch is only ever exercised with injected functions; nothing here
calls os.kill(-1, ...). RUNNER_SRC names another folder holding runner.py (mutation runs).

Run from the repository root:
    TMPDIR=/var/tmp python3 -B -m pytest -p no:cacheprovider tests/unit/server/training/test_runner.py
"""

import ast
import errno
import importlib.util
import json
import logging
import os
import signal
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

if os.getpid() == 1:
    raise RuntimeError("test_runner must not run as PID 1: its kill paths would reach every process")

REPO_ROOT = Path(__file__).resolve().parents[4]
RUNNER_DEFAULT_DIR = REPO_ROOT / "server" / "modules" / "training" / "runner"
FIXTURE = RUNNER_DEFAULT_DIR / "launch_fixture.json"
# RUNNER_SRC is either the runner.py file itself or a folder that holds runner.py (mutation runs).
_RUNNER_ENV = os.environ.get("RUNNER_SRC", "")
RUNNER_FILE = Path(_RUNNER_ENV) if _RUNNER_ENV.endswith(".py") else Path(_RUNNER_ENV or RUNNER_DEFAULT_DIR) / "runner.py"


def _load_runner():
    spec = importlib.util.spec_from_file_location("breaker_runner_under_test", RUNNER_FILE)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


runner = _load_runner()
SHELL_ADDED = {"PWD", "OLDPWD", "SHLVL", "_"}


def _fixture():
    return json.loads(FIXTURE.read_text(encoding="utf-8"))


def make_job(in_dir, job_id, timeout_s=3):
    """A job folder with an input folder and a valid job.json (written last)."""
    job = Path(in_dir) / job_id
    (job / "input" / "wake").mkdir(parents=True)
    (job / "job.json").write_text(json.dumps({"version": 1, "timeout_s": timeout_s}), encoding="utf-8")
    return job


def write_trainer(root, body):
    """An executable /bin/sh trainer. $1 is the input folder, $2 the output file."""
    path = Path(root) / "trainer.sh"
    path.write_text("#!/bin/sh\n" + body, encoding="utf-8")
    path.chmod(0o755)
    return str(path)


def archive_body(exit_code=0, after=""):
    return f'printf ARCHIVE > "$2"\n{after}exit {exit_code}\n'


def record_body(rec):
    # The shell's own fd 1 is the redirect target while a redirected command runs, so the
    # original streams are duplicated first (fds 3, 4, 5) and those duplicates are probed.
    return (
        "exec 3>&1 4<&0 5>&2\n"
        f'printf "%s\\n" "$0" "$@" > "{rec}/argv"\n'
        f'env > "{rec}/env"\n'
        f'readlink /proc/$$/fd/4 > "{rec}/stdin"\n'
        f'readlink /proc/$$/fd/3 > "{rec}/stdout"\n'
        f'readlink /proc/$$/fd/5 > "{rec}/stderr"\n'
    )


def read_env(path):
    env = {}
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if "=" in line:
            key, value = line.split("=", 1)
            env[key] = value
    return env


IDS_KEYWORDS = ("user", "group", "extra_groups")


class PopenShim:
    """# spec: popen shim (the runner drops to the trainer ids; a non-root test cannot).

    Records (argv, kwargs) for every spawn, then starts the trainer through subprocess.Popen
    WITHOUT the user, group and extra_groups keywords. A normal user cannot switch uid.
    """

    def __init__(self, before=None):
        self.calls = []
        self.before = before

    def __call__(self, argv, **kwargs):
        self.calls.append((list(argv), dict(kwargs)))
        if self.before is not None:
            self.before(list(argv))
        plain = {k: v for k, v in kwargs.items() if k not in IDS_KEYWORDS}
        return subprocess.Popen(argv, **plain)


def _never(*args):
    raise AssertionError("waitpid must not be called on this path")


def _no_children(*args):
    raise ChildProcessError(errno.ECHILD, "no children")


def _gone(pid, within=3.0):
    """True once the process has exited or is a zombie (a zombie has no live code)."""
    deadline = time.monotonic() + within
    while True:
        try:
            with open(f"/proc/{pid}/stat", "rb") as f:
                state = f.read().rsplit(b")", 1)[-1].split()[0]
        except FileNotFoundError:
            return True
        if state in (b"Z", b"X"):
            return True
        if time.monotonic() >= deadline:
            return False
        time.sleep(0.1)


def scratch_harness(testcase, root):
    """# spec: scratch root and chgrp recorder (a non-root test cannot chown to the trainer gid).

    BREAKER_RUNNER_SCRATCH points at a folder under root, and runner.chgrp records its calls
    instead of changing any group. Returns (scratch root path, list of recorded calls).
    """
    scratch = Path(root) / "scratch"
    scratch.mkdir()
    calls = []
    env = mock.patch.dict(os.environ, {"BREAKER_RUNNER_SCRATCH": str(scratch)})
    env.start()
    testcase.addCleanup(env.stop)
    chgrp = mock.patch.object(
        runner, "chgrp", lambda path, uid, gid: calls.append((str(path), uid, gid)), create=True
    )
    chgrp.start()
    testcase.addCleanup(chgrp.stop)
    return scratch, calls


class SpoolTest(unittest.TestCase):
    def setUp(self):
        # mkdtemp, not TemporaryDirectory: the folders stay where the run left them (no rm).
        self.root = Path(tempfile.mkdtemp(prefix="runner-test-", dir=os.environ.get("TMPDIR") or None))
        self.in_dir = self.root / "in"
        self.out_dir = self.root / "out"
        self.rec = self.root / "rec"
        for folder in (self.in_dir, self.out_dir, self.rec):
            folder.mkdir()
        self.scratch_root, self.chgrp_calls = scratch_harness(self, self.root)

    def run_job(self, job_id, command, on_tick=None):
        # spec: popen shim (the runner drops to the trainer ids; a non-root test cannot)
        return runner.run_job(
            job_id, str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep, on_tick=on_tick,
            popen=PopenShim(),
        )

    def spy_writes(self, job_id):
        """Records (file name, archive exists now) for every atomic write, and still writes."""
        real = runner._write_atomic
        archive = self.out_dir / job_id / runner.ARCHIVE
        seen = []

        def spy(path, data):
            seen.append((os.path.basename(path), archive.exists()))
            return real(path, data)

        return seen, mock.patch.object(runner, "_write_atomic", spy)


class ReadyJobsTest(SpoolTest):
    INCOMPLETE = {
        "nojson": None,
        "halfjson": '{"version": 1, "timeo',
        "extrakey": '{"version": 1, "timeout_s": 3, "extra": true}',
        "zerotimeout": '{"version": 1, "timeout_s": 0}',
        "overday": '{"version": 1, "timeout_s": 86401}',
        "floattimeout": '{"version": 1, "timeout_s": 2.5}',
        "booleversion": '{"version": true, "timeout_s": 3}',
        "versiontwo": '{"version": 2, "timeout_s": 3}',
        "notobject": "[1, 2]",
    }

    def test_incomplete_folders_are_never_claimed(self):
        make_job(self.in_dir, "good")
        for name, text in self.INCOMPLETE.items():
            folder = self.in_dir / name
            (folder / "input").mkdir(parents=True)
            if text is not None:
                (folder / "job.json").write_text(text, encoding="utf-8")
        self.assertEqual(runner.ready_jobs(str(self.in_dir)), ["good"])
        self.assertEqual(runner.next_job(str(self.in_dir), str(self.out_dir)), "good")
        self.assertFalse(any(self.out_dir.rglob("status")))

    def test_dot_folders_are_ignored(self):
        make_job(self.in_dir, ".hidden")
        make_job(self.in_dir, "visible")
        self.assertEqual(runner.ready_jobs(str(self.in_dir)), ["visible"])

    def test_symlinked_job_folder_is_refused(self):
        make_job(self.in_dir, "realjob")
        os.symlink(self.in_dir / "realjob", self.in_dir / "linked")
        self.assertEqual(runner.ready_jobs(str(self.in_dir)), ["realjob"])

    def test_symlinked_job_json_is_refused(self):
        make_job(self.in_dir, "control")
        spec = self.root / "spec.json"
        spec.write_text(json.dumps({"version": 1, "timeout_s": 3}), encoding="utf-8")
        folder = self.in_dir / "linkjson"
        (folder / "input").mkdir(parents=True)
        os.symlink(spec, folder / "job.json")
        self.assertEqual(runner.ready_jobs(str(self.in_dir)), ["control"])

    def test_bad_job_ids_are_refused(self):
        for name in ("bad.id", "sp ace", "x" * 65, "semi;colon"):
            make_job(self.in_dir, name)
        make_job(self.in_dir, "ok-id_1")
        make_job(self.in_dir, "x" * 64)
        self.assertCountEqual(runner.ready_jobs(str(self.in_dir)), ["ok-id_1", "x" * 64])
        # run_job refuses a traversal id before it touches anything
        self.assertIsNone(self.run_job("../escape", "/bin/false"))
        self.assertEqual(list(self.out_dir.iterdir()), [])
        self.assertFalse((self.root / "escape").exists())

    def test_oldest_first(self):
        for name in ("a", "b", "c"):
            make_job(self.in_dir, name)
        for name, stamp in {"a": 3_000_000_000, "b": 1_000_000_000, "c": 2_000_000_000}.items():
            os.utime(self.in_dir / name, ns=(stamp, stamp))
        self.assertEqual(runner.ready_jobs(str(self.in_dir)), ["b", "c", "a"])

    def test_claimed_job_is_skipped(self):
        make_job(self.in_dir, "a")
        make_job(self.in_dir, "b")
        (self.out_dir / "a").mkdir()
        (self.out_dir / "a" / "status").write_text("{}", encoding="utf-8")
        self.assertEqual(runner.next_job(str(self.in_dir), str(self.out_dir)), "b")


class RunTest(SpoolTest):
    def test_status_keys_exact_and_written_last(self):
        make_job(self.in_dir, "job", timeout_s=3)
        out_job = self.out_dir / "job"
        # spec: the partial output lives in the scratch out/ folder, not in the out job folder
        part = self.scratch_root / "job-job" / "out" / runner.ARCHIVE
        command = write_trainer(self.root, archive_body(0, "sleep 1\n"))
        ticks = []

        def on_tick():
            ticks.append((part.exists(), (out_job / "status").exists()))

        seen, patch = self.spy_writes("job")
        with patch:
            state = self.run_job("job", command, on_tick=on_tick)
        self.assertEqual(state, "done")
        self.assertTrue(any(mid_run for mid_run, _ in ticks), ticks)
        self.assertFalse(any(mid_run and has_status for mid_run, has_status in ticks), ticks)
        self.assertEqual(seen, [("status", True)])  # the archive was in place before status
        self.assertEqual(json.loads((out_job / "status").read_text(encoding="utf-8")), {"state": "done", "exit": 0})
        self.assertEqual((out_job / runner.ARCHIVE).read_bytes(), b"ARCHIVE")
        self.assertFalse(part.exists())

    def test_archive_appears_only_on_exit_zero(self):
        make_job(self.in_dir, "job")
        # spec: the partial output lives in the scratch out/ folder, not in the out job folder
        scratch_out = self.scratch_root / "job-job" / "out" / runner.ARCHIVE
        mid_run = []
        command = write_trainer(self.root, archive_body(3, "sleep 1\n"))

        def on_tick():
            mid_run.append(scratch_out.exists())

        self.assertEqual(self.run_job("job", command, on_tick=on_tick), "failed")
        out_job = self.out_dir / "job"
        self.assertTrue(any(mid_run), mid_run)  # the partial was in scratch while the trainer ran
        self.assertFalse((out_job / runner.ARCHIVE).exists())
        self.assertEqual(json.loads((out_job / "status").read_text(encoding="utf-8")), {"state": "failed", "exit": 3})
        # the same rule on exit 0: the archive is present once the job is done
        make_job(self.in_dir, "ok")
        self.assertEqual(self.run_job("ok", write_trainer(self.root, archive_body(0))), "done")
        self.assertEqual((self.out_dir / "ok" / runner.ARCHIVE).read_bytes(), b"ARCHIVE")

    def test_timeout_gives_state_timeout(self):
        make_job(self.in_dir, "job", timeout_s=1)
        command = write_trainer(self.root, archive_body(0, "sleep 30\n"))
        started = time.monotonic()
        self.assertEqual(self.run_job("job", command), "timeout")
        self.assertLess(time.monotonic() - started, 10)
        out_job = self.out_dir / "job"
        status = json.loads((out_job / "status").read_text(encoding="utf-8"))
        self.assertEqual(sorted(status), ["exit", "state"])
        self.assertEqual(status["state"], "timeout")
        self.assertLess(status["exit"], 0)  # killed by a signal
        self.assertFalse((out_job / runner.ARCHIVE).exists())

    def test_cancel_writes_ack_then_cancelled(self):
        job = make_job(self.in_dir, "job", timeout_s=3)
        command = write_trainer(self.root, archive_body(0, "sleep 30\n"))

        def on_tick():
            if not (job / "cancel").exists():
                (job / "cancel").write_text("", encoding="utf-8")

        seen, patch = self.spy_writes("job")
        with patch:
            self.assertEqual(self.run_job("job", command, on_tick=on_tick), "cancelled")
        out_job = self.out_dir / "job"
        self.assertTrue((out_job / "cancel_ack").exists())
        self.assertEqual([name for name, _ in seen], ["cancel_ack", "status"])
        status = json.loads((out_job / "status").read_text(encoding="utf-8"))
        self.assertEqual(status["state"], "cancelled")
        self.assertEqual(sorted(status), ["exit", "state"])

    def test_environment_is_scrubbed_to_the_fixture_rules(self):
        fixture_env = _fixture()["environment"]
        prefix = fixture_env["keep_prefix"][0]
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, record_body(self.rec) + archive_body(0))
        extra = {prefix + "PYTHON": "/venv/bin/python", "BREAKER_SERVICE_KEY": "service-secret-value"}
        with mock.patch.dict(os.environ, extra):
            self.assertEqual(self.run_job("job", command), "done")
        seen = read_env(self.rec / "env")
        self.assertNotIn("BREAKER_SERVICE_KEY", seen)
        self.assertEqual(seen[prefix + "PYTHON"], "/venv/bin/python")
        allowed = set(fixture_env["keep_exact"]) | {prefix + "PYTHON"}
        self.assertLessEqual(set(seen) - SHELL_ADDED, allowed)
        scratch = str(self.scratch_root / "job-job")
        for name in fixture_env["keep_exact"]:
            if name in ("HOME", "TMPDIR"):
                # spec: the trainer works only in its scratch (HOME and TMPDIR are the job's scratch dir)
                self.assertEqual(seen[name], scratch, name)
            elif name in os.environ:
                self.assertEqual(seen[name], os.environ[name], name)

    def test_launch_matches_fixture_argv_and_streams(self):
        fixture = _fixture()
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, record_body(self.rec) + archive_body(0))
        self.assertEqual(self.run_job("job", command), "done")
        argv = (self.rec / "argv").read_text(encoding="utf-8").splitlines()
        self.assertEqual(len(argv), len(fixture["argv"]))
        self.assertEqual(argv[0], command)
        # spec: the supervisor copies the input into scratch first; the trainer works in scratch only
        scratch = self.scratch_root / "job-job"
        self.assertEqual(argv[1], str(scratch / "input"))
        self.assertEqual(argv[2], str(scratch / "out" / runner.ARCHIVE))
        for stream in ("stdin", "stdout", "stderr"):
            self.assertEqual((self.rec / stream).read_text(encoding="utf-8").strip(), "/dev/null", stream)
        self.assertEqual(fixture["stdin"], "/dev/null")
        self.assertEqual(fixture["stdout"], "discarded")

    def test_fallback_kill_takes_background_child_in_same_session(self):
        make_job(self.in_dir, "job", timeout_s=1)
        bgpid_file = self.rec / "bgpid"
        command = write_trainer(self.root, f'sleep 30 &\necho $! > "{bgpid_file}"\nwait\n')
        self.assertEqual(self.run_job("job", command), "timeout")
        bgpid = int(bgpid_file.read_text(encoding="utf-8"))
        try:
            self.assertTrue(_gone(bgpid), "background sleep survived the fallback kill")
        finally:
            if not _gone(bgpid, within=0.0):
                os.kill(bgpid, signal.SIGKILL)


class EscapedChildTest(SpoolTest):
    def test_fallback_kill_takes_descendant_that_left_the_session(self):
        make_job(self.in_dir, "job", timeout_s=1)
        bgpid_file = self.rec / "bgpid"
        # the background child calls setsid, so it leaves the trainer's process group: only the
        # descendant walk can reach it, killpg cannot
        command = write_trainer(self.root, f'(exec setsid sleep 30) &\necho $! > "{bgpid_file}"\nwait\n')
        escaped = []

        def on_tick():
            if escaped or not bgpid_file.exists() or not bgpid_file.read_text(encoding="utf-8").strip():
                return
            pid = int(bgpid_file.read_text(encoding="utf-8"))
            try:
                fields = Path(f"/proc/{pid}/stat").read_bytes().rsplit(b")", 1)[-1].split()
            except OSError:
                return
            if int(fields[2]) == pid:  # process group equals its own pid: it left the trainer's group
                escaped.append(pid)

        self.assertEqual(self.run_job("job", command, on_tick=on_tick), "timeout")
        self.assertTrue(escaped, "the background child never left the trainer's process group")
        bgpid = escaped[0]
        try:
            self.assertTrue(_gone(bgpid), "escaped descendant survived the fallback kill")
        finally:
            if not _gone(bgpid, within=0.0):
                os.kill(bgpid, signal.SIGKILL)


def _fake_io(events):
    """kill, killpg and waitpid that record their calls and never signal or reap anything real."""

    def kill(pid, sig):
        events.append(("kill", pid, sig))

    def killpg(pgid, sig):
        events.append(("killpg", pgid, sig))

    def waitpid(pid, flags):
        events.append(("waitpid", pid, flags))
        raise ChildProcessError(errno.ECHILD, "no children")

    return kill, killpg, waitpid


class NormalExitSweepTest(SpoolTest):
    """After a normal exit run_job sweeps once more, after reading the exit code, before publishing."""

    def run_with(self, job_id, command, killer):
        # spec: popen shim (the runner drops to the trainer ids; a non-root test cannot)
        return runner.run_job(
            job_id, str(self.in_dir), str(self.out_dir), command, time.monotonic, time.sleep, killer=killer,
            popen=PopenShim(),
        )

    def test_normal_exit_sweeps_once_as_pid1_and_keeps_the_real_exit_code(self):
        for code, state in ((3, "failed"), (0, "done")):
            with self.subTest(exit=code):
                job = f"job{code}"
                make_job(self.in_dir, job)
                command = write_trainer(self.root, archive_body(code))
                events = []
                kill, killpg, waitpid = _fake_io(events)
                exit_seen = []

                def killer(proc):
                    exit_seen.append(proc.returncode)  # already read by proc.wait() before the sweep
                    return runner.kill_tree(proc, getpid=lambda: 1, kill=kill, killpg=killpg, waitpid=waitpid)

                self.assertEqual(self.run_with(job, command, killer), state)
                self.assertEqual(exit_seen, [code])
                # spec: the pid-1 reap is non-blocking (os.WNOHANG)
                self.assertEqual(events, [("kill", -1, signal.SIGKILL), ("waitpid", -1, os.WNOHANG)])
                status = json.loads((self.out_dir / job / "status").read_text(encoding="utf-8"))
                self.assertEqual(status, {"state": state, "exit": code})

    def test_normal_exit_in_fallback_mode_signals_the_trainers_session(self):
        make_job(self.in_dir, "job")
        command = write_trainer(self.root, archive_body(0))
        events = []
        kill, killpg, waitpid = _fake_io(events)
        pids = []

        def killer(proc):
            pids.append(proc.pid)
            return runner.kill_tree(proc, getpid=lambda: 4242, kill=kill, killpg=killpg, waitpid=_never)

        self.assertEqual(self.run_with("job", command, killer), "done")
        self.assertEqual(len(pids), 1, "the sweep must run once after a normal exit")
        self.assertEqual(events, [("killpg", pids[0], signal.SIGKILL)])  # the session, never kill(-1)

    def test_status_follows_the_sweep_and_archive_only_on_exit_zero(self):
        real_write = runner._write_atomic
        for code in (0, 3):
            with self.subTest(exit=code):
                job = f"j{code}"
                make_job(self.in_dir, job)
                command = write_trainer(self.root, archive_body(code))
                archive = self.out_dir / job / runner.ARCHIVE
                events = []
                kill, killpg, waitpid = _fake_io(events)
                log = []

                def killer(proc):
                    log.append(("sweep", archive.exists()))
                    return runner.kill_tree(proc, getpid=lambda: 1, kill=kill, killpg=killpg, waitpid=waitpid)

                def spy(path, data):
                    log.append((os.path.basename(path), archive.exists()))
                    return real_write(path, data)

                with mock.patch.object(runner, "_write_atomic", spy):
                    state = self.run_with(job, command, killer)
                self.assertEqual(state, "done" if code == 0 else "failed")
                self.assertEqual([name for name, _ in log], ["sweep", "status"])
                self.assertFalse(log[0][1])  # the sweep ran before the archive was published
                self.assertEqual(log[1][1], code == 0)  # the archive exists at status time only on exit 0
                self.assertEqual(archive.exists(), code == 0)


class KillTest(unittest.TestCase):
    def test_pid1_branch_kills_all_then_reaps_until_echild(self):
        events = []
        results = [(101, 0), (102, 256)]

        def kill(pid, sig):
            events.append(("kill", pid, sig))

        def killpg(pgid, sig):
            events.append(("killpg", pgid, sig))

        def waitpid(pid, flags):
            events.append(("waitpid", pid, flags))
            if results:
                return results.pop(0)
            raise ChildProcessError(errno.ECHILD, "no children")

        branch, reaped = runner.kill_tree(
            SimpleNamespace(pid=999), getpid=lambda: 1, kill=kill, killpg=killpg, waitpid=waitpid
        )
        self.assertEqual(branch, "pid1")
        self.assertEqual(reaped, {101: 0, 102: 256})
        # spec: the pid-1 reap is non-blocking (os.WNOHANG)
        self.assertEqual(
            events,
            [
                ("kill", -1, signal.SIGKILL),
                ("waitpid", -1, os.WNOHANG),
                ("waitpid", -1, os.WNOHANG),
                ("waitpid", -1, os.WNOHANG),
            ],
        )

    def test_fallback_branch_uses_killpg_and_never_minus_one(self):
        events = []

        def kill(pid, sig):
            events.append(("kill", pid, sig))

        def killpg(pgid, sig):
            events.append(("killpg", pgid, sig))

        with self.assertLogs("breaker.runner", level="WARNING") as logs:
            branch, reaped = runner.kill_tree(
                SimpleNamespace(pid=777), getpid=lambda: 4242, kill=kill, killpg=killpg, waitpid=_never
            )
        self.assertEqual(branch, "fallback")
        self.assertEqual(reaped, {})
        self.assertIn(("killpg", 777, signal.SIGKILL), events)
        self.assertFalse(any(event[0] == "kill" and event[1] == -1 for event in events))
        self.assertIn("fallback", logs.output[0])

    def test_minus_one_is_only_ever_passed_under_pid1(self):
        for value in (0, 2, 4242):
            calls = []

            def kill(pid, sig, calls=calls):
                calls.append(pid)

            branch, _ = runner.kill_tree(
                SimpleNamespace(pid=777),
                getpid=lambda v=value: v,
                kill=kill,
                killpg=lambda pgid, sig: None,
                waitpid=_never,
            )
            self.assertEqual(branch, "fallback", value)
            self.assertNotIn(-1, calls, value)
        calls = []

        def kill_all(pid, sig):
            calls.append(pid)

        runner.kill_tree(
            SimpleNamespace(pid=777), getpid=lambda: 1, kill=kill_all, killpg=lambda p, s: None, waitpid=_no_children
        )
        self.assertEqual(calls, [-1])  # positive control: the pid-1 branch does pass -1


class EnvironmentTest(unittest.TestCase):
    def test_trainer_environment_equals_fixture_keep_rules(self):
        fixture_env = _fixture()["environment"]
        self.assertTrue(fixture_env["start_empty"])
        prefix = fixture_env["keep_prefix"][0]
        parent = {name: f"value-{name}" for name in fixture_env["keep_exact"]}
        parent.update({prefix + "PYTHON": "/venv/bin/python", prefix + "BASE_DIR": "/base"})
        parent.update({"BREAKER_SERVICE_KEY": "secret", "AWS_KEY": "secret", "PATH_EXTRA": "x", "TZONE": "x"})
        env = runner.trainer_environment(parent)
        expected = set(fixture_env["keep_exact"]) | {prefix + "PYTHON", prefix + "BASE_DIR"}
        self.assertEqual(set(env), expected)
        self.assertEqual(env[prefix + "BASE_DIR"], "/base")
        self.assertEqual(runner.trainer_environment({}), {})


class LoopTest(SpoolTest):
    def test_serve_writes_heartbeat_file(self):
        runner.serve(str(self.in_dir), str(self.out_dir), "/bin/false", sleeper=lambda s: None, cycles=2)
        self.assertTrue((self.out_dir / ".alive").exists())

    def test_serve_keeps_looping_past_bad_folders(self):
        (self.in_dir / "halfjson").mkdir()
        (self.in_dir / "halfjson" / "job.json").write_text('{"version": 1,', encoding="utf-8")
        make_job(self.in_dir, ".dot")
        runner.serve(str(self.in_dir), str(self.out_dir), "/bin/false", sleeper=lambda s: None, cycles=3)
        self.assertFalse(any(self.out_dir.rglob("status")))


class KillLogOrderTest(unittest.TestCase):
    """The pid-1 branch logs one ECHILD line after the reap loop; the fallback branch never logs it."""

    PREFIX = "kill_tree: reaped: ECHILD reached after"

    def _capture(self, events):
        records = []

        class Capture(logging.Handler):
            def emit(self, record):
                if record.getMessage().startswith(KillLogOrderTest.PREFIX):
                    events.append("log")
                    records.append(record)

        logger = logging.getLogger("breaker.runner")
        handler = Capture(level=logging.DEBUG)
        logger.addHandler(handler)
        self.addCleanup(logger.removeHandler, handler)
        return records

    def test_pid1_logs_exactly_one_line_after_echild_with_the_count(self):
        events = []
        records = self._capture(events)
        results = [(101, 0), (102, 256)]

        def kill(pid, sig):
            events.append("kill")

        def waitpid(pid, flags):
            if results:
                events.append("waitpid")
                return results.pop(0)
            events.append("waitpid-ECHILD")
            raise ChildProcessError(errno.ECHILD, "no children")

        def killpg(pgid, sig):
            events.append("killpg")

        branch, reaped = runner.kill_tree(
            SimpleNamespace(pid=999), getpid=lambda: 1, kill=kill, killpg=killpg, waitpid=waitpid
        )
        self.assertEqual(branch, "pid1")
        self.assertEqual(reaped, {101: 0, 102: 256})
        self.assertEqual(events, ["kill", "waitpid", "waitpid", "waitpid-ECHILD", "log"])
        self.assertEqual(len(records), 1)
        self.assertEqual(records[0].levelno, logging.WARNING)
        self.assertEqual(records[0].getMessage(), "kill_tree: reaped: ECHILD reached after 2 process(es)")

    def test_fallback_branch_never_logs_the_echild_line(self):
        events = []
        records = self._capture(events)

        branch, reaped = runner.kill_tree(
            SimpleNamespace(pid=777),
            getpid=lambda: 4242,
            kill=lambda pid, sig: events.append("kill"),
            killpg=lambda pgid, sig: events.append("killpg"),
            waitpid=_never,
        )
        self.assertEqual(branch, "fallback")
        self.assertEqual(reaped, {})
        self.assertEqual(events, ["killpg"])
        self.assertEqual(records, [])


PICKLE_TORCH = frozenset({"pickle", "cPickle", "_pickle", "dill", "marshal", "shelve", "torch"})
HATCH = frozenset({"__import__", "eval", "exec", "compile"})
HATCH_ATTRS = frozenset({"__import__", "eval", "exec"})


def _root(dotted):
    return dotted.split(".")[0]


def dynamic_code_findings(source):
    """The forbidden items in a Python source, as (kind, name) pairs. Clean code gives [].

    import: a pickle, torch, or importlib import, including any dotted submodule.
    name:   a bare reference to pickle, torch, importlib, eval, exec, compile or __import__.
    attr:   an attribute call such as builtins.eval, or builtins.compile. re.compile is allowed.
    """
    found = []
    for node in ast.walk(ast.parse(source)):
        if isinstance(node, ast.Import):
            for alias in node.names:
                if _root(alias.name) in PICKLE_TORCH | {"importlib"}:
                    found.append(("import", alias.name))
        elif isinstance(node, ast.ImportFrom):
            if node.level == 0 and node.module and _root(node.module) in PICKLE_TORCH | {"importlib"}:
                found.append(("import", node.module))
        elif isinstance(node, ast.Name):
            if node.id in PICKLE_TORCH | {"importlib"} | HATCH:
                found.append(("name", node.id))
        elif isinstance(node, ast.Attribute):
            if node.attr in HATCH_ATTRS:
                found.append(("attr", node.attr))
            elif node.attr == "compile" and isinstance(node.value, ast.Name) and node.value.id == "builtins":
                found.append(("attr", "builtins.compile"))
    return found


class RunnerNoDynamicCodeTest(unittest.TestCase):
    """runner.py imports neither pickle nor torch and uses no dynamic-code hatch (reviewer ruling)."""

    def setUp(self):
        self.findings = dynamic_code_findings(RUNNER_FILE.read_text(encoding="utf-8"))

    def test_1_runner_imports_no_pickle_or_torch_module(self):
        bad = [f for f in self.findings if f[0] in ("import", "name") and _root(f[1]) in PICKLE_TORCH]
        self.assertEqual(bad, [], f"pickle or torch in {RUNNER_FILE}")

    def test_2_runner_uses_no_dynamic_code_hatch(self):
        bad = [
            f for f in self.findings
            if f[0] == "attr"
            or (f[0] == "name" and f[1] in HATCH | {"importlib"})
            or (f[0] == "import" and _root(f[1]) == "importlib")
        ]
        self.assertEqual(bad, [], f"dynamic-code hatch in {RUNNER_FILE}")

    def test_3_control_the_scanner_finds_planted_hatches_and_passes_clean_code(self):
        for planted in (
            "import pickle",
            "from pickle import loads",
            "import torch.nn",
            "eval('1')",
            "__import__('x')",
            "exec('x = 1')",
            "import importlib",
            "x = builtins.eval",
        ):
            with self.subTest(planted=planted):
                self.assertTrue(dynamic_code_findings(planted), f"the scanner missed {planted!r}")
        for clean in ("import json", "x = re.compile('a')"):
            with self.subTest(clean=clean):
                self.assertEqual(dynamic_code_findings(clean), [], f"the scanner flagged {clean!r}")


if __name__ == "__main__":
    unittest.main()
