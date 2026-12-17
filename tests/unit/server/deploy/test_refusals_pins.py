"""Exact pins: every mirrored constant of the refusals proof equals the source it mirrors.

The login route paths, the internal port keys and the login, retry and window caps are
checked against the Kotlin sources, the compose file and the contract. The pair-lock
threshold is read from the sign-in store declaration with its Long suffix.

Run: TMPDIR=<scratch> PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/deploy/test_refusals_pins.py
"""
import os, re, sys, tempfile, unittest

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
AUTH_DIR = os.path.join(REPO, 'server', 'modules', 'sync-api', 'src', 'main',
                        'kotlin', 'dev', 'breaker', 'server', 'syncapi')
LOGIN_ROUTE_SRC = os.path.join(AUTH_DIR, 'auth', 'AuthLoginRoute.kt')
ENFORCEMENT_SRC = os.path.join(AUTH_DIR, 'auth', 'RateLimitEnforcement.kt')
COUNTER_SRC = os.path.join(AUTH_DIR, 'accounts', 'RateLimitCounterStore.kt')
SIGNIN_SRC = os.path.join(AUTH_DIR, 'accounts', 'SigninAttemptStore.kt')
OPENAPI_SRC = os.path.join(REPO, 'shared', 'modules', 'api-contracts', 'openapi.yaml')
COMPOSE_SRC = os.path.join(REPO, 'server', 'modules', 'deploy', 'docker-compose.yml')
LIB_SRC = os.path.join(REPO, 'server', 'modules', 'deploy', 'scripts', 'prove_refusals_lib.py')
SCRIPT_SRC = os.path.join(REPO, 'server', 'modules', 'deploy', 'scripts', 'prove_refusals_e2e.py')
sys.path.insert(0, HERE)
from refusals_fake_core import (  # noqa: E402
    LOGIN_PER_ADDRESS, LOGIN_WINDOW_S, MAX_RETRY_AFTER_SECONDS, PAIR_LIMIT,
)
sys.path.insert(0, os.path.join(REPO, 'server', 'modules', 'deploy', 'scripts'))
import prove_refusals_lib as proof_lib  # noqa: E402


def read_source(path):
    with open(path, 'r', encoding='utf-8') as handle:
        return handle.read()


def kotlin_int(path, pattern):
    match = re.search(pattern, read_source(path))
    return int(match.group(1).replace('_', '')) if match else None


class ConstantPins(unittest.TestCase):
    """Exact equality: every mirrored constant equals the source it mirrors."""

    def test_login_cap_and_retry_after_and_window_match_the_kotlin_source(self):
        self.assertEqual(LOGIN_PER_ADDRESS,
                         kotlin_int(LOGIN_ROUTE_SRC, r'LOGIN_PER_ADDRESS: Int = (\d+)'))
        self.assertEqual(MAX_RETRY_AFTER_SECONDS,
                         kotlin_int(ENFORCEMENT_SRC, r'MAX_RETRY_AFTER_SECONDS: Int = (\d+)'))
        window_ms = kotlin_int(COUNTER_SRC, r'WINDOW_MS: Long = (\d[\d_]*)')
        self.assertEqual(LOGIN_WINDOW_S, window_ms // 1000)

    def test_pair_limit_matches_the_signin_lock_threshold(self):
        # The pair row locks when its wrong count reaches PAIR_LIMIT (SigninAttemptStore.kt).
        match = re.search(r'PAIR_LIMIT: Long = (\d+)L\b', read_source(SIGNIN_SRC))
        self.assertIsNotNone(match, msg='the pair lock threshold is missing from the source')
        self.assertEqual(PAIR_LIMIT, int(match.group(1)))

    def test_the_exact_reader_reads_the_pair_limit_with_its_long_suffix(self):
        self.assertEqual(proof_lib._read_int_constant(SIGNIN_SRC, 'PAIR_LIMIT'), PAIR_LIMIT)

    def test_route_paths_appear_in_the_openapi_contract(self):
        contract = read_source(OPENAPI_SRC)
        script = read_source(SCRIPT_SRC)
        for name in ('SYNC_API_ROUTE', 'WHISPER_ROUTE', 'ADMIN_ROUTE'):
            match = re.search(name + r" = '([^']+)'", script)
            self.assertIsNotNone(match, msg='the script carries no %s' % name)
            self.assertIn(match.group(1), contract, msg='%s is not in the contract' % name)

    def test_internal_port_keys_appear_in_the_compose_file(self):
        compose = read_source(COMPOSE_SRC)
        lib = read_source(LIB_SRC)
        match = re.search(r'INTERNAL_PORT_KEYS = \((.*?)\)', lib, re.DOTALL)
        self.assertIsNotNone(match, msg='the lib carries no INTERNAL_PORT_KEYS')
        keys = re.findall(r"'([^']+)'", match.group(1))
        self.assertTrue(keys, msg='INTERNAL_PORT_KEYS is empty')
        for key in keys:
            self.assertIn(key, compose, msg='%s is not in the compose file' % key)


class ExactNameReader(unittest.TestCase):
    """The constant reader matches the exact declared name only."""

    def test_a_longer_sibling_name_does_not_satisfy_the_exact_name(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, 'AuthLoginRoute.kt')
            with open(path, 'w', encoding='utf-8') as handle:
                handle.write('internal const val LOGIN_PER_ADDRESS_X: Int = 5\n')
            self.assertIsNone(proof_lib._read_int_constant(path, 'LOGIN_PER_ADDRESS'))
            with open(path, 'w', encoding='utf-8') as handle:
                handle.write('internal const val LOGIN_PER_ADDRESS: Int = 20\n')
            self.assertEqual(proof_lib._read_int_constant(path, 'LOGIN_PER_ADDRESS'), 20)


if __name__ == '__main__':
    unittest.main()
