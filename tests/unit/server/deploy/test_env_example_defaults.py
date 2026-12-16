"""Pins for the trainer runner memory default in the deploy env example.

The example must carry, as an uncommented line, the same default the compose
file falls back to, and only the names the compose file requires with ':?' may
be left empty (preflight refuses an empty required name). Both files are read
as text; nothing is built or run.

Run: python3 -m unittest discover -s tests/unit/server/deploy -p 'test_env_example_defaults.py'
"""
import re
import unittest
from pathlib import Path

DEPLOY = Path(__file__).resolve().parents[4] / "server" / "modules" / "deploy"
EXAMPLE = DEPLOY / ".env.example"
COMPOSE = DEPLOY / "docker-compose.yml"
NAME = "TRAINER_RUNNER_MEM_LIMIT"


def _lines(path):
    return path.read_text(encoding="utf-8").splitlines()


def example_value(name):
    """The value of the uncommented NAME= line of the example, or None."""
    found = [line.split("=", 1)[1] for line in _lines(EXAMPLE) if line.startswith(name + "=")]
    return found[-1] if found else None


def compose_default(name):
    """The text after ':-' in the compose interpolation of NAME, or None."""
    match = re.search(r"\$\{%s:-([^}]*)\}" % re.escape(name),
                      COMPOSE.read_text(encoding="utf-8"))
    return match.group(1) if match else None


def example_comment_above(name):
    """The contiguous comment lines directly above the uncommented NAME= line."""
    lines = _lines(EXAMPLE)
    for index, line in enumerate(lines):
        if line.startswith(name + "="):
            block = []
            for previous in reversed(lines[:index]):
                if not previous.startswith("#"):
                    break
                block.append(previous)
            return "\n".join(reversed(block))
    return ""


def compose_required_names():
    """Every NAME the compose file interpolates with ':?' outside a whole-line comment."""
    names = set()
    for line in _lines(COMPOSE):
        if line.strip().startswith("#"):
            continue
        names.update(re.findall(r"\$\{([A-Z][A-Z0-9_]*):\?", line))
    return names


def empty_example_names():
    """The NAME of every uncommented NAME= line of the example whose value is empty."""
    names = []
    for line in _lines(EXAMPLE):
        if line.startswith("#") or "=" not in line:
            continue
        name, value = line.split("=", 1)
        if value == "":
            names.append(name)
    return names


class ExampleDefaults(unittest.TestCase):

    def test_the_example_line_is_1600m(self):
        self.assertEqual(
            "1600m", example_value(NAME),
            "the uncommented %s line of the env example must carry 1600m" % NAME)

    def test_the_example_value_equals_the_compose_default(self):
        self.assertEqual(
            compose_default(NAME), example_value(NAME),
            "the env example value of %s must equal the default after ':-' "
            "in the compose file" % NAME)

    def test_only_names_compose_requires_may_be_empty(self):
        required = compose_required_names()
        empty = sorted(empty_example_names())
        offenders = [name for name in empty if name not in required]
        self.assertEqual(
            [], offenders,
            "empty NAME= lines in the env example: %s; compose does not require "
            "these with ':?': %s" % (empty, offenders))

    def test_the_comment_above_the_line_records_the_scratch_measurement(self):
        block = example_comment_above(NAME)
        self.assertNotIn("Empty means", block,
                         "the comment above %s must not say 'Empty means'" % NAME)
        self.assertNotIn("has to be measured again", block,
                         "the comment above %s must not say the figure has to be "
                         "measured again" % NAME)
        self.assertIn("measured again with the scratch folder on the /tmp tmpfs", block,
                      "the comment above %s must say 1600m was measured again with "
                      "the scratch folder on the /tmp tmpfs" % NAME)
        self.assertIn("1,105,952,768 B", block,
                      "the comment above %s must carry the measured tmpfs figure" % NAME)


if __name__ == "__main__":
    unittest.main()
