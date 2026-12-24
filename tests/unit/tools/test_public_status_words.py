"""Text pins for what the public documents say about what has run.

Held, white space aside:
- UNTRUE: these texts call a part untried or missing although it ran or is built, and must be absent.
- STANDS: these sentences on keys, on signing in and on what ran must be there, with their place.
- No document of SAY_WHERE leaves the place open between a phone and the emulator.
- README.md and docs/06-sideload-and-install.md claim neither a first install by install.sh on a
  machine that never had Breaker nor idle listening on a phone, because neither is confirmed.
Other sentences of these documents are not held. Broken samples are rejected.

Run: python3 -B -m unittest discover -s tests/unit/tools -p test_public_status_words.py
"""
import os
import re
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(4):
    ROOT = os.path.dirname(ROOT)

README = "README.md"
SIDELOAD = os.path.join("docs", "06-sideload-and-install.md")
THREATS = os.path.join("docs", "03-security-threat-model.md")
BUILD_ORDER = os.path.join("docs", "04-build-order.md")
DECISIONS = os.path.join("docs", "05-decisions-and-risks.md")
ARCHITECTURE = "ARCHITECTURE.md"
APP = os.path.join("android", "app", "README.md")
UI = os.path.join("android", "ui", "README.md")


def module(side, *names):
    return os.path.join(side, "modules", *names, "README.md")


AUTH = module("android", "auth-client")
TRAINING = module("server", "training")
UPDATER = module("android", "updater")

# (file, a text that is untrue)
UNTRUE = {
    "home_marks": (README, "do not answer a tap while recording"),
    "window_check": (README, "the check that the tile window is still ours is not built"),
    "account_keys": (README, "into the login path; not yet tried on a device"),
    "training_on_a_phone": (README, "none of it is tried on a phone"),
    "training_service": (README, "the training service has not run on a live server"),
    "training_never_live": (README, "never on a live server"),
    "updater_untried": (README, "are built with tests and not tried on a phone"),
    "install_row_untried": (README, "while an update is held (not tried on a phone)"),
    "server_untried": (SIDELOAD, "not yet run on a real server. Run on the"),
    "update_untried": (SIDELOAD, "nothing has run on a phone yet"),
    "update_heading": (SIDELOAD, "Built, not tried on a phone: the daily check"),
    "install_wiring_untried": (SIDELOAD, "(wired, not tried on a phone)"),
    "http_line_missing": (THREATS, "the quiet settings line that names this risk is decided and not built"),
    "website_hand_off": (THREATS, "built on the server and on the phone, not on the website"),
    "plain_http_limit": (THREATS, "how the app limits plain http to the configured server is still open"),
    "client_side_keys": (THREATS, "**client-side** (decided, not built: Phase 19)"),
    "plain_sync_rows": (THREATS, "until then sync stores development plaintext"),
    "key_swap_check": (THREATS, "for the key swap (decided, not built: Phase 19)"),
    "token_check_place": (THREATS, "belong to the deploy design and are open"),
    "bootstrap_not_wired": (BUILD_ORDER, "the app does not wire the bootstrap"),
    "token_check_place_risk": (DECISIONS, "belong to the deploy design and are not decided here"),
    "token_check_callers": (THREATS, "reachable only by whisper-server"),
    "training_not_built": (ARCHITECTURE, "Nothing here is built yet"),
    "wake_choice": (ARCHITECTURE, "(Keyboard only, Always, Off) is decided and not built"),
    "address_list": (ARCHITECTURE, "decided, not built; the phone holds no service API key"),
    "system_store_only": (ARCHITECTURE, "trusts the platform store only"),
    "system_store_only_app": (APP, "trusts only the system's certificate authorities"),
    "transcription_gap": (ARCHITECTURE, "transcription endpoint anywhere yet"),
    "deletes_on_the_phone": (ARCHITECTURE, "(decided, not built on the phone)"),
    "sign_in_switched_off": (ARCHITECTURE, "ADR-036, built, switched off"),
    "update_status": (DECISIONS, "Status: built with tests, not tried on a phone"),
    "install_row_decision": (DECISIONS, "the Install row is wired (not tried on a phone)"),
    "address_setter_decision": (DECISIONS, "not built: the quiet settings line"),
    "website_sealing": (DECISIONS, "website sealing not built"),
    "home_repair": (ARCHITECTURE, "not yet tried on a phone build that includes them"),
    "website_page": (ARCHITECTURE, "website page and device-list UI not built"),
    "address_setter": (ARCHITECTURE, "the settings line and the settings screen are decided, not built"),
    "website_sign_in": (APP, "the website's return link have not run on a device"),
    "app_training": (APP, "not tried on a phone or a live trainer"),
    "signed_out_block": (UI, "None of this has been run on a device"),
    "training_server": (TRAINING, "not run on a real server):**"),
}

