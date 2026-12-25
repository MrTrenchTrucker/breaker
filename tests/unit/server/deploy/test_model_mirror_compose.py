"""Pins for the model mirror: its compose service, the volume with the model copies, and its image recipe.

Every test READS files; nothing is built or run. The compose file is parsed with
tools/yaml_subset.py, as in test_compose.py, which holds the rules every service
shares; test_images.py holds the rules every recipe shares.

What is pinned:
- the mirror publishes no port, has no fixed address, no setting and no health
  check: nothing connects to it;
- it runs locked down: read-only root, a small /tmp without exec, no capability,
  no new privileges, memory without swap, a process limit, capped logs;
- a plain `up` starts it, and it restarts by itself;
- only the mirror writes the model volume; sync-api reads it, at the folder its
  setting names; no other service mounts it;
- the image creates the mount point for uid 10001, because a new named volume
  takes its owner from the folder in the image.

Each rule has a planted fault below that must turn that rule, by name, red.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p 'test_model_mirror_compose.py'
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

COMPOSE_REL = 'server/modules/deploy/docker-compose.yml'
RECIPE_REL = 'server/modules/deploy/images/model-mirror/Dockerfile'
MIRROR = 'model-mirror'
READER = 'sync-api'
VOLUME = 'breaker_models'
MODELS_DIR = '/var/lib/breaker/models'
READER_SETTING = 'BREAKER_SYNC_API_MODELS_DIR'
UID = '10001'

# Keys that would open a way in, name an address, or loosen the container. A plain list, so a
# new key of this kind is a decision somebody makes here.
FORBIDDEN = ('ports', 'expose', 'network_mode', 'environment', 'env_file', 'healthcheck',
             'profiles', 'cap_add', 'privileged', 'devices', 'user', 'pid', 'ipc', 'group_add')
FIXED = {
    'image': 'breaker/model-mirror:${BREAKER_IMAGE_TAG:?BREAKER_IMAGE_TAG is required}',
    'build': {'context': '../../..', 'dockerfile': RECIPE_REL},
    'restart': 'unless-stopped',
    'read_only': 'true',
    'cap_drop': ['ALL'],
    'security_opt': ['no-new-privileges:true'],
    'mem_limit': '512m',
    'memswap_limit': '512m',
    'pids_limit': '128',
    'logging': {'driver': 'json-file', 'options': {'max-size': '10m', 'max-file': '3'}},
}
TMP_FLAGS = {'size=64m', 'rw', 'nosuid', 'nodev', 'noexec'}


def read(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as handle:
        return handle.read()


def mounts(spec, volume):
    """The (target, mode) of each mount of the named volume; the mode is '' when none is written."""
    found = []
    for entry in spec.get('volumes') or []:
        parts = str(entry).split(':')
        if parts[0] == volume:
            found.append((parts[1], ':'.join(parts[2:])))
    return found


def compose_problems(text):
    """One line per broken rule; the first word names the rule."""
    doc = yaml_subset.loads(text, COMPOSE_REL)
    services = doc.get('services') or {}
    mirror = services.get(MIRROR)
    if not isinstance(mirror, dict):
        return ['service: %s is not in the compose file' % MIRROR]
    problems = ['forbidden: %s must not carry %s' % (MIRROR, key) for key in FORBIDDEN if key in mirror]
    problems += ['%s: is %r, must be %r' % (key, mirror.get(key), want)
                 for key, want in FIXED.items() if mirror.get(key) != want]
    if mirror.get('networks') != {'breaker': None}:
        problems.append('network: %s sits on breaker alone, with no fixed address; got %r'
                        % (MIRROR, mirror.get('networks')))
    tmpfs = mirror.get('tmpfs')
    path, _, flags = (tmpfs[0] if isinstance(tmpfs, list) and len(tmpfs) == 1 else '').partition(':')
    if path != '/tmp' or set(flags.split(',')) != TMP_FLAGS:
        problems.append('tmpfs: must be /tmp alone with %s; got %r' % (sorted(TMP_FLAGS), tmpfs))
    if mirror.get('volumes') != ['%s:%s' % (VOLUME, MODELS_DIR)]:
        problems.append('writer: %s mounts the model volume read-write and nothing else; got %r'
                        % (MIRROR, mirror.get('volumes')))
    if mounts(services.get(READER) or {}, VOLUME) != [(MODELS_DIR, 'ro')]:
        problems.append('reader: %s must mount the model volume once, read-only, at %s' % (READER, MODELS_DIR))
    if ((services.get(READER) or {}).get('environment') or {}).get(READER_SETTING) != MODELS_DIR:
        problems.append('setting: %s of %s must name the mount %s' % (READER_SETTING, READER, MODELS_DIR))
    for name, spec in services.items():
        if name not in (MIRROR, READER) and VOLUME in str((spec or {}).get('volumes')):
            problems.append('others: %s must not mount the model volume' % name)
    if VOLUME not in (doc.get('volumes') or {}) or doc['volumes'][VOLUME] is not None:
        problems.append('declared: %s must be a plain named volume of this stack' % VOLUME)
    return problems


def instructions(text):
    """(WORD, rest) of each Dockerfile instruction: comments dropped, continued lines joined."""
    kept = '\n'.join(line for line in text.splitlines() if not line.lstrip().startswith('#'))
    lines = [line.split(None, 1) for line in re.sub(r'\\\n', ' ', kept).splitlines() if line.strip()]
    return [(parts[0].upper(), ' '.join(parts[1].split()) if len(parts) > 1 else '') for parts in lines]


def recipe_problems(text):
    """One line per broken rule of the image recipe; the first word names the rule."""
    steps = instructions(text)
    words = [word for word, _ in steps]
    owned = 'mkdir -p %s && chown %s:%s %s' % (MODELS_DIR, UID, UID, MODELS_DIR)
    problems = []
    if ('RUN', owned) not in steps:
        problems.append('owner: one RUN must be exactly %r' % owned)
    if 'USER' not in words or ('RUN', owned) not in steps[:words.index('USER')]:
        problems.append('order: the mount point is made before USER, while the build is still root')
    if not any(word == 'RUN' and '--uid %s ' % UID in rest and rest.endswith(' breaker') for word, rest in steps):
        problems.append('account: the breaker account must have the uid %s that owns the volume' % UID)
    if [rest for word, rest in steps if word == 'USER'] != ['breaker']:
        problems.append('user: the last and only USER is breaker')
    if 'EXPOSE' in words or 'VOLUME' in words:
        problems.append('expose: no EXPOSE (nothing connects) and no VOLUME (compose names the one there is)')
    if 'curl' in ' '.join(rest for _, rest in steps):
        problems.append('curl: the image has no health check, so it carries no curl')
    return problems


class MirrorCompose(unittest.TestCase):

    def test_the_mirror_and_its_volume_keep_every_rule(self):
        self.assertEqual([], compose_problems(read(COMPOSE_REL)))

    def test_the_image_makes_the_mount_point_for_the_mirrors_user(self):
        self.assertTrue(os.path.isfile(os.path.join(ROOT, RECIPE_REL)), 'missing ' + RECIPE_REL)
        self.assertEqual([], recipe_problems(read(RECIPE_REL)))


class PlantedFaults(unittest.TestCase):
    """Break the REAL text in memory, one edit each; the named rule must report it."""

    def _red(self, rule, text, planted, problems):
        self.assertNotEqual(text, planted, 'the edit must change the text')
        found = problems(planted)
        self.assertIn(rule, [line.partition(':')[0] for line in found], found)

    def _service(self, name):
        """The compose text split around one service block."""
        text = read(COMPOSE_REL)
        block = re.search(r'(?ms)^  %s:\n.*?(?=^  \S|^\S)' % re.escape(name), text)
        self.assertIsNotNone(block, 'service %s is not in the compose file' % name)
        return text, block

    def _edited(self, name, old, new):
        text, block = self._service(name)
        self.assertEqual(1, block.group(0).count(old), 'the edit needs one place: %r' % old)
        return text, text[:block.start()] + block.group(0).replace(old, new) + text[block.end():]

    def test_each_loosened_line_of_the_mirror_is_reported(self):
        network = '    networks:\n      breaker:\n'
        for rule, old, new in (
                ('forbidden', network, network + '    ports:\n      - 8085:8085\n'),
                ('forbidden', network, network + '    environment:\n      A: b\n'),
                ('forbidden', network, network + '    profiles:\n      - training\n'),
                ('forbidden', network, network + '    cap_add:\n      - CHOWN\n'),
                ('network', network, network + '        ipv4_address: 10.20.30.16\n'),
                ('network', network, ''),
                ('read_only', '    read_only: true\n', ''),
                ('cap_drop', '      - ALL\n', '      - NET_RAW\n'),
                ('security_opt', 'no-new-privileges:true', 'no-new-privileges:false'),
                ('tmpfs', ',noexec', ''),
                ('mem_limit', '    mem_limit: 512m\n', ''),
                ('memswap_limit', 'memswap_limit: 512m', 'memswap_limit: 1g'),
                ('pids_limit', '    pids_limit: 128\n', ''),
                ('logging', '        max-file: "3"\n', ''),
                ('restart', 'unless-stopped', '"no"'),
                ('image', 'breaker/model-mirror:', 'breaker/mirror:'),
                ('build', 'images/model-mirror/', 'images/sync-api/'),
                ('writer', VOLUME + ':' + MODELS_DIR, VOLUME + ':' + MODELS_DIR + ':ro')):
            with self.subTest(rule=rule, new=new):
                self._red(rule, *self._edited(MIRROR, old, new), problems=compose_problems)

    def test_each_wrong_use_of_the_volume_elsewhere_is_reported(self):
        reader = '      - %s:%s:ro\n' % (VOLUME, MODELS_DIR)
        for rule, name, old, new in (
                ('reader', READER, reader, reader.replace(':ro', '')),
                ('reader', READER, reader, ''),
                ('setting', READER, '%s: %s' % (READER_SETTING, MODELS_DIR), READER_SETTING + ': /srv/models'),
                ('others', 'web-fe', '    volumes:\n', '    volumes:\n' + reader)):
            with self.subTest(rule=rule, service=name, new=new):
                self._red(rule, *self._edited(name, old, new), problems=compose_problems)
        text = read(COMPOSE_REL)
        self._red('declared', text, text.replace('\n  %s:\n' % VOLUME, '\n'), compose_problems)
        self._red('service', text, text.replace('  %s:\n' % MIRROR, '  mirror:\n'), compose_problems)

    def test_each_wrong_line_of_the_recipe_is_reported(self):
        text = read(RECIPE_REL)
        owned = 'chown 10001:10001 ' + MODELS_DIR
        for rule, old, new in (
                ('owner', owned, 'true'),
                ('owner', owned, 'chown 0:0 ' + MODELS_DIR),
                ('order', '\nUSER breaker\n', '\n'),
                ('account', '--uid 10001', '--uid 10002'),
                ('user', '\nUSER breaker\n', '\nUSER breaker\nUSER root\n'),
                ('expose', '\nUSER breaker\n', '\nEXPOSE 8085\nUSER breaker\n'),
                ('curl', '\nUSER breaker\n', '\nRUN apt-get install -y curl\nUSER breaker\n')):
            with self.subTest(rule=rule, new=new):
                self.assertEqual(1, text.count(old), 'the edit needs one place: %r' % old)
                self._red(rule, text, text.replace(old, new), recipe_problems)
        moved = text.replace('\nUSER breaker\n', '\n').replace('\nFROM ', '\nUSER breaker\nFROM ', 1)
        self._red('order', text, moved, recipe_problems)


if __name__ == '__main__':
    unittest.main()
