"""Pins for the end-to-end training proof script (prove_training_e2e.sh).

Nothing here runs docker. The script is read as text and run only in two ways: sh -n, and its
--selftest under env -i PATH=/usr/bin:/bin (no docker, no network). Four kinds of check:

- the selftest exits 0 and prints one SELFTEST-OK per planted-failure case, and the set of names
  is exactly SELFTEST_CASES;
- text rules on the script: no docker socket, no privileged container, no /var/run mount, no host
  network, the service key only as a file, and every docker rm / network rm / volume rm names this
  run's id in each of its arguments;
- the RED proof of each text rule: the same checker runs on planted script text that breaks the
  rule and reports it;
- the RED proof of the selftest: a planted break of one check makes the selftest report a MISS.

Set PROVE_TRAINING_E2E_SRC to test a scratch copy of the script instead of the real file.

Run: TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_training_e2e_script.py
"""
import os
import re
import shlex
import subprocess
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
SCRIPT = os.environ.get('PROVE_TRAINING_E2E_SRC') or os.path.join(
    REPO, 'server', 'modules', 'deploy', 'scripts', 'prove_training_e2e.sh')

# The seventeen planted-failure cases of the selftest, by name. The set must match exactly.
SELFTEST_CASES = {
    'planted-wrong-sha',
    'planted-wrong-size',
    'planted-job-not-done',
    'planted-body-not-bzip2',
    'planted-missing-size-header',
    'planted-token-accepts-wrong-token',
    'planted-http-not-200',
    'planted-layout-bad',
    'planted-key-accepted',
    # spec: a /proc/mounts line for /tmp without the noexec option fails ok_tmp_noexec
    'planted-tmp-not-noexec',
    # spec: noexec must be a whole option; rw,noexec2 is not noexec
    'planted-tmp-noexec-substring',
    # spec: a native library in the service /tmp listing fails ok_tmp_has_no_native
    'planted-tmp-holds-native',
    # spec: a control that still answers the health route (200) fails ok_start_failed
    'planted-neg-still-healthy',
    # spec: a control that runs without answering is not a clean refusal, so it fails
    'planted-neg-running-no-health',
    # spec: a control that never started (exit 125, empty log) has no cause, so it fails
    'planted-neg-never-started',
    # spec: a control that failed for another reason (port in use) fails: the loader failure is required
    'planted-neg-other-failure',
    # spec: the generic database-open line alone is not the loader's failure, so a control with only it fails
    'planted-neg-generic-open-error',
}

RM_CMD = re.compile(r'\bdocker\s+(?:rm|network\s+rm|volume\s+rm)\b')
BARE_KEY_ENV = re.compile(r'BREAKER_TRAINING_SYNC_API_SERVICE_KEY(?!_FILE)')
KEY_FILE_SET = 'BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE=/run/breaker/keys/key'
COMPOSE = os.path.join(REPO, 'server', 'modules', 'deploy', 'docker-compose.yml')
TMPFS_NOEXEC_OLD = '--tmpfs /tmp:size=256m,rw,nosuid,nodev,noexec'
# The gates and controls, in the order the script must run them, after the health gate.
GATE_ORDER = (
    'gate "service /tmp is mounted noexec"',
    'gate "service /tmp holds no native library"',
    'gate "precheck: unbroken service answered its health route"',
    '"JAVA_OPTS=-Dorg.sqlite.lib.path=/nonexistent-dir"',
    'gate "wrong lib.path refuses to start"',
    '"JAVA_OPTS=-Dorg.sqlite.lib.name=libnonexistent.so"',
    'gate "wrong lib.name refuses to start"',
    '    finish',
)
HEALTH_GATE = 'wait_until svc_health'


def rm_targets_without_run_id(text):
    """Each docker rm / network rm / volume rm line that has an argument without the run id."""
    bad = []
    for line in text.splitlines():
        match = RM_CMD.search(line)
        if not match:
            continue
        rest = re.split(r'\s(?:>|2>|\|\|)', line[match.end():], maxsplit=1)[0]
        for token in shlex.split(rest, posix=True):
            if token.startswith('-'):
                continue
            if '$RUN_ID' not in token:
                bad.append('rm-without-run-id: ' + line.strip())
    return bad


