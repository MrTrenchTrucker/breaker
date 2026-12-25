"""Pins for the wording of the deploy module card.

Each pinned change is one (old, new) pair of sentences in server/modules/deploy/AGENTS.md. The
new text must occur exactly once in the card, the old text must be gone, and two broken samples
built from the card (one word changed, and the sentence removed) must be rejected. Each check
reads the card text only and never states a count of scripts, tests or files.
"""
import os
import re
import unittest

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..', '..'))
CARD_REL = 'server/modules/deploy/AGENTS.md'

PAIRS = [
    ("It does not bind anything and it enforces nothing: the servers still accept any host they are configured with (ADR-042).",
     "It does not bind anything and changes nothing: it reports where the ports listen and whether each is exposed (ADR-042). "
     "The install, update and rollback steps run it after the health check and stop the stack when a port is exposed. "
     "The deploy preflight accepts only a private or loopback `BREAKER_BIND_ADDR` (`deploy_preflight` in `deploy-common.sh`)."),
    ("the three image recipes, the one compose file and the env example are built and were run on the gate owner's builder",
     "the seven image recipes, the one compose file and the env example are built; the sync-api, whisper-server and web-fe "
     "recipes, the compose file and the env example were run on the gate owner's builder"),
    ("fifteen scripts and their tests are built (the eight below, the five release-pipeline scripts described after them "
     "and the two website-manifest scripts)",
     "the scripts listed under Public Interface and their tests are built"),
    ("Not built: `apk-signing/`, `auth/`, any key-generating script, the rotation slice.",
     "Not built: `apk-signing/`, `auth/`, the rotation slice."),
    ("`serve-release.sh` and `write-web-manifest.py` (see the Release runbook)",
     "`serve-release.sh`, `write-web-manifest.py` and `verify-web-manifest.sh` (see the Release runbook)"),
    ("(one version line, then `<path> <sha256>` per served file, 79 files today)",
     "(one version line, then `<path> <sha256>` per served file)"),
    ("(a missing, extra or changed file refuses, naming it)",
     "(a missing, extra, changed or linked file refuses, naming it)"),
    ("No rotation is built in this slice.",
     "No app key rotation is built: the manifest has no key-id field."),
    ("The not-built list stays explicit: any key-generating script, the rotation slice (",
     "The not-built list stays explicit: the rotation slice ("),
    ("the three image recipes (`images/sync-api`, `images/whisper-server`, `images/web-fe`), the one compose file and the env example.",
     "three of the seven image recipes (`images/sync-api`, `images/whisper-server`, `images/web-fe`), the one compose file "
     "and the env example. The proxy, model-mirror, training and trainer-runner recipes were not part of that run (see the deploy facts above)."),
    ("as well as the three default services",
     "as well as the five default services"),
    ("owned by uid 10001 (checked by install.sh:483-491 and update.sh:312-316, not by ServiceKeyFile.kt)",
     "owned by uid 10001 (the uid is checked by install.sh, update.sh and rollback.sh, not by ServiceKeyFile.kt, "
     "which checks the mode only)"),
    ("Fine for this slice; the key-file route (sync-api) is not visible that way.",
     "This is an accepted risk for 1.0; the key-file route (sync-api) is not visible that way."),
    ("(ADR-042; `scripts/vpn-bind.sh` checks it, and no deploy step runs it).",
     "(ADR-042; `scripts/vpn-bind.sh` checks it, and the install, update and rollback steps run it)."),
    ("the first server-host build checks it.",
     "no script checks it yet; the first server-host build is the planned check."),
    ("Fifteen command-line scripts under `scripts/`:",
     "Command-line scripts under `scripts/`:"),
    ("`write-web-manifest.py` and `verify-web-manifest.sh` (usage in each file's header)",
     "`write-web-manifest.py`, `verify-web-manifest.sh`, `make-manifest-key.sh`, `rotate-service-key.sh`, "
     "`prove_trainer_runner.sh`, `prove_training_e2e.sh`, `prove_training_e2e_stack.py`, "
     "`prove_training_stack_lib.py`, `prove_account_e2e.py`, `prove_account_lib.py`, `prove_dictation_e2e.py`, "
     "`prove_dictation_lib.py`, `prove_refusals_e2e.py`, `prove_refusals_job.py`, `prove_refusals_lib.py`, "
     "`prove_refusals_source.py` and `prove_account_crypto.mjs` (usage in each file's header)"),
    ("Unit (Python): `tests/unit/server/deploy/` (`test_compose.py`,",
     "Unit (Python): `tests/unit/server/deploy/` (every `test_*.py` file in the folder, among them `test_compose.py`,"),
    ("`test_manifest_schema_text.py`).",
     "`test_manifest_schema_text.py`; `web_deploy_fixture.py` is a shared helper, not a test)."),
    ("is delete the key file and restart, see the sync-api card section Rotation.",
     "is `scripts/rotate-service-key.sh`, which never deletes the key file; the script is built and tested against a fake docker "
     "and has not been run on a real stack; see the sync-api card section Rotation."),
    ("The service-key rotation is built: `scripts/rotate-service-key.sh` (see the sync-api card section Rotation).",
     "The service-key rotation script `scripts/rotate-service-key.sh` is built and tested against a fake docker; "
     "it has not been run on a real stack. It refuses to run while the training switch is on (`BREAKER_TRAINING=on`) "
     "or while a training container is running with the switch off."),
    ("the manifest-key rotation is built",
     "The manifest-key rotation is not built, and the real release run is not done."),
    ("longer does, and it refuses a set value that differs from the file.",
     "longer does; it refuses a set value that differs from the file, and it refuses a fill from an "
     "empty or unreadable key file, writing nothing."),
]


def read_card():
    with open(os.path.join(REPO_ROOT, CARD_REL), 'r', encoding='utf-8') as handle:
        return handle.read()


def wording_problem(text, new, old):
    if text.count(new) != 1:
        return 'the required wording occurs %d times, not once' % text.count(new)
    if old in text:
        return 'the replaced wording is still present'
    return None


def altered(new):
    return re.sub(r'[A-Za-z]{4,}', 'altered', new, count=1)


class CardWordingPins(unittest.TestCase):
    """AGENTS.md of the deploy module carries each required sentence once and no replaced sentence."""

    def setUp(self):
        self.real = read_card()

    def test_real_card_carries_each_required_wording_once(self):
        for old, new in PAIRS:
            with self.subTest(wording=new[:60]):
                self.assertIsNone(wording_problem(self.real, new, old))

    def test_one_word_changed_sample_is_rejected(self):
        for old, new in PAIRS:
            with self.subTest(wording=new[:60]):
                self.assertEqual(self.real.count(new), 1, 'the required wording is not in the card')
                broken = self.real.replace(new, altered(new), 1)
                self.assertNotEqual(broken, self.real)
                self.assertTrue(wording_problem(broken, new, old))

    def test_removed_sentence_sample_is_rejected(self):
        for old, new in PAIRS:
            with self.subTest(wording=new[:60]):
                self.assertEqual(self.real.count(new), 1, 'the required wording is not in the card')
                broken = self.real.replace(new, '', 1)
                self.assertNotEqual(broken, self.real)
                self.assertTrue(wording_problem(broken, new, old))

    def test_reintroduced_replaced_wording_sample_is_rejected(self):
        for old, new in PAIRS:
            with self.subTest(wording=new[:60]):
                self.assertEqual(self.real.count(new), 1, 'the required wording is not in the card')
                broken = self.real + '\n' + old
                self.assertTrue(wording_problem(broken, new, old))


if __name__ == '__main__':
    unittest.main()
