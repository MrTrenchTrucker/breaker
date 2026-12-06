"""Pins for the training overlay, server/modules/deploy/docker-compose.training.yml.

The overlay is added to the stack only with BREAKER_TRAINING=on (the scripts
pass it as a second -f; see test_deploy_common.py for the switch). These tests
READ the file; nothing is built or run. It is parsed with tools/yaml_subset.py,
like the base compose file. Each guard has a firing control that changes the
REAL text once and requires the guard's own message.

The guards: exactly the training and proxy services; the proxy gets only the
one upstream line; training builds its own image at the release tag, restarts,
publishes no port, has no profile, is hardened (cap_drop ALL and
no-new-privileges), sits at its fixed address, has a /health check, keeps its
data in a named volume, and reads the service key from the read-only key file
(no key value in its environment); every required name is in the env example.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_training_overlay.py'
"""
import os
import re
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

OVERLAY_REL = 'server/modules/deploy/docker-compose.training.yml'
ENV_EXAMPLE_REL = 'server/modules/deploy/.env.example'

ADDRESS_VAR = 'BREAKER_TRAINING_ADDRESS'
PORT_VAR = 'BREAKER_TRAINING_PORT'
KEY_HOST_VAR = 'BREAKER_SYNC_API_SERVICE_KEY_HOST'
KEY_PATH = '/run/breaker/keys/sync-api-service-key'
KEY_FILE_VAR = 'BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE'
DATA_VOLUME = 'breaker_training_data'
DATA_DIR = '/var/lib/breaker/training'
DOCKERFILE = 'server/modules/deploy/images/training/Dockerfile'

SECRET_NAME_RE = re.compile(r'(?i)(KEY|TOKEN|PASSWORD|SECRET)')
REQUIRED_RE = re.compile(r'\$\{([A-Z][A-Z0-9_]*):\?')


def required(name):
    return '${%s:?%s is required}' % (name, name)