def violations(text):
    """Every text rule the script breaks, by name. The real script must give []."""
    found = []
    if 'docker.sock' in text:
        found.append('docker-socket')
    if '--privileged' in text:
        found.append('privileged')
    if re.search(r'-v\s+/var/run\b', text):
        found.append('var-run-mount')
    if re.search(r'--network(=|\s+)host\b', text):
        found.append('host-network')
    if BARE_KEY_ENV.search(text):
        found.append('service-key-in-env')
    if KEY_FILE_SET not in text:
        found.append('service-key-file-missing')
    found.extend(rm_targets_without_run_id(text))
    return found


def read_script():
    with open(SCRIPT, 'r', encoding='utf-8') as handle:
        return handle.read()


def run_sh(args, stdin_text=None):
    """Runs the script with sh under a clean environment (PATH only, as env -i PATH=/usr/bin:/bin)."""
    return subprocess.run(
        ['sh'] + args,
        input=stdin_text,
        env={'PATH': '/usr/bin:/bin'},
        capture_output=True,
        text=True,
        timeout=120,
    )


class ScriptSyntax(unittest.TestCase):
    """The script is valid POSIX sh."""

    def test_sh_n_passes(self):
        result = subprocess.run(['sh', '-n', SCRIPT], capture_output=True, text=True, timeout=60)
        self.assertEqual(result.returncode, 0, msg=result.stderr)

    def test_no_argument_is_a_usage_error_and_runs_no_docker(self):
        result = run_sh([SCRIPT])
        self.assertEqual(result.returncode, 2, msg=result.stdout + result.stderr)

    def test_one_argument_is_a_usage_error(self):
        result = run_sh([SCRIPT, 'only-one-image'])
        self.assertEqual(result.returncode, 2, msg=result.stdout + result.stderr)


class Selftest(unittest.TestCase):
    """--selftest runs the pure checks on planted evidence; no docker, no network."""

    def test_selftest_exits_zero_and_prints_one_ok_per_planted_case(self):
        result = run_sh([SCRIPT, '--selftest'])
        self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
        ok_names = [line[len('SELFTEST-OK '):] for line in result.stdout.splitlines()
                    if line.startswith('SELFTEST-OK ')]
        self.assertEqual(len(ok_names), len(SELFTEST_CASES), msg=result.stdout)
        self.assertEqual(set(ok_names), SELFTEST_CASES)
        self.assertNotIn('SELFTEST-MISS', result.stdout)
        self.assertIn('SELFTEST RESULT PASS', result.stdout)

    def test_a_broken_check_is_reported_as_a_miss(self):
        # Mutant: ok_http_200 accepts everything. The planted http case must then be a MISS.
        mutant = read_script().replace('ok_http_200() { ok_equals "$1" 200; }',
                                       'ok_http_200() { true; }', 1)
        self.assertIn('ok_http_200() { true; }', mutant)
        result = run_sh(['-s', '--', '--selftest'], stdin_text=mutant)
        self.assertEqual(result.returncode, 1, msg=result.stdout)
        self.assertIn('SELFTEST-MISS planted case passed: planted-http-not-200', result.stdout)
        self.assertIn('SELFTEST RESULT FAIL', result.stdout)

    def test_a_check_that_always_fails_is_reported_on_its_good_case(self):
        # Mutant: ok_sha rejects everything. The good case must then be a MISS.
        mutant = read_script().replace('ok_sha() { [ -n "$2" ] && ok_equals "$1" "$2"; }',
                                       'ok_sha() { false; }', 1)
        self.assertIn('ok_sha() { false; }', mutant)
        result = run_sh(['-s', '--', '--selftest'], stdin_text=mutant)
        self.assertEqual(result.returncode, 1, msg=result.stdout)
        self.assertIn('SELFTEST-MISS good case failed: ok_sha abc abc', result.stdout)


