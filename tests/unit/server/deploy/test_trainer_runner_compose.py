"""Pins for the trainer runner: its compose entry, the spool volumes, and its image recipe.

Every test READS files; nothing is built or run. The compose file is parsed with
tools/yaml_subset.py, the same reader test_compose.py uses. The recipes are read as text.

The files can be replaced by a scratch copy for the arm runs (the flag-removed copies
the work log lists) with these environment variables, so the real files are never edited:
  TRAINER_RUNNER_COMPOSE_SRC     the compose file
  TRAINER_RUNNER_DOCKERFILE_SRC  the trainer-runner Dockerfile
  TRAINING_DOCKERFILE_SRC        the training (service) Dockerfile

Each `# ARM:` comment names the flag whose removal from a scratch copy turns the test red.

Run: TMPDIR=/var/tmp python3 -B -m pytest -p no:cacheprovider tests/unit/server/deploy/test_trainer_runner_compose.py
"""
import ast
import json
import os
import re
import subprocess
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
RUNNER_DOCKERFILE_REL = 'server/modules/deploy/images/trainer-runner/Dockerfile'
TRAINING_DOCKERFILE_REL = 'server/modules/deploy/images/training/Dockerfile'

RUNNER = 'trainer-runner'
TRAINING = 'training'
SPOOL_IN_VOLUME = 'breaker_trainer_in'
SPOOL_OUT_VOLUME = 'breaker_trainer_out'
RUNNER_ENTRYPOINT = ['/opt/breaker/trainer-venv/bin/python', '-I', '/opt/breaker/runner/runner.py']
RUNNER_PY_REL = 'server/modules/training/runner/runner.py'
NO_DEFAULT = object()


def _path(env_name, rel):
    return os.environ.get(env_name) or os.path.join(ROOT, rel)


def runner_env_reads():
    """name -> default for each env.get("NAME"[, default]) call on `env` in runner.py.

    A call with no default, or with the empty-string default, is a required name: runner.py
    refuses to start without it (BREAKER_RUNNER_TRAINER)."""
    with open(_path('TRAINER_RUNNER_PY_SRC', RUNNER_PY_REL), encoding='utf-8') as handle:
        tree = ast.parse(handle.read())
    reads = {}
    for node in ast.walk(tree):
        if (isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute)
                and node.func.attr == 'get' and isinstance(node.func.value, ast.Name)
                and node.func.value.id == 'env' and node.args
                and isinstance(node.args[0], ast.Constant) and isinstance(node.args[0].value, str)):
            name = node.args[0].value
            default = NO_DEFAULT
            if len(node.args) > 1:
                default = node.args[1].value if isinstance(node.args[1], ast.Constant) else '<not a literal>'
            reads[name] = default
    return reads


def dockerfile_env(steps):
    """name -> value for every NAME=value pair in the ENV instructions."""
    pairs = {}
    for word, rest in steps:
        if word == 'ENV':
            for token in rest.split():
                name, _, value = token.partition('=')
                pairs[name] = value
    return pairs


def load_compose():
    return yaml_subset.load(_path('TRAINER_RUNNER_COMPOSE_SRC', COMPOSE_REL))


def _read(env_name, rel):
    with open(_path(env_name, rel), encoding='ascii') as handle:
        return handle.read()


def instructions(text):
    """(KEYWORD, rest) per Dockerfile instruction: continuation lines joined, comments dropped."""
    joined = re.sub(r'\\\n', ' ', '\n'.join(
        line for line in text.splitlines() if not line.lstrip().startswith('#')))
    out = []
    for line in joined.splitlines():
        if line.strip():
            word, _, rest = line.strip().partition(' ')
            out.append((word.upper(), ' '.join(rest.split())))
    return out


def _services(doc):
    return doc.get('services') or {}


def _spec(doc, name):
    spec = _services(doc).get(name)
    return spec if isinstance(spec, dict) else {}


