"""Pins for the signer image recipe, images/apk-signer/ (tools only, no service).

Text checks: nothing is built here.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_apk_signer_recipe.py
"""
import os
import re
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, '..', '..', '..', '..'))
IMAGES = os.path.join(ROOT, 'server', 'modules', 'deploy', 'images')


def instructions(*parts):
    """The recipe's instructions, comments dropped and continued lines joined."""
    with open(os.path.join(IMAGES, *parts), encoding='ascii') as fh:
        lines = [ln for ln in fh.read().split('\n') if ln.strip() and not ln.lstrip().startswith('#')]
    return [' '.join(ln.split()) for ln in '\n'.join(lines).replace('\\\n', ' ').split('\n')]


class ApkSignerRecipeTest(unittest.TestCase):
    def setUp(self):
        self.steps = instructions('apk-signer', 'Dockerfile')

    def test_the_base_is_the_pinned_debian_of_the_other_recipes(self):
        base = [s for s in instructions('web-fe', 'Dockerfile') if s.startswith('FROM ')]
        self.assertRegex(base[0], r'^FROM debian:trixie-slim@sha256:[0-9a-f]{64}$')
        self.assertEqual([s for s in self.steps if s.startswith('FROM ')], base)

    def test_the_tools_come_from_the_distribution_in_one_layer(self):
        layers = [s for s in self.steps if 'apt-get' in s]
        self.assertEqual(len(layers), 1)
        found = re.search(r'apt-get install -y --no-install-recommends ([^&]+)$', layers[0])
        self.assertEqual(sorted(found.group(1).split()), ['apksigner', 'default-jre-headless', 'zipalign'])

    def test_the_build_fails_when_a_tool_is_not_where_the_scripts_look(self):
        checks = [s for s in self.steps if s.startswith('RUN test -x /usr/bin/apksigner')]
        self.assertEqual(checks, ['RUN test -x /usr/bin/apksigner && command -v zipalign && command -v keytool'])

    def test_nothing_is_copied_fetched_or_set_as_an_entrypoint(self):
        words = [s.split(' ')[0] for s in self.steps]
        self.assertEqual(sorted(set(words)), ['FROM', 'RUN', 'USER'])
        self.assertNotRegex(' '.join(self.steps), r'curl|wget|https?:|sdkmanager|android-sdk')

    def test_the_last_step_leaves_root(self):
        self.assertEqual(self.steps[-1], 'USER breaker')

    def test_the_build_context_is_empty(self):
        self.assertEqual(instructions('apk-signer', 'Dockerfile.dockerignore'), ['*'])


if __name__ == '__main__':
    unittest.main()