class ScriptTextRules(unittest.TestCase):
    """Text rules on the real script, and the RED proof of each rule."""

    def setUp(self):
        self.text = read_script()

    def test_the_real_script_breaks_no_text_rule(self):
        self.assertEqual(violations(self.text), [])

    def test_the_key_is_passed_as_a_file_and_is_mounted_read_only(self):
        self.assertIn(KEY_FILE_SET, self.text)
        self.assertIn('-v "$RUN_ID-keys:/run/breaker/keys:ro"', self.text)

    def test_docker_socket_is_reported(self):
        planted = self.text + '\n# planted: -v /var/run/docker.sock:/var/run/docker.sock\n'
        self.assertIn('docker-socket', violations(planted))

    def test_privileged_is_reported(self):
        planted = self.text + '\n# planted: docker run --privileged x\n'
        self.assertIn('privileged', violations(planted))

    def test_var_run_mount_is_reported(self):
        planted = self.text + '\n# planted: docker run -v /var/run:/host/run x\n'
        self.assertIn('var-run-mount', violations(planted))

    def test_host_network_is_reported(self):
        planted = self.text + '\n# planted: docker run --network host x\n'
        self.assertIn('host-network', violations(planted))
        planted_eq = self.text + '\n# planted: docker run --network=host x\n'
        self.assertIn('host-network', violations(planted_eq))

    def test_the_bare_key_variable_is_reported_as_env(self):
        planted = self.text + '\n# planted: -e BREAKER_TRAINING_SYNC_API_SERVICE_KEY=abc\n'
        self.assertIn('service-key-in-env', violations(planted))

    def test_the_key_file_variable_alone_is_not_reported_as_env(self):
        planted = self.text + '\n# planted: -e BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE=/run/k\n'
        self.assertNotIn('service-key-in-env', violations(planted))

    def test_a_missing_key_file_is_reported(self):
        planted = self.text.replace(KEY_FILE_SET, 'BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE=/x', 1)
        self.assertNotEqual(planted, self.text)
        self.assertIn('service-key-file-missing', violations(planted))

    def test_an_rm_with_a_name_that_lacks_the_run_id_is_reported(self):
        old = 'docker rm -f "$RUN_ID-svc" "$RUN_ID-runner" "$RUN_ID-tokstub"'
        self.assertIn(old, self.text)
        planted = self.text.replace(old, 'docker rm -f "$RUN_ID-svc" "$svc" "$RUN_ID-tokstub"', 1)
        self.assertNotEqual(planted, self.text)
        found = violations(planted)
        self.assertEqual(len(found), 1, msg=found)
        self.assertTrue(found[0].startswith('rm-without-run-id'))
        self.assertIn('docker rm -f', found[0])

    def test_a_network_rm_without_the_run_id_is_reported(self):
        old = 'docker network rm "$RUN_ID-net"'
        self.assertIn(old, self.text)
        planted = self.text.replace(old, 'docker network rm "breaker-net"', 1)
        self.assertTrue(any(v.startswith('rm-without-run-id') and 'network rm' in v
                            for v in violations(planted)))

    def test_a_volume_rm_without_the_run_id_is_reported(self):
        old = 'docker volume rm "$RUN_ID-in"'
        self.assertIn(old, self.text)
        planted = self.text.replace(old, 'docker volume rm "breaker_trainer_in"', 1)
        self.assertTrue(any(v.startswith('rm-without-run-id') and 'volume rm' in v
                            for v in violations(planted)))


def function_body(text, name):
    """The text of one shell function: from 'name() {' to the closing brace at column 0."""
    start = text.index(name + '() {')
    return text[start:text.index('\n}\n', start)]


def start_service_tmpfs_options(text):
    """The option set of the service /tmp tmpfs in start_service (None when absent)."""
    match = re.search(r'--tmpfs /tmp:([^\s\\]+)', function_body(text, 'start_service'))
    return set(match.group(1).split(',')) if match else None


def compose_training_tmpfs_options():
    """The option set of the training service's /tmp tmpfs in the compose file."""
    with open(COMPOSE, 'r', encoding='utf-8') as handle:
        compose = handle.read()
    block = re.search(r'^  training:\n(.*?)(?=^  \S)', compose, re.M | re.S).group(1)
    match = re.search(r'^[ \t]+- /tmp:([^\s#]+)', block, re.M)
    return set(match.group(1).split(','))


