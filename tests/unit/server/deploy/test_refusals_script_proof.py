"""Contract checker and green proof for the refusals proof script.

The contract checker reads the script output and reports every way it breaks the
output contract; the correct run must give no problems. The green proof runs the
real script offline selftest against the in-process fake and asserts the contract
holds with all seven checks passing. Red proofs feed the checker broken output and
assert it catches each lie. The script under test is
server/modules/deploy/scripts/prove_refusals_e2e.py.
"""
import os, re, subprocess, sys, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
SCRIPT = os.path.join(REPO, 'server', 'modules', 'deploy', 'scripts', 'prove_refusals_e2e.py')
sys.path.insert(0, HERE)
from refusals_fake_server import FakeStack  # noqa: E402

CHECK_RE = re.compile(r'^(PASS|FAIL|SKIP) check ([1-7]) (.+)$')
RESULT_RE = re.compile(r'^RESULT (PASS|FAIL|INCOMPLETE)( .+)?$')
NOTE_RE = re.compile(r'^NOTE .+$')
SELFTEST_RE = re.compile(r'^selftest: .+$')
RUN_ENV = dict(os.environ, PYTHONDONTWRITEBYTECODE='1')


def contract_problems(stdout, exit_code):
    """Every way the output breaks the contract. The correct run must give []."""
    problems = []
    checks = {}
    result = None
    for line in stdout.splitlines():
        if not line.strip():
            problems.append('blank line in output')
            continue
        match = CHECK_RE.match(line)
        if match:
            number = int(match.group(2))
            if number in checks:
                problems.append('check %d has more than one verdict line' % number)
            checks[number] = line
        elif RESULT_RE.match(line):
            if result is not None:
                problems.append('more than one RESULT line')
            result = line
        elif SELFTEST_RE.match(line):
            pass
        elif not NOTE_RE.match(line):
            problems.append('line outside the contract: ' + line)
    missing = [n for n in range(1, 8) if n not in checks]
    if missing:
        problems.append('missing verdict lines for checks: ' + ', '.join(str(n) for n in missing))
    if result is None:
        problems.append('no RESULT line in the output')
    else:
        failed = sum(1 for line in checks.values() if line.startswith('FAIL '))
        if result.startswith('RESULT PASS') and failed:
            problems.append('RESULT PASS with FAIL lines present')
        if result == 'RESULT PASS' and any(line.startswith('SKIP ') for line in checks.values()):
            problems.append('RESULT PASS with SKIP lines present')
        if (exit_code == 0) != result.startswith('RESULT PASS'):
            problems.append('exit code %d does not match the RESULT line' % exit_code)
    order = [int(m.group(2)) for line in stdout.splitlines() if (m := CHECK_RE.match(line))]
    if len(order) == 7 and order[-1] != 4:
        problems.append('check 4 must run last, it ran at position %d of %d'
                        % (order.index(4) + 1, len(order)))
    return problems


def run_script(args, timeout=120, env=None):
    child_env = dict(RUN_ENV)
    if env:
        child_env.update(env)
    return subprocess.run([sys.executable] + args, capture_output=True, text=True,
                          timeout=timeout, env=child_env)


class GreenProof(unittest.TestCase):
    """The real script offline selftest satisfies the contract against the fake."""

    def test_the_selftest_run_satisfies_the_contract(self):
        result = run_script([SCRIPT, '--selftest'])
        self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
        self.assertEqual(contract_problems(result.stdout, result.returncode), [],
                         msg=result.stdout)
        self.assertIn('RESULT PASS', result.stdout)
        self.assertNotIn('FAIL check', result.stdout)
        self.assertNotIn('SKIP check', result.stdout)

    def test_the_selftest_prints_the_window_and_runs_check_four_last(self):
        result = run_script([SCRIPT, '--selftest'])
        self.assertIn('NOTE the login limit window is', result.stdout)
        order = [int(m.group(2)) for line in result.stdout.splitlines()
                 if (m := CHECK_RE.match(line))]
        self.assertEqual(order[-1], 4, msg=result.stdout)


class ContractCheckerReds(unittest.TestCase):
    """Red proofs: the contract checker catches the ways a run can lie."""

    def test_a_result_pass_over_fail_lines_is_caught(self):
        output = ('PASS check 1 a\nPASS check 2 b\nFAIL check 3 c\n'
                  'PASS check 5 e\nPASS check 6 f\nPASS check 7 g\n'
                  'PASS check 4 d\nRESULT PASS\n')
        problems = contract_problems(output, 0)
        self.assertIn('RESULT PASS with FAIL lines present', problems, msg=output)

    def test_a_plain_result_pass_over_a_skip_line_is_caught(self):
        output = ('PASS check 1 a\nPASS check 2 b\nPASS check 3 c\n'
                  'PASS check 5 e\nPASS check 6 f\nSKIP check 7 g: reason\n'
                  'PASS check 4 d\nRESULT PASS\n')
        problems = contract_problems(output, 0)
        self.assertIn('RESULT PASS with SKIP lines present', problems, msg=output)

    def test_a_missing_check_line_is_caught(self):
        output = ('PASS check 1 a\nPASS check 2 b\n'
                  'PASS check 5 e\nPASS check 6 f\nPASS check 7 g\n'
                  'PASS check 4 d\nRESULT PASS\n')
        problems = contract_problems(output, 0)
        self.assertIn('missing verdict lines for checks: 3', problems, msg=output)

    def test_check_four_not_last_is_caught(self):
        output = ('PASS check 4 d\nPASS check 1 a\nPASS check 2 b\n'
                  'PASS check 3 c\nPASS check 5 e\nPASS check 6 f\n'
                  'PASS check 7 g\nRESULT PASS\n')
        problems = contract_problems(output, 0)
        self.assertTrue(any('check 4 must run last' in p for p in problems), msg=output)

    def test_exit_code_that_contradicts_the_result_line_is_caught(self):
        output = ('PASS check 1 a\nPASS check 2 b\nPASS check 3 c\n'
                  'PASS check 5 e\nPASS check 6 f\nPASS check 7 g\n'
                  'PASS check 4 d\nRESULT PASS\n')
        problems = contract_problems(output, 1)
        self.assertTrue(any('exit code' in p for p in problems), msg=output)


if __name__ == '__main__':
    unittest.main()
