"""Text pins for what a server owner trusts: decisions/ADR-063-per-server-signing.md,
docs/06-sideload-and-install.md, the header and the one warning of
server/modules/deploy/scripts/verify-web-manifest.sh, and what
decisions/ADR-058-website-keeps-its-own-session.md, the deploy card and the
comments of install.sh and update.sh say of the website signature. Each pinned
text must be there once, white space aside, and a sample with it removed or with one part
changed is rejected. A text that promises more must be absent.

The header describes what install.sh, update.sh and rollback.sh do, so the lines
that hand the option on are pinned here too. How the three scripts behave without
a website key is held in test_web_without_key.py, which runs them.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_owner_trust_words.py
"""
import hashlib
import os
import re
import shutil
import subprocess
import tempfile
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

DEPLOY = os.path.join("server", "modules", "deploy")
SCRIPTS = os.path.join(DEPLOY, "scripts")
ADR = os.path.join("decisions", "ADR-063-per-server-signing.md")
SIDELOAD = os.path.join("docs", "06-sideload-and-install.md")
VERIFY = os.path.join(SCRIPTS, "verify-web-manifest.sh")
INSTALL = os.path.join(SCRIPTS, "install.sh")
UPDATE = os.path.join(SCRIPTS, "update.sh")
CARD = os.path.join(DEPLOY, "AGENTS.md")
SESSION_ADR = os.path.join("decisions", "ADR-058-website-keeps-its-own-session.md")
KEY_LIST = os.path.join(DEPLOY, "web-update-keys.txt")

