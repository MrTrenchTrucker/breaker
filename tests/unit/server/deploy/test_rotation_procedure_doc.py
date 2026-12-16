"""Text pins for the manifest signing key rotation section in
docs/10-release-checklist.md and the Release keys paragraph of the deploy card.
One focused pin per test; each assertion carries its own message.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_rotation_procedure_doc.py
"""
import os
import re
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

CHECKLIST = os.path.join(ROOT, "docs", "10-release-checklist.md")
CARD = os.path.join(ROOT, "server", "modules", "deploy", "AGENTS.md")

HEADING = "## Rotating the manifest key"
CARD_HEADING = "## Release keys"
POINTER = "Rotating the manifest key"
CHECKLIST_NAME = "10-release-checklist.md"
FLAG = "--allow-web-key-change"
FLAG_RE = re.compile(r"--allow-web-key-change(?![\w-])")
BOTH_RE = re.compile(r"\bboth\b.*\bkeys?\b", re.IGNORECASE)
ROLLBACK_RE = re.compile(r"\brollback\b.*\brefus", re.IGNORECASE)


def _read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def _section_lines(text, heading):
    """The lines under one level-2 heading, up to the next level-2 heading.
    Returns an empty list when the heading is missing or appears more than once."""
    lines = text.split("\n")
    starts = [i for i, line in enumerate(lines) if line.rstrip() == heading]
    if len(starts) != 1:
        return []
    start = starts[0] + 1
    end = len(lines)
    for j in range(start, len(lines)):
        if lines[j].startswith("## "):
            end = j
            break
    return lines[start:end]


def _heading_count(text):
    return sum(1 for line in text.split("\n") if line.rstrip() == HEADING)


def _flag_steps(text):
    """How many step lines of the section name the flag. The two key-list
    changes (the first changeover and the drop of the old key) are the steps
    that run update.sh with the flag; the rollback sentence is not a step."""
    return sum(1 for line in _section_lines(text, HEADING)
               if line.startswith("- [ ]") and FLAG_RE.search(line))


class RotationSectionPins(unittest.TestCase):
    def setUp(self):
        self.checklist = _read(CHECKLIST)
        self.card = _read(CARD)

    def test_checklist_heading_exists_once(self):
        n = _heading_count(self.checklist)
        self.assertEqual(n, 1, f"the heading {HEADING!r} must appear once in the checklist, found {n}")

    def test_heading_pin_rejects_renamed_heading(self):
        self.assertEqual(_heading_count(self.checklist), 1, "the real checklist must carry the heading")
        renamed = self.checklist.replace(HEADING, "## Rotating the key", 1)
        self.assertEqual(_heading_count(renamed), 0, "a renamed heading must be rejected")

    def test_heading_pin_rejects_duplicated_heading(self):
        self.assertEqual(_heading_count(self.checklist), 1, "the real checklist must carry the heading")
        doubled = self.checklist + "\n" + HEADING + "\n"
        self.assertNotEqual(_heading_count(doubled), 1, "a duplicated heading must be rejected")

    def test_section_names_allow_web_key_change(self):
        n = _flag_steps(self.checklist)
        self.assertGreaterEqual(n, 2, f"both key-list change steps must name {FLAG}, found {n}")

    def test_flag_pin_rejects_removed_flag(self):
        self.assertGreaterEqual(_flag_steps(self.checklist), 2, "the real section must name the flag in both steps")
        stripped = self.checklist.replace(FLAG, "")
        self.assertLess(_flag_steps(stripped), 2, "a section without the flag must be rejected")

    def test_flag_pin_rejects_wrong_flag_name(self):
        self.assertGreaterEqual(_flag_steps(self.checklist), 2, "the real section must name the flag in both steps")
        wrong = self.checklist.replace(FLAG, "--allow-key-change")
        self.assertLess(_flag_steps(wrong), 2, "a section naming a flag update.sh does not take must be rejected")

    def test_section_has_both_keys_changeover_step(self):
        lines = _section_lines(self.checklist, HEADING)
        self.assertTrue(any(BOTH_RE.search(line) for line in lines),
                        "the section must have a step that keeps BOTH keys valid during the changeover")

    def test_section_has_rollback_refusal_sentence(self):
        lines = _section_lines(self.checklist, HEADING)
        self.assertTrue(any(ROLLBACK_RE.search(line) for line in lines),
                        "the section must say that a rollback is refused across a key change")

    def test_card_release_keys_has_one_pointer_paragraph(self):
        hits = [line for line in _section_lines(self.card, CARD_HEADING) if POINTER in line]
        self.assertEqual(len(hits), 1, f"the Release keys subsection must hold one line pointing to {POINTER!r}, found {len(hits)}")
        self.assertIn(CHECKLIST_NAME, hits[0], "the pointer line must name the checklist file")

    def test_card_pointer_repeats_rollback_sentence(self):
        hits = [line for line in _section_lines(self.card, CARD_HEADING) if POINTER in line]
        self.assertTrue(hits and ROLLBACK_RE.search(hits[0]),
                        "the card pointer paragraph must repeat the rollback refusal sentence")


