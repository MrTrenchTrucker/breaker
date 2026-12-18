"""Pins for the refusals proof script: the output contract and the break switches.

The script under test is driven as a subprocess against the strict fake. The contract
pinned: one verdict line per check (PASS, FAIL or SKIP, one line for each of the
checks); a SKIP listed with its reason, never counted as a pass; one RESULT line; exit 0
only on RESULT PASS; check 4 (the login cap) runs LAST and prints the window length; the
429 carries Retry-After; the cap comes from the code constant; internal ports come from
the stack env file with a positive control; a dictation job uploads real audio, is
polled to done, and its logs are read only after done. Tokens are minted dynamically and
never fixed; a missing token FAILs the check that needs it and names the variable; the
check 2 username is unknown and random per run; the closed base port FAILs check 6.

The contract checker and the green proof live in test_refusals_script_proof.py. The check 7
pins live in test_refusals_check7.py.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_e2e_script.py
"""
import json, os, re, socket, subprocess, sys, tempfile, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from refusals_fake_core import LOGIN_PER_ADDRESS, LOGIN_WAIT_TEST_S  # noqa: E402
from refusals_fake_server import FakeStack  # noqa: E402
from test_refusals_script_proof import SCRIPT, run_script  # noqa: E402
from refusals_audio_helper import write_tone_wav  # noqa: E402

SCRIPTS_DIR = os.path.join(os.path.dirname(SCRIPT))
PROOF_FILES = ('prove_refusals_e2e.py', 'prove_refusals_lib.py',
               'prove_refusals_source.py', 'prove_refusals_job.py')


def fail_checks(stdout):
    return [line for line in stdout.splitlines() if line.startswith('FAIL check ')]


def verdict_lines(stdout, numbers):
    rows = []
    for line in stdout.splitlines():
        tokens = line.split(' ', 3)
        if len(tokens) >= 3 and tokens[0] in ('PASS', 'FAIL', 'SKIP') \
                and tokens[1] == 'check' and tokens[2].isdigit() \
                and int(tokens[2]) in numbers:
            rows.append(line)
    return rows


