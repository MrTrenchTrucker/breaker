"""Text pins for per-server signing in the owner's documents: the decision
record decisions/ADR-063-per-server-signing.md, docs/10-release-checklist.md and
docs/06-sideload-and-install.md. Each pinned text must be there once, white
space aside, and a sample with it removed or with one part changed is rejected.
A text that contradicts the decision must be absent.

Run: python3 -B -m unittest discover -s tests/unit/server/deploy -p test_per_server_signing_docs.py
"""
import os
import re
import unittest

HERE = os.path.abspath(__file__)
ROOT = HERE
for _ in range(5):
    ROOT = os.path.dirname(ROOT)

ADR = os.path.join("decisions", "ADR-063-per-server-signing.md")
INDEX = os.path.join("decisions", "README.md")
CHECKLIST = os.path.join("docs", "10-release-checklist.md")
SIDELOAD = os.path.join("docs", "06-sideload-and-install.md")

# (file, text, one part of it, the wrong part)
PINS = {
    "adr_status": (ADR, "**Status:** proposed", "proposed", "accepted"),
    "adr_who_holds": (
        ADR, "The owner of each server holds the two release keys of that server, and nobody else does.",
        "each server", "the project"),
    "adr_checksum_limit": (
        ADR, "The checksum comes from the same place as the APK, so it proves an undamaged download and "
        "not who made the APK.", "not who made", "also who made"),
    "adr_index": (INDEX, "[ADR-063](ADR-063-per-server-signing.md)", "ADR-063-per", "ADR-064-per"),
    "keys_command": (
        CHECKLIST, "`server/modules/deploy/scripts/server-keys.sh --dir /etc/breaker/release-keys "
        "--signer-image breaker-apk-signer:1`", "--dir", "--out"),
    "fetch_command": (
        CHECKLIST, "`server/modules/deploy/scripts/fetch-release-apk.sh --tag app-vA.B.C.D --release-base URL "
        "--keys /etc/breaker/release-keys/update_keys.txt --out-dir OUT --signer-image breaker-apk-signer:1`",
        "--keys", "--update-keys"),
    "sign_command": (
        CHECKLIST, "`server/modules/deploy/scripts/sign-apk.sh --in OUT/breaker-A.B.C.D-unsigned.apk "
        "--keystore /etc/breaker/release-keys/keystore.p12 --alias breaker "
        "--pass-file /etc/breaker/release-keys/keystore.pass --out-dir OUT "
        "--builder-image breaker-apk-signer:1 --apksigner /usr/bin/apksigner`",
        "--builder-image", "--signer-image"),
    "tag_publishes": (
        CHECKLIST, "The push publishes the unsigned APK, so the gates of section 1 come first.",
        "come first", "can wait"),
    "empty_web_list": (
        CHECKLIST, "With no key in the installed list and none in the incoming list, install and update skip "
        "the website signature and log one line; a key on either side keeps the check.",
        "either side", "both sides"),
    "backup_command": (
        SIDELOAD, "`(umask 077; tar -cpf /MEDIUM/release-keys.tar -C /etc/breaker release-keys)`",
        "umask 077", "umask 022"),
    "restore_command": (
        SIDELOAD, "`tar -xpf /MEDIUM/release-keys.tar -C /etc/breaker`", "-xpf", "-xf"),
    "restore_folder": (
        SIDELOAD, "in place: `mkdir -p /etc/breaker`, then `tar -xpf", "mkdir -p", "mkdir"),
    "keys_are_compared": (
        SIDELOAD, "The same stop applies, also when a key folder is there: install and update compare it with the "
        "app that is served.", "compare it", "do not compare it"),
    "failed_publish_and_the_server": (
        SIDELOAD, "the run ends with exit 1, but the server is running and an app that is served stays.",
        "is running", "is stopped"),
    "app_release_can_come_later": (
        SIDELOAD, "When the installer says that it is not at the release address, run `update.sh --remote "
        "<git URL>` again later.", "again later", "never again"),
    "server_tag_after_the_app": (
        CHECKLIST, "Push the server's release tag only after that", "after", "before"),
    "align_check": (CHECKLIST, "(`zipalign -c -p 4`)", "-c -p 4", "-c 4"),
    "database_backup_lacks_keys": (
        SIDELOAD, "The database backup of `update.sh` does not hold these keys.", "does not hold", "holds"),
    "lost_keys": (
        SIDELOAD, "Without a copy of the lost keys, every phone must uninstall Breaker and install it again "
        "from your server.", "every phone", "no phone"),
    "new_keys_need_the_option": (
        SIDELOAD, "While an app is served, `update.sh` makes no new keys by itself: it stops with exit 1 and says "
        "what follows, and the stack and the served app stay.", "makes no new keys", "makes new keys"),
    "new_keys_command": (
        SIDELOAD, "`update.sh --remote <git URL> --new-app-keys`", "--new-app-keys", "--new-keys"),
    "public_address": (
        SIDELOAD, "When phones reach the server by a name or by `https://`, give that address once with "
        "`--public-url`", "--public-url", "--url"),
    "release_file_not_for_apk": (
        CHECKLIST, "Never give the release file, or a signed copy of it, to `--apk`: it holds no update key, so an "
        "app made from it refuses every update.", "holds no update key", "holds an update key"),
    "tag_rule": (
        CHECKLIST, "A tag rule at GitHub covers `app-v*`: only the project owner creates such a tag, and nobody "
        "moves or deletes one.", "nobody moves", "anybody moves"),
    "move_a_phone": (
        SIDELOAD, "Changing only the server address in the app is not enough", "is not enough", "is enough"),
    "uninstall_costs": (
        SIDELOAD, "Uninstalling deletes what the app keeps on the phone: its settings, the speech model and "
        "every transcription that is not on the server.", "deletes", "keeps"),
}

ABSENT = (
    (CHECKLIST, "CHECK-ONLY"),
    (CHECKLIST, "throwaway"),
    (CHECKLIST, "with web-update-keys.txt empty, install refuses"),
    (CHECKLIST, "carries the **signed** APK"),
)


def read(name):
    with open(os.path.join(ROOT, name), encoding="utf-8") as fh:
        return fh.read()


def flat(text):
    return re.sub(r"\s+", " ", text)


def problem(text, wanted):
    found = flat(text).count(wanted)
    return None if found == 1 else "the text must be there once (found %d): %s" % (found, wanted)


class PerServerSigningDocs(unittest.TestCase):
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

    def test_the_contradicting_texts_are_absent(self):
        for name, unwanted in ABSENT:
            with self.subTest(text=unwanted):
                self.assertNotIn(unwanted, flat(read(name)))


if __name__ == "__main__":
    unittest.main()
