"""The android_overlay row of docs/module-status.json: its items, their statuses and wording hold.

The row splits the combined item into item A (Home ScreenMic X / check blocker, text and evidence
byte-identical to the base portion, status PARTIAL) and item B (window-ownership check T4, built
outside the overlay module, status DONE). Each check takes (row, root); main tests read the real
row, each control builds a minimal fixture breaking exactly one thing. The row names no test
classes: file-level evidence only, no counts and no paths, so there is no item B path break. The
ADR lines decisions/README.md:101 and ADR-048:34 are not asserted on here.
"""

from __future__ import annotations

import copy
import importlib.util
import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent.parent
STATUS_FILE = ROOT / "docs" / "module-status.json"
ROW_NAME = "android_overlay"

SPEC = "window-ownership check (T4)"
BUILT_OUTSIDE = "built outside the overlay module"
CROSS_WINDOW = "cross-window only"
STALE_TAIL = "86-87 (T4 not built)"
PR_CLAUSE = "PR #608 and PR #610"
HOME_BLOCKER = "Home ScreenMic X and check blocker"
BASE_ITEM_A_TEXT = ("Home ScreenMic X and check blocker while recording: cause found (the page scroll took a long "
                    "press on a Home that did not fit one screen), fixed in code by PR #608 and PR #610 "
                    "(2026-11-13), not yet tried on a phone build that includes them")
BASE_ITEM_A_EVIDENCE = "overlay card (blocker A: cause found, fixed by PR #608 and PR #610)"
BASE_ITEM_A_STATUS = "PARTIAL"

_spec = importlib.util.spec_from_file_location("module_status", ROOT / "tools" / "module_status.py")
module_status = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(module_status)

PATH_TOKEN = re.compile(r"(?<![A-Za-z0-9_./-])((?:android|docs|tests|server|shared)/[A-Za-z0-9_./*-]+)")
FILE_TOKEN = re.compile(r"(?<![A-Za-z0-9_./*-])((?:[A-Za-z0-9_.*-]+/)*[A-Za-z0-9_*-][A-Za-z0-9_.*-]*"
                        r"\.(?:py|sh|kt|mjs|js|json|yml|conf|md))(?![A-Za-z0-9_])")
IDENT_EXEMPT = [PATH_TOKEN, FILE_TOKEN,
          re.compile(r"\bADR-\d+\b"),
          re.compile(r"\bT\d+\b"),
          re.compile(r"\bPR #\d+\b"),
          re.compile(r"\b\d{4}-\d{2}-\d{2}\b"),
          re.compile(r"\bv\d+(?:\.\d+)*\b"),
          re.compile(r"\bpython[\s_-]*\d+(?:\.\d+)*\b", re.IGNORECASE),
          re.compile(r"\b(?=[0-9a-fA-F]*\d)(?=[0-9a-fA-F]*[a-fA-F])[0-9a-fA-F]{8,}\b"),
          ]
VERSION = re.compile(r"\b\d+\.\d+\b(?!\s*(?:ms|s|MB|GB|KB|min|h|%))")

def overlay_row(doc: dict) -> dict | None:
    return next((m for m in doc.get("modules", []) if m.get("name") == ROW_NAME), None)

def _find(row: dict, needle: str) -> dict | None:
    low = needle.lower()
    return next((i for i in row.get("items", [])
                if low in (i.get("item", "") + " " + i.get("evidence", "")).lower()), None)

def item_a(row: dict) -> dict | None:
    return _find(row, HOME_BLOCKER)

def item_b(row: dict) -> dict | None:
    return _find(row, SPEC)

def missing_paths(row: dict, root: Path) -> list[str]:
    out = []
    for item in row.get("items", []):
        for m in PATH_TOKEN.finditer(item.get("evidence", "")):
            token = m.group(1).rstrip(".")
            if "*" in token:
                parent, _, pat = token.rpartition("/")
                if not (root / parent).is_dir() or not any((root / parent).glob(pat)):
                    out.append(token)
            elif not (root / token).exists():
                out.append(token)
    return sorted(set(out))

def numbers_problems(row: dict) -> list[str]:
    """Flag a count or a dotted quantity with a unit; leave versions, ids, paths and dates alone."""
    flagged = []
    for item in row.get("items", []):
        text = item.get("item", "") + " " + item.get("evidence", "")
        for pattern in IDENT_EXEMPT:
            text = pattern.sub(" ", text)
        text = VERSION.sub(" ", text)
        if re.search(r"\d", text):
            flagged.append(item.get("item", ""))
    return flagged

def not_built_on_done(row: dict) -> list[str]:
    bad = re.compile(r"not built|not yet|planned|to be built", re.IGNORECASE)
    return [i.get("item", "") for i in row.get("items", [])
            if i.get("status") == "DONE" and bad.search(i.get("item", "") + " " + i.get("evidence", ""))]