# (file, text, one part of it, the wrong part). For VERIFY only the header is
# read, for the other scripts only the comment lines.
PINS = {
    "adr_no_direct_way": (
        ADR, "The project holds no key that a phone accepts, so it cannot send a phone an update directly, and an "
        "owner does not depend on the project to publish one.", "directly", "at all"),
    "adr_nobody_looks": (
        ADR, "But a server that serves no app or an older one fetches the app release of the project at its next "
        "install or update, signs it and serves it, and nobody looks at it first.",
        "nobody looks", "the owner looks"),
    "adr_who_reaches_phones": (
        ADR, "Whoever can change that release at GitHub therefore reaches the phones of every server that takes its "
        "app from there.",
        "every server", "no server"),
    "adr_way_out": (
        ADR, "An owner who does not want that sets `BREAKER_APP_RELEASE_BASE=none`.", "=none", "=off"),
    "adr_own_build": (
        ADR, "An app built from source needs that line too: without it, an update that brings a newer app fetches "
        "the release and serves it in place of the owner's build.", "needs that line too", "does not need that line"),
    "adr_app_only": (
        ADR, "The line covers the app only: the server's own programs come from `--remote`, and they run on the "
        "machine that holds the keys.", "the app only", "the server too"),
    "doc_no_direct_way": (
        SIDELOAD, "**What you trust.** The project has no key that your phones accept, so it cannot send them an "
        "update directly.", "directly", "at all"),
    "doc_nobody_looks": (
        SIDELOAD, "But at an install or update, when your server serves no app or an older one, it fetches the app "
        "release of the project, signs it with your keys and serves it, and nobody looks at it first.", "nobody looks", "you look"),
    "doc_who_reaches_phones": (
        SIDELOAD, "So whoever can change that release at GitHub reaches the phones of every server that takes its app "
        "from there.",
        "every server", "no server"),
    "doc_checksum": (
        SIDELOAD, "The checksum does not protect you from that: it comes from the same place as the app and shows "
        "only that the download is undamaged.", "does not protect", "protects"),
    "doc_way_out": (
        SIDELOAD, "If you do not want this, set `BREAKER_APP_RELEASE_BASE=none` in `stack.env`, and your server "
        "fetches no app.", "fetches no app", "fetches every app"),
    "doc_own_build": (
        SIDELOAD, "With that line in place you can build the app from source and publish it by hand "
        "(`docs/10-release-checklist.md`, section 3).", "With that line in place", "Without that line"),
    "doc_own_build_replaced": (
        SIDELOAD, "Without the line, an update that brings a newer app fetches the release and serves it in place "
        "of yours.", "Without the line", "With the line"),
    "doc_app_only": (
        SIDELOAD, "The line covers the app only: the server's own programs and the website come from your `--remote`, "
        "and the programs run on the machine that holds the keys.",
        "the app only", "the server too"),
    "doc_website": (
        SIDELOAD, "The website files are used without a signature check while neither the release nor your server "
        "names a website key.", "without a", "after a"),
    "doc_website_line": (
        SIDELOAD, "Install and update then say so in one line: `this release and the installed one name no key for "
        "the website, so the website files are used without a signature check`.", "name no key", "name a key"),
    "header_checked_unless": (
        VERIFY, "The signature is checked unless --allow-unsigned-web is given.", "unless", "even when"),
    "header_three_scripts": (
        VERIFY, "install.sh, update.sh and rollback.sh give it by themselves while neither the release nor the "
        "installed state names a website key (deploy_web_keyless in deploy-common.sh)", "by themselves", "never"),
    "header_empty_list": (
        VERIFY, "the key list of this repository, web-update-keys.txt, is empty.", "is empty", "holds a key"),
    "header_hashes_only": (
        VERIFY, "Without the check only the file hashes are compared with the manifest, and nobody vouches for the "
        "manifest.", "nobody vouches", "the owner vouches"),
    "header_no_manifest": (
        VERIFY, "When neither side names a key and the release has neither a manifest nor a signature file, the three "
        "scripts do not run this one, and nothing is compared.", "nothing is compared", "the hashes are compared"),
    "header_key_file": (
        VERIFY, "An absent key file is always refused. One without a key is refused when the signature is checked.",
        "when the signature is checked", "always"),
    "install_signature": (
        INSTALL, "Once this release or the installed state names a website key, the signature is verified BEFORE any "
        "manifest line is trusted, unless --allow-unsigned-web is given; while neither names one, the install goes "
        "on without the signature check and says so in one line.", "without the", "after the"),
    "install_compare": (
        INSTALL, "When the release has a manifest, the whole served set is compared with it, so a file the "
        "manifest does not list,", "When the release has", "Whether or not the release has"),
    "update_signature": (
        UPDATE, "Once this release or the installed state names a website key, the signature is verified BEFORE any "
        "manifest line is trusted, unless --allow-unsigned-web is given; while neither names one, the update goes "
        "on without the signature check and says so in one line.", "without the", "after the"),
    "update_compare": (
        UPDATE, "When the release has a manifest, the whole served set is compared with it.", "When the release has",
        "Whether or not the release has"),
    "card_option": (
        CARD, "`--allow-unsigned-web`, which whoever starts `install.sh` or `update.sh` can give by hand, skips the "
        "signature with a warning every run.", "can give", "cannot give"),
    "session_adr_signing": (
        SESSION_ADR, "Once the release or the installed state names a website key, the website files are signed at "
        "release with the owner's key, and the installer and the update refuse website files that are unsigned or "
        "that do not match the signed list.", "Once", "Before"),
    "session_adr_no_key": (
        SESSION_ADR, "Until one is named, install, update and rollback go on without the signature check and say so "
        "in one line (ADR-063, point 6).", "without the", "after the"),
    "session_adr_no_manifest": (
        SESSION_ADR, "When the release then has neither a manifest nor a signature file, nothing is compared.",
        "nothing is", "every file is"),
    "session_adr_reason": (
        SESSION_ADR, "Once a website key is named (point 4), signing at release and refusing changed files means an "
        "install or update cannot quietly ship a changed page;", "Once", "Before"),
}

# (file, text): each says more than the code does.
ABSENT = (
    (ADR, "cannot push an update to anybody's phone"),
    (ADR, "or builds the app from source"),
    (SIDELOAD, "cannot push an update to anybody's phone"),
    (SIDELOAD, "you can build the app from source instead"),
    (VERIFY, "is for source/dev installs"),
    (VERIFY, "FAILS CLOSED"),
    (VERIFY, "a manifest nobody signed is never read for its hashes"),
    (VERIFY, "refuse a website swap the signed manifest cannot vouch for"),
    (INSTALL, "The signature is verified BEFORE any manifest line is trusted"),
    (UPDATE, "The signature is verified BEFORE any manifest line is trusted"),
    (INSTALL, "The whole served set is compared with the manifest"),
    (UPDATE, "The whole served set is compared with the manifest"),
    (CARD, "source and development installs only"),
    (SESSION_ADR, "The website files are signed at release with the owner's key."),
    (SESSION_ADR, "- Signing at release and refusing changed files means"),
)

