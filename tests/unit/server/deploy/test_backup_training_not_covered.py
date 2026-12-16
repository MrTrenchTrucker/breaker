"""Unit tests: the backup script states that training data is not backed up.

The note must reach --help and the module docstring, its text must be defined
exactly once in the script, and the expected-table map must hold no
training-only table.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_backup_training_not_covered.py'
"""
import importlib.util
import os
import subprocess
import sys
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
# Mutant runs point BACKUP_DATA_SRC at a scratch copy; the default is the real file.
SCRIPT = Path(os.environ.get(
    "BACKUP_DATA_SRC",
    str(REPO_ROOT / "server" / "modules" / "deploy" / "scripts" / "backup-data.py")))

NOTE = "Training data (samples and models) is not backed up; a restore means recording and training again."

CARD = Path(os.environ.get(
    "CARD_SRC",
    str(REPO_ROOT / "server" / "modules" / "deploy" / "AGENTS.md")))
CARD_CLAUSE = " (samples and models are not backed up; a restore means recording and training again)"
CARD_NOTE = "the backup does not cover the training volume" + CARD_CLAUSE + "."
OLD_CLAUSE = "the backup does not cover the training volume"


def card_pinned(text):
    """True when the card sentence appears exactly once."""
    return text.count(CARD_NOTE) == 1


def note_count(text):
    """How many times the note text appears in a script's source."""
    return text.count(NOTE)


def pinned(text):
    """True when the note text appears exactly once in the source."""
    return note_count(text) == 1


def table_problems(tables):
    """Problems with an EXPECTED_TABLES-shaped map. An empty list means it is clean."""
    problems = []
    if set(tables) != {"sync-api", "whisper-server"}:
        problems.append("keys are %r" % sorted(tables))
    for training_only in ("samples", "models"):
        for key, names in tables.items():
            if training_only in names:
                problems.append("%s lists %s" % (key, training_only))
    holders = sorted(key for key, names in tables.items() if "jobs" in names)
    if holders != ["whisper-server"]:
        problems.append("jobs is listed under %r" % holders)
    return problems


def load_script():
    spec = importlib.util.spec_from_file_location("backup_data_training_note", str(SCRIPT))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class TrainingNotCoveredTest(unittest.TestCase):
    def test_help_and_docstring_carry_the_note(self):
        result = subprocess.run([sys.executable, str(SCRIPT), "--help"],
                                capture_output=True, text=True, timeout=60)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(NOTE, " ".join(result.stdout.split()))
        self.assertIn(NOTE, load_script().__doc__ or "")

    def test_the_note_is_defined_once_and_broken_samples_are_rejected(self):
        real = SCRIPT.read_text(encoding="utf-8")
        self.assertTrue(pinned(real), "the note must appear exactly once in %s" % SCRIPT.name)
        self.assertFalse(pinned(real.replace(NOTE, "")), "a script without the note was accepted")
        self.assertFalse(pinned(real.replace("is not backed up", "is not copied up", 1)),
                         "a script with one word changed was accepted")

    def test_the_expected_tables_hold_no_training_only_table(self):
        module = load_script()
        self.assertEqual(table_problems(module.EXPECTED_TABLES), [])
        self.assertTrue(table_problems(dict(module.EXPECTED_TABLES, training={"samples", "models"})))
        other = dict(module.EXPECTED_TABLES)
        other["whisper-server"] = {"jobs", "samples"}
        self.assertTrue(table_problems(other))

    def test_the_card_states_the_training_data_gap_once(self):
        real = CARD.read_text(encoding="utf-8")
        self.assertTrue(card_pinned(real), "the card sentence must appear exactly once in %s" % CARD.name)
        self.assertFalse(card_pinned(real.replace(CARD_CLAUSE, "")), "a card without the clause was accepted")
        self.assertFalse(card_pinned(real.replace("models are not backed up;", "models are not copied up;", 1)),
                         "a card with one word changed was accepted")

    def test_the_old_card_clause_is_not_contradicted(self):
        lines = [line for line in CARD.read_text(encoding="utf-8").splitlines() if OLD_CLAUSE in line]
        self.assertEqual(len(lines), 1, "the old card clause must appear on exactly one line")
        self.assertIn("samples and models are not backed up", lines[0])


if __name__ == "__main__":
    unittest.main()
