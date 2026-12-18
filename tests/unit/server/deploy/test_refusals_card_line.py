"""Pins for the refusals-proof lines of the deploy module card.

The sentences of server/modules/deploy/AGENTS.md that describe the refusals proof script cover
the wait for the login window, the audio rule of check 7, and the proxy access log that check 7
reads. Each sentence must occur exactly once in the card. A sample with a changed word, and a
sample with the sentence removed, must each be rejected. Only those sentences are read: no other
line of the card is checked here, and no scripts, tests or files are counted.
"""
import os
import re
import unittest

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..', '..'))
CARD_REL = 'server/modules/deploy/AGENTS.md'

SENTENCES = [
    ("After check 4 of `scripts/prove_refusals_e2e.py` makes its login tries, the stack refuses "
     "the operator's own address for up to a full login window (the `WINDOW_MS` constant in "
     "`RateLimitCounterStore.kt`), so run the proof from a machine whose address the stack may "
     "refuse for that long."),
    ("A run without `--audio PATH` skips check 7 and ends `RESULT INCOMPLETE, skipped: 7` (exit 2), "
     "never a plain `RESULT PASS`, and the clip must be a spoken PCM 16-bit mono WAV at 16 or 24 kHz "
     "of 3 to 8 seconds."),
    ("Check 7 also needs the logs that `--logs-cmd` or `--logs-file` reads to carry the proxy access "
     "log, because it SKIPs unless the job's own `GET /v1/jobs/<job_id>` line with a three-digit "
     "status is in them."),
]


def read_card(root=REPO_ROOT):
    with open(os.path.join(root, CARD_REL), 'r', encoding='utf-8') as handle:
        return handle.read()


def sentence_problem(text, sentence):
    count = text.count(sentence)
    if count != 1:
        return 'the sentence occurs %d times, not once' % count
    return None


def altered(sentence):
    return re.sub(r'[A-Za-z]{4,}', 'altered', sentence, count=1)


class RefusalsCardLines(unittest.TestCase):
    """The card carries each refusals-proof sentence once, and a changed or removed sentence is caught."""

    def setUp(self):
        self.real = read_card()

    def test_real_card_carries_each_sentence_once(self):
        for sentence in SENTENCES:
            with self.subTest(sentence=sentence[:60]):
                self.assertIsNone(sentence_problem(self.real, sentence))

    def test_one_word_changed_sample_is_rejected(self):
        for sentence in SENTENCES:
            with self.subTest(sentence=sentence[:60]):
                broken = self.real.replace(sentence, altered(sentence), 1)
                self.assertNotEqual(broken, self.real, msg='the sentence is not in the card')
                self.assertIsNotNone(sentence_problem(broken, sentence))

    def test_removed_sentence_sample_is_rejected(self):
        for sentence in SENTENCES:
            with self.subTest(sentence=sentence[:60]):
                broken = self.real.replace(sentence, '', 1)
                self.assertNotEqual(broken, self.real, msg='the sentence is not in the card')
                self.assertIsNotNone(sentence_problem(broken, sentence))


if __name__ == '__main__':
    unittest.main()
