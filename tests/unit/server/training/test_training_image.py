"""Pins for the training image recipe (server/modules/deploy/images/training/), read only.

Nothing is built here. Each guard reads the recipe; the break-and-restore proof for each is
in the PR (every guard was proven red by a one-line change to the real file).

Run: python3 -m unittest discover -s tests/unit/server/training
"""

import re
import unittest

import trainer_support as ts

IMAGE = ts.REPO_ROOT / "server" / "modules" / "deploy" / "images" / "training"
DOCKERFILE = IMAGE / "Dockerfile"
IGNORE = IMAGE / "Dockerfile.dockerignore"


def _instructions(text):
    """(KEYWORD, rest) per instruction, continuation lines joined, comments dropped."""
    joined = re.sub(r"\\\n", " ", "\n".join(l for l in text.splitlines() if not l.lstrip().startswith("#")))
    out = []
    for line in joined.splitlines():
        if line.strip():
            word, _, rest = line.strip().partition(" ")
            out.append((word.upper(), " ".join(rest.split())))
    return out


class TrainingImageRecipeTest(unittest.TestCase):
    def setUp(self):
        self.text = DOCKERFILE.read_text(encoding="ascii")
        self.steps = _instructions(self.text)

    def test_every_base_is_an_official_image_pinned_by_digest(self):
        froms = [rest for word, rest in self.steps if word == "FROM"]
        self.assertEqual(2, len(froms), froms)
        for rest in froms:
            image = rest.split()[0]
            self.assertRegex(image, r"^(python|eclipse-temurin):[0-9][^@]*@sha256:[0-9a-f]{64}$", image)

    def test_the_service_user_is_set_after_every_root_step_and_is_not_root(self):
        words = [w for w, _ in self.steps]
        users = [r for w, r in self.steps if w == "USER"]
        self.assertEqual(["breaker"], users)
        last_root = max(i for i, w in enumerate(words) if w in ("RUN", "COPY"))
        self.assertLess(last_root, words.index("USER"), "a RUN or COPY after USER runs as root after the switch")

    def test_the_entrypoint_is_the_service_launcher_in_exec_form(self):
        entry = [r for w, r in self.steps if w == "ENTRYPOINT"]
        self.assertEqual(['["/opt/breaker/training/bin/training"]'], entry)

    def test_both_launchers_are_made_executable_in_the_image(self):
        runs = " ".join(r for w, r in self.steps if w == "RUN")
        self.assertIn("chmod 0755 /opt/breaker/training/bin/training", runs)
        self.assertIn("chmod 0755 /opt/breaker/trainer/breaker-trainer", runs)

    def test_no_expose_and_no_secret_in_env_or_arg(self):
        words = [w for w, _ in self.steps]
        self.assertNotIn("EXPOSE", words)
        for word, rest in self.steps:
            if word in ("ENV", "ARG"):
                self.assertNotRegex(rest.upper(), r"SERVICE_KEY|SECRET|TOKEN|PASSWORD", rest)

    def test_packages_install_only_with_hashes_and_no_resolution(self):
        runs = " ".join(r for w, r in self.steps if w == "RUN")
        self.assertIn("pip install", runs)
        for flag in ("--require-hashes", "--no-deps", "-r /opt/breaker/trainer/requirements.txt"):
            self.assertIn(flag, runs)
        self.assertNotRegex(runs, r"pip install(?![^&]*--require-hashes)", "a pip install without --require-hashes")

    def test_the_model_and_recipe_files_are_fetched_by_their_pins(self):
        runs = " ".join(r for w, r in self.steps if w == "RUN")
        self.assertIn("python3 -I /opt/breaker/trainer/fetch_assets.py /opt/breaker/trainer-assets/recipe /opt/breaker/trainer-assets/base", runs)
        self.assertNotRegex(runs, r"\b(curl|wget)\b[^&]*https?://", "a download outside fetch_assets.py skips the pins")

    def test_the_trainer_settings_point_at_what_the_build_made(self):
        env = " ".join(r for w, r in self.steps if w == "ENV")
        for pair in (
            "BREAKER_TRAINING_TRAINER=/opt/breaker/trainer/breaker-trainer",
            "BREAKER_TRAINER_PYTHON=/opt/breaker/trainer-venv/bin/python",
            "BREAKER_TRAINER_BASE_DIR=/opt/breaker/trainer-assets/base",
            "BREAKER_TRAINER_RECIPE_DIR=/opt/breaker/trainer-assets/recipe",
        ):
            self.assertIn(pair, env)

    def test_copies_come_only_from_the_training_module_and_the_jre_stage(self):
        for word, rest in self.steps:
            if word != "COPY":
                continue
            if rest.startswith("--from=jre "):
                self.assertEqual("--from=jre /opt/java/openjdk /opt/java/openjdk", rest)
                continue
            source = rest.split()[0]
            self.assertIn(source, ("server/modules/training/trainer/", "server/modules/training/build/install/training/"))

    def test_the_build_context_is_an_allowlist_of_exactly_the_copied_trees(self):
        lines = [l.strip() for l in IGNORE.read_text(encoding="ascii").splitlines() if l.strip() and not l.startswith("#")]
        self.assertEqual("*", lines[0])
        allows = sorted(l for l in lines if l.startswith("!"))
        self.assertEqual(["!server/modules/training/build/install/training/**", "!server/modules/training/trainer/**"], allows)


if __name__ == "__main__":
    unittest.main()
