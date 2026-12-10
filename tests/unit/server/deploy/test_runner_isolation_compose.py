"""Pins for the trainer runner's identity, capabilities, /tmp tmpfs and log rotation.

The supervisor (PID 1) runs as root with group 10003 (compose user "0:10003"), joins group 10004
through group_add, and holds exactly three capabilities: SETUID, SETGID and KILL. Its /tmp is a
tmpfs with mode 0777 (not sticky, so the supervisor can remove the trainer's entries). Its logs
rotate. Every test READS the compose file; nothing is built or run.

The compose file is parsed with tools/yaml_subset.py. Each mutant edits the REAL text once, checks
the text really changed, and requires the runner rule to report a problem (the mutant is RED).

TRAINER_RUNNER_COMPOSE_SRC replaces the compose file for a scratch copy.

Run: TMPDIR=/var/tmp python3 -B -m pytest -p no:cacheprovider tests/unit/server/deploy/test_runner_isolation_compose.py
"""
import os
import sys
import unittest

ROOT = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..',
))
TOOLS = os.path.join(ROOT, 'tools')
if TOOLS not in sys.path:
    sys.path.insert(0, TOOLS)

import yaml_subset  # noqa: E402

COMPOSE_REL = 'server/modules/deploy/docker-compose.yml'
RUNNER = 'trainer-runner'
RUNNER_CAPS = {'SETUID', 'SETGID', 'KILL'}


def _compose_text():
    path = os.environ.get('TRAINER_RUNNER_COMPOSE_SRC') or os.path.join(ROOT, COMPOSE_REL)
    with open(path, encoding='utf-8') as handle:
        return handle.read()


def _runner(doc):
    spec = (doc.get('services') or {}).get(RUNNER)
    return spec if isinstance(spec, dict) else {}


def runner_problem(doc):
    """The first identity, capability, tmpfs or logging rule the runner breaks, or None."""
    runner = _runner(doc)
    if runner.get('user') != '0:10003':
        return 'trainer-runner: user must be "0:10003" (root supervisor, spool group)'
    if runner.get('group_add') != ['10004']:
        return "trainer-runner: group_add must be exactly ['10004']"
    cap_add = runner.get('cap_add')
    if not isinstance(cap_add, list) or len(cap_add) != len(RUNNER_CAPS) or set(cap_add) != RUNNER_CAPS:
        return 'trainer-runner: cap_add must be exactly SETUID, SETGID, KILL'
    tmpfs = runner.get('tmpfs')
    if not (isinstance(tmpfs, list) and len(tmpfs) == 1 and isinstance(tmpfs[0], str)
            and tmpfs[0].startswith('/tmp:')):
        return 'trainer-runner: tmpfs must be the single entry /tmp:...'
    flags = tmpfs[0][len('/tmp:'):].split(',')
    if 'mode=0777' not in flags:
        return 'trainer-runner: the /tmp tmpfs must carry mode=0777 (not sticky)'
    logging = runner.get('logging')
    if not (isinstance(logging, dict) and logging.get('driver') == 'json-file'
            and isinstance(logging.get('options'), dict)
            and logging['options'].get('max-size') == '10m'
            and logging['options'].get('max-file') == '3'):
        return 'trainer-runner: logging must be json-file with max-size 10m and max-file 3'
    return None


# The input caps the trainer-runner reads from its environment (server/modules/training/runner/runner.py).
# The values are the training contract's: 20 samples per kind, two kinds, 131072 bytes per sample.
INPUT_CAPS = {
    'BREAKER_RUNNER_MAX_INPUT_FILES': '40',
    'BREAKER_RUNNER_MAX_INPUT_FILE_BYTES': '131072',
    'BREAKER_RUNNER_MAX_INPUT_BYTES': '5242880',
}


def environment_problem(doc):
    """The first input-cap environment rule the trainer-runner breaks, or None."""
    env = _runner(doc).get('environment')
    if not isinstance(env, dict):
        return 'trainer-runner: environment must be a mapping that holds the three input caps'
    for key, value in INPUT_CAPS.items():
        if key not in env:
            return f'trainer-runner: environment is missing {key}'
        if env[key] != value:
            return f'trainer-runner: {key} must be "{value}"'
    return None


class RunnerIdentityAndCapabilities(unittest.TestCase):

    def setUp(self):
        self.doc = yaml_subset.loads(_compose_text(), COMPOSE_REL)

    def test_the_real_runner_block_passes_every_rule(self):
        self.assertIsNone(runner_problem(self.doc))

    def test_the_runner_user_is_pinned_to_root_with_the_spool_group(self):
        self.assertEqual('0:10003', _runner(self.doc).get('user'))

    def test_the_runner_group_add_is_exactly_the_trainer_group(self):
        self.assertEqual(['10004'], _runner(self.doc).get('group_add'))

    def test_the_runner_cap_add_is_exactly_setuid_setgid_kill(self):
        self.assertEqual(RUNNER_CAPS, set(_runner(self.doc).get('cap_add')))
        self.assertEqual(3, len(_runner(self.doc).get('cap_add')))

    def test_the_runner_tmpfs_mode_is_0777_and_not_sticky(self):
        flags = _runner(self.doc).get('tmpfs')[0][len('/tmp:'):].split(',')
        self.assertIn('mode=0777', flags)
        self.assertNotIn('mode=1777', flags)

    def test_the_runner_logs_are_rotated(self):
        logging = _runner(self.doc).get('logging')
        self.assertEqual('json-file', logging.get('driver'))
        self.assertEqual({'max-size': '10m', 'max-file': '3'}, logging.get('options'))


