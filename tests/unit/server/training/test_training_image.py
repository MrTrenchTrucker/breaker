"""Pins for the training image recipe (server/modules/deploy/images/training/), read only.

Nothing is built here. Each guard reads the recipe; the break-and-restore proof for each is
in the PR (every guard was proven red by a one-line change to the real file).

Run: python3 -m unittest discover -s tests/unit/server/training
"""

import os
import re
import unittest
from pathlib import Path

import trainer_support as ts

IMAGE = ts.REPO_ROOT / "server" / "modules" / "deploy" / "images" / "training"
DOCKERFILE = Path(os.environ.get("TRAINING_DOCKERFILE_SRC", str(IMAGE / "Dockerfile")))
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
        # spec: changed: two stages on one pinned base; the first is named native
        self.assertEqual(2, len(froms), froms)
        for rest in froms:
            image = rest.split()[0]
            self.assertRegex(image, r"^(python|eclipse-temurin):[0-9][^@]*@sha256:[0-9a-f]{64}$", image)
        self.assertEqual(froms[0].split()[0], froms[1].split()[0], froms)
        self.assertRegex(froms[0], r" [Aa][Ss] native$", froms[0])
        self.assertNotIn("AS", [t.upper() for t in froms[1].split()], froms[1])
        self.assertNotEqual("native", froms[1].split()[0], froms[1])

    def test_the_service_user_is_set_after_every_root_step_and_is_not_root(self):
        words = [w for w, _ in self.steps]
        users = [r for w, r in self.steps if w == "USER"]
        self.assertEqual(["breaker"], users)
        last_root = max(i for i, w in enumerate(words) if w in ("RUN", "COPY"))
        self.assertLess(last_root, words.index("USER"), "a RUN or COPY after USER runs as root after the switch")

    def test_the_entrypoint_is_the_service_launcher_in_exec_form(self):
        entry = [r for w, r in self.steps if w == "ENTRYPOINT"]
        self.assertEqual(['["/opt/breaker/training/bin/training"]'], entry)

    def test_the_service_launcher_is_made_executable_in_the_image(self):
        # spec: renamed from ...both_launchers...; the trainer launcher now lives in the trainer-runner image
        runs = " ".join(r for w, r in self.steps if w == "RUN")
        self.assertIn("chmod 0755 /opt/breaker/training/bin/training", runs)

    def test_no_expose_and_no_secret_in_env_or_arg(self):
        words = [w for w, _ in self.steps]
        self.assertNotIn("EXPOSE", words)
        for word, rest in self.steps:
            if word in ("ENV", "ARG"):
                self.assertNotRegex(rest.upper(), r"SERVICE_KEY|SECRET|TOKEN|PASSWORD", rest)

    def test_the_service_image_installs_no_packages_with_pip_and_fetches_nothing(self):
        # spec: the service image holds no Python and no trainer; pip and fetch_assets moved to trainer-runner
        runs = " ".join(r for w, r in self.steps if w == "RUN")
        self.assertNotIn("pip", runs)
        self.assertNotIn("fetch_assets", runs)
        self.assertNotRegex(runs, r"\b(curl|wget)\b[^&]*https?://", "a download in the service image skips the pins")

    def test_the_service_image_holds_no_trainer_settings(self):
        # spec: the BREAKER_TRAINER_* and BREAKER_TRAINING_TRAINER settings moved to trainer-runner
        env = " ".join(r for w, r in self.steps if w == "ENV")
        self.assertNotIn("BREAKER_TRAINER", env)
        self.assertNotIn("BREAKER_TRAINING_TRAINER", env)

    def test_copies_come_only_from_the_service_installdist_tree(self):
        # spec: changed: three COPY shapes only
        words = [w for w, _ in self.steps]
        froms = [i for i, w in enumerate(words) if w == "FROM"]
        self.assertGreaterEqual(len(froms), 2, "the stage split is needed before the COPY shapes are checked")
        second_from = froms[1]
        native_lib = ["server/modules/training/build/install/training/lib/", "/stage/lib/"]
        final_tree = ["server/modules/training/build/install/training/", "/opt/breaker/training/"]
        final_native = ["--from=native", "--chown=root:root", "/stage/native/libsqlitejdbc.so",
                        "/opt/breaker/training/native/libsqlitejdbc.so"]
        seen = {"native_lib": 0, "final_tree": 0, "final_native": 0}
        for i, (word, rest) in enumerate(self.steps):
            if word != "COPY":
                continue
            self.assertNotRegex(rest, r"[*?\[]", "a wildcard in a COPY source or destination: " + rest)
            tokens = rest.split()
            if i < second_from and tokens == native_lib:
                seen["native_lib"] += 1
            elif i > second_from and tokens == final_tree:
                seen["final_tree"] += 1
            elif i > second_from and tokens == final_native:
                seen["final_native"] += 1
            else:
                self.fail("a COPY outside the three shapes, at instruction %d: %s" % (i, rest))
        self.assertEqual({"native_lib": 1, "final_tree": 1, "final_native": 1}, seen)

    def test_the_build_context_is_an_allowlist_of_exactly_the_copied_trees(self):
        lines = [l.strip() for l in IGNORE.read_text(encoding="ascii").splitlines() if l.strip() and not l.startswith("#")]
        self.assertEqual("*", lines[0])
        allows = sorted(l for l in lines if l.startswith("!"))
        self.assertEqual(["!server/modules/training/build/install/training/**", "!server/modules/training/trainer/**"], allows)


if __name__ == "__main__":
    unittest.main()
