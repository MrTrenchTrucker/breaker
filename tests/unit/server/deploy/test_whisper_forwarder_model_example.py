"""Pins for BREAKER_WHISPER_FORWARDER_MODEL in the deploy stack and in docs/06.

The compose file lists the setting bare, in the whisper-server service only, so
compose passes it only when the env file sets it. The env example names it on
commented lines only: every uncommented name of the example is a required one,
and an installation that has no such line would refuse to start. An env file that
exists never gets a new line of the example, so docs/06 has to name the setting,
its default and the step that applies it. Each check also runs on samples with one
edit. Nothing is built or run.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_whisper_forwarder_model_example.py'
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
DOC_REL = 'docs/06-sideload-and-install.md'
CONFIG_REL = ('server/modules/whisper-server/src/main/kotlin/dev/breaker/'
              'server/whisper/config/WhisperConfig.kt')
NAME = 'BREAKER_WHISPER_FORWARDER_MODEL'
DEFAULT = 'whisper-1'
BARE_LINE = '      %s:\n' % NAME
WEB_FE_LINE = '      BREAKER_WEB_FE_PORT: ${BREAKER_WEB_FE_PORT:?BREAKER_WEB_FE_PORT is required}\n'
EXAMPLE_LINE = '# %s=%s' % (NAME, DEFAULT)
RANGE_WORDS = '1 to 128 printable ASCII characters; %s when unset.' % DEFAULT


def read_text(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as handle:
        return handle.read()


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


def example_problem(text):
    """One line with the default, commented, under a comment that ends with the range and the default."""
    lines = text.splitlines()
    if any(re.match(r'\s*(export\s+)?%s\s*=' % NAME, line) for line in lines):
        return '%s must never be uncommented in the env example' % NAME
    found = [index for index, line in enumerate(lines) if re.match(r'\s*#\s*%s\s*=' % NAME, line)]
    if len(found) != 1:
        return 'the env example must carry one commented line for %s (found %d)' % (NAME, len(found))
    if lines[found[0]] != EXAMPLE_LINE:
        return 'the commented line must hold the default: %s' % EXAMPLE_LINE
    if not lines[found[0] - 1].endswith(RANGE_WORDS):
        return 'the comment above %s must end with %r' % (NAME, RANGE_WORDS)
    return None


def doc_problem(text):
    """One point of the list names the setting, its default, the file and the command that applies it."""
    points = [point for point in re.split(r'\n(?=\s*- )', text) if NAME in point]
    if len(points) != 1:
        return 'docs/06 must name %s in one point (found %d)' % (NAME, len(points))
    for wanted in ('`%s`' % DEFAULT, '`%s`' % NAME, '`stack.env`', '`update.sh --remote <git URL>`'):
        if wanted not in points[0]:
            return 'the point of docs/06 about %s must name %s' % (NAME, wanted)
    return None


class WhisperForwarderModelExample(unittest.TestCase):

    def changed(self, text, present, broken):
        self.assertEqual(text.count(present), 1, 'the sample edit needs %r once' % present)
        return text.replace(present, broken)

    def test_compose_lists_the_setting_bare_in_whisper_server_only(self):
        self.assertIsNone(compose_problem(read_text(COMPOSE_REL)))

    def test_a_value_a_missing_line_and_a_second_service_are_rejected(self):
        text = read_text(COMPOSE_REL)
        self.assertIn('written bare', compose_problem(
            self.changed(text, BARE_LINE, '      %s: ${%s:-%s}\n' % (NAME, NAME, DEFAULT))))
        self.assertIn('service only', compose_problem(self.changed(text, BARE_LINE, '')))
        self.assertIn('service only', compose_problem(
            self.changed(text, WEB_FE_LINE, WEB_FE_LINE + BARE_LINE)))

    def test_the_example_line_is_the_commented_default_under_its_range(self):
        self.assertIsNone(example_problem(read_text(ENV_EXAMPLE_REL)))

    def test_an_uncommented_a_missing_and_a_misstated_example_are_rejected(self):
        text = read_text(ENV_EXAMPLE_REL)
        line = EXAMPLE_LINE + '\n'
        self.assertIn('never be uncommented', example_problem(self.changed(text, line, line[2:])))
        self.assertIn('never be uncommented', example_problem(self.changed(text, line, line + NAME + '=\n')))
        self.assertIn('one commented line', example_problem(self.changed(text, line, '')))
        self.assertIn('hold the default', example_problem(self.changed(text, line, '# %s=base\n' % NAME)))
        self.assertIn('must end with', example_problem(self.changed(text, RANGE_WORDS, 'any text.')))

    def test_docs_06_names_the_setting_its_default_and_how_it_is_applied(self):
        self.assertIsNone(doc_problem(read_text(DOC_REL)))

    def test_a_doc_without_the_setting_or_without_a_part_is_rejected(self):
        text = read_text(DOC_REL)
        self.assertIn('in one point', doc_problem(text.replace(NAME, 'the model setting')))
        point = [part for part in re.split(r'\n(?=\s*- )', text) if NAME in part][0]
        for wanted in ('`%s`' % DEFAULT, '`stack.env`', '`update.sh --remote <git URL>`'):
            with self.subTest(removed=wanted):
                self.assertIn('must name', doc_problem(self.changed(text, point, point.replace(wanted, 'it'))))

    def test_the_server_reads_the_name_and_has_the_same_default(self):
        source = read_text(CONFIG_REL)
        self.assertIn('"%s"' % NAME, source)
        self.assertIn('"%s"' % DEFAULT, source)


if __name__ == '__main__':
    unittest.main()
