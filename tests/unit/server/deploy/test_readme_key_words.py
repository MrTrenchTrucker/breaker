"""Pins for the release-key clause on line 3 of the deploy README.

The key clause must sit exactly once, on line 3, and that line must stay one ASCII line
ended by a single LF. The excluded clause must be absent. Broken samples built from the
README text (the key clause missing, duplicated or with one word altered, a non-ASCII byte
on the line, a CR before the LF, and the excluded clause put back) must each be rejected.
Each check reads the README bytes only and states no count of scripts, tests or files.
"""
import os
import re
import unittest

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..', '..'))
README_REL = os.path.join('server', 'modules', 'deploy', 'README.md')
LINE_INDEX = 2  # line 3, counted from 0

EXCLUDED_CLAUSE = ('any key-generating script and the key rotation are not built, '
                   'and the paragraph below is the target design;')
KEY_CLAUSE = ("the owner's update-manifest key script make-manifest-key.sh is built; "
              'the service-key rotation script rotate-service-key.sh is built and tested '
              'against a fake docker, not yet run on a real stack; '
              'the manifest key rotation is not built (see the deploy card, Release keys);')

NUMBER_WORDS = re.compile(
    r'\d|\b(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|'
    r'thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|'
    r'thirty|forty|fifty)\b', re.IGNORECASE)


def read_readme_text():
    """The README as text, one character per byte, so a non-ASCII byte stays visible."""
    with open(os.path.join(REPO_ROOT, README_REL), 'rb') as handle:
        return handle.read().decode('latin-1')


def readme_problem(text):
    """None when the key clause is right on line 3; otherwise the reason it is wrong."""
    lines = text.split('\n')
    occurrences = text.count(KEY_CLAUSE)
    if occurrences != 1:
        return 'the key clause occurs %d times, not once' % occurrences
    if EXCLUDED_CLAUSE in text or 'key-generating script' in text:
        return 'the excluded clause is still present'
    if KEY_CLAUSE not in lines[LINE_INDEX]:
        return 'the key clause is not on line 3'
    if LINE_INDEX == len(lines) - 1:
        return 'line 3 has no LF ending'
    line = lines[LINE_INDEX]
    if '\r' in line:
        return 'line 3 has a CR before its LF'
    if any(ord(char) > 127 for char in line):
        return 'line 3 has a non-ASCII byte'
    return None


class ReadmeKeyWordsPins(unittest.TestCase):
    """The deploy README carries the key clause once, on line 3, and not the excluded clause."""

    def setUp(self):
        self.real = read_readme_text()

    def _sample(self, broken):
        self.assertIsNone(readme_problem(self.real),
                          'the key clause is not in the README as the pin requires')
        self.assertNotEqual(broken, self.real, 'the sample must change the text')
        problem = readme_problem(broken)
        self.assertIsNotNone(problem, 'a broken README sample passed the check')
        return problem

    def test_real_readme_carries_the_key_clause_once_on_line_three(self):
        self.assertIsNone(readme_problem(self.real))

    def test_excluded_clause_is_absent(self):
        self.assertNotIn(EXCLUDED_CLAUSE, self.real)
        self.assertNotIn('key-generating script', self.real)

    def test_clause_missing_sample_is_rejected(self):
        self._sample(self.real.replace(KEY_CLAUSE, '', 1))

    def test_clause_duplicated_sample_is_rejected(self):
        self._sample(self.real.replace(KEY_CLAUSE, KEY_CLAUSE + ' ' + KEY_CLAUSE, 1))

    def test_one_word_changed_sample_is_rejected(self):
        self._sample(self.real.replace(KEY_CLAUSE, KEY_CLAUSE.replace('rotation', 'rotations', 1), 1))

    def test_non_ascii_byte_on_line_three_is_rejected(self):
        lines = self.real.split('\n')
        lines[LINE_INDEX] += '\xe9'
        problem = self._sample('\n'.join(lines))
        self.assertIn('non-ASCII', problem)

    def test_carriage_return_on_line_three_is_rejected(self):
        lines = self.real.split('\n')
        lines[LINE_INDEX] += '\r'
        problem = self._sample('\n'.join(lines))
        self.assertIn('CR', problem)

    def test_excluded_clause_put_back_sample_is_rejected(self):
        broken = self.real.replace(KEY_CLAUSE, EXCLUDED_CLAUSE, 1)
        self.assertIn(EXCLUDED_CLAUSE, broken)
        self._sample(broken)

    def test_key_clause_states_no_count(self):
        self.assertIsNone(NUMBER_WORDS.search(KEY_CLAUSE))


if __name__ == '__main__':
    unittest.main()
