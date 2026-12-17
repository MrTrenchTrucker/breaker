"""Text pins for the website key list and the website manifest step in the
release docs: docs/10-release-checklist.md (the owner steps) and the Release
keys paragraph of the deploy card (server/modules/deploy/AGENTS.md).

Each pin accepts the real text and rejects two broken samples. A sample edit
that did not change the text fails by itself, so a pin cannot pass on an
edit that never landed.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_release_web_files_doc.py
"""
import os
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

CHECKLIST = os.path.join(ROOT, "docs", "10-release-checklist.md")
CARD = os.path.join(ROOT, "server", "modules", "deploy", "AGENTS.md")

# docs/10 line 43: the owner's line about the public update-key list
LINE43_NEEDLE = "kept with the release tools"
DOC43_OLD = "it is public, but it is not committed either."
DOC43_WEB = "The website key list is committed at `server/modules/deploy/web-update-keys.txt`"
DOC43_APP = "The app's pinned keys are a separate list that changes only with a new app."
DOC43_PRIVATE = "The private keys are never committed."

# deploy card, Release keys, paragraph (b): one line
CARD_NEEDLE = "(b) The Ed25519 update-manifest key"
CARD_OLD_PHRASE = "no key is pinned in the repo"
CARD_OLD = "never committed, so no key is pinned in the repository; rotation later"
CARD_NEW = ("never committed; the website key list is committed at "
            "server/modules/deploy/web-update-keys.txt, and the app's pinned keys are a "
            "separate list that changes only with a new app; rotation later")
CARD_WEB = "the website key list is committed at server/modules/deploy/web-update-keys.txt"
CARD_APP = "the app's pinned keys are a separate list that changes only with a new app"

# docs/10 section 2: the new owner step, before the tag step
STEP_NEEDLE = "write-web-manifest.py"
SEC2 = "## 2. Bump and tag"
SEC3_FULL = "## 3. Build, sign, write the manifest, serve (the owner's machines)"
TAG_FULL = "- [ ] **owner** Tag that commit `app-vA.B.C.D` and push the tag."


def _read(path):
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def block_containing(text, needle):
    """The line that holds needle, with the lines indented under its bullet
    (six spaces). None unless exactly one line holds the needle."""
    lines = text.split("\n")
    hits = [i for i, ln in enumerate(lines) if needle in ln]
    if len(hits) != 1:
        return None
    start = hits[0]
    while start > 0 and lines[start].startswith("      "):
        start -= 1
    end = start + 1
    while end < len(lines) and lines[end].startswith("      "):
        end += 1
    return "\n".join(lines[start:end])


def _index(lines, prefix):
    hits = [i for i, ln in enumerate(lines) if ln.startswith(prefix)]
    return hits[0] if len(hits) == 1 else None


# ---- checks: each returns None when the text is right, else a reason ----

def check_doc43_old_gone(text):
    return "the old not-committed sentence is still in docs/10" if DOC43_OLD in text else None


def _doc43_block_has(text, part, reason):
    block = block_containing(text, LINE43_NEEDLE)
    if block is None:
        return "docs/10 line 43 is not found once"
    return None if part in block else reason


def check_doc43_web(text):
    return _doc43_block_has(text, DOC43_WEB, "docs/10 line 43 does not say the website key list is committed at the path")


def check_doc43_app(text):
    return _doc43_block_has(text, DOC43_APP, "docs/10 line 43 does not say the app's keys are a separate list")


def check_doc43_private(text):
    return _doc43_block_has(text, DOC43_PRIVATE, "docs/10 line 43 does not say the private keys are never committed")


def check_card_old_gone(text):
    return "the deploy card still says no key is pinned in the repo" if CARD_OLD_PHRASE in text else None


def _card_block_has(text, part, reason):
    block = block_containing(text, CARD_NEEDLE)
    if block is None:
        return "the deploy card paragraph (b) is not found once"
    return None if part in block else reason


def check_card_web(text):
    return _card_block_has(text, CARD_WEB, "the deploy card paragraph (b) does not name the website key list path")


def check_card_app(text):
    return _card_block_has(text, CARD_APP, "the deploy card paragraph (b) does not say the app's keys are a separate list")


def _step(text):
    return block_containing(text, STEP_NEEDLE)


def check_step_position(text):
    block = _step(text)
    if block is None:
        return "the website manifest step is not found once in docs/10"
    first = block.split("\n")[0]
    if not first.startswith("- [ ] **owner** "):
        return "the website manifest step is not an owner checkbox bullet"
    lines = text.split("\n")
    pos = _index(lines, first)
    sec2 = _index(lines, SEC2)
    sec3 = _index(lines, SEC3_FULL)
    tag = _index(lines, TAG_FULL)
    if None in (pos, sec2, sec3, tag):
        return "a section heading or the tag step is not found once in docs/10"
    if not (sec2 < pos < tag < sec3):
        return "the website manifest step must sit in section 2, before the tag step"
    return None


def check_step_parts(text):
    block = _step(text)
    if block is None:
        return "the website manifest step is not found once in docs/10"
    lines = block.split("\n")
    found = []
    for letter in "abcde":
        hits = [i for i, ln in enumerate(lines) if ln.startswith("      (%s) " % letter)]
        if len(hits) != 1:
            return "part (%s) of the website manifest step is not found once" % letter
        found.append(hits[0])
    if found != sorted(found):
        return "parts (a) to (e) of the website manifest step are out of order"
    return None