WARNING = ("verify-web-manifest.sh: WARNING: --allow-unsigned-web is set. The signature of the website manifest is "
           "NOT checked. The file hashes are compared with the manifest, but nobody vouches for that list.\n")

PAGE = "a page\n"

# How each script turns 'no website key on either side' into the option of the verifier.
KEYLESS_ON = {"install.sh": "ALLOW_UNSIGNED_WEB=1", "update.sh": "ALLOW_UNSIGNED_WEB=1",
              "rollback.sh": "WEB_KEYLESS=1"}
OPTION_LINE = '[ "$_dvw_unsigned" = 1 ] && set -- "$@" --allow-unsigned-web'


def read(name):
    with open(os.path.join(ROOT, name), encoding="utf-8") as handle:
        return handle.read()


def header(script):
    """The leading comment lines after the first line, without their marks."""
    lines = []
    for line in script.split("\n")[1:]:
        if not line.startswith("#"):
            break
        lines.append(line[1:])
    return "\n".join(lines)


def comments(script):
    """Every line that is a comment and nothing else, without its mark."""
    return "\n".join(line[1:] for line in script.split("\n") if line.startswith("#"))


def words(name):
    text = read(name)
    if name == VERIFY:
        text = header(text)
    elif name.endswith(".sh"):
        text = comments(text)
    return re.sub(r"\s+", " ", text)


def problem(text, wanted):
    found = text.count(wanted)
    return None if found == 1 else "the text must be there once (found %d): %s" % (found, wanted)


def keyless_problem(script, switch):
    """None when the keyless branch sets the switch, the verifier gets it as its
    seventh argument, and the verifier is left out only without the two files."""
    branch = re.search(r"^if deploy_web_keyless .*?^fi$", script, re.M | re.S)
    if branch is None:
        return "no branch asks deploy_web_keyless"
    if not re.search(r"^    %s$" % re.escape(switch), branch.group(0), re.M):
        return "the branch does not set %s" % switch
    if not re.search(r"^    if deploy_web_no_manifest .*\n        WEB_NO_MANIFEST=1$", branch.group(0), re.M):
        return "the branch does not ask deploy_web_no_manifest"
    call = re.search(r'deploy_verify_web ((?:"[^"]*"|\\\n|[ 0])+)', script[branch.end():])
    if call is None:
        return "no call of deploy_verify_web after the branch"
    given = re.findall(r'"[^"]*"|\b0\b', call.group(1))
    wanted = '"$%s"' % switch.split("=")[0]
    if len(given) < 7 or given[6] != wanted:
        return "the seventh argument of deploy_verify_web is not %s" % wanted
    return None


class OwnerTrustWords(unittest.TestCase):
    def test_every_pinned_text_is_there_once(self):
        for key, (name, wanted, _part, _wrong) in PINS.items():
            with self.subTest(pin=key):
                self.assertIsNone(problem(words(name), wanted))

    def test_a_changed_or_removed_text_is_rejected(self):
        for key, (name, wanted, part, wrong) in PINS.items():
            with self.subTest(pin=key):
                text = words(name)
                for sample in (text.replace(wanted, wanted.replace(part, wrong, 1), 1),
                               text.replace(wanted, "", 1)):
                    self.assertNotEqual(sample, text, "the sample edit did not apply")
                    self.assertIsNotNone(problem(sample, wanted))

    def test_the_texts_that_promise_more_are_absent(self):
        for name, unwanted in ABSENT:
            with self.subTest(text=unwanted):
                self.assertNotIn(unwanted, words(name))

    def test_the_header_reader_stops_at_the_code(self):
        text = header(read(VERIFY))
        self.assertIn("Usage:", text)
        self.assertNotIn("umask", text)
        self.assertNotIn("1. the signature", text)

    def test_the_comment_reader_leaves_the_code_out(self):
        text = comments("# one\necho two\n    # three\n# four\n")
        self.assertEqual(text, " one\n four")