# (file, a text that must be there)
STANDS = {
    "password_change": (README, "The change of the password, which makes and wraps new keys, ran on the emulator;"),
    "update": (README, "an update over an older app from inside the app ran on the emulator;"),
    "update_guide": (SIDELOAD, "an update over an older app from inside the app ran on the emulator."),
    "update_module": (UPDATER, "An update over an older app from inside the app ran on the emulator;"),
    "update_decision": (DECISIONS, "(an update over an older app from inside the app ran on the emulator)"),
    "update_design": (ARCHITECTURE, "An update over an older app from inside the app ran on the emulator; none of it "
                                    "has run on a phone."),
    "website_sign_in": (APP, "the sign-in start and the website's return link, ran on the emulator;"),
    "website_sign_in_screen": (UI, "Signing in through the website and signing out ran on the emulator; the auth "
                                   "screen has not been run on a device."),
    "website_sign_in_client": (AUTH, "Built (ADR-035, ADR-036), and ran on the emulator: signing in on the Breaker "
                                     "website"),
    "training": (README, "and run end to end on a test host, and one phrase training ran end to end between a phone "
                         "and a real server."),
    "training_guide": (SIDELOAD, "It has run end to end between a phone and a real server."),
    "idle_listening": (README, "off by default (ADR-056; built, unit-tested, not tried on a phone)"),
    "first_install": (SIDELOAD, "a first install by `install.sh` on a machine that never had Breaker is not "
                                "confirmed."),
    "key_swap": (THREATS, "Detection only, for the key swap (built on the phone and on the website)"),
    "service_key_holders": (THREATS, "as a file that sync-api and the training service read, and as a value in the env "
                                     "file for whisper-server."),
    "service_key_callers": (THREATS, "called only by whisper-server and, when training is on, by the training service"),
    "plain_http": (THREATS, "the app calls a plain http address only when it names the configured server"),
    "certificates": (ARCHITECTURE, "it trusts the certificates of the system and the ones the user installed on the "
                                   "phone."),
}

# The documents that say where a part ran.
SAY_WHERE = (README, SIDELOAD, THREATS, BUILD_ORDER, DECISIONS, ARCHITECTURE, APP, UI, AUTH, TRAINING,
             module("android", "overlay"), module("android", "commit"),
             module("android", "commit", "accessibility"), module("android", "history"),
             module("android", "stt-ondevice"), module("android", "training-client"),
             UPDATER, module("server", "web-fe"))
LEFT_OPEN = re.compile(r"on (a|the) (phone or (on )?(an |the )?emulator|emulator or (on )?(a |the )?phone)\b", re.IGNORECASE)

# What is not confirmed: a sentence that names one of these and says that it ran is a claim.
UNCONFIRMED = {
    "first_install": re.compile(r"first install|never had Breaker|install\.sh", re.IGNORECASE),
    "idle_listening": re.compile(r"idle listening|idle wake|waking by voice", re.IGNORECASE),
}
RAN = re.compile(r"\b(ran|works|passed|succeeded|completed|(has|have|had|was|were) (been )?(run|tried|seen|heard|done)|"
                 r"(is|are|was|were) (confirmed|proven|verified|tried|shown))\b", re.IGNORECASE)