class BreakSwitches(unittest.TestCase):
    """The real script path against the fake, one break switch per case."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.logs_file = os.path.join(self.tmp.name, 'compose.log')
        self.env_file = os.path.join(self.tmp.name, 'stack.env')
        with open(self.env_file, 'w', encoding='ascii') as handle:
            handle.write('# internal ports of the stack\n')
            handle.write('BREAKER_SYNC_API_PORT=%d\n' % self.free_port())
            handle.write('BREAKER_WHISPER_PORT=%d\n' % self.free_port())
        self.clip = write_tone_wav(self.tmp.name)
        self.audio_args = ('--audio', self.clip)
        self._case_n = 0

    def tearDown(self):
        self.tmp.cleanup()

    def free_port(self):
        probe = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        probe.bind(('127.0.0.1', 0))
        port = probe.getsockname()[1]
        probe.close()
        return port

    def run_case(self, breaks, extra=(), env=None, admin_user_token=False):
        """One stack and one script run. Tokens are minted on that stack unless env names
        them; admin_user_token puts an admin session token in the user token variable."""
        self._case_n += 1
        case_env = os.path.join(self.tmp.name, 'stack-%d.env' % self._case_n)
        with open(case_env, 'w', encoding='ascii') as handle:
            handle.write('# internal ports of the stack\n')
            handle.write('BREAKER_SYNC_API_PORT=%d\n' % self.free_port())
            handle.write('BREAKER_WHISPER_PORT=%d\n' % self.free_port())
        with open(self.logs_file, 'w', encoding='ascii'):
            pass
        child_env = {'LOGS_FILE': self.logs_file, 'ENV_FILE': case_env}
        child_env.update(breaks)
        stack = FakeStack(env=child_env, login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            named = dict(env or {})
            if 'PROVE_USER_TOKEN' not in named:
                named['PROVE_USER_TOKEN'] = (stack.mint_admin_token() if admin_user_token
                                             else stack.mint_user_token())
            if 'PROVE_AGENT_TOKEN' not in named:
                named['PROVE_AGENT_TOKEN'] = stack.mint_agent_token('transcribe')
            child_env.update(named)
            proc = run_script([SCRIPT, '--base-url', stack.base_url,
                               '--logs-file', self.logs_file,
                               '--env-file', case_env,
                               '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)] + list(extra),
                              env=child_env)
        finally:
            stack.stop()
        return stack, proc

    def run_without(self, names):
        """The script with the named variables removed from its environment."""
        stack = FakeStack(env={'LOGS_FILE': self.logs_file, 'ENV_FILE': self.env_file},
                          login_window_s=LOGIN_WAIT_TEST_S).start()
        try:
            env = {key: value for key, value in os.environ.items() if key not in names}
            env.update({'LOGS_FILE': self.logs_file, 'ENV_FILE': self.env_file})
            return subprocess.run([sys.executable, '-B', SCRIPT, '--base-url', stack.base_url,
                                   '--logs-file', self.logs_file, '--env-file', self.env_file,
                                   '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)],
                                  capture_output=True, text=True, timeout=120, env=env)
        finally:
            stack.stop()

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_b1_all_green_run_with_the_service_set(self):
        stack, proc = self.run_case({}, extra=self.audio_args)
        self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
        for n in range(1, 8):
            self.assertIn('PASS check %d ' % n, proc.stdout, msg=proc.stdout)
        results = [line for line in proc.stdout.splitlines() if line.startswith('RESULT')]
        self.assertEqual(results, ['RESULT PASS'], msg=proc.stdout)

    BREAK_CASES = (
        ('BREAK_SYNC_NO_TOKEN_200', 1),
        ('BREAK_WHISPER_NO_TOKEN_200', 1),
        ('BREAK_ADMIN_USER_200', 2),
        ('BREAK_ADMIN_USER_401', 2),
        ('BREAK_AGENT_ON_USER_200', 3),
        ('BREAK_NO_429', 4),
        ('BREAK_429_NO_RETRY_AFTER', 4),
        ('BREAK_INTERNAL_FORWARD_200', 5),
        ('BREAK_INTERNAL_PORT_OPEN', 6),
        ('BREAK_LOG_PHRASE', 7),
    )

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_b2_one_break_per_check_turns_only_its_own_check_fail(self):
        for name, number in self.BREAK_CASES:
            stack, proc = self.run_case({name: '1'}, extra=self.audio_args)
            fails = fail_checks(proc.stdout)
            self.assertEqual(len(fails), 1,
                             msg='%s must fail exactly one check: %r' % (name, proc.stdout))
            self.assertTrue(fails[0].startswith('FAIL check %d ' % number),
                            msg='%s must fail only check %d: %r' % (name, number, proc.stdout))
            self.assertIn('RESULT FAIL', proc.stdout, msg=name + ': ' + proc.stdout)
            self.assertNotEqual(proc.returncode, 0, msg=name)

    # check 7 runs only with an audio file, so this test supplies a generated WAV
    def test_b3_minted_tokens_make_checks_two_three_seven_run(self):
        stack, proc = self.run_case({}, extra=self.audio_args)
        verdicts = verdict_lines(proc.stdout, (2, 3, 7))
        self.assertEqual(len(verdicts), 3,
                         msg='checks 2, 3 and 7 need one verdict line: %r' % proc.stdout)
        for line in verdicts:
            self.assertTrue(line.startswith('PASS'),
                            msg='the check must pass with a minted token: %r' % proc.stdout)

    def test_b4_minted_token_reaches_a_header_and_never_the_output(self):
        stack, proc = self.run_case({})
        rows = stack.received_requests()
        auth_values = [row['authorization'] for row in rows if row['authorization']]
        self.assertTrue(auth_values, msg='a minted token must reach a request header')
        output = proc.stdout + proc.stderr
        for value in auth_values:
            self.assertNotIn(value.split(' ', 1)[1], output,
                             msg='the minted token must never appear in output')

    def test_b5_selftest_records_zero_connections(self):
        stack, proc = self.run_case({}, extra=('--selftest',))
        self.assertEqual(stack.connection_count(), 0,
                         msg='the selftest run must not touch the fake')
        self.assertEqual(proc.returncode, 0, msg=proc.stdout + proc.stderr)
        self.assertIn('selftest', proc.stdout.lower(), msg=proc.stdout)

    def test_b6_window_line_check_four_last_and_cap_plus_one_tries(self):
        stack, proc = self.run_case({})
        self.assertIn('NOTE the login limit window is', proc.stdout, msg=proc.stdout)
        order = [int(line.split(' ')[2]) for line in proc.stdout.splitlines()
                 if line.startswith(('PASS check ', 'FAIL check ', 'SKIP check '))]
        self.assertTrue(order, msg='no verdict lines at all: ' + proc.stdout)
        self.assertEqual(order[-1], 4, msg=proc.stdout)
        self.assertIn('PASS check 4 ', proc.stdout, msg=proc.stdout)
        logins = [row for row in stack.received_requests() if row['path'] == '/v1/auth/login']
        self.assertGreaterEqual(len(logins), LOGIN_PER_ADDRESS + 1,
                                msg='the cap plus one tries must reach the fake')

    def test_b7_log_source_and_port_file_are_injectable(self):
        with tempfile.TemporaryDirectory() as tmp:
            logs_file = os.path.join(tmp, 'inject.log')
            env_file = os.path.join(tmp, 'inject.env')
            with open(env_file, 'w', encoding='ascii') as handle:
                handle.write('BREAKER_SYNC_API_PORT=%d\n' % self.free_port())
            stack = FakeStack(env={'LOGS_FILE': logs_file, 'ENV_FILE': env_file},
                              login_window_s=LOGIN_WAIT_TEST_S).start()
            try:
                proc = run_script([SCRIPT, '--base-url', stack.base_url,
                                   '--logs-file', logs_file, '--env-file', env_file,
                                   '--logs-cmd', 'true',
                                   '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)])
            finally:
                stack.stop()
            self.assertNotIn('unrecognized arguments', proc.stderr,
                             msg='--logs-file, --env-file and --logs-cmd must be accepted')
            self.assertIn('RESULT', proc.stdout, msg=proc.stdout)

    def test_b8_check_four_waits_out_the_window_before_the_cap_tries(self):
        stack, proc = self.run_case({})
        self.assertIn('PASS check 4 ', proc.stdout, msg=proc.stdout)
        self.assertIn('NOTE waited ', proc.stdout, msg=proc.stdout)

    # Refusals on other routes do not use the login budget: with no wait, the cap tries are
    # LOGIN_PER_ADDRESS x 401, the try after them is refused with 429, and check 4 passes.
    def test_b9_no_wait_gives_the_login_cap_then_429_and_check_four_passes(self):
        stack, proc = self.run_case({}, extra=('--login-wait-seconds', '0'))
        check4 = [line for line in proc.stdout.splitlines() if line.startswith('PASS check 4 ')]
        self.assertEqual(len(check4), 1, msg=proc.stdout)
        logins = [row for row in stack.received_requests() if row['path'] == '/v1/auth/login']
        self.assertEqual(len(logins), LOGIN_PER_ADDRESS + 1, msg=proc.stdout)

    def test_missing_user_token_fails_check_two_and_names_the_variable(self):
        proc = self.run_without(('PROVE_USER_TOKEN',))
        check2 = [line for line in fail_checks(proc.stdout) if line.startswith('FAIL check 2 ')]
        self.assertEqual(len(check2), 1, msg='no token must FAIL check 2: ' + proc.stdout)
        self.assertIn('PROVE_USER_TOKEN', check2[0], msg=proc.stdout)

    def test_missing_agent_token_fails_check_three_and_names_the_variable(self):
        proc = self.run_without(('PROVE_AGENT_TOKEN',))
        check3 = [line for line in fail_checks(proc.stdout) if line.startswith('FAIL check 3 ')]
        self.assertEqual(len(check3), 1, msg='no token must FAIL check 3: ' + proc.stdout)
        self.assertIn('PROVE_AGENT_TOKEN', check3[0], msg=proc.stdout)

    def test_check_two_username_is_unknown_and_random_per_run(self):
        names = []
        for _ in range(2):
            stack, proc = self.run_case({})
            rows = [row for row in stack.received_requests()
                    if row['path'] == '/v1/admin/reset-account']
            self.assertEqual(len(rows), 1, msg=proc.stdout)
            names.append(json.loads(rows[0]['body'])['username'])
        for name in names:
            self.assertRegex(name, r'^proof-unknown-[0-9a-f]{16}$')
        self.assertNotEqual(names[0], names[1], msg='the name must differ per run')

    def test_admin_token_by_mistake_fails_check_two_and_names_it(self):
        stack, proc = self.run_case({}, admin_user_token=True)
        check2 = [line for line in fail_checks(proc.stdout) if line.startswith('FAIL check 2 ')]
        self.assertEqual(len(check2), 1, msg=proc.stdout)
        self.assertIn('PROVE_USER_TOKEN', check2[0], msg=proc.stdout)
        self.assertIn('admin', check2[0], msg=proc.stdout)

    def test_closed_base_port_fails_check_six_with_the_positive_control(self):
        closed = self.free_port()
        child_env = {'LOGS_FILE': self.logs_file, 'ENV_FILE': self.env_file,
                     'PROVE_USER_TOKEN': 'closed-port-user-token',
                     'PROVE_AGENT_TOKEN': 'closed-port-agent-token'}
        proc = run_script([SCRIPT, '--base-url', 'http://127.0.0.1:%d' % closed,
                           '--logs-file', self.logs_file, '--env-file', self.env_file,
                           '--login-wait-seconds', str(LOGIN_WAIT_TEST_S)],
                          env=child_env)
        check6 = [line for line in proc.stdout.splitlines()
                  if line.startswith(('PASS check 6 ', 'FAIL check 6 '))]
        self.assertEqual(len(check6), 1, msg=proc.stdout)
        self.assertTrue(check6[0].startswith('FAIL check 6 '), msg=proc.stdout)
        self.assertIn('port probe cannot see an open port', check6[0], msg=proc.stdout)

    def test_no_hook_or_fixed_token_names_remain_in_the_proof_files(self):
        for name in PROOF_FILES:
            with open(os.path.join(SCRIPTS_DIR, name), 'r', encoding='utf-8') as handle:
                text = handle.read()
            for hook in ('NO_MINT', 'FIXED_USER_TOKEN', 'FIXED_AGENT_TOKEN'):
                self.assertNotIn(hook, text, msg='%s still carries %s' % (name, hook))


if __name__ == '__main__':
    unittest.main()
