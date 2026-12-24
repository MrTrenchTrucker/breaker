"""Text pins for the first account in the documents: it needs no code, whoever
opens the address first becomes the admin until it exists, and a clean install
is the way out. The record is decisions/ADR-064-first-account-needs-no-code.md;
it replaces two points of ADR-043. Each pinned text must be there once, white
space aside, and a sample with it removed or with one part changed is rejected.
No document or card may ask for a code.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_first_account_docs.py
"""
import os
import re
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

ADR = "decisions/ADR-064-first-account-needs-no-code.md"
LOCK = "decisions/ADR-043-registration-lock-and-first-admin-install-code.md"
INDEX = "decisions/README.md"
THREATS = "docs/03-security-threat-model.md"
RISKS = "docs/05-decisions-and-risks.md"
SIDELOAD = "docs/06-sideload-and-install.md"
SYNC_CARD = "server/modules/sync-api/AGENTS.md"
SYNC_README = "server/modules/sync-api/README.md"
DEPLOY_CARD = "server/modules/deploy/AGENTS.md"
CONTRACT_CARD = "shared/modules/api-contracts/AGENTS.md"

# (file, text, one part of it, the wrong part)
PINS = {
    "lock_invites": (
        LOCK, "the sentence of point 4 on invites stays in force", "stays in force", "is replaced"),
    "adr_status": (ADR, "**Status:** accepted", "accepted", "proposed"),
    "adr_approval": (
        ADR, '"We can drop it, that works for me. And we can do that before we label it version one point zero '
        'on GitHub. I am okay with that."', "We can drop it", "We can keep it"),
    "adr_owner_rule": (
        ADR, '"If no accounts then no sign in and only first sign up. If account, then no admin first sign in but '
        'maby open sign up for normal accounts if turned on. That should probably be the logic gate."',
        "If account", "If no account"),
    "adr_risk": (
        ADR, "**Until the first account exists, whoever opens the address first becomes the admin.**",
        "whoever opens the address first", "the owner"),
    "adr_limit_is_no_guard": (
        ADR, "It does not keep a stranger out: one request is enough.", "does not keep", "keeps"),
    "adr_internet": (
        ADR, "is outside this check: the owner closes it until the first account exists", "closes", "opens"),
    "adr_line_twice": (
        ADR, "prints one line twice: as soon as that check has passed, and as its very last line", "twice", "once"),
    "adr_known_limit": (
        ADR, "**Known limit:** a server of an older version asks for its install code at the first account.",
        "asks for", "does not ask for"),
    "threat_model_risk": (
        THREATS, "**Accepted risk (ADR-064):** until the first account exists, whoever opens the address first "
        "becomes the admin.", "Accepted risk", "Closed risk"),
    "decision_title": (
        RISKS, "first account is admin, no code needed.", "no code needed", "install code required"),
    "decision_risk": (
        RISKS, "The first account needs no code: until it exists, whoever opens the address first becomes the "
        "admin", "whoever opens the address first", "the owner"),
    "risk_row": (
        RISKS, "Open until the first account exists: whoever opens the address first becomes the admin (ADR-064)",
        "Open until", "Closed until"),
    "owner_makes_it_at_once": (
        SIDELOAD, "**Open it in a browser at once and make the first account, which becomes the admin**",
        "at once", "some day"),
    "owner_risk": (
        SIDELOAD, "whoever opens the address first becomes the admin of your server", "admin", "guest"),
    "owner_sees_it_twice": (
        SIDELOAD, "You see the line twice: as soon as the server answers, and again as the very last line",
        "twice", "once"),
    "owner_form": (
        SIDELOAD, "The page opens with the form **Set up the admin account** by itself while the server has no account.",
        "no account", "an account"),
    "missing_data_form": (
        SIDELOAD, "or the website shows the form **Set up the admin account** there", "shows", "hides"),
    "adr_website": (
        ADR, "The website of a server without an account offers the first sign-up alone.", "alone", "beside Log In"),
    "adr_setup_answer": (
        ADR, "and nothing else: no number of accounts and no name.", "no number", "the number"),
    "owner_link": (
        SIDELOAD, "press **First time on this server? Set up the admin account**", "admin", "user"),
    "owner_after_a_stop": (
        SIDELOAD, "the server can be up although you were given no address. Open the address of your server "
        "yourself and make the account", "can be up", "is down"),
    "owner_internet": (
        SIDELOAD, "**If the server can be reached from the internet**, through a proxy, a port forward or a public "
        "address of your provider, anyone there can be first. Close that way until the account exists, also before "
        "a clean install.", "Close that way until", "Close that way after"),
    "owner_plain_address": (
        SIDELOAD, "Make the account at `http://<server address>:<port>` (`BREAKER_BIND_ADDR` and "
        "`BREAKER_PROXY_PORT` in `stack.env`), even when the line names the address you gave with `--public-url`.",
        "even when", "but not when"),
    "owner_closed_after": (
        SIDELOAD, "After the first account, registration is closed until you open it.", "closed until you open",
        "open until you close"),
    "owner_signs_in_first": (
        SIDELOAD, "First try to sign in with the name and password you chose", "First try", "Do not try"),
    "owner_way_out": (SIDELOAD, "The way out is a clean install.", "clean install", "new password"),
    "way_out_costs": (
        SIDELOAD, "It deletes every account, every transcription, every agent token, the recordings and results that "
        "wait on the server, and all that was set in the **Admin** part, the transcription service too. With training "
        "on, the recorded phrases and the trained models go as well.", "deletes", "keeps"),
    "way_out_backup": (
        SIDELOAD, "Only a backup in `/var/backups/breaker`, if there is one, holds a copy, without the "
        "recordings that wait and without training, and Breaker has no command that puts it back.",
        "has no command", "has a command"),
    "way_out_only_when_new": (
        SIDELOAD, "So do it only on a new server, where nobody has made an account you want to keep.",
        "only on a new server", "on any server"),
    "way_out_commands": (
        SIDELOAD, "so that no compose file plays a part: cd / docker compose -p breaker down docker volume rm "
        "breaker_breaker_sync_api_data breaker_breaker_whisper_data With training on, remove the volume "
        "`breaker_breaker_training_data` in the same way. Then go back to the checkout and run the installer again "
        "(Step 1.2).", "cd / ", ""),
    "way_out_keeps": (
        SIDELOAD, "The file `stack.env` and your keys in `/etc/breaker` stay.", "stay", "go too"),
    "update_makes_none": (SIDELOAD, "**An update makes no account.**", "makes no", "makes an"),
    "missing_data_opens_it": (
        SIDELOAD, "A server whose data volume is missing or empty, by mistake too, has no account and is open to "
        "the first sign-up again.", "is open", "is closed"),
    "missing_data_look_first": (
        SIDELOAD, "(`cd /`, then `docker compose -p breaker stop`) and look for the data before anybody signs up.",
        "before", "after"),
    "missing_data_place": (
        SIDELOAD, "The accounts lie in the Docker volume `breaker_breaker_sync_api_data`; copies made by an install, "
        "update or rollback over existing data lie in `/var/backups/breaker`.", "accounts lie", "keys lie"),
    "left_over_file": (SIDELOAD, "Nothing reads a file `install-code`", "Nothing reads", "The server reads"),
}

