"""Text pins for the swap sentence in the manifest key rotation section of
docs/10-release-checklist.md. The pins read the checklist text only; they never
state a line number or a count of scripts, tests or files.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_release_checklist_anchor_words.py
"""
import os
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

CHECKLIST = os.path.join(ROOT, "docs", "10-release-checklist.md")

OLD = ("After a verified swap the server records the new list's sha256, "
       "so later updates do not need the flag for that same list.")
NEW = ("After a verified swap and a passing health check the server records the new list's sha256, "
       "so later updates do not need the flag for that same list.")
ONE_WORD_CHANGED = NEW.replace("passing", "failing", 1)


def _read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def anchor_problem(text):
    """None when the checklist carries the new sentence exactly once and not the old one."""
    found = text.count(NEW)
    if found != 1:
        return "the swap sentence with the health check must appear once (found %d)" % found
    if OLD in text:
        return "the swap sentence without the health check must be absent"
    return None


class AnchorSentencePins(unittest.TestCase):
    def setUp(self):
        self.doc = _read(CHECKLIST)

    def test_real_text_is_accepted(self):
        self.assertIsNone(anchor_problem(self.doc))

    def test_old_sentence_is_absent(self):
        self.assertNotIn(OLD, self.doc, "the checklist must not carry the sentence without the health check")

    def test_one_word_changed_sample_is_rejected(self):
        self.assertIsNone(anchor_problem(self.doc), "the real checklist must pass before a sample is broken")
        broken = self.doc.replace(NEW, ONE_WORD_CHANGED, 1)
        self.assertNotEqual(broken, self.doc)
        self.assertIsNotNone(anchor_problem(broken), "a sample with one word changed must be rejected")

    def test_sentence_removed_sample_is_rejected(self):
        self.assertIsNone(anchor_problem(self.doc), "the real checklist must pass before a sample is broken")
        broken = self.doc.replace(NEW, "", 1)
        self.assertNotEqual(broken, self.doc)
        self.assertIsNotNone(anchor_problem(broken), "a sample with the sentence removed must be rejected")


if __name__ == "__main__":
    unittest.main()
