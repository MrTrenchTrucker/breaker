"""Pins and no-docker checks for the isolation proof script (prove_trainer_runner.sh).

Three kinds of check:
  - make_job's shell body is run in a temporary folder (no docker): the job it builds must carry
    an input folder with a regular file in each of input/wake and input/send.
  - the probes that run as the trainer user must read the trainer's own status (/proc/self/status),
    and the PID 1 probes must keep reading /proc/1/status. Read from the script text.
  - the pure check functions for the trainer are run on planted status text, and --selftest must
    name the new cases.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_runner_isolation_proof.py
"""
import collections
import io
import os
import pickle
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..',
))

PROVE_SCRIPT_REL = 'server/modules/deploy/scripts/prove_trainer_runner.sh'
TRAINER_STATUS_SELF = 'Name:\tcat\nCapEff:\t0000000000000000\nNoNewPrivs:\t1\n'
TRAINER_STATUS_NO_NNP = 'Name:\tcat\nCapEff:\t0000000000000000\nNoNewPrivs:\t0\n'
PID1_STATUS = 'Name:\trunner\nCapEff:\t00000000000000e0\nCapBnd:\t00000000000000e0\nNoNewPrivs:\t1\n'


def _path(env_name, rel):
    return os.environ.get(env_name) or os.path.join(ROOT, rel)


def prove_script_text():
    with open(_path('PROVE_SCRIPT_SRC', PROVE_SCRIPT_REL), encoding='ascii') as handle:
        return handle.read()


def _between(text, start, end):
    """The text from start up to (not including) the first end after it."""
    first = text.index(start)
    return text[first:text.index(end, first)]


def _one_line_function(text, name):
    """The one-line shell definition of name, e.g. ok_nnp() { ...; }."""
    match = re.search(r'^%s\(\)\s*\{.*\}$' % re.escape(name), text, re.M)
    if match is None:
        raise AssertionError('no one-line definition of %s in the script' % name)
    return match.group(0)


def _run_sh(script, *args):
    return subprocess.run(['sh', '-c', script, 'sh', *args], capture_output=True, text=True, timeout=30)


class MakeJobInputTest(unittest.TestCase):
    """make_job must give each job an input folder with a regular file in input/wake and input/send."""

    def setUp(self):
        self.text = prove_script_text()
        self.body = _between(self.text, 'make_job() {', '\n}\n')

    def test_make_job_body_names_input_wake_and_input_send_with_a_clip_each(self):
        self.assertIn('input/wake/clip0.wav', self.body)
        self.assertIn('input/send/clip0.wav', self.body)

    def test_the_input_files_are_written_before_job_json_which_stays_last(self):
        self.assertIn('clip0.wav', self.body)
        self.assertIn('job.json', self.body)
        self.assertLess(self.body.index('input/send/clip0.wav'), self.body.index('job.json'))

    def test_make_job_builds_a_job_whose_input_folder_holds_regular_files(self):
        # The -c script of make_job, run with sh in a temporary spool folder (no docker).
        start = self.body.index("-c '") + len("-c '")
        script = self.body[start:self.body.index("'", start)]
        self.assertIn('/spool/in', script)
        base = tempfile.mkdtemp(prefix='proof-make-job-', dir=os.environ.get('TMPDIR') or None)
        spool = os.path.join(base, 'spool-in')
        os.mkdir(spool)
        result = _run_sh(script.replace('/spool/in', spool), 'job-probe', '{"version":1,"timeout_s":60}')
        self.assertEqual(0, result.returncode, result.stderr)
        job = os.path.join(spool, 'job-probe')
        self.assertTrue(os.path.isfile(os.path.join(job, 'job.json')))
        for kind in ('wake', 'send'):
            clip = os.path.join(job, 'input', kind, 'clip0.wav')
            self.assertTrue(os.path.isfile(clip) and not os.path.islink(clip), clip)
            with open(clip, 'rb') as handle:
                self.assertEqual(b'RIFF', handle.read(), clip)