class RunnerComposeEntry(unittest.TestCase):
    """The trainer-runner service and the training service's spool mounts."""

    def setUp(self):
        self.doc = load_compose()
        self.runner = _spec(self.doc, RUNNER)
        self.training = _spec(self.doc, TRAINING)

    def test_the_runner_has_no_network(self):  # ARM: network
        self.assertEqual('none', self.runner.get('network_mode'))
        self.assertNotIn('networks', self.runner)

    def test_the_runner_root_filesystem_is_read_only(self):  # ARM: read-only
        self.assertEqual('true', self.runner.get('read_only'))

    def test_the_runner_tmpfs_is_noexec_nosuid_nodev_and_sized(self):  # ARM: noexec
        tmpfs = self.runner.get('tmpfs')
        self.assertIsInstance(tmpfs, list, tmpfs)
        self.assertEqual(1, len(tmpfs), tmpfs)
        path, _, options = tmpfs[0].partition(':')
        self.assertEqual('/tmp', path)
        flags = options.split(',')
        for flag in ('noexec', 'nosuid', 'nodev'):
            self.assertIn(flag, flags, options)
        self.assertTrue(any(flag.startswith('size=') for flag in flags), options)
        # spec: added (was not pinned): the tmpfs mode is 0777, not sticky, so the supervisor can remove the trainer's entries
        self.assertIn('mode=0777', flags, options)

    def test_the_runner_drops_every_capability(self):  # ARM: cap-drop
        self.assertEqual(['ALL'], self.runner.get('cap_drop'))

    def test_no_service_but_the_runner_adds_a_capability(self):
        # spec: was test_no_service_adds_a_capability (no service may carry cap_add). The runner now adds exactly
        # SETUID, SETGID and KILL; its exact set is pinned in test_runner_isolation_compose.py.
        for name in _services(self.doc):
            if name == RUNNER:
                continue
            self.assertNotIn('cap_add', _spec(self.doc, name), name)

    def test_the_runner_refuses_new_privileges(self):  # ARM: no-new-privileges
        self.assertEqual(['no-new-privileges:true'], self.runner.get('security_opt'))

    def test_the_runner_pids_limit_is_256(self):
        self.assertEqual('256', self.runner.get('pids_limit'))

    def test_the_runner_memory_defaults_to_1600m_and_is_overridable(self):
        # spec: the default is 1600m, the measured worst-case peak x1.5 rounded up
        self.assertEqual('${TRAINER_RUNNER_MEM_LIMIT:-1600m}', self.runner.get('mem_limit'))  # spec: the measured default

    def test_the_runner_runs_as_root_with_the_spool_group(self):
        # spec: was test_the_runner_runs_as_uid_10002_gid_10003 with user "10002:10003". The supervisor is root
        # with group 10003; the trainer is the one started as 10004 (see test_runner_isolation_compose.py).
        self.assertEqual('0:10003', self.runner.get('user'))

    def test_the_runner_mounts_exactly_the_two_spool_volumes_and_in_is_read_only(self):
        self.assertEqual(
            ['%s:/spool/in:ro' % SPOOL_IN_VOLUME, '%s:/spool/out' % SPOOL_OUT_VOLUME],
            self.runner.get('volumes'))

    def test_the_runner_publishes_no_port_and_has_no_devices(self):
        self.assertNotIn('ports', self.runner)
        self.assertNotIn('devices', self.runner)

    def test_the_runner_is_gated_behind_the_training_profile(self):
        self.assertEqual(['training'], self.runner.get('profiles'))
        # spec: training service moved to profile training-service (neither a plain up nor --profile training selects it)
        self.assertEqual(['training-service'], self.training.get('profiles'))

    def test_no_service_mounts_a_docker_socket_or_is_privileged(self):
        for name in _services(self.doc):
            spec = _spec(self.doc, name)
            self.assertNotEqual('true', spec.get('privileged'), name)
            for entry in spec.get('volumes') or []:
                self.assertNotIn('docker.sock', entry, name)

    def test_the_training_service_mounts_the_two_spool_volumes_and_its_own_data_volume(self):
        # spec: training service moved to its own profile; it also mounts its data volume at its database path
        self.assertEqual(
            ['%s:/var/lib/breaker/spool/in' % SPOOL_IN_VOLUME,
             '%s:/var/lib/breaker/spool/out' % SPOOL_OUT_VOLUME,
             'breaker_training_data:/var/lib/breaker/training',
             # spec: changed: training reads the shared key file read-only (its wiring folded in)
             '${BREAKER_SYNC_API_SERVICE_KEY_HOST:?BREAKER_SYNC_API_SERVICE_KEY_HOST is required}:/run/breaker/keys/sync-api-service-key:ro'],
            self.training.get('volumes'))
        self.assertEqual(['10003'], self.training.get('group_add'))

    def test_the_two_spool_volumes_are_declared_at_the_top_level(self):
        declared = self.doc.get('volumes') or {}
        self.assertIn(SPOOL_IN_VOLUME, declared)
        self.assertIn(SPOOL_OUT_VOLUME, declared)

    def test_no_other_service_names_a_spool_volume(self):
        for name in _services(self.doc):
            if name in (RUNNER, TRAINING):
                continue
            for entry in _spec(self.doc, name).get('volumes') or []:
                self.assertNotIn('breaker_trainer_', entry, name)


