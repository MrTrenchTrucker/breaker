"""Trainer runner: the supervisor that runs the trainer inside the runner container.

Standard library only (Python 3.11 and later). The training service never starts or kills
anything. It talks to this process through two spool folders:

    <in>/<jobid>/                 job folder, made by the service with an atomic rename
    <in>/<jobid>/input/           the trainer's input folder (input/wake, input/send)
    <in>/<jobid>/job.json         {"version": 1, "timeout_s": <int 1..86400>}, written last
    <in>/<jobid>/cancel           the service asks for cancellation by creating this file;
                                  a job folder that is gone asks for the same
    <out>/<jobid>/model.tar.bz2   the archive, only after the trainer exited 0
    <out>/<jobid>/status          {"state": ..., "exit": <int>}, written last
    <out>/<jobid>/cancel_ack      written before a cancelled status
    <out>/.alive                  heartbeat, touched every two seconds

Configuration (environment): BREAKER_RUNNER_IN (default /spool/in), BREAKER_RUNNER_OUT
(default /spool/out), BREAKER_RUNNER_TRAINER (the trainer command, required).

# note: the pid-1 sweep is what ends escapees (anything a job left running, including
# processes that double-forked or called setsid). The fallback branch of kill_tree is for
# tests and development only. Every job ends with a sweep: after a timeout or cancel the
# kill in the poll loop does it; after a normal exit run_job sweeps once more.
"""

import json
import logging
import os
import re
import resource
import signal
import stat
import subprocess
import sys
import time

log = logging.getLogger("breaker.runner")

JOB_ID = re.compile(r"^[A-Za-z0-9_-]{1,64}$")
KEEP_EXACT = ("HOME", "LANG", "LC_ALL", "PATH", "TMPDIR", "TZ")
KEEP_PREFIX = "BREAKER_TRAINER_"
JOB_KEYS = frozenset({"version", "timeout_s"})
TIMEOUT_MIN_S = 1
TIMEOUT_MAX_S = 86400
JOB_JSON_MAX = 4096
POLL_S = 0.5
HEARTBEAT_S = 2.0
SCRUB_GIVE_UP_S = 60.0  # a scratch that still holds after this long ends the runner
REAP_BUDGET_S = 120.0  # the pid-1 reap gives up after this long on its clock, and reports pid1-stuck
ARCHIVE = "model.tar.bz2"
PARTIAL = ".model.part"
ARCHIVE_MAX_ENV, ARCHIVE_MAX_DEFAULT = "BREAKER_RUNNER_MAX_ARCHIVE_BYTES", 33554432
STATUS = "status"
CANCEL_ACK = "cancel_ack"
# The trainer's (uid, gid). The only place these numbers appear; the ids are never read from the
# environment, the spool or job.json. The runner runs as root, so it can drop to them at spawn.
TRAINER_IDS = (10004, 10004)
FSIZE_ENV = "BREAKER_RUNNER_FSIZE_BYTES"
FSIZE_DEFAULT = 2147483648
SCRATCH_ENV = "BREAKER_RUNNER_SCRATCH"
SCRATCH_DEFAULT = "/tmp"
REFUSED_EXIT = 126  # the exit code of a job refused for its input or its out folder
INPUT_FILES_ENV, INPUT_FILES_DEFAULT = "BREAKER_RUNNER_MAX_INPUT_FILES", 1000
INPUT_FILE_BYTES_ENV, INPUT_FILE_BYTES_DEFAULT = "BREAKER_RUNNER_MAX_INPUT_FILE_BYTES", 67108864
INPUT_BYTES_ENV, INPUT_BYTES_DEFAULT = "BREAKER_RUNNER_MAX_INPUT_BYTES", 2147483648
COPY_CHUNK = 1 << 20
SCRUB_WAIT_S = 30
SCRUB_CODE = "import shutil,sys; shutil.rmtree(sys.argv[1], ignore_errors=True)"
# Group changes for the scratch folders. A module-level name so tests can replace it.
chgrp = os.chown


