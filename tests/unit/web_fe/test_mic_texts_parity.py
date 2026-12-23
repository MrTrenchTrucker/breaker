import os
import re
import unittest

# The Home microphone words are the app's own words. This test reads the app's Home texts and
# the Home wiring from the repository and fails, naming the constant, when a word of MIC_TEXT
# differs from the app. Each value is compared with the app source, never with a copy of it.
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
HOME_TEXTS_REL = "android/ui/src/main/kotlin/dev/breaker/dictation/ui/screen/home/HomeTexts.kt"
HOME_ENTRY_REL = "android/ui/src/main/kotlin/dev/breaker/dictation/ui/HomeEntry.kt"
MIC_TEXTS_REL = "server/modules/web-fe/src/main/resources/web/js/mic-texts.js"


def read_text(relative):
    with open(os.path.join(ROOT, relative), "r", encoding="utf-8") as handle:
        return handle.read()


HOME_TEXTS = read_text(HOME_TEXTS_REL)
HOME_ENTRY = read_text(HOME_ENTRY_REL)
MIC_TEXTS = read_text(MIC_TEXTS_REL)


def mic_text_table(source):
    """Return (frozen, {key: value}) for the MIC_TEXT literal of mic-texts.js."""
    match = re.search(r"export const MIC_TEXT = (Object\.freeze\()?\{(.*?)\}\)?;", source, re.S)
    if match is None:
        return False, {}
    frozen = match.group(1) is not None
    return frozen, dict(re.findall(r"(\w+):\s*'([^']*)'", match.group(2)))


class MicTextsParityTest(unittest.TestCase):

    def app_text(self, source, name, file_label):
        # The text of one app constant: `const val NAME = "text"`, declared exactly once in the source.
        found = re.findall(r'const val %s = "([^"]*)"' % re.escape(name), source)
        self.assertEqual(len(found), 1,
                         "%s: %s must be declared exactly once as a string constant" % (file_label, name))
        return found[0]

    def test_mic_text_is_frozen_table_of_talk_cancel_send_sending(self):
        frozen, values = mic_text_table(MIC_TEXTS)
        self.assertTrue(frozen, "mic-texts.js: MIC_TEXT is not frozen")
        self.assertEqual(sorted(values), ["cancel", "send", "sending", "talk"],
                         "mic-texts.js: MIC_TEXT must hold exactly talk, cancel, send and sending")

    def test_mic_text_talk_equals_app_tap_to_talk(self):
        _frozen, values = mic_text_table(MIC_TEXTS)
        self.assertEqual(values.get("talk"), self.app_text(HOME_TEXTS, "TAP_TO_TALK", HOME_TEXTS_REL),
                         "MIC_TEXT.talk differs from the app constant HomeTexts.TAP_TO_TALK")

    def test_mic_text_cancel_equals_app_cancel(self):
        _frozen, values = mic_text_table(MIC_TEXTS)
        self.assertEqual(values.get("cancel"), self.app_text(HOME_TEXTS, "CANCEL", HOME_TEXTS_REL),
                         "MIC_TEXT.cancel differs from the app constant HomeTexts.CANCEL")

    def test_mic_text_send_equals_app_done_and_home_entry_wires_it(self):
        _frozen, values = mic_text_table(MIC_TEXTS)
        self.assertEqual(values.get("send"), self.app_text(HOME_TEXTS, "DONE", HOME_TEXTS_REL),
                         "MIC_TEXT.send differs from the app constant HomeTexts.DONE")
        self.assertIsNotNone(re.search(r"val DONE: String get\(\) = HomeTexts\.DONE", HOME_ENTRY),
                             "HomeEntry.kt: the DONE companion value does not read HomeTexts.DONE")
        self.assertIsNotNone(re.search(r"val CANCEL: String get\(\) = HomeTexts\.CANCEL", HOME_ENTRY),
                             "HomeEntry.kt: the CANCEL companion value does not read HomeTexts.CANCEL")

    def test_mic_text_sending_is_page_word_sending(self):
        _frozen, values = mic_text_table(MIC_TEXTS)
        self.assertEqual(values.get("sending"), "Sending",
                         "mic-texts.js: MIC_TEXT.sending is not the page word Sending")
        self.assertIsNone(re.search(r"const val SENDING\b", HOME_TEXTS),
                          "HomeTexts.kt declares a SENDING constant: MIC_TEXT.sending must be pointed at it")


if __name__ == "__main__":
    unittest.main()
