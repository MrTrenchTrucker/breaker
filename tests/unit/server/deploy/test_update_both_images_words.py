"""Text pin for the update step of docs/06-sideload-and-install.md: sync-api and whisper-server move together.

whisper-server asks sync-api which transcription service to use. An older sync-api has no
answer to that, so dictations are taken and wait. The step that explains update.sh and
rollback.sh has to say so. Line breaks do not count. Samples with the text removed, with
one word changed and with the text moved out of the step are rejected.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_update_both_images_words.py
"""
import os
import re
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

DOC = os.path.join(ROOT, "docs", "06-sideload-and-install.md")
STEP = "6. Later: `update.sh --remote <git URL>` moves to the newest release"
WANTED = ("Always update sync-api and whisper-server together, never one alone; the two scripts do that. "
          "A newer whisper-server beside an older sync-api takes dictations but lets them wait in the queue, "
          "because that sync-api cannot tell it which transcription service to use.")


def flat(text):
    return re.sub(r"\s+", " ", text)


def problem(text):
    """None when the step on updating holds the text, and the whole file holds it once."""
    steps = [step for step in re.split(r"\n(?=\d+\. )", text) if step.startswith(STEP)]
    if len(steps) != 1:
        return "the step on updating must be there once (found %d)" % len(steps)
    if WANTED not in flat(steps[0]):
        return "the step on updating must say that both images move together, and why"
    if flat(text).count(WANTED) != 1:
        return "the text must be there once"
    return None


class UpdateBothImagesWords(unittest.TestCase):
    def setUp(self):
        with open(DOC, encoding="utf-8") as handle:
            self.text = handle.read()

    def test_the_update_step_says_that_both_move_together(self):
        self.assertIsNone(problem(self.text))

    def test_a_removed_a_changed_and_a_moved_text_are_rejected(self):
        found = re.search(r"\s+".join(re.escape(word) for word in WANTED.split()), self.text)
        self.assertIsNotNone(found, "the text is not in docs/06")
        without = self.text[:found.start()] + self.text[found.end():]
        self.assertIn("must say", problem(without))
        self.assertIn("must say", problem(self.text.replace("never one alone", "or one alone", 1)))
        self.assertIn("must say", problem(without + "\n" + WANTED + "\n"))


if __name__ == "__main__":
    unittest.main()
