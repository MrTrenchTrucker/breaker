"""Pins for the OPTIONAL names in the deploy env example.

The stack's env example lists every name the operator may set. A REQUIRED name
is an uncommented `NAME=` line (deploy_preflight refuses an empty one, and
test_compose.py G18 matches those lines with the compose file). An OPTIONAL
name is different: the server reads it only when it is set, and a present but
empty value stops whisper-server at start (WhisperConfig.kt refuses a blank
rate limit, result TTL or word-timestamps value). So an optional name must sit
in the example as a COMMENTED assignment, `# NAME=example`, never as an
uncommented line, and the block above it must say why.

Each guard has a firing control that changes the REAL example text once and
requires the guard's own message. Nothing is built or run.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_env_optional.py'
"""
import os
import re
import unittest

ROOT = os.path.normpath(os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    '..', '..', '..', '..',
))
ENV_EXAMPLE_REL = 'server/modules/deploy/.env.example'
WHISPER_CONFIG_REL = ('server/modules/whisper-server/src/main/kotlin/dev/breaker/'
                      'server/whisper/config/WhisperConfig.kt')

# The optional whisper-server settings and the example value each commented
# line carries. The value is the server's own default or a sensible start, and
# it must parse under WhisperConfig.kt's rules.
OPTIONAL_WHISPER = {
    'BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN': '60',
    'BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN': '60',
    'BREAKER_WHISPER_RESULT_TTL_S': '600',
    'BREAKER_WHISPER_WORD_TIMESTAMPS': 'false',
    'BREAKER_WHISPER_WORKERS': '1',
}

# The training switch and the names only the training overlay needs: optional
# for the default stack, so commented too.
# spec: changed: training is wired in the one compose file; its port is a required name, its rate limits are always on,
# and the switch is an uncommented BREAKER_TRAINING=off line (the compose file reads it as ${BREAKER_TRAINING:-off}, so an
# empty value is off and never reaches a service as a blank value).
TRAINING_SWITCH_LINE = 'BREAKER_TRAINING=off'
TRAINING_REQUIRED = ('BREAKER_TRAINING_PORT',)
TRAINING_GONE = ('BREAKER_TRAINING_RATE_LIMITS',)

WHY_PHRASE = 'an empty value'


