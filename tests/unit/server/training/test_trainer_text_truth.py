"""Catches training docs that drift from the card, and a trainer docstring that names the wrong starter.

Pins three sentences: the README's image claim, the card's status line that it must agree with,
and the trainer package docstring that says the trainer runner starts the trainer.

Run: python3 -B -m unittest discover -s tests/unit/server/training -p test_trainer_text_truth.py
"""

import ast
import unittest

import trainer_support as ts

TRAINING = ts.REPO_ROOT / "server" / "modules" / "training"
README = TRAINING / "README.md"
AGENTS = TRAINING / "AGENTS.md"
INIT = TRAINING / "trainer" / "breaker_trainer" / "__init__.py"

NEVER_TOGETHER = "have not been run together"
RUN_SENTENCE = (
    "the service image was run end to end against the runner image in test runs that passed; "
    "someone other than the author made those runs and the author did not reproduce them; "
    "and neither runs on a real server."
)
CARD_WORDING = "run end to end against the runner image"
BAD_STARTER = "Run by the training service"
RUNNER_STARTER = "Started by the trainer runner"


class ReadmeImagesTest(unittest.TestCase):
    """Catches the README claim about the two images being out of step with the rest of the docs."""

    def test_readme_does_not_say_the_images_were_never_run_together(self):
        """Catches the README keeping the claim that the service image and the runner image have not been run together."""
        text = README.read_text(encoding="utf-8")
        self.assertNotIn(
            NEVER_TOGETHER,
            text,
            "README.md still says the service image and the runner image have not been run together",
        )

    def test_readme_states_the_end_to_end_run(self):
        """Catches the README image paragraph losing the sentence that says the images were run end to end."""
        text = README.read_text(encoding="utf-8")
        self.assertIn(
            RUN_SENTENCE,
            text,
            "README.md image paragraph does not contain the end-to-end run sentence",
        )


class TrainerDocstringTest(unittest.TestCase):
    """Catches the trainer package docstring naming the training service as the starter."""

    def _docstring(self):
        return ast.get_docstring(ast.parse(INIT.read_text(encoding="utf-8"))) or ""

    def test_docstring_does_not_name_the_training_service_as_starter(self):
        """Catches the package docstring saying the training service runs the trainer."""
        self.assertNotIn(
            BAD_STARTER,
            self._docstring(),
            "breaker_trainer/__init__.py docstring says the training service starts the trainer",
        )

    def test_docstring_names_the_trainer_runner_as_starter(self):
        """Catches the package docstring failing to name the trainer runner as the starter."""
        self.assertIn(
            RUNNER_STARTER,
            self._docstring(),
            "breaker_trainer/__init__.py docstring does not say the trainer runner starts the trainer",
        )


class CardAgreementTest(unittest.TestCase):
    """Catches the README and the card drifting apart on whether the two images ran together."""

    def test_card_status_line_keeps_the_end_to_end_wording(self):
        """Catches the card status paragraph losing the end-to-end run wording the README must agree with."""
        lines = [
            line
            for line in AGENTS.read_text(encoding="utf-8").splitlines()
            if line.startswith("**Status on main:**")
        ]
        self.assertEqual(1, len(lines), "AGENTS.md must hold exactly one Status on main paragraph")
        self.assertIn(
            CARD_WORDING,
            lines[0],
            "AGENTS.md status paragraph does not say the images were run end to end against the runner image",
        )

    def test_readme_and_card_share_the_end_to_end_wording(self):
        """Catches the README and the card disagreeing: the README carries the card's wording and not the never-together claim."""
        text = README.read_text(encoding="utf-8")
        self.assertIn(CARD_WORDING, text, "README.md does not carry the card's end-to-end run wording")
        self.assertNotIn(NEVER_TOGETHER, text, "README.md still disagrees with the card on whether the images ran together")


if __name__ == "__main__":
    unittest.main()
