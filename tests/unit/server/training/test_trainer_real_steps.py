"""The real trainer run on synthetic tone clips, and the torch checkpoint tests, on a build host.

The run starts train.py the way the trainer's wrapper does (the trainer venv's python with -I),
on tone clips made here, with a short fine-tune. It needs torch, k2, lhotse, onnx, onnxruntime
and numpy from trainer/requirements.txt, and the base and recipe folders that fetch_assets.py
fills. The real-run tests are skipped on any other host; the probe and child-run checks run everywhere.

The build host sets BREAKER_TRAINER_REAL=1, BREAKER_TRAINER_PYTHON (the trainer venv's python),
BREAKER_TRAINER_BASE_DIR and BREAKER_TRAINER_RECIPE_DIR. Run the real tests with the trainer venv's
python, not a plain python3: the torch checkpoint tests check for torch in the interpreter that runs them.
Run it with:
  BREAKER_TRAINER_REAL=1 BREAKER_TRAINER_BASE_DIR=<base> BREAKER_TRAINER_RECIPE_DIR=<recipe> \
    "$BREAKER_TRAINER_PYTHON" -B -m unittest discover -s tests/unit/server/training -p "test_trainer_real_*.py"
"""

import math
import os
import struct
import subprocess
import sys
import tarfile
import tempfile
import unittest
import wave
from pathlib import Path

import test_trainer_pickle_storage as pickle_storage
import trainer_support as ts
from breaker_trainer import archive, phrases

FLAG = "BREAKER_TRAINER_REAL"
PYTHON_VAR = "BREAKER_TRAINER_PYTHON"
REQUIRED_VARS = (PYTHON_VAR, "BREAKER_TRAINER_BASE_DIR", "BREAKER_TRAINER_RECIPE_DIR")
PASS_THROUGH = ("PATH", "LANG", "LC_ALL", "TZ")
TRAIN_PY = ts.TRAINER / "train.py"
TIME_LIMIT_S = 120
STEPS = 2
THREADS = 2
RATE = 16000
CLIP_SECONDS = 1
CLIPS_PER_KIND = 10
AMPLITUDE = 8000
TONE_HZ = {"wake": 440, "send": 660}
ONNX_FILES = (phrases.ENCODER, phrases.DECODER, phrases.JOINER)
PROBE_MODULES = ("torch", "onnxruntime", "k2", "lhotse")
PROBE_MARK = "PROBE-MISSING "
PROBE_CODE = (
    "import importlib, sys\n"
    "for name in sys.argv[1:]:\n"
    "    try:\n"
    "        importlib.import_module(name)\n"
    "    except Exception:\n"
    f"        print('{PROBE_MARK}' + name)\n"
)


class ProbeError(Exception):
    """The interpreter could not run the import probe, so its modules are not known."""


def probe_missing(python, modules=PROBE_MODULES):
    """Return the modules the interpreter cannot import; raise ProbeError when the probe itself cannot run."""
    try:
        done = subprocess.run(
            [python, "-I", "-c", PROBE_CODE, *modules], capture_output=True, text=True, timeout=TIME_LIMIT_S
        )
    except (OSError, subprocess.TimeoutExpired) as e:
        raise ProbeError(f"{PYTHON_VAR}={python} could not run the import probe ({type(e).__name__}: {e})") from e
    if done.returncode != 0:
        raise ProbeError(f"{PYTHON_VAR}={python} exited {done.returncode} in the import probe: {done.stderr[-400:]}")
    return [line[len(PROBE_MARK):] for line in done.stdout.splitlines() if line.startswith(PROBE_MARK)]


def _skip_reason(environ=os.environ):
    """The reason the real tests are skipped: only when the flag is not "1"; never when it is set."""
    if environ.get(FLAG) != "1":
        return f"set {FLAG}=1 and {PYTHON_VAR} on the build host to run the real trainer tests"
    return None  # flag set: never skip


def _host_failure(environ=os.environ, modules=PROBE_MODULES):
    """The message that fails a flag-set run whose host is not ready; None when the host is ready."""
    missing = [v for v in REQUIRED_VARS if not environ.get(v)]
    if missing:
        return "the build host must set " + ", ".join(missing)
    python = environ[PYTHON_VAR]
    try:
        absent = probe_missing(python, modules)
    except ProbeError as e:
        return str(e)
    if absent:
        return f"{PYTHON_VAR}={python} cannot import {', '.join(absent)}, so the real trainer tests cannot run"
    return None


SKIP = _skip_reason()


def _exited_zero(completed, what="child run"):
    """Return the finished child run; raise with the tail of its stderr when it did not exit 0."""
    if completed.returncode != 0:
        raise AssertionError(f"{what} exited {completed.returncode}, expected 0; stderr tail: {completed.stderr[-800:]}")
    return completed


def _tone(path, hz):
    samples = [int(AMPLITUDE * math.sin(2 * math.pi * hz * i / RATE)) for i in range(RATE * CLIP_SECONDS)]
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(struct.pack(f"<{len(samples)}h", *samples))


def _write_input(root):
    for kind, hz in TONE_HZ.items():
        (root / kind).mkdir(parents=True)
        for i in range(CLIPS_PER_KIND):
            _tone(root / kind / f"{kind}_{i:02d}.wav", hz + 37 * i)
    return root


