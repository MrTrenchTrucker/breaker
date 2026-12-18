"""Text pins for the service-key rotation wording in the sync-api card, in the comment
line of ServiceKeyFile.kt and in docs/06-sideload-and-install.md.

Each sentence of the Rotation paragraph, the comment line and the docs pointer must
sit exactly once in its file. The delete-and-restart procedure and the retired
sentences must be gone from each of those files. Every sentence is checked by the real
text being accepted, by a sample with a changed word being rejected, and by a sample
with the sentence removed being rejected. The pins read file text only and never
hard-code a line number.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_rotation_words_sync_api.py
"""
import os
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

FILES = {
    "card": os.path.join(ROOT, "server", "modules", "sync-api", "AGENTS.md"),
    "kotlin": os.path.join(ROOT, "server", "modules", "sync-api", "src", "main", "kotlin",
                           "dev", "breaker", "server", "syncapi", "servicecheck", "ServiceKeyFile.kt"),
    "doc": os.path.join(ROOT, "docs", "06-sideload-and-install.md"),
}

# The delete-and-restart procedure that must not appear, per file.
DELETE_AND_RESTART = {
    "card": "Rotation. Delete the key file, delete any file named service-key-*.tmp in the same folder, "
            "and start again",
    "kotlin": "// Rotation: delete the file and start again",
    "doc": "change it, see the sync-api card's Rotation section.",
}

# Sentences that were in the card before the rotation wording changed; none may remain.
RETIRED_CARD_SENTENCES = [
    "delete it by hand once the health check has passed",
    "checks health with health-check.sh",
    "puts back the key in place before the run",
    "Only a crash can leave a temporary or backup file",
    "puts the old key file back with its owner and mode, restores the whisper environment line, "
    "restarts the stack, and exits non-zero",
]

# name: (file key, the sentence, a word to change, its replacement)
SENTENCES = {
    "card_heading": (
        "card",
        "Rotation. Run `server/modules/deploy/scripts/rotate-service-key.sh` on the Docker host.",
        "Run", "Read"),
    "card_status_fake_docker": (
        "card",
        "The script is built and tested against a fake docker; it has not been run on a real stack.",
        "fake", "real"),
    "card_training_refusal": (
        "card",
        "It refuses to run while the training switch is on, because the training service mounts the "
        "same key file, and changes nothing then; it also refuses while a training container is "
        "running with the switch off, and changes nothing then.",
        "refuses", "accepts"),
    "card_stops_and_replaces": (
        "card",
        "It stops whisper-server and then sync-api, writes a fresh key to a temporary file in the key "
        "file's folder, and replaces the key file by rename, so the host key file is never deleted.",
        "never", "often"),
    "card_empty_directory": (
        "card",
        "A deleted host key file is bind-mounted into the compose stack as an empty directory, which the "
        "code refuses.",
        "empty", "absent"),
    "card_env_line_owner": (
        "card",
        "The script then changes the whisper environment line to the same key and keeps the env file's "
        "owner and group.",
        "same", "other"),
    "card_starts_forced_recreate": (
        "card",
        "It starts sync-api with a forced recreate, because a renamed key file is a different file and a "
        "plain start would keep the old mount, then starts whisper-server, and checks the stack health the "
        "way the install step does.",
        "forced", "plain"),
    "card_failure_before_rename": (
        "card",
        "A failure before the rename leaves the current key in place and restarts the stack with it.",
        "before", "after"),
    "card_failure_after_rename": (
        "card",
        "A failure after the rename makes the script try to put back the env file as it was before the "
        "run, byte for byte, then the old key file with its owner and mode, and to restart the stack; "
        "if one of those steps itself fails, the script says so and states what the key file and the "
        "env line hold, and the stack may be stopped: check it.",
        "says", "hides"),
    "card_signal_recovery": (
        "card",
        "A signal (hang up, interrupt or terminate) runs the same recovery as a failure at the same point, "
        "except after the script has finished the rotation: then the new key stays in place, the script says "
        "so and exits 0. A signal after the health check has passed but before the rotation is finished runs "
        "the failure recovery instead: the old key and the env line go back, the stack restarts with them, "
        "and the script exits 1, although the health check had passed.",
        "exits 1", "exits 0"),
    "card_leftover_after_failure": (
        "card",
        "A failed or interrupted rotation can leave a temporary or backup file in the key file's folder or "
        "the env file's folder; it holds key text: check which key the stack uses, from the health check or "
        "the whisper environment line, and then delete it by hand.",
        "by hand", "by script"),
    "card_leftover_rerun_refuses": (
        "card",
        "A rerun refuses while a copy of the old key or of the env file is left beside its file, names "
        "each copy, and prints the commands that resolve it.",
        "refuses", "accepts"),
    "card_success_removes_copy": (
        "card",
        "A run that succeeds removes its own copies of the old key and of the env file and leaves none; "
        "a copy that cannot be removed is named with its full path on stderr, and the run still succeeds.",
        "removes", "keeps"),
    "card_leftover_no_block": (
        "card",
        "A leftover temporary file never blocks a start, and a start does not remove it.",
        "never", "always"),
    "card_never_printed": (
        "card",
        "The key text is never printed.",
        "never", "always"),
    "kotlin_comment": (
        "kotlin",
        "// Rotation: the deploy script rotate-service-key.sh replaces this file by rename and never "
        "deletes it.",
        "never", "always"),
    "doc_pointer": (
        "doc",
        "   change it, run `rotate-service-key.sh` on the Docker host; it replaces the file by rename\n"
        "   (see the sync-api card's Rotation section).",
        "replaces", "deletes"),
}