class RunnerImageRecipe(unittest.TestCase):
    """images/trainer-runner/Dockerfile: no JRE, no curl, trainer user, exec-form runner."""

    def setUp(self):
        self.steps = instructions(_read('TRAINER_RUNNER_DOCKERFILE_SRC', RUNNER_DOCKERFILE_REL))
        self.words = [word for word, _ in self.steps]

    def test_the_runner_base_is_the_python_image_pinned_by_digest(self):
        froms = [rest for word, rest in self.steps if word == 'FROM']
        self.assertEqual(1, len(froms), froms)
        self.assertRegex(froms[0], r'^python:3\.14-slim-trixie@sha256:[0-9a-f]{64}$')

    def test_the_runner_has_no_jre_and_no_curl(self):  # ARM: no-jre (scratch copy only)
        self.assertNotRegex(' '.join(rest for _, rest in self.steps), r'temurin|openjdk|\bjre\b')
        runs = ' '.join(rest for word, rest in self.steps if word == 'RUN')
        self.assertNotRegex(runs, r'\bcurl\b|\bwget\b')

    def test_the_runner_has_no_user_line_so_it_starts_as_root(self):
        # spec: was test_the_runner_runs_as_the_trainer_user_after_every_root_step (USER ['trainer'], after every RUN/COPY).
        # The supervisor runs as root with three capabilities; compose sets its user (0:10003).
        users = [rest for word, rest in self.steps if word == 'USER']
        self.assertEqual([], users)

    def test_the_runner_entrypoint_is_the_runner_in_exec_form(self):
        entry = [rest for word, rest in self.steps if word == 'ENTRYPOINT']
        self.assertEqual(1, len(entry), entry)
        self.assertEqual(RUNNER_ENTRYPOINT, json.loads(entry[0]))

    def test_the_runner_fixes_the_trainer_and_spool_ids(self):
        # spec: was useradd --uid 10002 --gid 10003; the trainer is now uid 10004 with its own group 10004 (group spool 10003 is kept)
        runs = ' '.join(rest for word, rest in self.steps if word == 'RUN')
        self.assertIn('groupadd --gid 10003 spool', runs)
        self.assertIn('groupadd --gid 10004 trainer', runs)
        self.assertIn('useradd --uid 10004 --gid 10004', runs)

    def test_the_runner_creates_the_spool_mount_points_owned_by_root_spool(self):
        # spec: was ..._so_trainer_can_write_out with chown trainer:spool /spool/out. Both spools are root:spool 2770 now:
        # the supervisor writes the results and the trainer (uid 10004) has no spool access.
        # A named volume takes the owner and mode of the image directory it first mounts over.
        runs = ' '.join(rest for word, rest in self.steps if word == 'RUN')
        self.assertIn('/spool/in', runs)
        self.assertIn('/spool/out', runs)
        self.assertIn('chown root:spool /spool/out', runs)
        self.assertIn('2770', runs)

    def test_the_runner_names_the_spool_and_the_trainer(self):
        # spec: the names are the ones runner.py reads (BREAKER_RUNNER_*); the old SPOOL_* and BREAKER_TRAINING_TRAINER names are gone
        env = ' '.join(rest for word, rest in self.steps if word == 'ENV')
        for pair in ('BREAKER_RUNNER_IN=/spool/in', 'BREAKER_RUNNER_OUT=/spool/out',
                     'BREAKER_RUNNER_TRAINER=/opt/breaker/trainer/breaker-trainer'):
            self.assertIn(pair, env)
        for stale in ('SPOOL_IN=', 'SPOOL_OUT=', 'BREAKER_TRAINING_TRAINER='):
            self.assertNotIn(stale, env)


    def test_the_runner_has_no_add_and_no_expose(self):
        self.assertNotIn('ADD', self.words)
        self.assertNotIn('EXPOSE', self.words)

    def test_the_runner_assets_are_hash_pinned_and_fetched_by_the_pinned_script(self):  # ARM: no-hashes (scratch copy)
        runs = ' '.join(rest for word, rest in self.steps if word == 'RUN')
        self.assertIn('--require-hashes', runs)
        self.assertIn('python3 -I /opt/breaker/trainer/fetch_assets.py', runs)
        self.assertNotRegex(runs, r'\b(curl|wget)\b[^&]*https?://')