def order_problems(text):
    """Each gate or control marker that is missing, or that does not come after the previous one,
    counted from the health gate on."""
    lines = text.splitlines()
    start = next((i for i, line in enumerate(lines) if HEALTH_GATE in line), None)
    if start is None:
        return ['health gate missing']
    problems = []
    pos = start
    for marker in GATE_ORDER:
        found = next((i for i in range(pos + 1, len(lines)) if marker in lines[i]), None)
        if found is None:
            problems.append('missing or out of order: ' + marker.strip())
            break
        pos = found
    return problems


class TmpfsDrift(unittest.TestCase):
    """The service /tmp flags are the compose flags, noexec included."""

    def setUp(self):
        self.text = read_script()

    def test_start_service_tmpfs_options_equal_the_compose_training_block(self):
        self.assertEqual(start_service_tmpfs_options(self.text),
                         compose_training_tmpfs_options())

    def test_the_compose_block_has_noexec(self):
        self.assertIn('noexec', compose_training_tmpfs_options())

    def test_removing_noexec_from_start_service_is_reported(self):
        self.assertIn(TMPFS_NOEXEC_OLD, self.text)
        mutant = self.text.replace(TMPFS_NOEXEC_OLD, '--tmpfs /tmp:size=256m,rw,nosuid,nodev', 1)
        self.assertNotEqual(start_service_tmpfs_options(mutant), compose_training_tmpfs_options())


class StartServiceShape(unittest.TestCase):
    """start_service takes an optional name suffix and extra docker run args before the image."""

    def setUp(self):
        self.text = read_script()

    def test_default_name_suffix_is_svc_and_the_name_carries_the_suffix(self):
        body = function_body(self.text, 'start_service')
        self.assertIn('svc_name_suffix=svc', body)
        self.assertIn('--name "$RUN_ID-$svc_name_suffix"', body)

    def test_extra_args_come_before_the_image(self):
        body = function_body(self.text, 'start_service')
        self.assertIn('"$@"', body)
        self.assertLess(body.index('"$@"'), body.index('"$SVC_IMAGE"'))

    def test_cleanup_removes_the_negative_control_containers_by_run_id(self):
        cleanup = function_body(self.text, 'cleanup')
        self.assertIn('"$RUN_ID-neg-path"', cleanup)
        self.assertIn('"$RUN_ID-neg-name"', cleanup)


class GatesAndControls(unittest.TestCase):
    """The /tmp gates and the two negative controls run after the health gate, in order."""

    def setUp(self):
        self.text = read_script()

    def test_the_gates_and_controls_come_after_the_health_gate_in_order(self):
        self.assertEqual(order_problems(self.text), [])

    def test_removing_the_lib_name_control_is_reported(self):
        kept = [line for line in self.text.splitlines(keepends=True)
                if not (('neg-name' in line or 'libnonexistent' in line)
                        and 'docker rm' not in line)]
        mutant = ''.join(kept)
        self.assertLess(len(mutant), len(self.text))
        self.assertTrue(order_problems(mutant))

    def test_the_mount_line_is_printed_on_every_run(self):
        self.assertIn('echo "MOUNT $MOUNT_LINE"', self.text)

    def test_the_first_loader_cause_line_is_printed_for_each_control(self):
        self.assertIn('echo "CAUSE neg-path: $(log_cause "$NEG_LOG")"', self.text)
        self.assertIn('echo "CAUSE neg-name: $(log_cause "$NEG_LOG")"', self.text)

    def test_the_wait_helper_is_bounded_and_used_for_the_controls(self):
        self.assertIn('wait_bounded 20 health_ok_in "$RUN_ID-neg-path"', self.text)
        self.assertIn('wait_bounded 20 health_ok_in "$RUN_ID-neg-name"', self.text)

    def test_a_broken_tmp_noexec_check_is_reported_as_a_miss(self):
        mutant = re.sub(r'^ok_tmp_noexec\(\) \{.*$', 'ok_tmp_noexec() { true; }',
                        self.text, count=1, flags=re.M)
        self.assertIn('ok_tmp_noexec() { true; }', mutant)
        result = run_sh(['-s', '--', '--selftest'], stdin_text=mutant)
        self.assertEqual(result.returncode, 1, msg=result.stdout)
        self.assertIn('SELFTEST-MISS planted case passed: planted-tmp-not-noexec', result.stdout)
        self.assertIn('SELFTEST RESULT FAIL', result.stdout)

    def test_a_broken_start_failed_check_is_reported_as_a_miss(self):
        mutant = re.sub(r'^ok_start_failed\(\) \{.*$', 'ok_start_failed() { true; }',
                        self.text, count=1, flags=re.M)
        self.assertIn('ok_start_failed() { true; }', mutant)
        result = run_sh(['-s', '--', '--selftest'], stdin_text=mutant)
        self.assertEqual(result.returncode, 1, msg=result.stdout)
        self.assertIn('SELFTEST-MISS planted case passed: planted-neg-never-started', result.stdout)


