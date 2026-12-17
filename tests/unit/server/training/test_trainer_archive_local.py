"""Archive rules that the shared case file does not reach, checked with local archives.

Each archive is built by the materialiser of the parity test module. These are local expectations
of this module's own rules, not verdicts copied from the shared case file.

Run: python3 -B -m unittest discover -s tests/unit/server/training -p test_trainer_archive_local.py
"""

import tempfile
import unittest
from pathlib import Path

import test_trainer_archive_parity as parity
from breaker_trainer import archive, phrases

CARD = "training module card: server/modules/training/AGENTS.md (archive rules)"
TOP = "user-kws/"


def _model_entries(folder):
    """The four model files under folder, with a token table that holds every phrase token."""
    return [
        {"path": folder + name, "type": "file", "content": "@phrase_tokens" if name == phrases.TOKENS else "x"}
        for name in phrases.MODEL_FILES
    ]


def _spec(extra_entries, model_folder):
    """A top folder, the four model files in model_folder, then any extra entries."""
    return {"entries": [{"path": TOP, "type": "dir"}] + _model_entries(model_folder) + extra_entries}


def _refusal(spec, name):
    """The message of the ArchiveError that archive.check raises for the archive built from spec, or None."""
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / name
        path.write_bytes(parity.materialise(spec))
        try:
            archive.check(path)
        except archive.ArchiveError as e:
            return str(e)
    return None


class LocalExpectationsTest(unittest.TestCase):
    def test_model_files_one_folder_too_deep_are_refused(self):
        """Catches a depth rule that lets model files sit one folder deeper than the phone reads them."""
        spec = _spec([{"path": "user-kws/extra/", "type": "dir"}], "user-kws/extra/")
        refusal = _refusal(spec, "too_deep.tar.bz2")
        self.assertIsNotNone(refusal, f"the four model files in user-kws/extra/ were accepted ({CARD})")
        self.assertIn(
            "the archive is missing", refusal,
            f"the too-deep archive was refused for another reason: {refusal} ({CARD})",
        )

    def test_model_files_at_the_right_depth_are_accepted(self):
        """Catches a depth rule so strict that the four model files in their own folder are refused."""
        refusal = _refusal(_spec([], TOP), "right_depth.tar.bz2")
        self.assertIsNone(refusal, f"the four model files in user-kws/ were refused: {refusal} ({CARD})")

    def test_a_backslash_inside_the_folder_is_refused(self):
        """Catches a name rule that lets a backslash through in an entry that is not at the archive root."""
        spec = _spec([{"path": "user-kws/tokens\\evil.txt", "type": "file", "content": "x"}], TOP)
        refusal = _refusal(spec, "backslash.tar.bz2")
        self.assertIsNotNone(refusal, f"an entry with a backslash inside user-kws/ was accepted ({CARD})")
        self.assertIn(
            "an entry name is not one the phone accepts", refusal,
            f"the backslash entry was refused for another reason: {refusal} ({CARD})",
        )

    def test_a_dot_segment_entry_inside_the_folder_is_refused(self):
        """Catches a name rule that lets a folder entry with a dot segment through; the phone's nameRefusal in ArchiveCheck.kt refuses it as BAD_NAME."""
        accepted = _refusal(_spec([], TOP), "dot_control.tar.bz2")
        self.assertIsNone(accepted, f"the control archive without the dot entry was refused: {accepted} ({CARD})")
        spec = _spec([{"path": "user-kws/.", "type": "dir"}], TOP)
        refusal = _refusal(spec, "dot_segment.tar.bz2")
        self.assertIsNotNone(refusal, f"a folder entry named user-kws/. was accepted ({CARD})")
        self.assertIn(
            "an entry name is not one the phone accepts", refusal,
            f"the dot-segment entry was refused for another reason: {refusal} ({CARD})",
        )

    def test_a_safe_extra_name_inside_the_folder_is_accepted(self):
        """Catches a name rule that refuses an ordinary extra file inside the model folder."""
        spec = _spec([{"path": "user-kws/notes.txt", "type": "file", "content": "x"}], TOP)
        refusal = _refusal(spec, "safe_extra.tar.bz2")
        self.assertIsNone(refusal, f"an ordinary extra file inside user-kws/ was refused: {refusal} ({CARD})")


if __name__ == "__main__":
    unittest.main()