class RunnerEnvironmentContract(unittest.TestCase):
    """The names runner.py reads with env.get must be the names the runner image sets."""

    def setUp(self):
        self.reads = runner_env_reads()
        self.env = dockerfile_env(instructions(_read('TRAINER_RUNNER_DOCKERFILE_SRC', RUNNER_DOCKERFILE_REL)))

    def test_every_required_name_runner_reads_is_set_in_the_dockerfile(self):
        required = [name for name, default in self.reads.items() if default in (NO_DEFAULT, '')]
        self.assertEqual(['BREAKER_RUNNER_TRAINER'], required)
        for name in required:
            self.assertIn(name, self.env, name)
            self.assertNotEqual('', self.env[name], name)

    def test_the_spool_names_and_paths_equal_what_the_dockerfile_sets(self):
        for name in ('BREAKER_RUNNER_IN', 'BREAKER_RUNNER_OUT'):
            self.assertIn(name, self.reads, name)
            self.assertIn(name, self.env, name)
            self.assertEqual(self.reads[name], self.env[name], name)
        self.assertEqual('/spool/in', self.env['BREAKER_RUNNER_IN'])
        self.assertEqual('/spool/out', self.env['BREAKER_RUNNER_OUT'])


class ServiceImageRecipe(unittest.TestCase):
    """images/training/Dockerfile after the split: the Kotlin service only."""

    def setUp(self):
        self.steps = instructions(_read('TRAINING_DOCKERFILE_SRC', TRAINING_DOCKERFILE_REL))

    def test_the_service_image_holds_no_python_venv_or_trainer_line(self):
        for word, rest in self.steps:
            if word in ('RUN', 'COPY', 'ENV'):
                self.assertNotRegex(rest, r'venv|trainer|python|pip|fetch_assets', '%s %s' % (word, rest))

    def test_the_service_image_creates_the_spool_mount_points_for_group_10003(self):
        runs = ' '.join(rest for word, rest in self.steps if word == 'RUN')
        self.assertIn('/var/lib/breaker/spool/in', runs)
        self.assertIn('/var/lib/breaker/spool/out', runs)
        self.assertIn('2770', runs)
        self.assertIn('groupadd --gid 10003', runs)


class MultiSourceAddGuard(unittest.TestCase):
    """spec: a shell-form ADD with several sources: every token but the last is a source (A5)."""

    def test_a_url_in_front_of_the_destination_is_refused(self):
        self.assertEqual(1, len(add_refused('ADD local/file https://example.invalid/x /dest\n')))

    def test_a_url_in_the_first_of_two_sources_is_refused(self):
        self.assertEqual(1, len(add_refused('ADD https://a.invalid/x local/file /dest\n')))

    def test_two_url_sources_are_both_refused(self):
        self.assertEqual(2, len(add_refused('ADD https://a.invalid/x https://b.invalid/y /dest\n')))

    def test_two_local_sources_pass(self):
        self.assertEqual(['local/a', 'local/b'], add_sources('ADD local/a local/b /dest\n'))
        self.assertEqual([], add_refused('ADD local/a local/b /dest\n'))

    def test_a_shell_add_with_one_token_has_no_source(self):
        self.assertEqual([None], add_refused('ADD only\n'))


# -- the proof script (round 4 and addendum): static pins on its text, and its selftest ---------

# -- ADD guard: no recipe may fetch a URL at build time ----------------------------------------

# spec: new: a URL scheme in any case, git+https included; a local path is not refused
URL_SCHEME_RE = re.compile(r'^[A-Za-z][A-Za-z0-9+.-]*://')