DENIED = re.compile(r"\bnot (yet )?(been )?(confirmed|proven|verified|tried|run)\b", re.IGNORECASE)


def read(name):
    with open(os.path.join(ROOT, name), encoding="utf-8") as fh:
        return fh.read()


def flat(text):
    """The text on one line, without the marks of a quoted block."""
    return re.sub(r"\s+", " ", re.sub(r"(?m)^\s*> ?", "", text))


def untrue_in(name, text):
    """The keys of the untrue texts that the text of the file holds."""
    return sorted(key for key, (where, words) in UNTRUE.items() if where == name and words in flat(text))


def claims_in(text):
    """The parts of a sentence that say of an unconfirmed thing that it ran, each with the thing.

    A part ends at a semicolon. It speaks of the things named in it, and when it names none, of the
    things named before it in the same sentence.
    """
    found = []
    for sentence in re.split(r"(?<=[.|]) ", flat(text)):
        subject = []
        for part in re.split(r"(?<=;) ", sentence):
            subject = [key for key, names in UNCONFIRMED.items() if names.search(part)] or subject
            if RAN.search(part) and not DENIED.search(part):
                found += [(key, part) for key in subject]
    return found


class PublicStatusWords(unittest.TestCase):
    def test_no_untrue_sentence_is_there(self):
        for name in sorted({where for where, _words in UNTRUE.values()}):
            with self.subTest(file=name):
                self.assertEqual([], untrue_in(name, read(name)))

    def test_a_sentence_that_must_stand_is_there(self):
        for key, (name, words) in STANDS.items():
            with self.subTest(sentence=key):
                self.assertIn(words, flat(read(name)))

    def test_every_document_says_where_a_part_ran(self):
        for name in SAY_WHERE:
            with self.subTest(file=name):
                self.assertIsNone(LEFT_OPEN.search(flat(read(name))))

    def test_a_place_that_is_left_open_is_found(self):
        for sample in ("Home ran on a phone or on the emulator.", "Home ran on a\n> phone or an emulator.",
                       "Home ran on the emulator or on a phone."):
            with self.subTest(sample=sample):
                self.assertIsNotNone(LEFT_OPEN.search(flat(sample)))
        self.assertIsNone(LEFT_OPEN.search(flat("Home ran on a phone, the update on the emulator.")))

    def test_nothing_unconfirmed_is_claimed(self):
        for name in (README, SIDELOAD):
            with self.subTest(file=name):
                self.assertEqual([], claims_in(read(name)))

    def test_an_untrue_sentence_put_back_is_found(self):
        for key, (name, words) in UNTRUE.items():
            with self.subTest(sentence=key):
                broken = read(name) + "\n" + words.replace(" ", "\n", 1) + "\n"
                self.assertIn(key, untrue_in(name, broken))

    def test_a_claim_is_found(self):
        samples = {
            "first_install": "A first install by `install.sh` ran on an empty machine.",
            "idle_listening": "Dictation and idle listening have run on a phone.",
        }
        for key, sample in samples.items():
            with self.subTest(claim=key):
                self.assertEqual([(key, sample)], claims_in(sample))

    def test_a_claim_in_a_later_part_of_the_sentence_is_found(self):
        self.assertEqual([("idle_listening", "built, unit-tested, ran on a phone).")],
                         claims_in("Waking by voice is off by default (ADR-056; built, unit-tested, ran on a phone)."))
        self.assertEqual([], claims_in("Waking by voice is built. Home ran on a phone."))

    def test_a_claim_in_other_words_is_found(self):
        for words in ("works", "has passed", "was done", "has been seen"):
            sample = "A first install by `install.sh` on an empty machine %s." % words
            with self.subTest(words=words):
                self.assertEqual([("first_install", sample)], claims_in(sample))

    def test_a_sentence_that_says_not_confirmed_is_no_claim(self):
        self.assertEqual([], claims_in("Not confirmed: a first install by `install.sh`, and idle listening on a phone."))
        self.assertEqual([], claims_in("> Waking by voice is built;\n> it was not tried on a phone."))


if __name__ == "__main__":
    unittest.main()