def read_text(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as handle:
        return handle.read()


def parse(text):
    return yaml_subset.loads(text, OVERLAY_REL)


def _training(doc):
    return ((doc.get('services') or {}).get('training')) or {}


def services_problem(doc):
    names = sorted((doc.get('services') or {}).keys())
    if names != ['proxy', 'training']:
        return "the overlay must declare exactly the training and proxy services, not %s" % names
    return None


def proxy_problem(doc):
    proxy = (doc.get('services') or {}).get('proxy') or {}
    if sorted(proxy.keys()) != ['environment']:
        return "the overlay may only add environment to proxy, not %s" % sorted(proxy.keys())
    env = proxy.get('environment') or {}
    want = {'BREAKER_PROXY_TRAINING_UPSTREAM': required(ADDRESS_VAR) + ':' + required(PORT_VAR)}
    if env != want:
        return "proxy's environment must be exactly %s" % want
    return None


def image_problem(doc):
    spec = _training(doc)
    build = spec.get('build') or {}
    if build.get('context') != '../../..' or build.get('dockerfile') != DOCKERFILE:
        return "training must build from the repo root with %s" % DOCKERFILE
    if spec.get('image') != 'breaker/training:' + required('BREAKER_IMAGE_TAG'):
        return "training's image must be breaker/training at the release tag"
    if spec.get('restart') != 'unless-stopped':
        return "training must restart unless-stopped"
    return None


def exposure_problem(doc):
    spec = _training(doc)
    if 'ports' in spec:
        return "training publishes no port: the proxy reaches it on the network"
    if 'profiles' in spec:
        return "training carries no profile: the overlay itself is the switch"
    nets = spec.get('networks') or {}
    if (nets.get('breaker') or {}).get('ipv4_address') != required(ADDRESS_VAR):
        return "training must sit at %s on the breaker network" % required(ADDRESS_VAR)
    return None


def hardening_problem(doc):
    spec = _training(doc)
    if spec.get('cap_drop') != ['ALL']:
        return "training must drop every capability (cap_drop: ALL)"
    if 'no-new-privileges:true' not in (spec.get('security_opt') or []):
        return "training must run with no-new-privileges"
    return None


def health_problem(doc):
    test = ((_training(doc).get('healthcheck') or {}).get('test')) or []
    want = 'http://%s:%s/health' % (required(ADDRESS_VAR), required(PORT_VAR))
    if test[:3] != ['CMD', 'curl', '-fsS'] or test[-1:] != [want]:
        return "training's health check must curl %s" % want
    return None


def data_problem(doc):
    spec = _training(doc)
    if DATA_VOLUME not in (doc.get('volumes') or {}):
        return "the overlay must declare the named volume %s" % DATA_VOLUME
    if '%s:%s' % (DATA_VOLUME, DATA_DIR) not in (spec.get('volumes') or []):
        return "training must keep its data in %s at %s" % (DATA_VOLUME, DATA_DIR)
    env = spec.get('environment') or {}
    for name in ('BREAKER_TRAINING_DB', 'BREAKER_TRAINING_WORK_DIR'):
        if not str(env.get(name, '')).startswith(DATA_DIR + '/'):
            return "%s must be inside %s, on the named volume" % (name, DATA_DIR)
    return None


def key_problem(doc):
    spec = _training(doc)
    env = spec.get('environment') or {}
    if env.get(KEY_FILE_VAR) != KEY_PATH:
        return "training must read the service key from the file: %s=%s" % (KEY_FILE_VAR, KEY_PATH)
    for name in env:
        if SECRET_NAME_RE.search(name) and name != KEY_FILE_VAR:
            return "training's environment must carry no key value: %s" % name
    mount = '%s:%s:ro' % (required(KEY_HOST_VAR), KEY_PATH)
    if mount not in (spec.get('volumes') or []):
        return "training must mount the key file read-only: %s" % mount
    return None


def example_problem(overlay_text, example_text):
    """Every required name of the overlay is in the env example, commented or not."""
    code = '\n'.join(line for line in overlay_text.splitlines()
                     if not line.lstrip().startswith('#'))
    for name in sorted(set(REQUIRED_RE.findall(code))):
        if not re.search(r'^(# )?%s=' % re.escape(name), example_text, re.MULTILINE):
            return "the env example has no line for %s, which the training overlay requires" % name
    return None


DOC_GUARDS = (services_problem, proxy_problem, image_problem, exposure_problem,
              hardening_problem, health_problem, data_problem, key_problem)


class OverlayPins(unittest.TestCase):

    def setUp(self):
        self.text = read_text(OVERLAY_REL)
        self.doc = parse(self.text)

    def test_every_guard_passes(self):
        for guard in DOC_GUARDS:
            with self.subTest(guard=guard.__name__):
                self.assertIsNone(guard(self.doc))

    def test_every_required_name_is_in_the_env_example(self):
        self.assertIsNone(example_problem(self.text, read_text(ENV_EXAMPLE_REL)))


class FiringControls(unittest.TestCase):

    def setUp(self):
        self.text = read_text(OVERLAY_REL)

    def _fires(self, guard, old, new, expected):
        self.assertIn(old, self.text, "the control's anchor is gone from the overlay")
        changed = self.text.replace(old, new, 1)
        self.assertNotEqual(changed, self.text)
        problem = guard(parse(changed))
        self.assertIsNotNone(problem, "%s did not fire" % guard.__name__)
        self.assertIn(expected, problem)

    def test_a_third_service_fires(self):
        self._fires(services_problem, '\n  proxy:\n', '\n  extra:\n    image: x\n  proxy:\n',
                    'exactly the training and proxy services')

    def test_a_proxy_port_fires(self):
        self._fires(proxy_problem, '  proxy:\n    environment:\n',
                    '  proxy:\n    ports:\n      - 1:1\n    environment:\n',
                    'only add environment to proxy')

    def test_a_wrong_upstream_fires(self):
        self._fires(proxy_problem,
                    'BREAKER_PROXY_TRAINING_UPSTREAM: ${BREAKER_TRAINING_ADDRESS',
                    'BREAKER_PROXY_TRAINING_UPSTREAM: ${BREAKER_WHISPER_ADDRESS',
                    "proxy's environment must be exactly")

    def test_a_latest_image_fires(self):
        self._fires(image_problem,
                    'image: breaker/training:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}',
                    'image: breaker/training:latest', 'at the release tag')

    def test_a_published_port_fires(self):
        self._fires(exposure_problem, '    healthcheck:\n',
                    '    ports:\n      - 9000:9000\n    healthcheck:\n', 'publishes no port')

    def test_a_profile_fires(self):
        self._fires(exposure_problem, '    healthcheck:\n',
                    '    profiles:\n      - training\n    healthcheck:\n', 'carries no profile')

    def test_a_dropped_cap_drop_fires(self):
        self._fires(hardening_problem, '    cap_drop:\n      - ALL\n', '', 'cap_drop: ALL')

    def test_a_wrong_health_url_fires(self):
        self._fires(health_problem, '/health\n      interval', '/ready\n      interval',
                    'health check must curl')

    def test_a_data_dir_off_the_volume_fires(self):
        self._fires(data_problem, 'BREAKER_TRAINING_WORK_DIR: /var/lib/breaker/training/work',
                    'BREAKER_TRAINING_WORK_DIR: /tmp/work', 'on the named volume')

    def test_a_key_value_in_the_environment_fires(self):
        self._fires(key_problem,
                    '      BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE: /run/breaker/keys/sync-api-service-key\n',
                    '      BREAKER_TRAINING_SYNC_API_SERVICE_KEY_FILE: /run/breaker/keys/sync-api-service-key\n'
                    '      BREAKER_TRAINING_SYNC_API_SERVICE_KEY: ${BREAKER_WHISPER_SYNC_API_SERVICE_KEY:?x}\n',
                    'no key value')

    def test_a_writable_key_mount_fires(self):
        self._fires(key_problem, ':/run/breaker/keys/sync-api-service-key:ro',
                    ':/run/breaker/keys/sync-api-service-key', 'read-only')

    def test_a_name_missing_from_the_env_example_fires(self):
        example = read_text(ENV_EXAMPLE_REL)
        changed = re.sub(r'^# BREAKER_TRAINING_PORT=.*\n', '', example, flags=re.MULTILINE)
        self.assertNotEqual(changed, example)
        problem = example_problem(self.text, changed)
        self.assertIsNotNone(problem)
        self.assertIn('no line for BREAKER_TRAINING_PORT', problem)


if __name__ == '__main__':
    unittest.main()