class TrainerProbeSourceTest(unittest.TestCase):
    """The probes run as the trainer user must read the trainer's own status; PID 1 probes read PID 1."""

    def setUp(self):
        self.text = prove_script_text()

    def _trainer_probe(self, name):
        match = re.search(r'probe_as "%s" "\$TRAINER_USER" "\$M" "\$(CMD_\w+)" (\w+)' % re.escape(name), self.text)
        self.assertIsNotNone(match, 'no trainer probe named %s' % name)
        value = re.search(r"^%s='([^']*)'$" % match.group(1), self.text, re.M)
        self.assertIsNotNone(value, 'no assignment for %s' % match.group(1))
        return value.group(1), match.group(2)

    def test_trainer_cap_eff_zero_reads_the_trainers_own_status(self):
        command, fn = self._trainer_probe('trainer-cap-eff-zero')
        self.assertEqual('cat /proc/self/status', command)
        self.assertEqual('ok_trainer_capeff_zero', fn)

    def test_trainer_nnp_set_reads_the_trainers_own_status(self):
        command, fn = self._trainer_probe('trainer-nnp-set')
        self.assertEqual('cat /proc/self/status', command)
        self.assertEqual('ok_nnp', fn)

    def test_no_probe_run_as_the_trainer_reads_pid_1(self):
        found = re.findall(r'probe_as "([^"]+)" "\$TRAINER_USER" "\$M" "\$(CMD_\w+)"', self.text)
        self.assertGreaterEqual(len(found), 4)
        for name, var in found:
            value = re.search(r"^%s='([^']*)'$" % var, self.text, re.M).group(1)
            self.assertNotIn('/proc/1/', value, name)

    def test_the_pid1_probes_keep_reading_proc_1_status(self):
        for name in ('pid1-cap-eff', 'pid1-cap-bnd', 'NoNewPrivs is set'):
            matches = re.findall(r'probe "%s" "\$M" "\$(CMD_\w+)"' % re.escape(name), self.text)
            self.assertTrue(matches, name)
            for var in matches:
                value = re.search(r"^%s='([^']*)'$" % var, self.text, re.M).group(1)
                self.assertEqual('cat /proc/1/status', value, name)


class TrainerCheckFunctionTest(unittest.TestCase):
    """The trainer checks, run on planted status text (no docker, no selftest)."""

    def setUp(self):
        self.text = prove_script_text()

    def _check(self, name, status):
        return _run_sh('%s\n%s "$1"' % (_one_line_function(self.text, name), name), status).returncode

    def test_the_trainer_cap_check_fails_on_the_pid1_status(self):
        self.assertEqual(1, self._check('ok_trainer_capeff_zero', PID1_STATUS))

    def test_the_trainer_cap_check_passes_on_the_trainers_own_status(self):
        self.assertEqual(0, self._check('ok_trainer_capeff_zero', TRAINER_STATUS_SELF))

    def test_the_trainer_nnp_check_fails_when_no_new_privs_is_zero(self):
        # vacuity control: a status whose NoNewPrivs line is 0 must not pass the NNP check
        self.assertEqual(1, self._check('ok_nnp', TRAINER_STATUS_NO_NNP))

    def test_the_trainer_nnp_check_passes_when_no_new_privs_is_one(self):
        self.assertEqual(0, self._check('ok_nnp', TRAINER_STATUS_SELF))


class SelftestTrainerCasesTest(unittest.TestCase):
    """--selftest names the planted-status cases for the trainer checks."""

    def test_the_selftest_prints_ok_for_the_trainer_cap_and_nnp_cases(self):
        result = subprocess.run(
            ['sh', _path('PROVE_SCRIPT_SRC', PROVE_SCRIPT_REL), '--selftest'],
            capture_output=True, text=True, env={'PATH': os.environ.get('PATH', '/usr/bin:/bin'), 'TMPDIR': '/var/tmp'},
            timeout=60)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('SELFTEST-OK trainer-self-cap-eff\n', result.stdout)
        self.assertIn('SELFTEST-OK trainer-self-nnp\n', result.stdout)
        self.assertNotIn('SELFTEST-FAIL', result.stdout)

    def test_the_selftest_feeds_the_pid1_status_to_the_trainer_cap_check_and_expects_a_fail(self):
        selftest = _between(prove_script_text(), 'selftest() {', '\n}\n')
        self.assertIn('st_case fail ok_trainer_capeff_zero "$GOOD_STATUS"', selftest)
        self.assertIn('st_case pass ok_trainer_capeff_zero "$TRAINER_SELF_STATUS"', selftest)