def claims_overlay_verifies(row: dict) -> list[str]:
    bad = re.compile(r"overlay (?:itself |module )?verif(?:y|ies) window ownership|this module verifies window ownership",
                     re.IGNORECASE)
    return [i.get("item", "") for i in row.get("items", [])
            if bad.search(i.get("item", "") + " " + i.get("evidence", ""))]

def cites_stale_tail(row: dict) -> list[str]:
    return [i.get("item", "") for i in row.get("items", []) if STALE_TAIL in (i.get("item", "") + " " + i.get("evidence", ""))]

def item_a_text_evidence_match_base(row: dict) -> list[str]:
    """The byte-identical pin: compares item A text and evidence to the base portion only, not the status."""
    a = item_a(row)
    if a is None:
        return ["item A (Home ScreenMic X) is missing"]
    problems = []
    if a.get("item") != BASE_ITEM_A_TEXT:
        problems.append("item A text is not the base Home ScreenMic X text")
    if a.get("evidence") != BASE_ITEM_A_EVIDENCE:
        problems.append("item A evidence is not the base blocker evidence")
    return problems

def item_a_status_problems(row: dict) -> list[str]:
    """Separate status pin: item A carries PARTIAL."""
    a = item_a(row)
    if a is None:
        return ["item A (Home ScreenMic X) is missing"]
    if a.get("status") != BASE_ITEM_A_STATUS:
        return [f"item A status is {a.get('status')!r}, expected {BASE_ITEM_A_STATUS}"]
    return []

def item_b_evidence_ok(row: dict) -> list[str]:
    b = item_b(row)
    if b is None:
        return ["item B (window-ownership check T4) is missing"]
    problems = []
    if SPEC not in b.get("item", ""):
        problems.append("item B does not name the window-ownership check (T4)")
    if BUILT_OUTSIDE not in b.get("evidence", ""):
        problems.append("item B evidence does not say built outside the overlay module")
    if CROSS_WINDOW not in b.get("evidence", ""):
        problems.append("item B evidence does not say cross-window only")
    if STALE_TAIL in b.get("evidence", ""):
        problems.append("item B evidence still cites 86-87 (T4 not built)")
    return problems

def item_b_status_problems(row: dict) -> list[str]:
    """The window-ownership check (T4) item carries status DONE."""
    b = item_b(row)
    if b is None:
        return ["item B (window-ownership check T4) is missing"]
    if b.get("status") != "DONE":
        return [f"T4 item status is {b.get('status')!r}, expected DONE"]
    return []

def item_a_keeps_pr_clause(row: dict) -> list[str]:
    a = item_a(row)
    if a is None:
        return ["item A (Home ScreenMic X) is missing"]
    if PR_CLAUSE not in a.get("item", ""):
        return ["item A no longer carries the PR #608 and PR #610 clause"]
    return []

def _plant_combined(row: dict) -> dict:
    """Restore the single combined item (the unsplit state) as a planted row."""
    planted = copy.deepcopy(row)
    new_items = []
    for it in planted.get("items", []):
        if HOME_BLOCKER in it.get("item", "") and "window-ownership" not in it.get("item", ""):
            new_items.append({"item": BASE_ITEM_A_TEXT + "; " + SPEC,
                              "status": "NOT_STARTED",
                              "evidence": BASE_ITEM_A_EVIDENCE + " and " + STALE_TAIL})
        elif SPEC in it.get("item", ""):
            continue
        else:
            new_items.append(it)
    planted["items"] = new_items
    return planted

def _minimal_row() -> dict:
    """A minimal row fixture: the two items with correct text, evidence and statuses."""
    return {"name": ROW_NAME, "items": [
        {"item": BASE_ITEM_A_TEXT, "status": BASE_ITEM_A_STATUS, "evidence": BASE_ITEM_A_EVIDENCE},
        {"item": SPEC, "status": "DONE",
         "evidence": f"{BUILT_OUTSIDE} (commit module, its accessibility adapter, the app wiring), decided in ADR-048; {CROSS_WINDOW}"},
    ]}