GENERIC_OPEN_LINE = 'Exception in thread "main" java.sql.SQLException: Error opening connection'
REAL_CAUSE_PREFIX = ('org.sqlite.NativeLibraryNotFoundException: No native library found '
                     'for os.name=Linux, os.arch=x86_64, paths=[')
REAL_CAUSE_LINE = 'Caused by: ' + REAL_CAUSE_PREFIX + '/opt/breaker/training/native:/usr/java/packages/lib]'
TWO_LINE_LOG = GENERIC_OPEN_LINE + '\n' + REAL_CAUSE_LINE
LOADER_ERR_LINE = re.compile(r"^LOADER_ERR='([^']*)'$", re.M)
MAIN_GUARD = '\nif [ "${1:-}" = --selftest ]; then'
PASS_OR_FAIL = 'if ok_start_failed 000 false 1 "$1"; then echo PASS; else echo FAIL; fi'


def definitions_text(text):
    """The script text before its main guard: the fixed values, the checks and the selftest fixtures.
    The main guard runs usage and exits when the file is sourced with no arguments, so the
    tests load the definitions this way instead of sourcing the file."""
    return text[:text.index(MAIN_GUARD)]


def call_script_function(call, arg):
    """Runs one call of a script function, with the argument in $1, from the real script text."""
    probe = definitions_text(read_script()) + '\n' + call + '\n'
    return run_sh(['-s', '--', arg], stdin_text=probe)


class LoaderErrorPattern(unittest.TestCase):
    """The loader pattern names the loader's own failure, not the generic database-open line."""

    def setUp(self):
        self.text = read_script()

    def test_loader_err_is_exactly_the_loader_text(self):
        match = LOADER_ERR_LINE.search(self.text)
        self.assertIsNotNone(match, msg='no LOADER_ERR assignment at column 0')
        self.assertEqual(match.group(1), 'NativeLibraryNotFoundException|No native library found')

    def test_the_generic_open_error_alone_does_not_pass_a_control(self):
        result = call_script_function(PASS_OR_FAIL, GENERIC_OPEN_LINE)
        self.assertEqual(result.stdout.strip(), 'FAIL', msg=result.stdout + result.stderr)

    def test_the_real_two_line_log_passes_a_control(self):
        result = call_script_function(PASS_OR_FAIL, TWO_LINE_LOG)
        self.assertEqual(result.stdout.strip(), 'PASS', msg=result.stdout + result.stderr)

    def test_log_cause_on_the_two_line_log_prints_the_caused_by_line(self):
        result = call_script_function('log_cause "$1"', TWO_LINE_LOG)
        cause = result.stdout.strip()
        self.assertTrue(cause.startswith('Caused by: ' + REAL_CAUSE_PREFIX), msg=result.stdout)
        self.assertNotIn('java.sql.SQLException', cause, msg=result.stdout)

    def test_log_cause_on_the_generic_only_log_prints_nothing(self):
        result = call_script_function('log_cause "$1"', GENERIC_OPEN_LINE)
        self.assertEqual(result.stdout.strip(), '', msg=result.stdout)

    def test_the_script_fixture_holds_the_real_two_line_log(self):
        result = call_script_function('printf "%s\\n" "$NEG_REAL_LOG"', '')
        lines = result.stdout.splitlines()
        self.assertEqual(len(lines), 2, msg=result.stdout + result.stderr)
        self.assertEqual(lines[0], GENERIC_OPEN_LINE)
        self.assertTrue(lines[1].startswith('Caused by: ' + REAL_CAUSE_PREFIX), msg=result.stdout)


if __name__ == '__main__':
    unittest.main()