def read(file_key):
    with open(FILES[file_key], encoding="utf-8") as fh:
        return fh.read()


def sentence_problem(text, sentence):
    """None unless the sentence occurs exactly once in the text."""
    found = text.count(sentence)
    if found != 1:
        return "the sentence must occur once (found %d)" % found
    return None


def procedure_problem(text, procedure):
    """None unless the delete-and-restart procedure is absent from the text."""
    if procedure in text:
        return "the delete-and-restart procedure is still present"
    return None


class RotationWordsSyncApi(unittest.TestCase):
    def setUp(self):
        self.texts = {file_key: read(file_key) for file_key in FILES}

    def _accepts(self, key):
        file_key, sentence, _word, _repl = SENTENCES[key]
        self.assertIsNone(sentence_problem(self.texts[file_key], sentence),
                          "the real text of %s must be accepted" % key)

    def _rejects_word_change(self, key):
        self._accepts(key)
        file_key, sentence, word, repl = SENTENCES[key]
        text = self.texts[file_key]
        broken = text.replace(sentence, sentence.replace(word, repl, 1), 1)
        self.assertNotEqual(broken, text, "the word sample must change the text of %s" % key)
        self.assertIsNotNone(sentence_problem(broken, sentence),
                             "a changed word in %s must be rejected" % key)

    def _rejects_removal(self, key):
        self._accepts(key)
        file_key, sentence, _word, _repl = SENTENCES[key]
        text = self.texts[file_key]
        broken = text.replace(sentence, "", 1)
        self.assertNotEqual(broken, text, "the removal sample must change the text of %s" % key)
        self.assertIsNotNone(sentence_problem(broken, sentence),
                             "a removed %s sentence must be rejected" % key)

    def _procedure_is_absent(self, file_key):
        self.assertIsNone(procedure_problem(self.texts[file_key], DELETE_AND_RESTART[file_key]),
                          "the delete-and-restart procedure must be gone from %s" % file_key)

    def _procedure_put_back_is_rejected(self, file_key):
        self._procedure_is_absent(file_key)
        broken = self.texts[file_key] + "\n" + DELETE_AND_RESTART[file_key] + "\n"
        self.assertIsNotNone(procedure_problem(broken, DELETE_AND_RESTART[file_key]),
                             "the delete-and-restart procedure put back into %s must be rejected" % file_key)


class RotationCardRetiredWording(unittest.TestCase):
    """The card names no health script and carries none of the retired sentences."""

    def test_sync_api_card_does_not_name_health_check_script(self):
        with open(FILES["card"], encoding="utf-8") as fh:
            text = fh.read()
        self.assertNotIn("health-check.sh", text,
                         "the sync-api card must not name health-check.sh")

    def test_retired_card_sentences_are_gone(self):
        with open(FILES["card"], encoding="utf-8") as fh:
            text = fh.read()
        for sentence in RETIRED_CARD_SENTENCES:
            self.assertNotIn(sentence, text,
                             "the retired sentence must be gone from the card: %r" % sentence)


def _test_method(action, key):
    def test(self):
        action(self, key)
    return test


for _key in SENTENCES:
    setattr(RotationWordsSyncApi, "test_%s_real_text_is_accepted" % _key,
            _test_method(RotationWordsSyncApi._accepts, _key))
    setattr(RotationWordsSyncApi, "test_%s_changed_word_is_rejected" % _key,
            _test_method(RotationWordsSyncApi._rejects_word_change, _key))
    setattr(RotationWordsSyncApi, "test_%s_removed_sentence_is_rejected" % _key,
            _test_method(RotationWordsSyncApi._rejects_removal, _key))

for _file_key in FILES:
    setattr(RotationWordsSyncApi, "test_procedure_absent_from_%s" % _file_key,
            _test_method(lambda self, k: RotationWordsSyncApi._procedure_is_absent(self, k), _file_key))
    setattr(RotationWordsSyncApi, "test_procedure_put_back_into_%s_is_rejected" % _file_key,
            _test_method(lambda self, k: RotationWordsSyncApi._procedure_put_back_is_rejected(self, k), _file_key))


if __name__ == "__main__":
    unittest.main()