def trainer_environment(parent):
    """The trainer's environment: only the names the launch fixture keeps, nothing else."""
    return {k: v for k, v in parent.items() if k in KEEP_EXACT or k.startswith(KEEP_PREFIX)}


def limit_file_size(limit):
    """The preexec hook that caps the trainer's RLIMIT_FSIZE at limit bytes (soft and hard)."""

    def apply():
        resource.setrlimit(resource.RLIMIT_FSIZE, (limit, limit))

    return apply


def _read_regular(path, limit):
    """The bytes of a regular file, or None. Never follows a symlink and never blocks on a FIFO."""
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC)
    except OSError:
        return None
    with os.fdopen(fd, "rb") as f:
        st = os.fstat(f.fileno())
        if not stat.S_ISREG(st.st_mode) or st.st_size > limit:
            return None
        data = f.read(limit + 1)
    return data if len(data) <= limit else None


def _dir_mtime(path):
    """mtime_ns of a real directory (a symlink is not one), or None."""
    try:
        st = os.lstat(path)
    except OSError:
        return None
    return st.st_mtime_ns if stat.S_ISDIR(st.st_mode) else None


def parse_job_spec(data):
    """timeout_s when data is exactly {"version": 1, "timeout_s": <int 1..86400>}, else None."""
    if data is None:
        return None
    try:
        obj = json.loads(data.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        return None
    if not isinstance(obj, dict) or set(obj) != JOB_KEYS:
        return None
    version, timeout = obj["version"], obj["timeout_s"]
    if type(version) is not int or version != 1:
        return None
    if type(timeout) is not int or not TIMEOUT_MIN_S <= timeout <= TIMEOUT_MAX_S:
        return None
    return timeout


def read_job_timeout(job_dir):
    """timeout_s of a ready job folder, or None when the folder is not ready."""
    if _dir_mtime(job_dir) is None:
        return None
    return parse_job_spec(_read_regular(os.path.join(job_dir, "job.json"), JOB_JSON_MAX))


def ready_jobs(in_dir):
    """Ready job ids, oldest first (folder mtime, then name).

    Dot names, names outside JOB_ID, symlinks and folders without a valid job.json are skipped:
    they are retried later, never claimed and never failed.
    """
    try:
        names = os.listdir(in_dir)
    except OSError:
        return []
    found = []
    for name in names:
        if name.startswith(".") or not JOB_ID.fullmatch(name):
            continue
        path = os.path.join(in_dir, name)
        mtime = _dir_mtime(path)
        if mtime is None or read_job_timeout(path) is None:
            continue
        found.append((mtime, name))
    return [name for _, name in sorted(found)]


def next_job(in_dir, out_dir):
    """The oldest ready job that has no status yet, or None."""
    for job_id in ready_jobs(in_dir):
        if not os.path.lexists(os.path.join(out_dir, job_id, STATUS)):
            return job_id
    return None


def _write_atomic(path, data):
    """Writes data to path.tmp and renames it over path, so a reader sees all or nothing."""
    tmp = path + ".tmp"
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o640)
    with os.fdopen(fd, "wb") as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    os.rename(tmp, path)


def _status_bytes(state, exit_code):
    return json.dumps({"state": state, "exit": exit_code}, sort_keys=True).encode("ascii")


def _descendants(root):
    """Pids below root, found by walking /proc (parent links)."""
    children = {}
    try:
        names = os.listdir("/proc")
    except OSError:
        return []
    for name in names:
        if not name.isdigit():
            continue
        try:
            with open(f"/proc/{name}/stat", "rb") as f:
                fields = f.read().decode("utf-8", "replace").rsplit(")", 1)[-1].split()
            children.setdefault(int(fields[1]), []).append(int(name))
        except (OSError, IndexError, ValueError):
            continue
    found, todo = [], [root]
    while todo:
        for child in children.get(todo.pop(), ()):
            found.append(child)
            todo.append(child)
    return found