def _trainer_env(root):
    env = {k: v for k, v in os.environ.items() if k in PASS_THROUGH or k.startswith("BREAKER_TRAINER_")}
    env.update(
        BREAKER_TRAINER_STEPS=str(STEPS),
        BREAKER_TRAINER_THREADS=str(THREADS),
        HOME=str(root),
        TMPDIR=str(root),
    )
    return env


@unittest.skipIf(SKIP is not None, SKIP or "")
class RealTrainerRunTest(unittest.TestCase):
    """Runs the real trainer once on synthetic clips; the tests below read that one run."""

    @classmethod
    def setUpClass(cls):
        failure = _host_failure()
        if failure:
            raise AssertionError(failure)
        tmp = tempfile.TemporaryDirectory(prefix="trainer-real-")
        cls.addClassCleanup(tmp.cleanup)
        cls.root = Path(tmp.name)
        cls.output = cls.root / "out" / "model.tar.bz2"
        cls.output.parent.mkdir()
        input_dir = _write_input(cls.root / "input")
        env = _trainer_env(cls.root)
        cmd = [os.environ[PYTHON_VAR], "-I", "-B", str(TRAIN_PY), str(input_dir), str(cls.output)]
        try:
            cls.completed = subprocess.run(cmd, env=env, cwd=str(cls.root), capture_output=True, text=True, timeout=TIME_LIMIT_S)
        except subprocess.TimeoutExpired:
            cls.completed = None

    def _run(self):
        if self.completed is None:
            self.fail(f"train.py did not finish within {TIME_LIMIT_S} s")
        return self.completed

    def _finished(self):
        return _exited_zero(self._run(), "train.py")

    def test_the_real_run_exits_zero_within_the_time_limit(self):
        """Catches a real trainer run that exits non-zero, or that runs past the time limit."""
        done = self._run()
        self.assertEqual(
            0,
            done.returncode,
            f"train.py exited {done.returncode}, expected 0; last events: {done.stderr[-800:]}",
        )

    def test_the_written_archive_passes_the_archive_check(self):
        """Catches an archive the phone's rules refuse, or no archive at all, after the real run."""
        self._finished()
        self.assertTrue(self.output.is_file(), f"no archive was written to {self.output.name}")
        try:
            archive.check(self.output)
        except archive.ArchiveError as e:
            self.fail(f"archive.check refused the written archive: {e}")

    def test_the_archive_holds_the_user_kws_folder_and_the_four_files(self):
        """Catches an archive whose folder or file layout differs from the one the phone installs."""
        self._finished()
        folder = phrases.ARCHIVE_FOLDER
        with tarfile.open(self.output, "r:bz2") as tar:
            members = tar.getmembers()
        kinds = {m.name: ("dir" if m.isdir() else "file" if m.isreg() else "other") for m in members}
        expected = {folder: "dir"}
        expected.update({f"{folder}/{name}": "file" for name in phrases.MODEL_FILES})
        self.assertEqual(expected, kinds, f"archive entries differ from the phone's layout: {sorted(kinds)}")

    def test_the_three_onnx_files_open_in_an_onnxruntime_session(self):
        """Catches an ONNX model in the archive that onnxruntime cannot open as a session."""
        self._finished()
        import onnxruntime

        folder = self.root / "onnx"
        folder.mkdir()
        with tarfile.open(self.output, "r:bz2") as tar:
            for name in ONNX_FILES:
                path = folder / name
                path.write_bytes(tar.extractfile(tar.getmember(f"{phrases.ARCHIVE_FOLDER}/{name}")).read())
                try:
                    session = onnxruntime.InferenceSession(str(path), providers=["CPUExecutionProvider"])
                except Exception as e:  # any load failure is the finding; the message names the file
                    self.fail(f"onnxruntime could not open {name}: {type(e).__name__}")
                self.assertTrue(session.get_inputs(), f"{name} opened as a session with no inputs")


@unittest.skipIf(SKIP is not None, SKIP or "")
class TorchCheckpointSuiteTest(unittest.TestCase):
    """Runs the torch checkpoint tests of the pickle-storage module here, so a build host reports them."""

    @classmethod
    def setUpClass(cls):
        failure = _host_failure()
        if failure:
            raise AssertionError(failure)

    def test_the_torch_checkpoint_tests_run_and_pass(self):
        """Catches a real torch checkpoint the pickle scan refuses, or a torch test that is skipped instead of run."""
        suite = unittest.defaultTestLoader.loadTestsFromTestCase(pickle_storage.RealTorchCheckpointTest)
        result = unittest.TestResult()
        suite.run(result)
        problems = [text for _, text in result.failures + result.errors]
        self.assertGreater(suite.countTestCases(), 0, "no torch checkpoint test was found to run")
        self.assertEqual(suite.countTestCases(), result.testsRun, "not every torch checkpoint test ran")
        self.assertEqual(
            [],
            result.skipped,
            f"torch checkpoint tests were skipped: {result.skipped}; the torch check runs in the interpreter "
            "that runs the tests, so run them with the trainer venv's python",
        )
        self.assertEqual([], problems, "a torch checkpoint test failed:\n" + "\n".join(problems))


if __name__ == "__main__":
    unittest.main()
