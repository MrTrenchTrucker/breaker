"""The deploy row of docs/module-status.json counts the update-manifest key script as built.

The pins read the real status file and check three things: the key script item exists once, is DONE,
sits right before the not-built item and names the script and its two tests; the not-built item keeps
its exact text without the key-script phrase and stays NOT_STARTED; and copies of the parsed file with
one break each (in memory only, nothing is written) are refused.
"""

from __future__ import annotations

import copy
import json
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
STATUS_FILE = REPO_ROOT / "docs" / "module-status.json"

DEPLOY_ROW = "server_deploy"
KEY_ITEM = "the owner's update-manifest key pair (make-manifest-key.sh)"
KEY_EVIDENCE = (
    "server/modules/deploy/scripts/make-manifest-key.sh; "
    "tests/unit/server/deploy/test_make_manifest_key.py, "
    "tests/unit/server/deploy/test_make_manifest_key_docs.py"
)
NOT_BUILT_ITEM = "manifest key rotation, and a run of the release pipeline on a real build"
ROTATION_ITEM = "service-key rotation (rotate-service-key.sh)"
ROTATION_EVIDENCE = (
    "server/modules/deploy/scripts/rotate-service-key.sh; "
    "tests/unit/server/deploy/test_rotate_service_key.py; "
    "built and tested against a fake docker; not run on a real stack"
)
PHRASE = "key-generating script"


def _find_items(doc: dict, text: str) -> list[tuple[str, int, dict]]:
    """Every (row name, position in that row, item) whose item text is exactly `text`."""
    found = []
    for module in doc.get("modules", []):
        for position, item in enumerate(module.get("items", [])):
            if item.get("item") == text:
                found.append((module.get("name"), position, item))
    return found


def row_problems(doc: dict) -> list[str]:
    problems = []
    for module in doc.get("modules", []):
        for item in module.get("items", []):
            if PHRASE in str(item.get("item", "")):
                problems.append(f"the phrase {PHRASE!r} is still in an item: {item.get('item')!r}")
    keys = _find_items(doc, KEY_ITEM)
    if len(keys) != 1:
        problems.append(f"expected one key-script item, found {len(keys)}")
        return problems
    row, position, key = keys[0]
    if row != DEPLOY_ROW:
        problems.append(f"key-script item sits in {row}, not {DEPLOY_ROW}")
    if key.get("status") != "DONE":
        problems.append(f"key-script item status is {key.get('status')!r}, not DONE")
    if key.get("evidence") != KEY_EVIDENCE:
        problems.append("key-script item evidence is not the expected text")
    not_built = _find_items(doc, NOT_BUILT_ITEM)
    if len(not_built) != 1:
        problems.append(f"expected one not-built item, found {len(not_built)}")
        return problems
    nb_row, nb_position, nb_item = not_built[0]
    if nb_row != DEPLOY_ROW or nb_position != position + 1:
        problems.append("key-script item is not directly before the not-built item")
    if nb_item.get("status") != "NOT_STARTED":
        problems.append(f"not-built item status is {nb_item.get('status')!r}, not NOT_STARTED")
    rotations = _find_items(doc, ROTATION_ITEM)
    if len(rotations) != 1:
        problems.append(f"expected one rotation item, found {len(rotations)}")
        return problems
    r_row, r_position, r_item = rotations[0]
    if r_row != DEPLOY_ROW or r_position != nb_position + 1:
        problems.append("rotation item is not directly after the not-built item")
    if r_item.get("status") != "PARTIAL":
        problems.append(f"rotation item status is {r_item.get('status')!r}, not PARTIAL")
    if r_item.get("evidence") != ROTATION_EVIDENCE:
        problems.append("rotation item evidence is not the expected text")
    return problems


class KeyScriptRowPins(unittest.TestCase):
    def setUp(self):
        self.doc = json.loads(STATUS_FILE.read_text(encoding="utf-8"))

    def _key_item(self, doc: dict) -> dict:
        keys = _find_items(doc, KEY_ITEM)
        self.assertEqual(len(keys), 1, "the key-script item is missing from the status file")
        return keys[0][2]

    def test_the_status_file_parses_as_a_json_object(self):
        self.assertIsInstance(self.doc, dict)

    def test_the_real_file_passes_every_pin(self):
        self.assertEqual(row_problems(self.doc), [])

    def test_a_copy_with_the_key_script_item_not_done_is_refused(self):
        doc = copy.deepcopy(self.doc)
        self._key_item(doc)["status"] = "PLANNED"
        problems = row_problems(doc)
        self.assertTrue(any("not DONE" in p for p in problems), problems)

    def test_a_copy_without_the_key_script_item_is_refused(self):
        doc = copy.deepcopy(self.doc)
        for module in doc["modules"]:
            module["items"] = [i for i in module["items"] if i.get("item") != KEY_ITEM]
        problems = row_problems(doc)
        self.assertIn("expected one key-script item, found 0", problems)

    def test_a_copy_with_the_phrase_back_in_the_not_built_item_is_refused(self):
        doc = copy.deepcopy(self.doc)
        for module in doc["modules"]:
            for item in module["items"]:
                if item.get("item") == NOT_BUILT_ITEM:
                    item["item"] = "key-generating script, " + NOT_BUILT_ITEM
        problems = row_problems(doc)
        self.assertTrue(any(PHRASE in p for p in problems), problems)

    def _rotation_item(self, doc: dict) -> dict:
        rotations = _find_items(doc, ROTATION_ITEM)
        self.assertEqual(len(rotations), 1, "the service-key rotation item is missing from the status file")
        return rotations[0][2]

    def test_a_copy_with_the_rotation_item_not_done_is_refused(self):
        doc = copy.deepcopy(self.doc)
        self._rotation_item(doc)["status"] = "NOT_STARTED"
        problems = row_problems(doc)
        self.assertTrue(any("rotation item status" in p for p in problems), problems)

    def test_a_copy_without_the_rotation_item_is_refused(self):
        doc = copy.deepcopy(self.doc)
        for module in doc["modules"]:
            module["items"] = [i for i in module["items"] if i.get("item") != ROTATION_ITEM]
        problems = row_problems(doc)
        self.assertIn("expected one rotation item, found 0", problems)


if __name__ == "__main__":
    unittest.main()