def add_sources(text):
    """The sources of each ADD instruction, in order.

    Leading --flag tokens are dropped. If the rest starts with `[` it is the exec form, a JSON
    list: every element but the last is a source; a parse error, a non-list, a non-string
    element, or a list with no source (fewer than two elements) yields None (refused). Otherwise
    every remaining token but the last is a source; a lone token (no destination) yields None.
    None when an ADD names no source at all (refused by add_refused)."""
    sources = []
    for word, rest in instructions(text):
        if word != 'ADD':
            continue
        tokens = rest.split()
        while tokens and tokens[0].startswith('--'):
            tokens.pop(0)
        if tokens and tokens[0].startswith('['):
            try:
                items = json.loads(' '.join(tokens))
            except ValueError:
                items = None
            if (not isinstance(items, list) or len(items) < 2
                    or not all(isinstance(item, str) for item in items)):
                sources.append(None)
            else:
                sources.extend(items[:-1])
        elif len(tokens) < 2:
            sources.append(None)
        else:
            sources.extend(tokens[:-1])
    return sources


def add_refused(text):
    """The ADD sources refused by the guard: a missing source, or one with a URL scheme."""
    return [src for src in add_sources(text) if src is None or URL_SCHEME_RE.match(src)]


class AddInstructionGuard(unittest.TestCase):
    """spec: new: every ADD in both recipes takes a local source only. The recipe paths
    can be replaced for a scratch proof with TRAINING_DOCKERFILE and TRAINER_RUNNER_DOCKERFILE."""

    def test_the_training_recipe_has_no_add_of_a_url(self):
        self.assertEqual([], add_refused(_read('TRAINING_DOCKERFILE', TRAINING_DOCKERFILE_REL)))

    def test_the_trainer_runner_recipe_has_no_add_of_a_url(self):
        self.assertEqual([], add_refused(_read('TRAINER_RUNNER_DOCKERFILE', RUNNER_DOCKERFILE_REL)))

    def test_the_guard_refuses_each_planted_url_add_and_passes_a_local_one(self):
        # the control: the same helper on planted texts. Each URL form is refused; a local path passes.
        for planted in ('ADD https://example.invalid/x.bin /tmp/x.bin\n',
                        'ADD --checksum=sha256:abc HTTPS://example.invalid/x /tmp/x\n',
                        'ADD git+https://example.invalid/r.git /src\n',
                        'ADD \\\n    --chown=0:0 https://example.invalid/y /tmp/y\n',
                        'ADD ["https://example.invalid/x", "/tmp/x"]\n',
                        'ADD --chown=0:0 ["HTTPS://example.invalid/y", "/tmp/y"]\n',
                        'ADD [broken\n',
                        'ADD [ "https://example.invalid/x" , "/tmp/x" ]\n',
                        "ADD ['https://example.invalid/x', '/tmp/x']\n"):
            self.assertEqual(1, len(add_refused(planted)), planted)
        self.assertEqual([], add_refused('ADD local/file /tmp/f\n'))
        self.assertEqual([], add_refused('ADD ["local/file", "/tmp/f"]\n'))


PROVE_SCRIPT_REL = 'server/modules/deploy/scripts/prove_trainer_runner.sh'
# spec: the check names the script's --selftest prints, one SELFTEST-OK line each (round 4 addendum)
# spec: (old -> new): cap-eff-zero -> pid1-cap-eff and cap-bnd-zero -> pid1-cap-bnd (PID 1 holds 0xe0, not zero);
# added: trainer-cap-eff-zero, trainer-cannot-write-out, trainer-cannot-list-in, trainer-cannot-kill-pid1,
# archive-mode-640, archive-read-nonempty
SELFTEST_CHECKS = (
    'pid1-is-runner-py', 'pid1-cap-eff', 'pid1-cap-bnd', 'trainer-cap-eff-zero', 'nnp-set', 'only-lo',
    'root-ro-mount', 'tmp-exec-denied', 'no-docker-socket', 'root-write-refused', 'spool-in-readonly',
    'container-running', 'sleeper-pid', 'sleeper-alive-before', 'sleeper-gone-after',
    'status-state', 'reap-order', 'service-key-absent', 'service-key-canary', 'db-path-absent',
    'no-url-add', 'arm-verdict', 'trainer-cannot-write-out', 'trainer-cannot-list-in',
    'trainer-cannot-kill-pid1', 'archive-mode-640', 'archive-read-nonempty',
    # spec: added (publish case): the status and the trainer's read of the published archive
    'publish-status-done', 'trainer-read-denied',
    # spec: added: the trainer's own status passes the trainer cap and NNP checks; PID 1's status fails the cap check
    'trainer-self-cap-eff', 'trainer-self-nnp',
    # spec: added: the trainer's own scanner on the pinned base checkpoint prints the marker
    'pinned-checkpoint-scan',
)


