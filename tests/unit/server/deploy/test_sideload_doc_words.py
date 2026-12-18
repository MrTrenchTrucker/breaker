"""Text pins for the sideload and install sentences in docs/06-sideload-and-install.md
that the required wording replaces. Each changed sentence must sit once in the file,
the old wording must be gone, the real text is accepted, and two broken samples
(one word changed, the sentence removed) are rejected. The pins read the doc text
only and never hard-code a line number.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_sideload_doc_words.py
"""
import os
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

DOC = os.path.join(ROOT, "docs", "06-sideload-and-install.md")

# key: (new sentence, old wording that must be gone, one word to change, its replacement)
SENTENCES = {
    "downloads": (
        "A Downloads page on the web FE is built (`#download`): it shows the latest release's version, "
        "notes and SHA-256, and a download link when the APK address is on the same origin as the page.",
        "A Downloads page on the web FE is planned, not built.",
        "latest", "newest",
    ),
    "training": (
        "> Planned, not built: high-power mode (nothing in the app checks power-saving). Phrase training "
        "is built in the code: the server training service (tested in the Python tier, not run on a real "
        "server) and the phone-side training client.",
        "(neither the server-side training nor the phone-side download exists)",
        "Phrase", "Phrases",
    ),
    "high_power_step": (
        "3. **High-power mode** (F12): not built yet; skip this step.",
        "3. **Enable high-power mode** (F12)",
        "skip", "keep",
    ),
    "admin_view": (
        "> Built: the admin view in the web FE (shown to admins only), with the users, agent tokens, "
        "transcription store, settings and transcription service panels, and the server routes behind "
        "them. Not built in that view: the server health detail and the force update check.",
        "Planned, not built: the admin panels",
        "panels", "boards",
    ),
    "update_notice": (
        "- Breaker checks for updates **once a day** automatically. The app posts one notification per "
        "new version to every user who allows notifications, with the title \"Breaker update ready\" and "
        "the text \"Version X.Y.Z is available. Tap to install.\" Tapping it opens the About screen, where "
        "every signed-in user can install the update (**Install update**). Your data and settings are "
        "preserved.",
        "only an admin sees an offered update",
        "once a day", "once a week",
    ),
    "sync_cell": (
        "sync retries automatically when sync is on. Sync is on in debug builds and off in release builds "
        "until the sync release gate passes",
        "(it is not wired yet)",
        "debug", "test",
    ),
    "backup_clause": (
        "Both back up\n   the databases first, unless you pass `--no-backup`.",
        "   the databases first.\n",
        "unless", "if",
    ),
}


def problem(text, new, old):
    """None unless the new sentence occurs once and the old wording is absent."""
    found = text.count(new)
    if found != 1:
        return "the new sentence must occur once (found %d)" % found
    if old in text:
        return "the old wording is still present: %r" % old
    return None


class SideloadDocWordsPins(unittest.TestCase):
    def setUp(self):
        with open(DOC, encoding="utf-8") as fh:
            self.text = fh.read()

    def _accepts(self, key):
        new, old, _word, _repl = SENTENCES[key]
        self.assertIsNone(problem(self.text, new, old),
                          "the real text of %s must be accepted" % key)

    def _rejects_word_change(self, key):
        self._accepts(key)
        new, old, word, repl = SENTENCES[key]
        broken = self.text.replace(new, new.replace(word, repl, 1), 1)
        self.assertNotEqual(broken, self.text, "the word sample must change the text")
        self.assertIsNotNone(problem(broken, new, old),
                             "a changed word in %s must be rejected" % key)

    def _rejects_removal(self, key):
        self._accepts(key)
        new, old, _word, _repl = SENTENCES[key]
        broken = self.text.replace(new, "", 1)
        self.assertNotEqual(broken, self.text, "the removal sample must change the text")
        self.assertIsNotNone(problem(broken, new, old),
                             "a removed %s sentence must be rejected" % key)

    def test_downloads_real_text_is_accepted(self):
        self._accepts("downloads")

    def test_downloads_changed_word_is_rejected(self):
        self._rejects_word_change("downloads")

    def test_downloads_removed_sentence_is_rejected(self):
        self._rejects_removal("downloads")

    def test_training_real_text_is_accepted(self):
        self._accepts("training")

    def test_training_changed_word_is_rejected(self):
        self._rejects_word_change("training")

    def test_training_removed_sentence_is_rejected(self):
        self._rejects_removal("training")

    def test_high_power_step_real_text_is_accepted(self):
        self._accepts("high_power_step")

    def test_high_power_step_changed_word_is_rejected(self):
        self._rejects_word_change("high_power_step")

    def test_high_power_step_removed_sentence_is_rejected(self):
        self._rejects_removal("high_power_step")

    def test_admin_view_real_text_is_accepted(self):
        self._accepts("admin_view")

    def test_admin_view_changed_word_is_rejected(self):
        self._rejects_word_change("admin_view")

    def test_admin_view_removed_sentence_is_rejected(self):
        self._rejects_removal("admin_view")

    def test_update_notice_real_text_is_accepted(self):
        self._accepts("update_notice")

    def test_update_notice_changed_word_is_rejected(self):
        self._rejects_word_change("update_notice")

    def test_update_notice_removed_sentence_is_rejected(self):
        self._rejects_removal("update_notice")

    def test_sync_cell_real_text_is_accepted(self):
        self._accepts("sync_cell")

    def test_sync_cell_changed_word_is_rejected(self):
        self._rejects_word_change("sync_cell")

    def test_sync_cell_removed_sentence_is_rejected(self):
        self._rejects_removal("sync_cell")

    def test_backup_clause_real_text_is_accepted(self):
        self._accepts("backup_clause")

    def test_backup_clause_changed_word_is_rejected(self):
        self._rejects_word_change("backup_clause")

    def test_backup_clause_removed_sentence_is_rejected(self):
        self._rejects_removal("backup_clause")


if __name__ == "__main__":
    unittest.main()