STEP_COMMANDS = (
    "write-web-manifest.py --version-name A.B.C.D --out server/modules/deploy/web-manifest.txt "
    "--sig-out server/modules/deploy/web-manifest.sig --key-file KEY",
    "sign-manifest.sh --key-file KEY --message-file web-manifest.txt",
    "the printed line is web-manifest.sig",
    "Commit `server/modules/deploy/web-manifest.txt` and `server/modules/deploy/web-manifest.sig`",
)


def check_step_commands(text):
    block = _step(text)
    if block is None:
        return "the website manifest step is not found once in docs/10"
    for command in STEP_COMMANDS:
        if command not in block:
            return "the website manifest step does not carry a required command or file name"
    return None


def check_step_fail_closed(text):
    block = _step(text)
    if block is None:
        return "the website manifest step is not found once in docs/10"
    e_line = [ln for ln in block.split("\n") if ln.startswith("      (e) ")]
    if len(e_line) != 1:
        return "part (e) of the website manifest step is not found once"
    for phrase in ("refuses to install without both files", "install refuses (fail closed)"):
        if phrase not in e_line[0]:
            return "part (e) does not say the release refuses to install without the files, and fails closed on an empty key file"
    return None


# ---- broken-sample builders (return the text unchanged when the target is absent) ----

def _move_after_tag(text):
    block = _step(text)
    if block is None or TAG_FULL + "\n" not in text:
        return text
    rest = text.replace(block + "\n", "", 1)
    return rest.replace(TAG_FULL + "\n", TAG_FULL + "\n" + block + "\n", 1)


def _move_into_section_three(text):
    block = _step(text)
    if block is None or SEC3_FULL not in text:
        return text
    rest = text.replace(block + "\n", "", 1)
    return rest.replace(SEC3_FULL, block + "\n\n" + SEC3_FULL, 1)


def replaced(source, pairs):
    """One broken sample per (old, new) pair, each applied alone to source."""
    return [source.replace(old, new, 1) for old, new in pairs]


def assert_pin(test, check, source, brokens):
    """The real text is accepted; every broken sample is rejected, and each
    sample must differ from the real text (an edit that did not land fails)."""
    test.assertIsNone(check(source), check.__name__)
    for index, broken in enumerate(brokens):
        with test.subTest(sample=index):
            test.assertTrue(broken != source, "sample edit did not apply: the target text is not in the file")
            test.assertIsNotNone(check(broken), "a broken sample was accepted by %s" % check.__name__)


class ReleaseDocsKeyListPins(unittest.TestCase):
    def setUp(self):
        self.docs = _read(CHECKLIST)
        self.card = _read(CARD)

    def test_doc43_old_sentence_gone(self):
        assert_pin(self, check_doc43_old_gone, self.docs, replaced(self.docs, [
            ("it is public. The website", "it is public, but it is not committed either. The website"),
            (DOC43_PRIVATE, DOC43_PRIVATE + " it is public, but it is not committed either.")]))

    def test_doc43_website_path(self):
        assert_pin(self, check_doc43_web, self.docs, replaced(self.docs, [
            (DOC43_WEB, "The website key list is kept at `server/modules/deploy/web-update-keys.txt`"),
            (DOC43_WEB, "The website key list is committed at `server/modules/deploy/keys.txt`")]))

    def test_doc43_app_list(self):
        assert_pin(self, check_doc43_app, self.docs, replaced(self.docs, [
            (DOC43_APP, "The app's pinned keys change with each release."), (DOC43_APP, "")]))

    def test_doc43_private_keys(self):
        assert_pin(self, check_doc43_private, self.docs, replaced(self.docs, [
            (DOC43_PRIVATE, "The private keys may be committed."), (DOC43_PRIVATE, "")]))

    def test_card_old_phrase_gone(self):
        assert_pin(self, check_card_old_gone, self.card, replaced(self.card, [
            (CARD_NEW, CARD_OLD),
            ("The public key is to be built into the app",
             "no key is pinned in the repo; the public key is to be built into the app")]))

    def test_card_website_path(self):
        assert_pin(self, check_card_web, self.card, replaced(self.card, [
            (CARD_WEB, "the website key list is kept at server/modules/deploy/web-update-keys.txt"),
            (CARD_WEB, "the website key list is committed at server/modules/deploy/keys.txt")]))

    def test_card_app_list(self):
        assert_pin(self, check_card_app, self.card, replaced(self.card, [
            (CARD_APP, "the app's pinned keys change with each release"), (CARD_APP, "")]))


class ReleaseDocsManifestStepPins(unittest.TestCase):
    def setUp(self):
        self.docs = _read(CHECKLIST)

    def test_step_position(self):
        assert_pin(self, check_step_position, self.docs,
                   [_move_after_tag(self.docs), _move_into_section_three(self.docs)])

    def test_step_parts(self):
        assert_pin(self, check_step_parts, self.docs, replaced(self.docs, [
            ("      (c) Sign it", "      (x) Sign it"),
            ("      (e) Tag the release commit", "      (d) Tag the release commit")]))

    def test_step_commands(self):
        assert_pin(self, check_step_commands, self.docs, replaced(self.docs, [
            ("--sig-out server/modules/deploy/web-manifest.sig ", ""),
            ("on the owner's machine with `sign-manifest.sh --key-file KEY --message-file web-manifest.txt`",
             "on the owner's machine with `sign-manifest.sh --message-file web-manifest.txt`")]))

    def test_step_fail_closed(self):
        assert_pin(self, check_step_fail_closed, self.docs, replaced(self.docs, [
            (" (fail closed)", ""),
            ("The release refuses to install without both files", "The release may install without both files")]))


if __name__ == "__main__":
    unittest.main()