def kill_tree(proc, getpid=os.getpid, kill=os.kill, killpg=os.killpg, waitpid=os.waitpid,
              on_tick=None, clock=time.monotonic, sleeper=time.sleep):
    """Kills the trainer and everything it started. Returns (branch, reaped).

    Under PID 1 (the container's init) kill(-1, SIGKILL) reaches every process this container
    may signal, except PID 1 itself. The waitpid loop then reaps until ECHILD; reaped maps
    pid -> wait status. Anywhere else (tests, development) only the trainer's own session and
    its descendants are killed, and reaped is empty.
    """
    me = getpid()
    if me == 1:
        log.warning("kill_tree: pid-1 branch: kill(-1, SIGKILL), then reap until ECHILD")
        try:
            kill(-1, signal.SIGKILL)
        except ProcessLookupError:
            pass
        reaped = {}
        started = clock()
        while True:
            try:
                pid, status = waitpid(-1, os.WNOHANG)
            except ChildProcessError:
                log.warning("kill_tree: reaped: ECHILD reached after %d process(es)", len(reaped))
                return "pid1", reaped
            if pid == 0:
                # (0, 0): processes are still alive. Wait for them, but never past the budget.
                if on_tick is not None:
                    on_tick()
                sleeper(POLL_S)
                if clock() - started >= REAP_BUDGET_S:
                    log.error("kill_tree: processes still alive after %.1f s; giving up the reap", REAP_BUDGET_S)
                    return "pid1-stuck", reaped
                continue
            reaped[pid] = status
    log.warning("kill_tree: fallback branch (pid %d is not 1): killpg of session %d and its descendants",
                me, proc.pid)
    targets = _descendants(proc.pid)
    try:
        killpg(proc.pid, signal.SIGKILL)
    except ProcessLookupError:
        pass
    for pid in targets:
        try:
            kill(pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
    return "fallback", {}


class InputRefused(Exception):
    """The job's input is over a cap. The job ends failed with exit REFUSED_EXIT."""


def _input_caps():
    return {
        "files": int(os.environ.get(INPUT_FILES_ENV, INPUT_FILES_DEFAULT)),
        "file_bytes": int(os.environ.get(INPUT_FILE_BYTES_ENV, INPUT_FILE_BYTES_DEFAULT)),
        "bytes": int(os.environ.get(INPUT_BYTES_ENV, INPUT_BYTES_DEFAULT)),
    }


def _remove_at(dir_fd, name):
    st = os.stat(name, dir_fd=dir_fd, follow_symlinks=False)
    if not stat.S_ISDIR(st.st_mode):
        os.unlink(name, dir_fd=dir_fd)
        return
    fd = os.open(name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC, dir_fd=dir_fd)
    try:
        for child in os.listdir(fd):
            _remove_at(fd, child)
    finally:
        os.close(fd)
    os.rmdir(name, dir_fd=dir_fd)


def remove_tree(path):
    """Removes path and everything under it, never following a link. A missing path is fine."""
    parent, name = os.path.split(path)
    try:
        parent_fd = os.open(parent, os.O_RDONLY | os.O_DIRECTORY | os.O_CLOEXEC)
    except FileNotFoundError:
        return
    try:
        try:
            _remove_at(parent_fd, name)
        except FileNotFoundError:
            pass
    finally:
        os.close(parent_fd)


def _make_dir(path):
    """A folder with the setgid bit, owned by the trainer's group, so files made in it inherit that group."""
    os.mkdir(path, 0o2770)
    chgrp(path, -1, TRAINER_IDS[1])
    os.chmod(path, 0o2770)


def _spawn_as_trainer(popen, argv, **kwargs):
    """The ONE spawn site that runs code as the trainer ids. Every trainer process starts here.

    The trainer runs as TRAINER_IDS, in its own session, with a umask that keeps other users out.
    """
    return popen(argv, user=TRAINER_IDS[0], group=TRAINER_IDS[1], extra_groups=[], umask=0o007, **kwargs)


def scrub_scratch(scratch, popen):
    """Removes a scratch folder. Returns True when it is gone.

    The trainer makes folders only its own uid can list (mode 0700), so the root supervisor may be
    refused. Then the trainer's uid clears the tree (a bounded wait), and the supervisor removes what
    is left: only the folders the supervisor made.
    """
    try:
        remove_tree(scratch)
    except PermissionError:
        log.warning("scratch %s: the supervisor cannot delete it; the trainer uid clears it", scratch)
    else:
        if not os.path.lexists(scratch):
            return True
    cleaner = _spawn_as_trainer(
        popen, [sys.executable, "-I", "-c", SCRUB_CODE, scratch],
        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        close_fds=True, start_new_session=True, env={},
    )
    try:
        cleaner.wait(timeout=SCRUB_WAIT_S)
    except subprocess.TimeoutExpired:
        log.error("scratch %s: the trainer-uid cleanup did not finish in %d s; terminated", scratch, SCRUB_WAIT_S)
        cleaner.terminate()
    try:
        remove_tree(scratch)
    except PermissionError:
        log.error("scratch %s: still not removable after the cleanup", scratch)
        return False
    return not os.path.lexists(scratch)


def make_scratch(job_id, popen=subprocess.Popen):
    """Makes SCRATCH/job-<id> with input/ and out/ inside it, after removing any leftover."""
    path = os.path.join(os.environ.get(SCRATCH_ENV, SCRATCH_DEFAULT), f"job-{job_id}")
    if not scrub_scratch(path, popen):
        raise OSError(f"scratch folder {path} could not be cleared")
    _make_dir(path)
    _make_dir(os.path.join(path, "input"))
    _make_dir(os.path.join(path, "out"))
    return path


def _copy_file(src, dst, caps, totals, on_tick=None):
    try:
        fd = os.open(src, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC)
    except OSError:
        totals["skipped"] += 1
        return
    with os.fdopen(fd, "rb") as src_f:
        if not stat.S_ISREG(os.fstat(src_f.fileno()).st_mode):
            totals["skipped"] += 1
            return
        totals["files"] += 1
        if totals["files"] > caps["files"]:
            raise InputRefused("more input files than the cap")
        out_fd = os.open(dst, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC, 0o640)
        with os.fdopen(out_fd, "wb") as out_f:
            os.fchmod(out_f.fileno(), 0o640)
            copied = 0
            while True:
                chunk = src_f.read(COPY_CHUNK)
                if not chunk:
                    break
                copied += len(chunk)
                if copied > caps["file_bytes"]:
                    raise InputRefused("an input file is larger than the per-file cap")
                if totals["bytes"] + copied > caps["bytes"]:
                    raise InputRefused("the input is larger than the total cap")
                out_f.write(chunk)
                if on_tick is not None:
                    on_tick()
            totals["bytes"] += copied
    chgrp(dst, -1, TRAINER_IDS[1])


def _copy_dir(src, dst, caps, totals, on_tick=None):
    with os.scandir(src) as it:
        entries = sorted(it, key=lambda entry: entry.name)
    for entry in entries:
        target = os.path.join(dst, entry.name)
        if entry.is_dir(follow_symlinks=False):
            _make_dir(target)
            _copy_dir(entry.path, target, caps, totals, on_tick)
        elif entry.is_file(follow_symlinks=False):
            _copy_file(entry.path, target, caps, totals, on_tick)
        else:
            totals["skipped"] += 1


def copy_input(src, dst, on_tick=None):
    """Copies the regular files and folders of src into dst. Returns (files, bytes, skipped).

    Links, FIFOs and devices are skipped and counted. Going over a cap raises InputRefused.
    """
    totals = {"files": 0, "bytes": 0, "skipped": 0}
    _copy_dir(src, dst, _input_caps(), totals, on_tick)
    return totals["files"], totals["bytes"], totals["skipped"]


class ArchiveRefused(Exception):
    """The trainer's archive is not a regular, non-empty, capped file. The job ends failed."""


def publish_archive(out_fd, out_job, on_tick=None):
    """Copies the trainer's archive from the scratch out folder into out_job, mode 0640, then renames it.

    out_fd is a descriptor of that scratch out folder, taken by the supervisor before the trainer
    starts. The archive is looked up by name inside that folder, so a path the trainer renamed or
    linked cannot redirect the copy. Only a regular file of 1..cap bytes is accepted; it is opened
    without following links and without blocking. Raises ArchiveRefused on any refusal, and leaves
    no partial file behind.
    """
    limit = int(os.environ.get(ARCHIVE_MAX_ENV, ARCHIVE_MAX_DEFAULT))
    try:
        st = os.stat(ARCHIVE, dir_fd=out_fd, follow_symlinks=False)
    except FileNotFoundError:
        raise ArchiveRefused("the trainer wrote no archive")
    if not stat.S_ISREG(st.st_mode):
        raise ArchiveRefused("the archive is not a regular file")
    if not 1 <= st.st_size <= limit:
        raise ArchiveRefused("the archive is empty or larger than the cap")
    part = os.path.join(out_job, PARTIAL)
    try:
        fd = os.open(ARCHIVE, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC, dir_fd=out_fd)
        with os.fdopen(fd, "rb") as src:
            if not stat.S_ISREG(os.fstat(src.fileno()).st_mode):
                raise ArchiveRefused("the archive is not a regular file at open")
            out_fd = os.open(part, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC, 0o640)
            with os.fdopen(out_fd, "wb") as dst:
                os.fchmod(dst.fileno(), 0o640)
                copied = 0
                while True:
                    chunk = src.read(COPY_CHUNK)
                    if not chunk:
                        break
                    copied += len(chunk)
                    if copied > limit:
                        raise ArchiveRefused("the archive grew past the cap while it was copied")
                    dst.write(chunk)
                    if on_tick is not None:
                        on_tick()
                dst.flush()
                os.fsync(dst.fileno())
        os.replace(part, os.path.join(out_job, ARCHIVE))
    except OSError as exc:
        try:
            os.unlink(part)
        except FileNotFoundError:
            pass
        raise ArchiveRefused(f"the archive could not be copied: {exc.strerror}") from exc
    except ArchiveRefused:
        try:
            os.unlink(part)
        except FileNotFoundError:
            pass
        raise


def _exit_code(proc, reaped):
    """The trainer's exit code: its reaped status, else its returncode once it has exited, else -9.

    An unreaped trainer that is still alive is never waited for here: a wait could block the loop.
    """
    if proc.pid in reaped:
        return os.waitstatus_to_exitcode(reaped[proc.pid])
    if proc.poll() is not None:
        return proc.returncode
    return -9


def _refuse_existing(job_id, out_job):
    """An out folder that already exists is never reused, so nothing is written into the trainer's reach.

    A failed status is written into it, best effort, when it is a real folder with no status yet, so
    the queue moves on. A symlink or other non-folder is left alone.
    """
    if _dir_mtime(out_job) is None:
        log.warning("job %s: output path is not a real directory; refused", job_id)
        return
    log.warning("job %s: output folder already exists; refused, not reused", job_id)
    if os.path.lexists(os.path.join(out_job, STATUS)):
        return
    try:
        _write_atomic(os.path.join(out_job, STATUS), _status_bytes("failed", REFUSED_EXIT))
    except OSError as exc:
        log.error("job %s: could not write the refusal status: %s", job_id, exc)


def _clear_scratch(scratch, popen, clock, sleeper):
    """Returns only once the scratch folder is gone: an answer or a heartbeat after it means no clips are left.

    After SCRUB_GIVE_UP_S the runner exits instead. Docker starts the container again, and its /tmp is a
    tmpfs, so the scratch is empty then.
    """
    give_up = clock() + SCRUB_GIVE_UP_S
    while True:
        try:
            if scrub_scratch(scratch, popen):
                return
            log.error("scratch %s: not removed; trying again before anything else", scratch)
        except Exception:
            log.exception("scratch %s: the removal failed; trying again before anything else", scratch)
        if clock() >= give_up:
            log.error("scratch %s: still there; the runner exits", scratch)
            raise SystemExit(1)
        sleeper(HEARTBEAT_S)


def _write_answer(job_dir, path, data):
    """Writes an answer file. With the job folder gone, the out folder may be gone too; that is no error."""
    try:
        _write_atomic(path, data)
    except FileNotFoundError:
        if _dir_mtime(job_dir) is not None:
            raise


def run_job(job_id, in_dir, out_dir, command, clock=time.monotonic, sleeper=time.sleep, on_tick=None,
            killer=kill_tree, popen=subprocess.Popen):
    """Claims one job, runs the trainer, publishes the archive on exit 0, writes the status last.

    killer(proc) is the kill_tree call used for the sweeps; tests inject getpid, kill and waitpid
    through it. Returns the state written, or None when the job id or folder is refused (nothing
    is written).
    """
    if not JOB_ID.fullmatch(job_id):
        log.warning("refused a job id that does not match the spool rule")
        return None
    job_dir = os.path.join(in_dir, job_id)
    timeout_s = read_job_timeout(job_dir)
    if timeout_s is None:
        log.warning("job %s is not ready; not claimed", job_id)
        return None
    out_job = os.path.join(out_dir, job_id)
    try:
        os.mkdir(out_job, 0o770)
    except FileExistsError:
        _refuse_existing(job_id, out_job)
        return None
    os.chmod(out_job, 0o770)
    scratch = make_scratch(job_id, popen)
    beat = None
    if on_tick is not None:
        def beat():
            # No heartbeat while the job folder is gone and the scratch is not: the service takes a
            # later heartbeat as the sign that the clips are cleared.
            if _dir_mtime(job_dir) is not None:
                on_tick()
    try:
        # The out folder is held open before the trainer can run, so publish reads the folder made here.
        out_fd = os.open(os.path.join(scratch, "out"), os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC)
        try:
            state, exit_code, cancelled = _run_in_scratch(job_id, job_dir, out_job, scratch, out_fd, timeout_s,
                                                          command, clock, sleeper, beat, killer, popen)
        finally:
            os.close(out_fd)
    finally:
        _clear_scratch(scratch, popen, clock, sleeper)
    # The answers come after the scratch is cleared: the service reads either one as "no clips are left".
    if cancelled:
        _write_answer(job_dir, os.path.join(out_job, CANCEL_ACK), b"cancelled\n")
    _write_answer(job_dir, os.path.join(out_job, STATUS), _status_bytes(state, exit_code))
    log.info("job %s: %s (exit %s)", job_id, state, exit_code)
    return state


def _run_in_scratch(job_id, job_dir, out_job, scratch, out_fd, timeout_s, command, clock, sleeper, on_tick,
                    killer, popen):
    """The job's body, run inside its scratch folder. out_fd is the descriptor of that folder's out folder.

    Returns (state, exit code, whether a cancel is to be acknowledged). run_job removes the scratch
    folder afterwards and only then writes the answers.
    """
    input_dir = os.path.join(scratch, "input")
    scratch_out = os.path.join(scratch, "out", ARCHIVE)
    cancel_path = os.path.join(job_dir, "cancel")
    # The sweeps keep the heartbeat going while the reap waits (kill_tree takes on_tick).
    kill = (lambda p: killer(p, on_tick=on_tick)) if killer is kill_tree else killer
    try:
        copy_input(os.path.join(job_dir, "input"), input_dir, on_tick)
    except InputRefused as exc:
        log.error("job %s: input refused: %s", job_id, exc)
        return "failed", REFUSED_EXIT, False
    except (FileNotFoundError, NotADirectoryError):
        # A job folder with no input folder (or an input that is not a folder) is refused like an
        # over-cap input: one log line, no traceback, the status written, and the loop keeps serving.
        log.error("job %s: the input folder is missing; refused", job_id)
        return "failed", REFUSED_EXIT, False
    env = trainer_environment(os.environ)
    env["TMPDIR"] = scratch
    env["HOME"] = scratch
    try:
        # The trainer is started through the one spawn helper, with a file-size cap.
        proc = _spawn_as_trainer(
            popen,
            [command, input_dir, scratch_out],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            env=env,
            start_new_session=True,
            close_fds=True,
            preexec_fn=limit_file_size(int(os.environ.get(FSIZE_ENV, FSIZE_DEFAULT))),
        )
    except OSError as exc:
        log.error("job %s: cannot start the trainer: %s", job_id, exc)
        return "failed", 127, False

    deadline = clock() + timeout_s
    outcome = None
    reaped = {}
    while True:
        if on_tick is not None:
            on_tick()
        if proc.poll() is not None:
            break
        if os.path.lexists(cancel_path) or _dir_mtime(job_dir) is None:
            outcome = "cancelled"
        elif clock() >= deadline:
            outcome = "timeout"
        if outcome is not None:
            _, reaped = kill(proc)
            break
        sleeper(POLL_S)

    if outcome is None:
        # The trainer ended on its own. Read its exit code first: the sweep's waitpid(-1) would
        # otherwise take the status and Popen would report 0. Then sweep whatever it left running
        # (pid 1: kill(-1, SIGKILL) and reap orphans), and only then publish the archive and status.
        exit_code = proc.wait()
        kill(proc)
        # A cancel that arrived as the trainer ended is acknowledged; the state stays what it is.
        cancelled = os.path.lexists(cancel_path) or _dir_mtime(job_dir) is None
        state = "failed"
        if exit_code == 0:
            try:
                publish_archive(out_fd, out_job, on_tick)
                state = "done"
            except ArchiveRefused as exc:
                log.error("job %s: archive refused: %s", job_id, exc)
    else:
        exit_code = _exit_code(proc, reaped)
        state = outcome
        cancelled = outcome == "cancelled"
    return state, exit_code, cancelled


class _Heartbeat:
    """Touches <out>/.alive at most every HEARTBEAT_S seconds."""

    def __init__(self, out_dir, clock):
        self.path = os.path.join(out_dir, ".alive")
        self.clock = clock
        self.last = None

    def tick(self):
        now = self.clock()
        if self.last is not None and now - self.last < HEARTBEAT_S:
            return
        self.last = now
        try:
            fd = os.open(self.path, os.O_WRONLY | os.O_CREAT | os.O_NOFOLLOW, 0o640)
            os.close(fd)
            os.utime(self.path, follow_symlinks=False)
        except OSError as exc:
            log.error("heartbeat failed: %s", exc)


def serve(in_dir, out_dir, command, clock=time.monotonic, sleeper=time.sleep, cycles=None,
          popen=subprocess.Popen):
    """The main loop: one job at a time, heartbeat every two seconds, never exits on a bad folder."""
    beat = _Heartbeat(out_dir, clock)
    done = 0
    while cycles is None or done < cycles:
        done += 1
        beat.tick()
        job_id = next_job(in_dir, out_dir)
        if job_id is None:
            sleeper(POLL_S)
            continue
        try:
            state = run_job(job_id, in_dir, out_dir, command, clock, sleeper, on_tick=beat.tick, popen=popen)
        except Exception:  # keep serving; the folder is retried after a pause
            log.exception("job %s failed before its status was written", job_id)
            sleeper(POLL_S)
            continue
        if state is None:  # refused: pause, so a refused folder never spins the loop
            sleeper(POLL_S)


def main(environ=None):
    env = os.environ if environ is None else environ
    command = env.get("BREAKER_RUNNER_TRAINER", "")
    if not command:
        sys.stderr.write("BREAKER_RUNNER_TRAINER must name the trainer command\n")
        return 2
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    serve(env.get("BREAKER_RUNNER_IN", "/spool/in"), env.get("BREAKER_RUNNER_OUT", "/spool/out"), command)
    return 0


if __name__ == "__main__":
    sys.exit(main())