def read_text(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as handle:
        return handle.read()


def _commented_value(text, name):
    """The value of the commented assignment `# NAME=value`, or None."""
    match = re.search(r'^# %s=(.*)$' % re.escape(name), text, re.MULTILINE)
    return match.group(1) if match else None


def _uncommented(text, name):
    return re.search(r'^\s*%s\s*=' % re.escape(name), text, re.MULTILINE) is not None


def optional_problem(text, names):
    """Every optional name is a commented assignment and never an uncommented line."""
    for name in names:
        if _uncommented(text, name):
            return ("%s is optional: it must stay a commented line, because an "
                    "uncommented empty value stops the server" % name)
        if _commented_value(text, name) is None:
            return "the env example has no commented line '# %s=' for the optional name" % name
    return None


def training_problem(text):
    """The training switch is the one uncommented line BREAKER_TRAINING=off, the training port is an
    uncommented required name, and the rate-limit name is gone (always on in a deployment)."""
    lines = [line.strip() for line in text.splitlines()]
    switch = [line for line in lines if line.startswith('BREAKER_TRAINING=')]
    if switch != [TRAINING_SWITCH_LINE]:
        return "the env example must carry exactly one line %s (found %s)" % (TRAINING_SWITCH_LINE, switch)
    for name in TRAINING_REQUIRED:
        if not _uncommented(text, name):
            return "%s is a required name: it must be an uncommented line" % name
    for name in TRAINING_GONE:
        if _uncommented(text, name) or _commented_value(text, name) is not None:
            return "%s must not be in the env example (the limits are always on)" % name
    return None


def whisper_value_problem(text):
    """Each commented whisper example value is the pinned one."""
    for name, value in sorted(OPTIONAL_WHISPER.items()):
        found = _commented_value(text, name)
        if found is not None and found != value:
            return "%s's example value must be %s, not %r" % (name, value, found)
    return None


def why_problem(text):
    """The comment block above the whisper settings says why they stay commented."""
    found = [text.find('# %s=' % name) for name in OPTIONAL_WHISPER]
    found = [index for index in found if index >= 0]
    if not found:
        return "the env example has no optional whisper block"
    first = min(found)
    head = text[:first]
    block_start = head.rfind('\n\n')
    block = head[block_start:] if block_start >= 0 else head
    if WHY_PHRASE not in block:
        return ("the comment above the optional whisper settings must say that "
                "%s stops whisper-server" % WHY_PHRASE)
    return None


def server_reads_problem(source):
    """Every optional whisper name is a name whisper-server really reads."""
    for name in sorted(OPTIONAL_WHISPER):
        if '"%s"' % name not in source:
            return "whisper-server does not read %s: drop it from the env example" % name
    return None


class OptionalNamesPin(unittest.TestCase):

    def setUp(self):
        self.text = read_text(ENV_EXAMPLE_REL)

    def test_whisper_settings_are_commented(self):
        self.assertIsNone(optional_problem(self.text, sorted(OPTIONAL_WHISPER)))

    def test_the_training_switch_is_an_off_line_and_the_port_is_required(self):
        self.assertIsNone(training_problem(self.text))

    def test_whisper_example_values(self):
        self.assertIsNone(whisper_value_problem(self.text))

    def test_the_block_says_why(self):
        self.assertIsNone(why_problem(self.text))

    def test_whisper_server_reads_every_name(self):
        self.assertIsNone(server_reads_problem(read_text(WHISPER_CONFIG_REL)))


class FiringControls(unittest.TestCase):
    """Each guard fails, with its own message, on a one-edit change of the real text."""

    def setUp(self):
        self.text = read_text(ENV_EXAMPLE_REL)

    def _mutate(self, old, new):
        self.assertIn(old, self.text, "the control's anchor is gone from the env example")
        changed = self.text.replace(old, new, 1)
        self.assertNotEqual(changed, self.text)
        return changed

    def test_an_uncommented_empty_line_fails(self):
        changed = self._mutate('# BREAKER_WHISPER_RESULT_TTL_S=600', 'BREAKER_WHISPER_RESULT_TTL_S=')
        problem = optional_problem(changed, sorted(OPTIONAL_WHISPER))
        self.assertIsNotNone(problem)
        self.assertIn('must stay a commented line', problem)

    def test_a_missing_line_fails(self):
        changed = self._mutate('# BREAKER_WHISPER_WORD_TIMESTAMPS=false\n', '')
        problem = optional_problem(changed, sorted(OPTIONAL_WHISPER))
        self.assertIsNotNone(problem)
        self.assertIn("no commented line '# BREAKER_WHISPER_WORD_TIMESTAMPS='", problem)

    def test_a_training_switch_example_of_on_fails(self):
        changed = self._mutate('\nBREAKER_TRAINING=off\n', '\nBREAKER_TRAINING=on\n')
        problem = training_problem(changed)
        self.assertIsNotNone(problem)
        self.assertIn('BREAKER_TRAINING=off', problem)

    def test_a_commented_training_port_fails(self):
        changed = self._mutate('\nBREAKER_TRAINING_PORT=\n', '\n# BREAKER_TRAINING_PORT=\n')
        problem = training_problem(changed)
        self.assertIsNotNone(problem)
        self.assertIn('BREAKER_TRAINING_PORT', problem)

    def test_a_wrong_example_value_fails(self):
        changed = self._mutate('# BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN=60',
                               '# BREAKER_WHISPER_AGENT_RATE_LIMIT_PER_MIN=0')
        problem = whisper_value_problem(changed)
        self.assertIsNotNone(problem)
        self.assertIn('must be 60', problem)

    def test_a_missing_why_fails(self):
        changed = self._mutate(WHY_PHRASE, 'a blank')
        problem = why_problem(changed)
        self.assertIsNotNone(problem)
        self.assertIn('stops whisper-server', problem)

    def test_a_name_the_server_does_not_read_fails(self):
        source = read_text(WHISPER_CONFIG_REL)
        changed = source.replace('"BREAKER_WHISPER_WORD_TIMESTAMPS"', '"BREAKER_WHISPER_WORDS"')
        self.assertNotEqual(changed, source)
        problem = server_reads_problem(changed)
        self.assertIsNotNone(problem)
        self.assertIn('does not read BREAKER_WHISPER_WORD_TIMESTAMPS', problem)


if __name__ == '__main__':
    unittest.main()