class PinnedCheckpointScanTest(unittest.TestCase):
    """The pinned-checkpoint-scan probe: the trainer's own scanner, run inside the container."""

    PINNED = '/opt/breaker/trainer-assets/base/pretrained.pt'
    PACKAGE = '/opt/breaker/trainer'

    def setUp(self):
        self.text = prove_script_text()

    def _command(self):
        """The probe's command string, as sh expands it (the CMD_PINNED_SCAN assignment, evaluated)."""
        start = self.text.find('CMD_PINNED_SCAN="')
        if start < 0:
            self.fail('no CMD_PINNED_SCAN assignment in the script')
        end = self.text.index('|| true"', start) + len('|| true"')
        assignment = self.text[start:end]
        result = subprocess.run(['sh', '-c', assignment + '; printf "%s" "$CMD_PINNED_SCAN"'],
                                capture_output=True, text=True, timeout=30)
        self.assertEqual(0, result.returncode, result.stderr)
        return result.stdout

    def test_the_pinned_scan_is_a_main_run_probe_with_an_exact_marker_check(self):
        main = self.text[self.text.index('trap cleanup EXIT'):]
        self.assertIn('probe "pinned-checkpoint-scan" "$M" "$CMD_PINNED_SCAN" ok_pinned_scan', main)

    def test_the_command_runs_the_image_python_on_the_trainer_package_and_the_pinned_checkpoint(self):
        cmd = self._command()
        self.assertIn('/opt/breaker/trainer-venv/bin/python -I -c', cmd)
        self.assertIn("sys.path.insert(0, '%s')" % self.PACKAGE, cmd)
        self.assertIn('from breaker_trainer import pickle_scan', cmd)
        self.assertIn("pickle_scan.scan_checkpoint('%s')" % self.PINNED, cmd)
        self.assertIn("print('PINNED-SCAN-OK')", cmd)

    def test_the_command_prints_the_marker_for_a_safe_checkpoint_and_the_scanner_text_for_an_unsafe_one(self):
        cmd = self._command()
        trainer_dir = os.path.join(ROOT, 'server', 'modules', 'training', 'trainer')
        base = tempfile.mkdtemp(prefix='proof-pinned-scan-', dir=os.environ.get('TMPDIR') or None)
        safe = os.path.join(base, 'safe.pt')
        unsafe = os.path.join(base, 'unsafe.pt')
        with zipfile.ZipFile(safe, 'w') as z:
            z.writestr('archive/data.pkl', pickle.dumps(collections.OrderedDict(), protocol=2))

        class Persistent(pickle.Pickler):
            def persistent_id(self, obj):
                return 'stored' if obj == 'bad' else None

        buf = io.BytesIO()
        Persistent(buf, protocol=2).dump(['bad'])
        with zipfile.ZipFile(unsafe, 'w') as z:
            z.writestr('archive/data.pkl', buf.getvalue())

        def run(checkpoint):
            # Path swaps: the checkpoint first (it shares a prefix with the package path), then the python, then the package.
            text = cmd.replace(self.PINNED, checkpoint).replace('/opt/breaker/trainer-venv/bin/python', sys.executable)
            text = text.replace("'%s'" % self.PACKAGE, "'%s'" % trainer_dir)
            result = subprocess.run(['sh', '-c', text], capture_output=True, text=True, timeout=60)
            return result.stdout.strip()

        self.assertEqual('PINNED-SCAN-OK', run(safe))
        refusal = run(unsafe)
        # The scanner's wording for a refused persistent id changed in the working tree (per-shape checks now);
        # the pin is that the file is refused (no marker) and the message names the BINPERSID opcode.
        self.assertNotEqual('PINNED-SCAN-OK', refusal)
        self.assertIn('BINPERSID', refusal)

    def test_the_marker_check_passes_only_the_exact_marker(self):
        ok = _one_line_function(self.text, 'ok_pinned_scan')
        for value, expected in (('PINNED-SCAN-OK', 0),
                                ('the pickle uses a persistent id that is not a storage', 1),
                                ('PINNED-SCAN-OK extra', 1),
                                ('', 1)):
            rc = _run_sh('%s\nok_pinned_scan "$1"' % ok, value).returncode
            self.assertEqual(expected, rc, value)

    def test_the_selftest_plants_a_scanner_failure_and_expects_the_marker(self):
        selftest = _between(prove_script_text(), 'selftest() {', '\n}\n')
        self.assertIn("st_case fail ok_pinned_scan 'the pickle uses a persistent id that is not a storage'", selftest)
        self.assertIn("st_case pass ok_pinned_scan 'PINNED-SCAN-OK'", selftest)

    def test_the_selftest_prints_ok_for_the_pinned_scan(self):
        result = subprocess.run(
            ['sh', _path('PROVE_SCRIPT_SRC', PROVE_SCRIPT_REL), '--selftest'],
            capture_output=True, text=True, env={'PATH': os.environ.get('PATH', '/usr/bin:/bin'), 'TMPDIR': '/var/tmp'},
            timeout=60)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('SELFTEST-OK pinned-checkpoint-scan\n', result.stdout)


if __name__ == '__main__':
    unittest.main()
