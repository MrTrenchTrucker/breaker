"""Pins for two sentences of docs/module-status.json that the whisper-server words change.

The first pin covers the evidence text of the whisper-server card item. The second covers one new
sync-api item, placed right after the pending-sealed table and route item, that names the sealed copy
intake route and the test class that covers it. Each new text must occur exactly once in the file, the
card evidence without the new location must not occur, the parsed file must hold the item where the pin
says, and two broken copies built from the real text (the text removed, and one word changed) must be
refused. The pins read the status file only and never state a count of scripts, tests or files.
"""

from __future__ import annotations

import json
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
STATUS_FILE = REPO_ROOT / "docs" / "module-status.json"

WHISPER_ROW = "server_whisper"
CARD_ITEM = "job queue, FIFO worker, job API, result retention, token check, rate limit, forwarder, health"
CARD_OLD = "whisper-server card: built; tests in src/test"
CARD_NEW = "whisper-server card (server/modules/whisper-server/AGENTS.md): built; tests in server/modules/whisper-server/src/test"

SYNC_ROW = "server_sync_api"
ANCHOR_ITEM = "pending-sealed table and route"
INTAKE_ITEM = "sealed copy intake from whisper-server (POST /internal/v1/pending-sealed)"
INTAKE_EVIDENCE = (
    "server/modules/sync-api/src/main/kotlin/dev/breaker/server/syncapi/servicecheck/PendingSealedIntakeRoute.kt:54 "
    "(POST route); tested by PendingSealedIntakeRouteTest in "
    "server/modules/sync-api/src/test/kotlin/dev/breaker/server/syncapi/servicecheck/PendingSealedIntakeRouteTest.kt"
)
INTAKE_BLOCK = (
    "    {\n"
    '     "item": "' + INTAKE_ITEM + '",\n'
    '     "status": "DONE",\n'
    '     "evidence": "' + INTAKE_EVIDENCE + '"\n'
    "    },\n"
)


def _row_items(doc: dict, row: str) -> list:
    for module in doc.get("modules", []):
        if module.get("name") == row:
            return module.get("items", [])
    return []


def card_problems(text: str) -> list[str]:
    found = []
    count = text.count(CARD_NEW)
    if count != 1:
        found.append("the new card evidence occurs %d times, not once" % count)
    if CARD_OLD in text:
        found.append("the card evidence without the new location is still present: %r" % CARD_OLD)
    try:
        doc = json.loads(text)
    except ValueError as exc:
        return found + ["the status file does not parse as JSON: %s" % exc]
    card = [i for i in _row_items(doc, WHISPER_ROW) if i.get("item") == CARD_ITEM]
    if len(card) != 1 or card[0].get("status") != "DONE" or card[0].get("evidence") != CARD_NEW:
        found.append("the whisper-server card item does not carry the new evidence with status DONE")
    return found


def intake_problems(text: str) -> list[str]:
    found = []
    count = text.count(INTAKE_BLOCK)
    if count != 1:
        found.append("the new intake item occurs %d times, not once" % count)
    try:
        doc = json.loads(text)
    except ValueError as exc:
        return found + ["the status file does not parse as JSON: %s" % exc]
    items = _row_items(doc, SYNC_ROW)
    names = [i.get("item") for i in items]
    if ANCHOR_ITEM not in names:
        found.append("the anchor item %r is missing from the sync-api row" % ANCHOR_ITEM)
    else:
        at = names.index(ANCHOR_ITEM)
        expected = {"item": INTAKE_ITEM, "status": "DONE", "evidence": INTAKE_EVIDENCE}
        if at + 1 >= len(items) or items[at + 1] != expected:
            found.append("the intake item does not sit right after the anchor item with the new text")
    return found


class WhisperStatusWordsPins(unittest.TestCase):
    def setUp(self):
        self.real = STATUS_FILE.read_text(encoding="utf-8")

    def test_card_evidence_real_text_is_accepted(self):
        self.assertEqual(card_problems(self.real), [])

    def test_card_evidence_sentence_removed_is_rejected(self):
        broken = self.real.replace(CARD_NEW, "", 1)
        self.assertNotEqual(broken, self.real, "the removal sample must change the text")
        self.assertTrue(card_problems(broken))

    def test_card_evidence_one_word_changed_is_rejected(self):
        broken = self.real.replace(CARD_NEW, CARD_NEW.replace("built", "planned", 1), 1)
        self.assertNotEqual(broken, self.real, "the word sample must change the text")
        self.assertTrue(card_problems(broken))

    def test_intake_item_real_text_is_accepted(self):
        self.assertEqual(intake_problems(self.real), [])

    def test_intake_item_removed_is_rejected(self):
        broken = self.real.replace(INTAKE_BLOCK, "", 1)
        self.assertNotEqual(broken, self.real, "the removal sample must change the text")
        self.assertTrue(intake_problems(broken))

    def test_intake_item_one_word_changed_is_rejected(self):
        broken = self.real.replace(INTAKE_BLOCK, INTAKE_BLOCK.replace("tested by", "seen by", 1), 1)
        self.assertNotEqual(broken, self.real, "the word sample must change the text")
        self.assertTrue(intake_problems(broken))


if __name__ == "__main__":
    unittest.main()
