"""Text pins for the time limit of one transcription call and for the retries after it.

How long the phone waits is set on the phone and is shorter than the limit of the
server, so every place that explains the limit must say so and none may call it the
wait of the phone. The two checklists that count the retries must name the one
failure that has none. Comment marks and line breaks are taken out before a text is
compared, and a sample with the sentence removed or with one part changed is
rejected.

Run: python3 -B -m unittest discover -s tests/unit/server/whisper -p test_forward_timeout_words.py
"""
import os
import re
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

MODULE = "server/modules/whisper-server/"
KOTLIN = "kotlin/dev/breaker/server/whisper/config/"
ENV_EXAMPLE = "server/modules/deploy/.env.example"
README = MODULE + "README.md"
CARD = MODULE + "AGENTS.md"
CONFIG = MODULE + "src/main/" + KOTLIN + "WhisperConfig.kt"
CONFIG_TEST = MODULE + "src/test/" + KOTLIN + "WhisperConfigForwardTimeoutTest.kt"
THREATS = "docs/03-security-threat-model.md"
BUILD_ORDER = "docs/04-build-order.md"

PHONE = ("The phone does not wait that long: it gives up after its own server wait, 10 seconds unless changed, 60 at "
         "most. The time is for the website, for other clients and for the job itself.")
CLAUSE = "except after a request timeout: the transcription service had the job, so it is not asked again"

# (file, text, one part of it, the wrong part)
PINS = [(name, PHONE, "does not wait", "waits") for name in (ENV_EXAMPLE, README, CARD, CONFIG)] + [
    (THREATS, "3\u00d7 retry @10 s, %s (F28)" % CLAUSE, "except", "also"),
    (BUILD_ORDER, "the 3\u00d7 retry @10 s (%s) are built" % CLAUSE, "except", "also"),
]

# Each calls the limit of the server the wait of the phone.
UNTRUE = ("phone itself waits", "longest time the phone waits")


def words(name):
    """The text of a file without the marks that open a comment line, on one line."""
    with open(os.path.join(ROOT, name), encoding="utf-8") as handle:
        lines = [re.sub(r"^\s*(?:#|\*)\s", "", line) for line in handle.read().split("\n")]
    return re.sub(r"\s+", " ", " ".join(lines))


def problem(text, wanted):
    found = text.count(wanted)
    return None if found == 1 else "the text must be there once (found %d): %s" % (found, wanted)


class ForwardTimeoutWords(unittest.TestCase):
    def test_every_pinned_text_is_there_once(self):
        for name, wanted, _part, _wrong in PINS:
            with self.subTest(file=name):
                self.assertIsNone(problem(words(name), wanted))

    def test_a_changed_or_removed_text_is_rejected(self):
        for name, wanted, part, wrong in PINS:
            with self.subTest(file=name):
                text = words(name)
                for sample in (text.replace(wanted, wanted.replace(part, wrong, 1), 1),
                               text.replace(wanted, "", 1)):
                    self.assertNotEqual(sample, text, "the sample edit did not apply")
                    self.assertIsNotNone(problem(sample, wanted))

    def test_no_place_calls_the_limit_the_wait_of_the_phone(self):
        for name in (ENV_EXAMPLE, README, CARD, CONFIG, CONFIG_TEST):
            for unwanted in UNTRUE:
                with self.subTest(file=name, text=unwanted):
                    self.assertNotIn(unwanted, words(name))


if __name__ == "__main__":
    unittest.main()