class WhatTheHeaderDescribes(unittest.TestCase):
    def test_no_website_key_leads_to_the_option_in_the_three_scripts(self):
        for name, switch in KEYLESS_ON.items():
            with self.subTest(script=name):
                script = read(os.path.join(SCRIPTS, name))
                self.assertIsNone(keyless_problem(script, switch))
                sample = script.replace("\n    %s\n" % switch, "\n")
                self.assertNotEqual(sample, script, "the sample edit did not apply")
                self.assertIsNotNone(keyless_problem(sample, switch))

    def test_the_shared_helper_hands_the_option_on(self):
        self.assertEqual(read(os.path.join(SCRIPTS, "deploy-common.sh")).count(OPTION_LINE), 1)

    def test_the_line_quoted_for_the_owner_is_the_one_that_is_printed(self):
        printed = re.findall(r"^DEPLOY_WEB_KEYLESS_LINE='([^']*)'$",
                             read(os.path.join(SCRIPTS, "deploy-common.sh")), re.M)
        self.assertEqual(len(printed), 1)
        self.assertIsNone(problem(words(SIDELOAD), "in one line: `%s`." % printed[0]))
        for name in ("install.sh", "update.sh"):
            with self.subTest(script=name):
                self.assertIn("printf '%s: %%s\\n' \"$DEPLOY_WEB_KEYLESS_LINE\"" % name[:-3],
                              read(os.path.join(SCRIPTS, name)))

    def test_the_key_list_of_the_repository_is_empty(self):
        self.assertEqual(read(KEY_LIST).strip(), "", "a key is listed: the header says that the list is empty")


class TheWarning(unittest.TestCase):
    """The real script with a docker stand-in that copies a site of one file."""

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="breaker-owner-trust-")
        self.addCleanup(shutil.rmtree, self.tmp, True)
        stub = self.file("docker", '#!/bin/sh\n[ "$1" = create ] && echo c0ffee\n'
                                   '[ "$1" = cp ] && cp -R "$STUB_SITE/." "$3/"\nexit 0\n')
        os.chmod(stub, 0o755)
        os.mkdir(os.path.join(self.tmp, "site"))
        self.file(os.path.join("site", "index.html"), PAGE)

    def file(self, name, text):
        path = os.path.join(self.tmp, name)
        with open(path, "w", encoding="utf-8") as handle:
            handle.write(text)
        return path

    def run_script(self, *options, page=PAGE):
        env = dict(os.environ, PATH=self.tmp + os.pathsep + os.environ["PATH"], TMPDIR=self.tmp,
                   STUB_SITE=os.path.join(self.tmp, "site"))
        listed = "1.2.3.4\nindex.html %s\n" % hashlib.sha256(page.encode("utf-8")).hexdigest()
        done = subprocess.run(
            ["sh", os.path.join(ROOT, VERIFY), "--image", "site:test",
             "--manifest", self.file("web-manifest.txt", listed),
             "--signature", self.file("web-manifest.sig", "none\n"),
             "--keys", self.file("web-update-keys.txt", ""), *options],
            capture_output=True, text=True, env=env, timeout=60)
        return done.returncode, done.stdout, done.stderr

    def test_the_option_warns_and_takes_files_that_match(self):
        self.assertEqual(self.run_script("--allow-unsigned-web"), (0, "1 files verified\n", WARNING))

    def test_the_option_warns_and_refuses_a_file_that_differs(self):
        self.assertEqual(
            self.run_script("--allow-unsigned-web", page="another page\n"),
            (1, "", WARNING + "verify-web-manifest.sh: refused: a file in the image does not match its manifest "
                              "hash: index.html\n"))

    def test_without_the_option_a_list_without_a_key_is_refused(self):
        self.assertEqual(
            self.run_script(),
            (1, "", "verify-web-manifest.sh: refused: the web update key file is empty; nothing can be verified\n"))


if __name__ == "__main__":
    unittest.main()
