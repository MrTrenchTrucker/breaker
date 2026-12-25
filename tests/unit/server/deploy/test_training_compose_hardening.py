"""Pins for the trainer runner's memory swap and health check, and for the training
service's own profile and hardening.

Every test READS the compose file; nothing is built or run. The file is parsed with
tools/yaml_subset.py through load_compose() in test_trainer_runner_compose.py, which
honours the TRAINER_RUNNER_COMPOSE_SRC variable. That variable lets a scratch copy stand
in for the real file, so a flag-removed copy shows a test goes red without editing the
real file. Each `# ARM:` comment names the flag whose removal from a scratch copy turns
the test red.

Run: TMPDIR=/var/tmp python3 -B -m pytest -p no:cacheprovider tests/unit/server/deploy/test_training_compose_hardening.py
"""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:
    sys.path.insert(0, HERE)

from test_trainer_runner_compose import RUNNER, TRAINING, _services, _spec, load_compose  # noqa: E402

# spec: changed: the proxy joins the default services (ADR-055); it carries no profile. So does the model mirror (ADR-068)
DEFAULT_SERVICES = ('sync-api', 'whisper-server', 'web-fe', 'proxy', 'model-mirror')
RUNNER_MEM_LIMIT = '${TRAINER_RUNNER_MEM_LIMIT:-1600m}'
TRAINING_PROFILE = 'training-service'
TRAINING_DATA_MOUNT = 'breaker_training_data:/var/lib/breaker/training'
HEALTH_PROBE = [
    'CMD', 'python3', '-c',
    "import os, sys, time; sys.exit(0 if time.time() - os.stat('/spool/out/.alive').st_mtime < 30 else 1)",
]


class RunnerMemorySwap(unittest.TestCase):
    """Memory plus swap equal to memory: the runner never swaps, it is killed cleanly."""

    def setUp(self):
        self.runner = _spec(load_compose(), RUNNER)

    def test_the_runner_sets_a_memswap_limit(self):  # ARM: memswap
        self.assertIn('memswap_limit', self.runner)

    def test_the_runner_memswap_limit_text_equals_mem_limit_text(self):  # ARM: memswap-differs
        self.assertEqual(self.runner.get('mem_limit'), self.runner.get('memswap_limit'))

    def test_the_runner_memswap_limit_is_the_same_defaulted_expression(self):  # ARM: memswap-differs
        self.assertEqual(RUNNER_MEM_LIMIT, self.runner.get('memswap_limit'))


class RunnerHealthcheck(unittest.TestCase):
    """A health check that only marks the container; restart stays on exit alone."""

    def setUp(self):
        self.runner = _spec(load_compose(), RUNNER)
        self.check = self.runner.get('healthcheck') or {}

    def test_the_runner_has_a_healthcheck(self):  # ARM: healthcheck
        self.assertIn('healthcheck', self.runner)

    def test_the_healthcheck_runs_the_alive_file_probe(self):  # ARM: healthcheck-probe
        self.assertEqual(HEALTH_PROBE, self.check.get('test'))

    def test_the_healthcheck_command_names_the_alive_file_and_the_thirty_second_window(self):  # ARM: healthcheck-probe
        command = ' '.join(self.check.get('test') or [])
        self.assertIn('/spool/out/.alive', command)
        self.assertIn('< 30', command)

    def test_the_healthcheck_timings_are_pinned(self):  # ARM: healthcheck-timings
        self.assertEqual('15s', self.check.get('interval'))
        self.assertEqual('5s', self.check.get('timeout'))
        self.assertEqual('3', self.check.get('retries'))
        self.assertEqual('30s', self.check.get('start_period'))

    def test_the_restart_policy_stays_unless_stopped(self):  # ARM: restart
        self.assertEqual('unless-stopped', self.runner.get('restart'))


