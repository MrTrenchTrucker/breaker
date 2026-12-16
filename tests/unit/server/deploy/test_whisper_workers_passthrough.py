"""Pins for the BREAKER_WHISPER_WORKERS passthrough in the deploy stack.

The compose file lists the setting bare, in the whisper-server service only, so
compose passes it only when the env file sets it. The env example carries one
commented example line right after the word-timestamps pair, and the comment
above it states the range and the default. The name is never a required name.
Each check reads the real files, or a sample text built from them with one
edit. Nothing is built or run, and no container command runs.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_whisper_workers_passthrough.py'
"""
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
ENV_EXAMPLE_REL = 'server/modules/deploy/.env.example'
COMMON_REL = 'server/modules/deploy/scripts/deploy-common.sh'
CONFIG_REL = ('server/modules/whisper-server/src/main/kotlin/dev/breaker/'
              'server/whisper/config/WhisperConfig.kt')

NAME = 'BREAKER_WHISPER_WORKERS'
BARE_LINE = '      %s:' % NAME
WORD_TIMESTAMPS_LINE = '      BREAKER_WHISPER_WORD_TIMESTAMPS:'
WEB_FE_LINE = '      BREAKER_WEB_FE_PORT: ${BREAKER_WEB_FE_PORT:?BREAKER_WEB_FE_PORT is required}'
EXAMPLE_ANCHOR = '# BREAKER_WHISPER_WORD_TIMESTAMPS=false'
EXAMPLE_COMMENT = '# Jobs transcribed at once, 1 to 16; 1 is the default when unset.'
EXAMPLE_LINE = '# %s=1' % NAME
GOOD_BLOCK = EXAMPLE_COMMENT + '\n' + EXAMPLE_LINE + '\n'


