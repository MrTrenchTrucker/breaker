"""Pins for BREAKER_WHISPER_FORWARD_TIMEOUT_S in the deploy stack.

The compose file lists the setting bare, in the whisper-server service only, so
compose passes it only when the env file sets it. The env example carries one
commented line whose value is the server's default, under a comment that states
the range and the default. The numbers are read from WhisperConfig.kt. Each
check also runs on samples with one edit. Nothing is built or run.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_whisper_forward_timeout_example.py'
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
ENV_EXAMPLE_REL = 'server/modules/deploy/.env.example'
CONFIG_REL = ('server/modules/whisper-server/src/main/kotlin/dev/breaker/'
              'server/whisper/config/WhisperConfig.kt')
NAME = 'BREAKER_WHISPER_FORWARD_TIMEOUT_S'
BARE_LINE = '      %s:\n' % NAME
WEB_FE_LINE = '      BREAKER_WEB_FE_PORT: ${BREAKER_WEB_FE_PORT:?BREAKER_WEB_FE_PORT is required}\n'


def read_text(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as handle:
        return handle.read()


def constant(source, name):
    """The value of a Kotlin Int constant written as one number."""
    found = re.search(r'const val %s = ([0-9_]+)$' % name, source, re.MULTILINE)
    if found is None:
        raise AssertionError('WhisperConfig.kt has no constant %s' % name)
    return int(found.group(1).replace('_', ''))


def compose_problem(text):
    """The name is listed in the whisper-server service only, and written with no value."""
    services = yaml_subset.loads(text, COMPOSE_REL)['services']
    owners = sorted(service for service, spec in services.items()
                    if NAME in (spec.get('environment') or {}))
    if owners != ['whisper-server']:
        return '%s must be listed in the whisper-server service only (found in %r)' % (NAME, owners)
    if services['whisper-server']['environment'][NAME] is not None:
        return '%s must be written bare, with no value' % NAME
    return None


def example_problem(text, source):
    """One commented line with the server's default, under a comment that ends with the range and the default."""
    default, low, high = (constant(source, key % 'FORWARD_TIMEOUT_SECONDS')
                          for key in ('DEFAULT_%s', 'MIN_%s', 'MAX_%s'))
    lines = text.splitlines()
    found = [index for index, line in enumerate(lines) if re.match(r'\s*#?\s*%s\s*=' % NAME, line)]
    if len(found) != 1:
        return 'the env example must carry one line for %s (found %d)' % (NAME, len(found))
    index = found[0]
    if lines[index] != '# %s=%d' % (NAME, default):
        return '%s must be a commented line with the default %d' % (NAME, default)
    words = '%d to %d; %d when unset.' % (low, high, default)
    if not lines[index - 1].startswith('# ') or not lines[index - 1].endswith(words):
        return 'the comment above %s must end with %r' % (NAME, words)
    return None


class WhisperForwardTimeoutExample(unittest.TestCase):

    def changed(self, text, present, broken):
        self.assertEqual(text.count(present), 1, 'the sample edit needs %r once' % present)
        return text.replace(present, broken)

    def test_compose_lists_the_setting_bare_in_whisper_server_only(self):
        self.assertIsNone(compose_problem(read_text(COMPOSE_REL)))

    def test_a_value_a_missing_line_and_a_second_service_are_rejected(self):
        text = read_text(COMPOSE_REL)
        self.assertIn('written bare', compose_problem(
            self.changed(text, BARE_LINE, '      %s: ${%s:-300}\n' % (NAME, NAME))))
        self.assertIn('service only', compose_problem(self.changed(text, BARE_LINE, '')))
        self.assertIn('service only', compose_problem(
            self.changed(text, WEB_FE_LINE, WEB_FE_LINE + BARE_LINE)))

    def test_the_example_line_is_the_commented_default_under_its_range(self):
        self.assertIsNone(example_problem(read_text(ENV_EXAMPLE_REL), read_text(CONFIG_REL)))

    def test_a_missing_uncommented_or_misstated_example_is_rejected(self):
        text, source = read_text(ENV_EXAMPLE_REL), read_text(CONFIG_REL)
        line = '# %s=300\n' % NAME
        self.assertIn('one line', example_problem(self.changed(text, line, ''), source))
        self.assertIn('commented line', example_problem(self.changed(text, line, line[2:]), source))
        self.assertIn('commented line', example_problem(self.changed(text, line, '# %s=60\n' % NAME), source))
        self.assertIn('must end with', example_problem(
            self.changed(text, '10 to 3600; 300 when unset.', '1 to 3600; 300 when unset.'), source))

    def test_a_number_that_moves_in_the_server_is_seen(self):
        text, source = read_text(ENV_EXAMPLE_REL), read_text(CONFIG_REL)
        for present, broken in (
                ('DEFAULT_FORWARD_TIMEOUT_SECONDS = 300', 'DEFAULT_FORWARD_TIMEOUT_SECONDS = 60'),
                ('MIN_FORWARD_TIMEOUT_SECONDS = 10', 'MIN_FORWARD_TIMEOUT_SECONDS = 1'),
                ('MAX_FORWARD_TIMEOUT_SECONDS = 3_600', 'MAX_FORWARD_TIMEOUT_SECONDS = 600')):
            with self.subTest(present=present):
                self.assertIsNotNone(example_problem(text, self.changed(source, present, broken)))

    def test_the_server_reads_the_name(self):
        self.assertIn('"%s"' % NAME, read_text(CONFIG_REL))


if __name__ == '__main__':
    unittest.main()
