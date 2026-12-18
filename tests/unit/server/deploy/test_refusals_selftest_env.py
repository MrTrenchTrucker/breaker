"""Selftest ports, the selftest clip, and the env file of the refusals proof script.

The offline selftest takes free loopback ports (never a range set in advance), so a port another
process holds does not fail check 6. The selftest supplies its own tone clip and
passes. The env file is read as UTF-8 with replacement: one non-ASCII byte is never a
traceback, and an env file that cannot be read gives one plain FAIL line for check 6.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_selftest_env.py
"""
import os
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT, run_script  # noqa: E402

sys.path.insert(0, os.path.dirname(SCRIPT))
import prove_refusals_lib as lib  # noqa: E402


def free_port():
    probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    probe.bind(('127.0.0.1', 0))
    port = probe.getsockname()[1]
    probe.close()
    return port


class SelftestPorts(unittest.TestCase):

    def test_five_free_ports_are_distinct_and_bindable_after_release(self):
        import prove_refusals_inputs as inputs
        ports = inputs.free_ports(5)
        self.assertEqual(len(ports), 5)
        self.assertEqual(len(set(ports)), 5)
        for port in ports:
            self.assertTrue(1024 <= port <= 65535, msg=port)
            probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            probe.bind(('127.0.0.1', port))
            probe.close()

    def test_a_listener_on_port_10200_does_not_fail_the_selftest(self):
        occupy = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.addCleanup(occupy.close)
        try:
            occupy.bind(('127.0.0.1', 10200))
        except OSError:
            self.skipTest('port 10200 is held by another process; the precondition fails')
        occupy.listen(1)
        proc = subprocess.run([sys.executable, '-B', SCRIPT, '--selftest'],
                              capture_output=True, text=True, timeout=120,
                              env=dict(os.environ))
        self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
        self.assertIn('RESULT PASS', proc.stdout)
        self.assertNotIn('FAIL check 6', proc.stdout)

    def test_the_selftest_supplies_its_own_clip_and_passes_check_seven(self):
        proc = subprocess.run([sys.executable, '-B', SCRIPT, '--selftest'],
                              capture_output=True, text=True, timeout=120,
                              env=dict(os.environ))
        self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
        self.assertIn('PASS check 7 ', proc.stdout)
        self.assertIn('RESULT PASS', proc.stdout)


class EnvFile(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix='refusals-env-')
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.logs_file = os.path.join(self.tmp, 'compose.log')
        with open(self.logs_file, 'w', encoding='ascii'):
            pass

    def test_a_non_ascii_byte_in_the_env_file_reads_without_error(self):
        path = os.path.join(self.tmp, 'stack.env')
        port = free_port()
        with open(path, 'wb') as handle:
            handle.write(b'# caf\xc3\xa9 \xff\nBREAKER_SYNC_API_PORT=%d\n' % port)
        self.assertEqual(lib.internal_ports(path), [port])

    def test_a_non_ascii_env_file_gives_a_normal_run_and_no_token_text(self):
        path = os.path.join(self.tmp, 'stack.env')
        planted = secrets.token_hex(20)
        with open(path, 'wb') as handle:
            handle.write(b'# note \xff\xfe\nBREAKER_SYNC_API_PORT=%d\nNOTE=%s\n'
                         % (free_port(), planted.encode('ascii')))
        stack = FakeStack(env={'LOGS_FILE': self.logs_file}, login_window_s=LOGIN_WAIT_TEST_S)
        stack.start()
        try:
            child = {'PROVE_USER_TOKEN': stack.mint_user_token(),
                     'PROVE_AGENT_TOKEN': stack.mint_agent_token('transcribe')}
            proc = run_script([SCRIPT, '--base-url', stack.base_url,
                               '--logs-file', self.logs_file, '--env-file', path,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)], env=child)
        finally:
            stack.stop()
        self.assertNotIn('Traceback', proc.stderr)
        self.assertIn('PASS check 6 ', proc.stdout, msg=proc.stdout)
        for piece in {planted[i:i + 8] for i in range(len(planted) - 7)}:
            self.assertNotIn(piece, proc.stdout + proc.stderr)

    def test_an_unreadable_env_file_gives_one_plain_check_six_line(self):
        missing = os.path.join(self.tmp, 'absent.env')
        stack = FakeStack(login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            child = {'PROVE_USER_TOKEN': stack.mint_user_token(),
                     'PROVE_AGENT_TOKEN': stack.mint_agent_token('transcribe')}
            proc = run_script([SCRIPT, '--base-url', stack.base_url,
                               '--logs-file', self.logs_file, '--env-file', missing,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)], env=child)
        finally:
            stack.stop()
        check6 = [line for line in proc.stdout.splitlines() if 'check 6' in line]
        self.assertEqual(len(check6), 1, msg=proc.stdout)
        self.assertTrue(check6[0].startswith('FAIL check 6 '), msg=check6[0])
        self.assertNotIn('Traceback', proc.stderr)
        self.assertNotIn(missing, proc.stdout + proc.stderr)


if __name__ == '__main__':
    unittest.main()