def read_text(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as handle:
        return handle.read()


def compose_text_problem(text):
    """The name is exactly one line of the compose file, the bare form, after the word-timestamps line."""
    lines = text.splitlines()
    found = [line for line in lines if NAME in line]
    if found != [BARE_LINE]:
        return ('compose must carry %s as one bare line %r and no other line with the name (found %r)'
                % (NAME, BARE_LINE, found))
    if lines.index(BARE_LINE) < lines.index(WORD_TIMESTAMPS_LINE):
        return '%s must come after BREAKER_WHISPER_WORD_TIMESTAMPS in compose' % NAME
    return None


def compose_service_problem(doc):
    """The name is listed in the whisper-server service only, and written with no value."""
    services = doc.get('services') or {}
    owners = sorted(name for name, spec in services.items()
                    if isinstance(spec, dict) and NAME in (spec.get('environment') or {}))
    if owners != ['whisper-server']:
        return '%s must be listed in the whisper-server service only (found in %r)' % (NAME, owners)
    if services['whisper-server']['environment'][NAME] is not None:
        return '%s must be written bare, with no value' % NAME
    return None


def example_problem(text):
    """One commented example line, right after the word-timestamps pair, under a comment that says 1 to 16 and the default."""
    if re.search(r'^\s*%s\s*=' % NAME, text, re.MULTILINE):
        return '%s must stay a commented line in the env example, never an uncommented one' % NAME
    lines = text.splitlines()
    found = [line for line in lines if NAME in line]
    if found != [EXAMPLE_LINE]:
        return ('the env example must carry exactly one line %r for %s (found %r)'
                % (EXAMPLE_LINE, NAME, found))
    anchor = lines.index(EXAMPLE_ANCHOR)
    pair = lines[anchor + 1:anchor + 3]
    if (len(pair) != 2 or pair[1] != EXAMPLE_LINE or not pair[0].startswith('#')
            or '1 to 16' not in pair[0] or 'the default' not in pair[0]):
        return ('%s must sit right after the word-timestamps pair, under a comment that says '
                '1 to 16 and the default' % NAME)
    return None


def config_range_problem(source):
    """WhisperConfig.kt reads the range the example states, under the name the example uses."""
    if not re.search(r'private const val MIN_WORKERS = 1\b', source):
        return 'WhisperConfig.kt must read the minimum of 1 for %s' % NAME
    if not re.search(r'private const val MAX_WORKERS = 16\b', source):
        return 'WhisperConfig.kt must read the maximum of 16 for %s' % NAME
    if '"%s"' % NAME not in source:
        return 'WhisperConfig.kt does not read %s' % NAME
    return None


def without_name_lines(text, also=()):
    """The text with every line that names the setting (and the lines in `also`) removed."""
    return ''.join(line + '\n' for line in text.splitlines()
                   if NAME not in line and line not in also)


def compose_sample(bare_line=None, web_fe_line=None):
    """The real compose text with every line naming the setting removed, then the given lines put back."""
    text = without_name_lines(read_text(COMPOSE_REL))
    if bare_line is not None:
        text = text.replace(WORD_TIMESTAMPS_LINE + '\n',
                            WORD_TIMESTAMPS_LINE + '\n' + bare_line + '\n', 1)
    if web_fe_line is not None:
        text = text.replace(WEB_FE_LINE + '\n', WEB_FE_LINE + '\n' + web_fe_line + '\n', 1)
    return text


def example_sample(block, at_end=False):
    """The real env example with the name's lines removed, then `block` put back after the word-timestamps line."""
    text = without_name_lines(read_text(ENV_EXAMPLE_REL), also=(EXAMPLE_COMMENT,))
    if at_end:
        return text + block
    return text.replace(EXAMPLE_ANCHOR + '\n', EXAMPLE_ANCHOR + '\n' + block, 1)


def required_names_result():
    """deploy-common.sh's own required-name list for the real compose file (sourced, nothing run)."""
    return subprocess.run(
        ['sh', '-c', '. "$1" && deploy_required_names "$2"', 'sh',
         os.path.join(ROOT, COMMON_REL), os.path.join(ROOT, COMPOSE_REL)],
        capture_output=True, text=True, timeout=30)


class WhisperWorkersPassthrough(unittest.TestCase):

    def test_compose_lists_the_setting_bare_in_whisper_server_only(self):
        text = read_text(COMPOSE_REL)
        self.assertIsNone(compose_text_problem(text))
        self.assertIsNone(compose_service_problem(yaml_subset.loads(text, COMPOSE_REL)))

    def test_the_good_compose_sample_is_accepted(self):
        text = compose_sample(BARE_LINE)
        self.assertIsNone(compose_text_problem(text))
        self.assertIsNone(compose_service_problem(yaml_subset.loads(text, COMPOSE_REL)))

    def test_a_defaulted_or_quoted_value_in_compose_is_rejected(self):
        for value in ('${%s:-1}' % NAME, '"1"'):
            text = compose_sample('      %s: %s' % (NAME, value))
            self.assertIsNotNone(compose_text_problem(text), value)
            self.assertIsNotNone(compose_service_problem(yaml_subset.loads(text, COMPOSE_REL)), value)

    def test_the_setting_in_a_second_service_is_rejected(self):
        text = compose_sample(BARE_LINE, web_fe_line=BARE_LINE)
        self.assertIsNotNone(compose_text_problem(text))
        self.assertIsNotNone(compose_service_problem(yaml_subset.loads(text, COMPOSE_REL)))

    def test_env_example_carries_one_commented_example_after_the_word_timestamps_pair(self):
        self.assertIsNone(example_problem(read_text(ENV_EXAMPLE_REL)))

    def test_the_good_example_sample_is_accepted(self):
        self.assertIsNone(example_problem(example_sample(GOOD_BLOCK)))

    def test_an_uncommented_misplaced_or_misstated_example_is_rejected(self):
        samples = (
            example_sample(EXAMPLE_COMMENT + '\n' + NAME + '=1\n'),
            example_sample('# Jobs transcribed at once, 1 to 15; 1 is the default when unset.\n'
                           + EXAMPLE_LINE + '\n'),
            example_sample(GOOD_BLOCK, at_end=True),
        )
        for text in samples:
            self.assertIsNotNone(example_problem(text))

    def test_the_setting_is_not_a_required_name(self):
        result = required_names_result()
        self.assertEqual(result.returncode, 0, result.stderr)
        names = result.stdout.split()
        self.assertIn('BREAKER_WHISPER_ADDRESS', names)
        self.assertNotIn(NAME, names)

    def test_the_range_the_example_states_is_the_range_the_server_reads(self):
        source = read_text(CONFIG_REL)
        self.assertIsNone(config_range_problem(source))
        changed = source.replace('MAX_WORKERS = 16', 'MAX_WORKERS = 15', 1)
        self.assertNotEqual(changed, source)
        self.assertIsNotNone(config_range_problem(changed))


CARD_REL = 'server/modules/deploy/AGENTS.md'
CARD_LEAD = "- whisper-server's optional settings ("
CARD_ITEM = ', `%s` (jobs transcribed at once, 1 to 16; 1 when unset)' % NAME
CARD_TAIL = '`BREAKER_WHISPER_WORD_TIMESTAMPS`' + CARD_ITEM + ')'


def card_problem(text):
    """The card sentence that lists whisper-server's optional settings names the setting after the word-timestamps name, with the example's words."""
    lines = [line for line in text.split('\n') if line.startswith(CARD_LEAD)]
    if len(lines) != 1:
        return 'the card must carry one sentence that starts with %r (found %d)' % (CARD_LEAD, len(lines))
    if CARD_TAIL not in lines[0]:
        return 'the card sentence must list %s after the word-timestamps name, with its words' % NAME
    return None


class CardSentencePins(unittest.TestCase):

    def setUp(self):
        self.card = read_text(CARD_REL)

    def test_the_card_sentence_lists_the_setting_after_the_word_timestamps_name(self):
        self.assertIsNone(card_problem(self.card))

    def test_a_card_sentence_without_the_setting_is_rejected(self):
        self.assertIsNone(card_problem(self.card))
        broken = self.card.replace(CARD_ITEM, '', 1)
        self.assertNotEqual(broken, self.card)
        self.assertIsNotNone(card_problem(broken))

    def test_a_card_sentence_with_the_wrong_range_is_rejected(self):
        self.assertIsNone(card_problem(self.card))
        broken = self.card.replace('1 to 16; 1 when unset', '1 to 15; 1 when unset', 1)
        self.assertNotEqual(broken, self.card)
        self.assertIsNotNone(card_problem(broken))


if __name__ == '__main__':
    unittest.main()