class RunnerMutantsAreRed(unittest.TestCase):
    """Each mutant is one edit of the real compose text. The rule must report a problem for it."""

    def _mutant_problem(self, old, new):
        real = _compose_text()
        sample = real.replace(old, new, 1)
        self.assertNotEqual(real, sample, 'the one edit must change the compose text')
        problem = runner_problem(yaml_subset.loads(sample, COMPOSE_REL))
        self.assertIsNotNone(problem, 'the mutant must be red')
        return problem

    def test_an_extra_capability_is_red(self):
        problem = self._mutant_problem('      - KILL\n', '      - KILL\n      - NET_ADMIN\n')
        self.assertIn('cap_add', problem)

    def test_a_missing_capability_is_red(self):
        problem = self._mutant_problem('      - KILL\n', '')
        self.assertIn('cap_add', problem)

    def test_an_absent_cap_add_is_red(self):
        problem = self._mutant_problem('    cap_add:\n      - SETUID\n      - SETGID\n      - KILL\n', '')
        self.assertIn('cap_add', problem)

    def test_a_root_root_user_is_red(self):
        problem = self._mutant_problem('    user: "0:10003"\n', '    user: "0:0"\n')
        self.assertIn('user', problem)

    def test_a_dropped_group_add_is_red(self):
        problem = self._mutant_problem('    group_add:\n      - "10004"\n', '')
        self.assertIn('group_add', problem)

    def test_a_tmpfs_mode_other_than_0777_is_red(self):
        problem = self._mutant_problem('mode=0777', 'mode=0755')
        self.assertIn('mode=0777', problem)

    def test_a_sticky_tmpfs_mode_is_red(self):
        problem = self._mutant_problem('mode=0777', 'mode=1777')
        self.assertIn('mode=0777', problem)

    def test_a_dropped_logging_block_is_red(self):
        problem = self._mutant_problem(
            '    logging:\n      driver: json-file\n      options:\n'
            '        max-size: "10m"\n        max-file: "3"\n', '')
        self.assertIn('logging', problem)


class RunnerInputCaps(unittest.TestCase):
    """The three input caps are in the runner's environment, with the contract's values."""

    def setUp(self):
        self.doc = yaml_subset.loads(_compose_text(), COMPOSE_REL)

    def _env(self):
        return _runner(self.doc).get('environment') or {}

    def test_the_real_runner_block_passes_the_input_cap_rule(self):
        self.assertIsNone(environment_problem(self.doc))

    def test_the_three_input_caps_are_present_with_their_exact_values(self):
        env = self._env()
        self.assertEqual(INPUT_CAPS, {key: env.get(key) for key in INPUT_CAPS})

    def test_the_total_cap_is_the_file_count_times_the_per_file_cap(self):
        env = self._env()
        for key in INPUT_CAPS:
            self.assertIn(key, env)
        files = int(env['BREAKER_RUNNER_MAX_INPUT_FILES'])
        per_file = int(env['BREAKER_RUNNER_MAX_INPUT_FILE_BYTES'])
        total = int(env['BREAKER_RUNNER_MAX_INPUT_BYTES'])
        self.assertEqual(total, files * per_file)
        self.assertEqual(5242880, files * per_file)


class RunnerInputCapMutantsAreRed(unittest.TestCase):
    """Each mutant is one edit of the real compose text. The input-cap rule must report it, naming the key."""

    def _mutant_problem(self, old, new):
        real = _compose_text()
        sample = real.replace(old, new, 1)
        self.assertNotEqual(real, sample, 'the one edit must change the compose text')
        problem = environment_problem(yaml_subset.loads(sample, COMPOSE_REL))
        self.assertIsNotNone(problem, 'the mutant must be red')
        return problem

    def test_a_dropped_files_cap_is_red(self):
        problem = self._mutant_problem('      BREAKER_RUNNER_MAX_INPUT_FILES: "40"\n', '')
        self.assertIn('BREAKER_RUNNER_MAX_INPUT_FILES', problem)

    def test_a_dropped_file_bytes_cap_is_red(self):
        problem = self._mutant_problem('      BREAKER_RUNNER_MAX_INPUT_FILE_BYTES: "131072"\n', '')
        self.assertIn('BREAKER_RUNNER_MAX_INPUT_FILE_BYTES', problem)

    def test_a_dropped_total_cap_is_red(self):
        problem = self._mutant_problem('      BREAKER_RUNNER_MAX_INPUT_BYTES: "5242880"\n', '')
        self.assertIn('BREAKER_RUNNER_MAX_INPUT_BYTES', problem)

    def test_a_changed_files_cap_is_red(self):
        problem = self._mutant_problem('BREAKER_RUNNER_MAX_INPUT_FILES: "40"',
                                       'BREAKER_RUNNER_MAX_INPUT_FILES: "41"')
        self.assertIn('BREAKER_RUNNER_MAX_INPUT_FILES', problem)

    def test_a_changed_file_bytes_cap_is_red(self):
        problem = self._mutant_problem('BREAKER_RUNNER_MAX_INPUT_FILE_BYTES: "131072"',
                                       'BREAKER_RUNNER_MAX_INPUT_FILE_BYTES: "131073"')
        self.assertIn('BREAKER_RUNNER_MAX_INPUT_FILE_BYTES', problem)

    def test_a_changed_total_cap_is_red(self):
        problem = self._mutant_problem('BREAKER_RUNNER_MAX_INPUT_BYTES: "5242880"',
                                       'BREAKER_RUNNER_MAX_INPUT_BYTES: "5242881"')
        self.assertIn('BREAKER_RUNNER_MAX_INPUT_BYTES', problem)


if __name__ == '__main__':
    unittest.main()
