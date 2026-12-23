"""Pins for whisper-server's upload and queue caps in the deploy env example.

Each cap is one commented line whose value is the server's default, directly
under a comment that states the range and the default. The numbers are read from
WhisperConfig.kt. Nothing is built or run.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_whisper_caps_example.py'
"""
import os
import re
import unittest

ROOT = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..',
))
ENV_EXAMPLE_REL = 'server/modules/deploy/.env.example'
CONFIG_REL = ('server/modules/whisper-server/src/main/kotlin/dev/breaker/'
              'server/whisper/config/WhisperConfig.kt')

# name: (default constant, minimum constant, maximum constant) of WhisperConfig.kt
CAPS = {
    'BREAKER_WHISPER_MAX_BODY_BYTES': (
        'DEFAULT_MAX_REQUEST_BODY_BYTES', 'MIN_MAX_REQUEST_BODY_BYTES', 'MAX_MAX_REQUEST_BODY_BYTES'),
    'BREAKER_WHISPER_MAX_QUEUED_JOBS': (
        'DEFAULT_MAX_QUEUED_JOBS', 'MIN_MAX_QUEUED_JOBS', 'MAX_MAX_QUEUED_JOBS'),
    'BREAKER_WHISPER_MAX_QUEUED_JOBS_PER_ACCOUNT': (
        'DEFAULT_MAX_QUEUED_JOBS_PER_ACCOUNT', 'MIN_MAX_QUEUED_JOBS', 'MAX_MAX_QUEUED_JOBS'),
}


def read_text(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as handle:
        return handle.read()


def constant(source, name):
    """The value of a Kotlin Int constant written as a number or a product of numbers."""
    found = re.search(r'const val %s = ([0-9_ *]+)$' % name, source, re.MULTILINE)
    if found is None:
        raise AssertionError('WhisperConfig.kt has no constant %s' % name)
    value = 1
    for factor in found.group(1).split('*'):
        value *= int(factor.strip().replace('_', ''))
    return value


def cap_problem(text, source, name):
    default, low, high = (constant(source, key) for key in CAPS[name])
    lines = text.splitlines()
    found = [index for index, line in enumerate(lines)
             if re.match(r'\s*#?\s*%s\s*=' % name, line)]
    if len(found) != 1:
        return 'the env example must carry one line for %s (found %d)' % (name, len(found))
    index = found[0]
    if lines[index] != '# %s=%d' % (name, default):
        return '%s must be a commented line with the default %d' % (name, default)
    words = '%d to %d; %d when unset.' % (low, high, default)
    if not lines[index - 1].startswith('# ') or not lines[index - 1].endswith(words):
        return 'the comment above %s must end with %r' % (name, words)
    return None


class WhisperCapsExample(unittest.TestCase):

    def setUp(self):
        self.text = read_text(ENV_EXAMPLE_REL)
        self.source = read_text(CONFIG_REL)

    def test_each_cap_is_a_commented_default_under_its_range(self):
        for name in CAPS:
            with self.subTest(name=name):
                self.assertIsNone(cap_problem(self.text, self.source, name))

    def test_the_server_reads_each_name(self):
        for name in CAPS:
            self.assertIn('"%s"' % name, self.source)

    def test_a_wrong_line_is_rejected(self):
        name = 'BREAKER_WHISPER_MAX_QUEUED_JOBS'
        line = '# %s=200\n' % name
        self.assertEqual(self.text.count(line), 1)
        for changed in ('', line[2:], line.replace('200', '201')):
            sample = self.text.replace(line, changed, 1)
            self.assertIsNotNone(cap_problem(sample, self.source, name), changed)

    def test_a_default_that_moves_in_the_server_is_seen(self):
        changed = self.source.replace('DEFAULT_MAX_QUEUED_JOBS = 200', 'DEFAULT_MAX_QUEUED_JOBS = 100', 1)
        self.assertNotEqual(changed, self.source)
        self.assertIsNotNone(cap_problem(self.text, changed, 'BREAKER_WHISPER_MAX_QUEUED_JOBS'))


if __name__ == '__main__':
    unittest.main()