def prove_script_text():
    with open(_path('PROVE_SCRIPT_SRC', PROVE_SCRIPT_REL), encoding='ascii') as handle:
        return handle.read()


def _between(text, start, end):
    """The text from start up to (not including) the first end after it."""
    first = text.index(start)
    return text[first:text.index(end, first)]


class ProofScriptSelftest(unittest.TestCase):
    """spec: the script's --selftest runs without docker and passes every check on its good
    and planted-bad inputs (round 4 addendum). One subprocess, bounded by a timeout."""

    def test_the_selftest_passes_and_names_every_check(self):
        env = {'PATH': os.environ.get('PATH', '/usr/bin:/bin'), 'TMPDIR': '/var/tmp'}
        result = subprocess.run(
            ['sh', _path('PROVE_SCRIPT_SRC', PROVE_SCRIPT_REL), '--selftest'],
            capture_output=True, text=True, env=env, timeout=60)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        for name in SELFTEST_CHECKS:
            self.assertIn('SELFTEST-OK %s\n' % name, result.stdout)
        self.assertNotIn('SELFTEST-FAIL', result.stdout)


class ProofScriptPins(unittest.TestCase):
    """spec: static pins on the script text (round 4). Each fails when its fix is reverted."""

    def setUp(self):
        self.text = prove_script_text()

    def test_the_stub_takes_its_output_path_from_the_second_argument(self):
        # pin: stub-output-arg
        stub = _between(self.text, "<<'STUB'", '\nSTUB\n')
        self.assertIn('dirname "$2"', stub)
        self.assertNotIn('$3', stub)

    def test_a_sleeper_pid_must_be_a_non_empty_number(self):
        # pin: pid-non-empty
        self.assertIn("''|*[!0-9]*)", self.text)
        self.assertIn('ok_sleeper_pid "$p"', self.text)

    def test_the_sleeper_is_seen_alive_before_the_kill_and_gone_after(self):
        # pin: alive-before
        self.assertIn('alive_before "$c" "$pid"', self.text)
        self.assertLess(self.text.index('sleeper alive before the kill'),
                        self.text.index('sleeper pid gone after the kill'))

    def test_a_missing_sleeper_pid_is_its_own_named_fail(self):
        # pin: pid-missing-name
        self.assertIn('kill-$label-sleeper-pid-missing', self.text)

    def test_the_arm_checks_run_inside_the_container(self):
        # pin: arm-docker-exec
        arm = _between(self.text, '# ARM-BEGIN', '# ARM-END')
        self.assertIn('probe "', arm)
        for host_side in ('/proc/net/dev', '/proc/self/mountinfo', 'tail -n', 'cat /proc/'):
            self.assertNotIn(host_side, arm)
        probe = _between(self.text, 'probe() {', '\n}\n')
        self.assertIn('docker exec "$c" sh -c "$cmd"', probe)

    def test_the_read_only_arm_reads_the_root_mount_in_mountinfo(self):
        # pin: mountinfo
        self.assertIn("CMD_MOUNTINFO='cat /proc/self/mountinfo'", self.text)
        self.assertIn('$5 == "/"', self.text)
        self.assertIn('CMD_MOUNTINFO', _between(self.text, '# ARM-BEGIN', '# ARM-END'))

    def test_the_noexec_arm_passes_exec_explicitly(self):
        # pin: explicit-exec
        self.assertIn('[ "$ARM" = noexec ] && tmp=--tmpfs=/tmp:size=512m,exec,nosuid,nodev', self.text)

    def test_the_cap_drop_arm_checks_the_bounding_set_and_capeff_stays(self):
        # pin: capbnd
        self.assertIn('CapBnd', self.text)
        arm = _between(self.text, '# ARM-BEGIN', '# ARM-END')
        # spec: was probe "CapBnd is zero" ... ok_capbnd and probe "CapEff is zero" (old -> new): PID 1 holds 0xe0 now
        self.assertIn('probe "pid1-cap-bnd" "$M" "$CMD_STATUS" ok_pid1_capbnd', arm)
        self.assertIn('probe "pid1-cap-eff"', self.text[self.text.index('# ARM-END'):])

    def test_the_precheck_runs_before_every_other_check(self):
        # pin: precheck-first (round 5): in the main run, nothing but the runner start comes before the precheck
        main = self.text[self.text.index('trap cleanup EXIT'):]
        at = main.index('precheck "$M"')
        for later in ('probe "', 'gate "', 'kill_case ', 'finish_arm', '# ARM-BEGIN'):
            self.assertLess(at, main.index(later), later)
        self.assertLess(self.text.index('State.Running'), self.text.index('precheck() {'))

    def test_an_aborted_arm_run_prints_arm_aborted(self):
        # pin: arm-aborted (round 5): the abort names the flag and exits non-zero
        self.assertIn('echo "ARM-ABORTED $ARM"', self.text)
        self.assertIn('abort_run() {', self.text)

    def test_the_precheck_names_its_passes_and_fails(self):
        # pin: precheck-names (round 5)
        for line in ('pass container-running', 'pass pid1-is-runner-py',
                     'fail precheck-container-not-running', 'fail precheck-pid1-not-runner-py'):
            self.assertIn(line, self.text)

    def test_the_kill_line_must_come_before_the_reap_line(self):
        # pin: reap-order
        self.assertIn('kill(-1, SIGKILL), then reap until ECHILD', self.text)
        self.assertIn('reaped: ECHILD', self.text)
        self.assertIn('[ "$kline" -lt "$rline" ]', self.text)

    def test_the_arm_verdict_names_every_outcome(self):
        # pin: verdicts
        for line in ('echo "ARM-NOT-RED $1"', 'echo "ARM-MULTI-RED $1"',
                     'echo "ARM-OK $1"', 'echo "ARM-WRONG-RED $1"'):
            self.assertIn(line, self.text)

    def test_the_selftest_is_answered_before_any_docker_call(self):
        # pin: selftest-first
        self.assertLess(self.text.index('--selftest ]'), self.text.index('IMAGE=$1'))

    def test_the_publish_case_runs_after_the_kill_cases_and_checks_the_archive(self):
        # pin: publish-case: the archive checks are wired into a run, after the kill cases
        main = self.text[self.text.index('trap cleanup EXIT'):]
        self.assertLess(main.index('kill_case cancel 600 1'), main.index('\npublish_case\n'))
        publish = _between(self.text, 'publish_case() {', '\n}\n')
        for name in ('publish-status-done', 'archive-read-nonempty', 'archive-mode-640', 'trainer-read-denied'):
            self.assertIn('"%s"' % name, publish)
        # spec: the first RED draft looked for a literal "--user 10001:10003"; the probe passes the uid as an argument
        self.assertIn('"archive-read-nonempty" 10001:10003', publish)
        self.assertIn('"trainer-read-denied" "$TRAINER_USER"', publish)

    def test_the_publish_stub_writes_only_its_output_argument(self):
        # pin: publish-stub: the output path is argv[2], the trainer's scratch file
        stub = _between(self.text, "<<'PUBSTUB'", '\nPUBSTUB\n')
        self.assertIn('"$2"', stub)
        self.assertNotIn('$3', stub)

    def test_the_sleeper_pid_is_read_from_the_trainers_scratch_as_group_10004(self):
        # pin: scratch-pid: read via root in the trainer's group, from /tmp/job-<id>/out
        probe = _between(self.text, 'read_pid() {', '\n}\n')
        self.assertIn('docker exec --user 0:10004', probe)
        self.assertIn('/tmp/job-$2/out/sleeper.pid', probe)
        self.assertNotIn('/spool/out/$2/sleeper.pid', probe)

    def test_the_kill_stub_makes_the_pid_file_group_readable(self):
        # pin: stub-pid-mode: the trainer's umask gives 0660; the stub sets 0640 as well
        stub = _between(self.text, "<<'STUB'", '\nSTUB\n')
        self.assertIn('chmod 0640 "$0"', stub)


if __name__ == '__main__':
    unittest.main()