# The records of the decision tell what the code is, so they name it freely.
RECORDS = (ADR, LOCK)
# These name the code only to say that it has no effect.
MAY_NAME = (INDEX, SIDELOAD, SYNC_CARD, SYNC_README, DEPLOY_CARD, CONTRACT_CARD)
NEVER_NAME = (
    "ARCHITECTURE.md",
    THREATS,
    RISKS,
    "docs/10-release-checklist.md",
    "docs/module-status.json",
    "server/modules/deploy/README.md",
    "server/modules/web-fe/AGENTS.md",
    "android/app/AGENTS.md",
    "android/app/README.md",
    "android/modules/auth-client/AGENTS.md",
    "android/modules/auth-client/README.md",
    "android/modules/core/AGENTS.md",
    "android/ui/AGENTS.md",
    "android/ui/README.md",
)
NAME = re.compile(r"install[ _-]?code", re.IGNORECASE)
NO_EFFECT = ("ignored", "not read", "neither read", "nothing reads", "replaced")
# The wire form of the register body in the api-contracts card.
WIRE_FORM = "auth_verifier, install_code?}`"
MARK = "**(replaced: see ADR-064)**"


def read(name):
    with open(os.path.join(ROOT, *name.split("/")), encoding="utf-8") as fh:
        return fh.read()


