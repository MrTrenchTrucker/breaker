"""Pins for the backup line of the deploy module card.

The backup line (the paragraph of server/modules/deploy/AGENTS.md about scripts/backup-data.py)
carries four backup sentences: three about the whisper-server copy that the deploy backup scrubs,
and one saying that the sync-api copy is not scrubbed. Each sentence must occur exactly once in
the card. For each one, a sample with the sentence removed, a sample with one word of it changed,
and a sample with it duplicated must all be rejected. Each check reads the card text only and
never states a count of scripts, tests or files.
"""
import os
import re
import unittest

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..', '..'))
CARD_REL = 'server/modules/deploy/AGENTS.md'

SENTENCES = [
    "The deploy backup scrubs the whisper-server copy it makes: queued and processing jobs are removed "
    "from that copy, and the audio and result text of every job are erased.",
    "A copy that cannot be scrubbed is not kept.",
    "So queued jobs are not restorable from a backup.",
    "The sync-api copy is not scrubbed.",
]


def sentence_problem(text, sentence):
    count = text.count(sentence)
    if count != 1:
        return 'the backup sentence occurs %d times, not once' % count
    return None


def altered(sentence):
    return re.sub(r'[A-Za-z]{4,}', 'altered', sentence, count=1)


class BackupLineSentencePins(unittest.TestCase):
    """AGENTS.md of the deploy module carries each backup sentence exactly once."""

    def setUp(self):
        with open(os.path.join(REPO_ROOT, CARD_REL), 'r', encoding='utf-8') as handle:
            self.real = handle.read()

    def test_real_card_carries_each_backup_sentence_once(self):
        for sentence in SENTENCES:
            with self.subTest(sentence=sentence[:60]):
                self.assertIsNone(sentence_problem(self.real, sentence))

    def test_missing_sentence_sample_is_rejected(self):
        for sentence in SENTENCES:
            with self.subTest(sentence=sentence[:60]):
                self.assertEqual(self.real.count(sentence), 1, 'the backup sentence is not in the card')
                broken = self.real.replace(sentence, '', 1)
                self.assertNotEqual(broken, self.real)
                self.assertIsNotNone(sentence_problem(broken, sentence))

    def test_one_word_changed_sample_is_rejected(self):
        for sentence in SENTENCES:
            with self.subTest(sentence=sentence[:60]):
                self.assertEqual(self.real.count(sentence), 1, 'the backup sentence is not in the card')
                broken = self.real.replace(sentence, altered(sentence), 1)
                self.assertNotEqual(broken, self.real)
                self.assertIsNotNone(sentence_problem(broken, sentence))

    def test_duplicated_sentence_sample_is_rejected(self):
        for sentence in SENTENCES:
            with self.subTest(sentence=sentence[:60]):
                self.assertEqual(self.real.count(sentence), 1, 'the backup sentence is not in the card')
                broken = self.real + ' ' + sentence
                self.assertIsNotNone(sentence_problem(broken, sentence))


if __name__ == '__main__':
    unittest.main()
