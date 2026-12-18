"""Pins for the sync proof paragraph of the deploy module card.

Each pinned sentence of the paragraph that describes the sync proof script must occur exactly
once in server/modules/deploy/AGENTS.md. A card with a changed word in a pinned sentence, or
with a pinned sentence removed, must be rejected. The check reads the card text only.
"""
import os
import re
import unittest

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..', '..'))
CARD_REL = 'server/modules/deploy/AGENTS.md'

PINNED = [
    "`scripts/prove_sync_e2e.py BASE_URL --crypto-helper PATH [--node PATH] [--username NAME] "
    "[--allow-skip N] [--selftest]` runs the sync flow proof against a stack that is already up, "
    "through its one published port; it never starts or stops a container.",
    "It takes the password only from the environment variable `PROVE_ACCOUNT_PASSWORD`, and the account "
    "should be an admin whose keys exist or can be made; the run never resets the account, and a "
    "non-admin account makes the refusal check skip.",
    "Use a dedicated probe account, not a person's account, because a run writes test records into its "
    "feed and leaves a second account behind.",
    "The refusal check ends with an isolation sub-check: it opens the registration switch only when "
    "it is shut, registers and signs in a second account, and restores the switch; a failed restore "
    "is a FAIL, and the second account stays in the stack.",
    "Each run leaves live records and tombstones, the second account and live sessions in the account, "
    "so the stack should be quiet while it runs; the script has been tested against a strict fake and "
    "NOT run on a real stack.",
]


def read_card():
    with open(os.path.join(REPO_ROOT, CARD_REL), 'r', encoding='utf-8') as handle:
        return handle.read()


def wording_problem(text, sentence):
    if text.count(sentence) != 1:
        return 'the pinned sentence occurs %d times, not once' % text.count(sentence)
    return None


def altered(sentence):
    return re.sub(r'[A-Za-z]{4,}', 'altered', sentence, count=1)


class SyncCardLinePins(unittest.TestCase):
    """AGENTS.md of the deploy module carries each pinned sentence of the sync proof paragraph once."""

    def setUp(self):
        self.real = read_card()

    def test_real_card_carries_each_pinned_sentence_once(self):
        for sentence in PINNED:
            with self.subTest(wording=sentence[:60]):
                self.assertIsNone(wording_problem(self.real, sentence))

    def test_changed_word_sample_is_rejected(self):
        for sentence in PINNED:
            with self.subTest(wording=sentence[:60]):
                self.assertEqual(self.real.count(sentence), 1, 'the pinned sentence is not in the card')
                broken = self.real.replace(sentence, altered(sentence), 1)
                self.assertNotEqual(broken, self.real)
                self.assertTrue(wording_problem(broken, sentence))

    def test_removed_sentence_sample_is_rejected(self):
        for sentence in PINNED:
            with self.subTest(wording=sentence[:60]):
                self.assertEqual(self.real.count(sentence), 1, 'the pinned sentence is not in the card')
                broken = self.real.replace(sentence, '', 1)
                self.assertNotEqual(broken, self.real)
                self.assertTrue(wording_problem(broken, sentence))


if __name__ == '__main__':
    unittest.main()