def flat(text):
    return re.sub(r"\s+", " ", text)


def problem(text, wanted):
    found = flat(text).count(wanted)
    return None if found == 1 else "the text must be there once (found %d): %s" % (found, wanted)


def sentences(text):
    return re.split(r"(?<=[.;]) ", flat(text))


def asking(text):
    """The sentences that name the code and do not say that it has no effect."""
    return [part for part in sentences(text.replace(WIRE_FORM, ""))
            if NAME.search(part) and not any(word in part.lower() for word in NO_EFFECT)]


def mark_problems(text):
    """Points 4 and 6 of ADR-043 carry the mark, the other four do not."""
    found = []
    for number in range(1, 7):
        lines = [line for line in text.split("\n") if line.startswith("%d. " % number)]
        wanted = 1 if number in (4, 6) else 0
        if len(lines) != 1 or lines[0].count(MARK) != wanted:
            found.append(number)
    return found


class FirstAccountDocs(unittest.TestCase):
    def test_every_pinned_text_is_there_once(self):
        for key, (name, wanted, _part, _wrong) in PINS.items():
            with self.subTest(pin=key):
                self.assertIsNone(problem(read(name), wanted))

    def test_a_changed_or_removed_text_is_rejected(self):
        for key, (name, wanted, part, wrong) in PINS.items():
            with self.subTest(pin=key):
                text = flat(read(name))
                for sample in (text.replace(wanted, wanted.replace(part, wrong, 1), 1),
                               text.replace(wanted, "", 1)):
                    self.assertNotEqual(sample, text, "the sample edit did not apply")
                    self.assertIsNotNone(problem(sample, wanted))

    def test_the_record_points_both_ways(self):
        index = read(INDEX)
        for row in ("| [ADR-043](%s) |" % os.path.basename(LOCK), "| [ADR-064](%s) |" % os.path.basename(ADR)):
            with self.subTest(row=row):
                self.assertEqual(1, sum(line.startswith(row) for line in index.split("\n")))
        free = re.findall(r"^Next free number: \*\*ADR-(\d+)\*\*", index, re.MULTILINE)
        self.assertEqual(1, len(free))
        self.assertGreater(int(free[0]), 64)
        lock = read(LOCK)
        self.assertEqual([], mark_problems(lock))
        self.assertEqual(2, lock.count(MARK))

    def test_a_mark_at_the_wrong_point_is_found(self):
        lock = read(LOCK)
        self.assertEqual([3], mark_problems(lock.replace("\n3. ", "\n3. %s " % MARK, 1)))
        self.assertEqual([4], mark_problems(lock.replace("\n4. %s " % MARK, "\n4. ", 1)))

    def test_no_document_asks_for_a_code(self):
        for name in NEVER_NAME:
            with self.subTest(file=name):
                self.assertEqual([], [part for part in sentences(read(name)) if NAME.search(part)])
        for name in MAY_NAME:
            with self.subTest(file=name):
                self.assertEqual([], asking(read(name)))

    def test_the_name_scan_finds_planted_spellings(self):
        for planted in ("Install code", "install-code", "install_code", "installCode", "INSTALL_CODE_FILE"):
            with self.subTest(text=planted):
                self.assertEqual(1, len(asking("One. The admin types the %s here. Two." % planted)))
                self.assertEqual([], asking("One. The %s is accepted and ignored. Two." % planted))
        self.assertEqual([], asking("The app is installed. Codes of the installer stay."))
        self.assertEqual([], asking(WIRE_FORM))


if __name__ == "__main__":
    unittest.main()