class TrainingServiceProfileAndHardening(unittest.TestCase):
    """The training service has its own profile, and its own hardening."""

    def setUp(self):
        self.doc = load_compose()
        self.training = _spec(self.doc, TRAINING)
        self.runner = _spec(self.doc, RUNNER)

    def test_the_training_service_has_its_own_profile(self):  # ARM: training-profile
        self.assertEqual([TRAINING_PROFILE], self.training.get('profiles'))

    def test_the_trainer_runner_stays_behind_the_training_profile(self):  # ARM: runner-profile
        self.assertEqual(['training'], self.runner.get('profiles'))

    def test_every_service_outside_the_default_four_names_a_profile(self):  # ARM: profile-key
        for name in _services(self.doc):
            if name in DEFAULT_SERVICES:
                continue
            self.assertIn('profiles', _spec(self.doc, name), name)

    def test_profile_training_selects_only_the_trainer_runner(self):  # ARM: training-profile
        selected = set(name for name in _services(self.doc)
                       if 'training' in (_spec(self.doc, name).get('profiles') or []))
        self.assertEqual(set([RUNNER]), selected)

    def test_profile_training_service_selects_only_the_training_service(self):  # ARM: training-profile
        selected = set(name for name in _services(self.doc)
                       if TRAINING_PROFILE in (_spec(self.doc, name).get('profiles') or []))
        self.assertEqual(set([TRAINING]), selected)

    def test_the_training_service_refuses_new_privileges(self):  # ARM: no-new-privileges
        self.assertEqual(['no-new-privileges:true'], self.training.get('security_opt'))

    def test_the_training_service_drops_every_capability(self):  # ARM: cap-drop
        self.assertEqual(['ALL'], self.training.get('cap_drop'))

    def test_the_training_root_filesystem_is_read_only(self):  # ARM: read-only
        self.assertEqual('true', self.training.get('read_only'))

    def test_the_training_tmp_is_a_sized_nosuid_nodev_tmpfs(self):  # ARM: tmpfs
        tmpfs = self.training.get('tmpfs')
        self.assertIsInstance(tmpfs, list, tmpfs)
        self.assertEqual(1, len(tmpfs), tmpfs)
        path, _, options = tmpfs[0].partition(':')
        self.assertEqual('/tmp', path)
        flags = options.split(',')
        for flag in ('nosuid', 'nodev'):
            self.assertIn(flag, flags, options)
        self.assertTrue(any(flag.startswith('size=') for flag in flags), options)

    def test_the_training_tmp_is_exactly_the_noexec_tmpfs(self):  # ARM: tmpfs-noexec
        # /tmp is noexec on purpose: the SQLite library is read from the image, never unpacked
        # into /tmp, so nothing executable is written there at run time. The flag is written out
        # because Docker's default would give noexec anyway and a default nobody wrote is the bug.
        tmpfs = self.training.get('tmpfs')
        self.assertIsInstance(tmpfs, list, tmpfs)
        self.assertEqual(1, len(tmpfs), tmpfs)
        path, _, options = tmpfs[0].partition(':')
        self.assertEqual('/tmp', path)
        flags = options.split(',')
        self.assertEqual(5, len(flags), options)
        self.assertEqual(set(['size=256m', 'rw', 'nosuid', 'nodev', 'noexec']), set(flags), options)
        self.assertNotIn('exec', flags, options)

    def test_the_training_service_joins_the_spool_group(self):  # ARM: group-add
        self.assertEqual(['10003'], self.training.get('group_add'))

    def test_the_training_data_volume_is_mounted_at_the_service_home(self):  # ARM: data-mount
        self.assertIn(TRAINING_DATA_MOUNT, self.training.get('volumes') or [])

    def test_the_training_data_volume_is_declared_at_the_top_level(self):  # ARM: data-declare
        self.assertIn('breaker_training_data', self.doc.get('volumes') or {})


# spec: one definition, one switch: the training and trainer-runner services are defined in the one compose file and
# switched by its profiles; no second compose file may define either (take-over ruling A, ADR-055).
REPO_ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
THE_COMPOSE_FILE = os.path.join('server', 'modules', 'deploy', 'docker-compose.yml')
SKIPPED_DIRS = ('.git', '.gradle', 'build', 'node_modules')


def _yaml_files(root):
    for folder, dirs, files in os.walk(root):
        dirs[:] = [d for d in dirs if d not in SKIPPED_DIRS]
        for name in files:
            if name.endswith(('.yml', '.yaml')):
                yield os.path.join(folder, name)


def _defines_a_training_service(path):
    """True if the file has a top-level services: mapping holding a training or trainer-runner key,
    read as text so a file the YAML subset could not parse is still caught."""
    in_services = False
    with open(path, encoding='utf-8', errors='replace') as handle:
        for line in handle:
            if not line.strip() or line.lstrip().startswith('#'):
                continue
            if not line[0].isspace():
                in_services = line.rstrip() == 'services:'
                continue
            if in_services:
                key = line.strip().split(':', 1)[0].strip('\'"')
                indent = len(line) - len(line.lstrip(' '))
                if indent == 2 and key in (TRAINING, RUNNER):
                    return True
    return False


class OneTrainingDefinition(unittest.TestCase):
    """Only docker-compose.yml defines training and trainer-runner; there is no overlay file."""

    def test_no_other_compose_file_defines_a_training_service(self):  # ARM: stub-overlay
        root = os.environ.get('TRAINING_DEFINITION_ROOT', REPO_ROOT)
        others = sorted(os.path.relpath(path, root) for path in _yaml_files(root)
                        if os.path.relpath(path, root) != THE_COMPOSE_FILE
                        and _defines_a_training_service(path))
        self.assertEqual([], others)

    def test_the_compose_file_itself_defines_both(self):  # ARM: stub-overlay (the detector is live)
        self.assertTrue(_defines_a_training_service(os.path.join(REPO_ROOT, THE_COMPOSE_FILE)))