class OverlayRowPins(unittest.TestCase):
    def setUp(self):
        self.doc = json.loads(STATUS_FILE.read_text(encoding="utf-8"))
        self.row = overlay_row(self.doc)
        self.assertIsNotNone(self.row, "the android_overlay row is missing from the status file")

    def test_the_row_computes_partial_and_its_statuses_are_allowed(self):
        self.assertEqual(module_status.row_status(self.row), "PARTIAL")
        for item in self.row["items"]:
            self.assertIn(item["status"], module_status.STATUSES, item["item"])

    def test_item_a_text_and_evidence_match_the_base(self):
        self.assertEqual(item_a_text_evidence_match_base(self.row), [], "item A text or evidence is not the base portion")

    def test_item_a_status_is_partial(self):
        self.assertEqual(item_a_status_problems(self.row), [], "item A status is not PARTIAL")

    def test_item_b_evidence_is_built_outside_and_cross_window(self):
        self.assertEqual(item_b_evidence_ok(self.row), [], "the T4 item does not say built outside the overlay module, cross-window only, without the stale tail")

    def test_item_b_is_done(self):
        self.assertEqual(item_b_status_problems(self.row), [], "the T4 item is not marked DONE")

    def test_item_a_keeps_the_pr_608_and_610_clause(self):
        self.assertEqual(item_a_keeps_pr_clause(self.row), [], "item A lost the PR clause")

    def test_no_item_evidence_cites_the_stale_86_87_tail(self):
        self.assertEqual(cites_stale_tail(self.row), [], "an item still cites 86-87 (T4 not built)")

    def test_the_row_does_not_claim_the_overlay_verifies_window_ownership(self):
        self.assertEqual(claims_overlay_verifies(self.row), [], "the row claims the overlay verifies window ownership")

    def test_no_count_or_quantity_is_left_in_the_prose(self):
        self.assertEqual(numbers_problems(self.row), [], "a count or quantity is left in the row prose")

    def test_a_done_item_never_says_it_is_not_built(self):
        self.assertEqual(not_built_on_done(self.row), [], "a DONE item says it is not built or planned")

    def test_real_row_names_no_evidence_path(self):
        self.assertEqual(missing_paths(self.row, ROOT), [], "the row names a path that does not exist")

    def test_control_the_combined_row_is_caught(self):
        planted = _plant_combined(_minimal_row())
        self.assertTrue(cites_stale_tail(planted), "the combined row is not caught for the stale tail")
        self.assertTrue(item_a_text_evidence_match_base(planted), "the combined row is not caught for the text mismatch")

    def test_control_a_stale_tail_is_found(self):
        row = _minimal_row()
        item_b(row)["evidence"] += " and 86-87 (T4 not built)"
        self.assertTrue(cites_stale_tail(row))

    def test_control_a_claim_the_overlay_verifies_is_found(self):
        row = _minimal_row()
        item_b(row)["item"] += " and the overlay verifies window ownership"
        self.assertTrue(claims_overlay_verifies(row))

    def test_control_dropping_the_pr_clause_is_found(self):
        row = _minimal_row()
        item_a(row)["item"] = item_a(row)["item"].replace(PR_CLAUSE, "PRs")
        self.assertTrue(item_a_keeps_pr_clause(row))

    def test_control_editing_item_a_text_is_found(self):
        row = _minimal_row()
        item_a(row)["item"] = item_a(row)["item"] + " edited"
        self.assertTrue(item_a_text_evidence_match_base(row))

    def test_control_item_a_status_not_partial_is_found(self):
        row = _minimal_row()
        item_a(row)["status"] = "NOT_STARTED"
        self.assertTrue(item_a_status_problems(row))

    def test_control_item_b_status_not_done_is_found(self):
        row = _minimal_row()
        item_b(row)["status"] = "NOT_STARTED"
        self.assertTrue(item_b_status_problems(row))

    def test_control_a_quantity_in_prose_is_found(self):
        row = _minimal_row()
        item_b(row)["evidence"] += " ran in 11 s"
        self.assertTrue(numbers_problems(row))

    def test_control_a_bare_count_is_flagged(self):
        row = _minimal_row()
        item_b(row)["evidence"] += " 20 clips"
        self.assertTrue(numbers_problems(row))

    def test_control_a_dotted_quantity_with_a_unit_is_flagged(self):
        row = _minimal_row()
        item_b(row)["evidence"] += " ran in 11.5 s"
        self.assertTrue(numbers_problems(row))

    def test_control_version_and_pr_tokens_are_not_flagged(self):
        row = _minimal_row()
        item_b(row)["item"] += " (ADR-048, T4, PR #999, 2026-12-17, v3.14)"
        self.assertEqual(numbers_problems(row), [])

    def test_control_a_missing_path_is_found(self):
        row = _minimal_row()
        item_b(row)["evidence"] += " see docs/module-status.json.bak"
        self.assertTrue(missing_paths(row, ROOT), "a nonexistent path is not caught")

    def test_control_a_b_item_evidence_is_caught_when_wrong(self):
        row = _minimal_row()
        item_b(row)["evidence"] = "commit module, its accessibility adapter, the app wiring; cross-window only"
        self.assertTrue(item_b_evidence_ok(row))

    def test_control_a_done_item_saying_not_built_is_found(self):
        row = _minimal_row()
        item_b(row)["status"] = "DONE"
        item_b(row)["item"] = "window-ownership check (T4): not built yet"
        self.assertTrue(not_built_on_done(row))


if __name__ == "__main__": unittest.main()