ROLLBACK_OPEN = "**A rollback cannot cross a key change.**"
ROLLBACK_PARTS = ("`rollback.sh`", "`update.sh --allow-web-key-change`", "has no flag to accept a change")
COMPROMISED_OLD = "A COMPROMISED KEY takes the same two steps"
COMPROMISED_NEW = "**A compromised key** takes the same two steps"


def rollback_hits(text):
    """The lines that open with the bold rollback sentence."""
    return [line for line in text.split("\n") if ROLLBACK_OPEN in line]


def rollback_paragraph_problem(text):
    """One line opens with the bold sentence and names rollback.sh, the update flag and the no-flag fact."""
    hits = rollback_hits(text)
    if len(hits) != 1:
        return "the checklist must hold the rollback paragraph once (found %d)" % len(hits)
    for part in ROLLBACK_PARTS:
        if part not in hits[0]:
            return "the rollback paragraph must contain %s" % part
    return None


def compromised_problem(text):
    """The compromised-key paragraph opens with the bold words, and the old capitals are gone."""
    if text.count(COMPROMISED_NEW) != 1:
        return "the compromised-key paragraph must open with the bold words once"
    if COMPROMISED_OLD in text:
        return "the compromised-key paragraph must not open with the old capitals"
    return None


class ParagraphWordingPins(unittest.TestCase):

    def setUp(self):
        self.checklist = _read(CHECKLIST)

    def test_rollback_paragraph_has_the_new_words_once(self):
        self.assertIsNone(rollback_paragraph_problem(self.checklist))

    def test_rollback_paragraph_rejects_a_removed_sentence(self):
        hits = rollback_hits(self.checklist)
        self.assertEqual(len(hits), 1, "the real checklist must carry the rollback paragraph once")
        broken = self.checklist.replace(hits[0], "", 1)
        self.assertNotEqual(broken, self.checklist)
        self.assertIsNotNone(rollback_paragraph_problem(broken))

    def test_rollback_paragraph_rejects_a_wrong_flag_name(self):
        self.assertIsNone(rollback_paragraph_problem(self.checklist))
        broken = self.checklist.replace("`update.sh --allow-web-key-change`", "`update.sh --allow-key-change`", 1)
        self.assertNotEqual(broken, self.checklist)
        self.assertIsNotNone(rollback_paragraph_problem(broken))

    def test_rollback_paragraph_rejects_a_flag_that_would_be_accepted(self):
        self.assertIsNone(rollback_paragraph_problem(self.checklist))
        broken = self.checklist.replace("has no flag to accept a change", "has a flag to accept a change", 1)
        self.assertNotEqual(broken, self.checklist)
        self.assertIsNotNone(rollback_paragraph_problem(broken))

    def test_compromised_key_paragraph_opens_with_the_bold_words(self):
        self.assertIsNone(compromised_problem(self.checklist))

    def test_compromised_key_pin_rejects_the_old_capitals(self):
        self.assertIsNone(compromised_problem(self.checklist))
        broken = self.checklist.replace(COMPROMISED_NEW, COMPROMISED_OLD, 1)
        self.assertNotEqual(broken, self.checklist)
        self.assertIsNotNone(compromised_problem(broken))

    def test_compromised_key_pin_rejects_missing_bold(self):
        self.assertIsNone(compromised_problem(self.checklist))
        broken = self.checklist.replace(COMPROMISED_NEW, COMPROMISED_NEW.replace("**", ""), 1)
        self.assertNotEqual(broken, self.checklist)
        self.assertIsNotNone(compromised_problem(broken))


if __name__ == "__main__":
    unittest.main()
