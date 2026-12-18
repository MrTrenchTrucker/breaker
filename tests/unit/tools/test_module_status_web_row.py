"""The web-fe row of docs/module-status.json: its names resolve and its wording holds.
Each check takes (row, root), so tests can pass the real row, a planted row or a temp tree.
"""

from __future__ import annotations

import copy
import fnmatch
import importlib.util
import json
import os
import re
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent.parent
STATUS_FILE = ROOT / "docs" / "module-status.json"
ROW_NAME = "server_web_fe"
WEB_TESTS = "server/modules/web-fe/src/test/js"
ALWAYS_NAMED = "tests/unit/web_fe/test_aesgcm_js.py"
BUILT_WORDS = ("delete all", "password change")
SEARCH_DIRS = ("server", "tests", "docs", "shared")
SKIP_DIRS = {".git", "build", "node_modules", ".gradle", "__pycache__"}
PATH_TOKEN = re.compile(r"(?<![A-Za-z0-9_./-])((?:server|tests|shared|docs)/[A-Za-z0-9_./*-]+)")
FILE_TOKEN = re.compile(
    r"(?<![A-Za-z0-9_./*-])((?:[A-Za-z0-9_.*-]+/)*[A-Za-z0-9_*-][A-Za-z0-9_.*-]*"
    r"\.(?:py|sh|kt|mjs|js|json|yml|conf|template))(?![A-Za-z0-9_])")
WILD_TEST = re.compile(r"([a-z-]+\*[a-z.-]*\.mjs)")
NOT_BUILT = re.compile(r"not built", re.IGNORECASE)
NOT_BUILT_ANY = re.compile(r"not built|not yet|planned|to be built", re.IGNORECASE)
GUARDED = ("password change", "delete all")
DOTTED = re.compile(r"\b\d+\.\d+\b(?!\s*(?:ms|s|MB|GB|KB|min|h|%)(?![A-Za-z0-9]))")
OLD_DOTTED = re.compile(r"\b\d+\.\d+\b")
EXEMPT = [
    FILE_TOKEN, PATH_TOKEN,
    re.compile(r"\bADR-\d+\b"),
    re.compile(r"\bv\d+\b"),
    DOTTED,
    re.compile(r"\bpython\d*(?:\.\d+)?\b", re.IGNORECASE),
    re.compile(r"\b(?=[0-9a-fA-F]*\d)(?=[0-9a-fA-F]*[a-fA-F])[0-9a-fA-F]{8,}\b"),
]

_spec = importlib.util.spec_from_file_location("module_status", ROOT / "tools" / "module_status.py")
module_status = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(module_status)


def web_row(doc: dict) -> dict | None:
    return next((m for m in doc.get("modules", []) if m.get("name") == ROW_NAME), None)


def _texts(row: dict) -> list[str]:
    return [text for item in row.get("items", []) for text in (item.get("item", ""), item.get("evidence", ""))]


def _resolves_from_root(root: Path, token: str) -> bool:
    if "*" in token:
        parent, _, pattern = token.rpartition("/")
        folder = root / parent
        return folder.is_dir() and any(folder.glob(pattern))
    return (root / token).exists()


def _basenames(root: Path) -> set[str]:
    names: set[str] = set()
    for folder in SEARCH_DIRS:
        for _current, dirs, files in os.walk(root / folder):
            dirs[:] = [d for d in dirs if d not in SKIP_DIRS]
            names.update(files)
    return names


def missing_paths(row: dict, root: Path) -> list[str]:
    return [m.group(1).rstrip(".") for item in row.get("items", []) for m in PATH_TOKEN.finditer(item.get("evidence", ""))
            if not _resolves_from_root(root, m.group(1).rstrip("."))]


def missing_test_names(row: dict, root: Path) -> list[str]:
    """Wildcard test names such as transcriptions*.test.mjs must match a file in the web-fe test folder."""
    folder = root / WEB_TESTS
    return [m.group(1) for item in row.get("items", []) for m in WILD_TEST.finditer(item.get("evidence", ""))
            if not (folder.is_dir() and any(folder.glob(m.group(1))))]


def name_problems(row: dict, root: Path) -> list[str]:
    """Every file name named in an item's text or evidence that does not resolve on the tree."""
    bases = _basenames(root)
    missing: set[str] = set()
    for text in _texts(row):
        for m in FILE_TOKEN.finditer(text):
            token = m.group(1)
            ok = _resolves_from_root(root, token) if "/" in token else any(fnmatch.fnmatchcase(b, token) for b in bases)
            if not ok:
                missing.add(token)
    return sorted(missing)


def guarded_not_built(row: dict, root: Path | None = None) -> list[str]:
    return [item.get("item", "") for item in row.get("items", [])
            if NOT_BUILT.search(item.get("item", "") + " " + item.get("evidence", ""))
            and any(g in (item.get("item", "") + " " + item.get("evidence", "")).lower() for g in GUARDED)]


def not_built_problems(row: dict, root: Path | None = None) -> list[str]:
    """A DONE item that says it is not built, not yet, planned or to be built contradicts its status."""
    return [item.get("item", "") for item in row.get("items", [])
            if item.get("status") == "DONE" and NOT_BUILT_ANY.search(item.get("item", "") + " " + item.get("evidence", ""))]


def built_claim_problems(row: dict, root: Path | None = None) -> list[str]:
    """The first item must be DONE and its text must name both features the website now builds."""
    first = row.get("items", [{}])[0]
    problems = ["the first item is not DONE"] if first.get("status") != "DONE" else []
    return problems + [f"the first item does not name {w!r}" for w in BUILT_WORDS if w not in first.get("item", "").lower()]


def lacks_test_folder(row: dict, root: Path | None = None) -> bool:
    return WEB_TESTS not in " ".join(item.get("evidence", "") for item in row.get("items", []))


def digits_in_prose(row: dict, root: Path | None = None) -> list[str]:
    return [i.get("item", "") for i in row.get("items", []) if re.search(r"[0-9]", i.get("item", "") + " " + i.get("evidence", ""))]


def numbers_problems(row: dict, root: Path | None = None, dotted=DOTTED) -> list[str]:
    """Items whose prose still has a digit once exempt tokens (names, paths, ADR ids, versions, hex) are gone."""
    patterns = [dotted if p is DOTTED else p for p in EXEMPT]
    flagged = []
    for item in row.get("items", []):
        text = item.get("item", "") + " " + item.get("evidence", "")
        for pattern in patterns:
            text = pattern.sub(" ", text)
        if re.search(r"\d", text):
            flagged.append(item.get("item", ""))
    return flagged


def _build_tree(root: Path, names: list[str], skip: set[str]) -> None:
    for name in (n for n in names if n not in skip):
        rel = name.replace("*", "sample")
        path = root / rel if "/" in name else root / "tests" / "placeholder" / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("x\n", encoding="ascii")


class WebRowPins(unittest.TestCase):
    def setUp(self):
        self.doc = json.loads(STATUS_FILE.read_text(encoding="utf-8"))
        self.row = web_row(self.doc)
        self.assertIsNotNone(self.row, "the web-fe row is missing from the status file")

    def test_the_row_computes_partial(self):
        self.assertEqual(module_status.row_status(self.row), "PARTIAL")

    def test_every_evidence_path_exists_on_the_tree(self):
        self.assertEqual(missing_paths(self.row, ROOT), [], "a path named in the web-fe row is not on the tree")

    def test_every_named_file_resolves_on_the_tree(self):
        self.assertEqual(name_problems(self.row, ROOT), [], "a file named in the web-fe row does not resolve")

    def test_every_wildcard_test_name_matches_a_file(self):
        self.assertEqual(missing_test_names(self.row, ROOT), [], "a wildcard test name in the web-fe row matches no file")

    def test_the_admin_health_test_file_exists_under_the_web_folder(self):
        self.assertTrue((ROOT / WEB_TESTS / "admin-health.test.mjs").exists())

    def test_the_row_names_its_test_folder(self):
        self.assertFalse(lacks_test_folder(self.row, ROOT), "the web-fe row does not name its test folder")

    def test_no_item_calls_password_change_or_delete_all_not_built(self):
        self.assertEqual(guarded_not_built(self.row, ROOT), [], "an item says password change or delete all is not built")

    def test_the_first_item_says_password_change_and_delete_all_are_built(self):
        self.assertEqual(built_claim_problems(self.row, ROOT), [], "the first item does not claim both as built")

    def test_a_done_item_never_says_it_is_not_built(self):
        self.assertEqual(not_built_problems(self.row, ROOT), [], "a DONE item says it is not built")

    def test_the_row_carries_no_digits_in_its_prose(self):
        self.assertEqual(digits_in_prose(self.row, ROOT), [], "a digit appears in the web-fe row prose")

    def test_no_digit_is_left_in_the_prose_after_the_exempt_tokens(self):
        self.assertEqual(numbers_problems(self.row, ROOT), [], "a digit is left in the web-fe row prose")

    def test_control_a_planted_missing_path_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["evidence"] = "server/modules/web-fe/src/main/resources/web/js/no_such_file.js"
        self.assertEqual(len(missing_paths(row, ROOT)), 1)

    def test_control_a_planted_unresolved_bare_name_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["item"] = "the probe no_such_probe_script.sh"
        self.assertIn("no_such_probe_script.sh", name_problems(row, ROOT))

    def test_control_a_planted_not_built_guard_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"].append({"item": "password change", "status": "NOT_STARTED", "evidence": "not built"})
        self.assertEqual(len(guarded_not_built(row, ROOT)), 1)

    def test_control_a_planted_not_built_done_item_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"].append({"item": "a planned extra piece", "status": "DONE", "evidence": "src/test/js"})
        self.assertEqual(len(not_built_problems(row, ROOT)), 1)

    def test_control_a_planted_first_item_without_the_built_claim_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"][0] = {"item": "the website pages", "status": "PARTIAL", "evidence": "tests/unit/web_fe"}
        self.assertTrue(built_claim_problems(row, ROOT))

    def test_control_a_planted_quantity_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"][1]["evidence"] += " ran in 11 s"
        self.assertEqual(len(numbers_problems(row, ROOT)), 1)

    def test_control_dotted_quantities_with_a_unit_are_found(self):
        for prose in ("ran in 11.5 s", "used 3.5 GB"):
            row = copy.deepcopy(self.row)
            row["items"][1]["evidence"] += " " + prose
            self.assertEqual(len(numbers_problems(row, ROOT)), 1, prose)

    def test_control_version_tokens_with_dots_are_not_flagged(self):
        row = copy.deepcopy(self.row)
        row["items"][1]["evidence"] = "Python 3.14, Node 20.19, format 1.0"
        self.assertEqual(numbers_problems(row, ROOT), [])

    def test_control_the_named_test_file_is_not_flagged(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["evidence"] = "tests/unit/web_fe/test_aesgcm_js.py, server/modules/web-fe/src/test/js"
        self.assertEqual(numbers_problems(row, ROOT), [])

    def test_control_a_temp_tree_missing_only_the_named_file_reports_exactly_it(self):
        names = sorted({m.group(1) for text in _texts(self.row) for m in FILE_TOKEN.finditer(text)})
        self.assertIn(ALWAYS_NAMED, names, "the web-fe row no longer names the file this test checks")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _build_tree(root, names, skip={ALWAYS_NAMED})
            self.assertEqual(name_problems(self.row, root), [ALWAYS_NAMED])
            _build_tree(root, [ALWAYS_NAMED], skip=set())
            self.assertEqual(name_problems(self.row, root), [])

    def test_mutant_a_wildcard_with_no_match_is_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["evidence"] += " (zzz-none*.test.mjs)"
        self.assertTrue(missing_test_names(row, ROOT), "a wildcard with no match slipped through")

    def test_mutant_a_bare_name_with_no_file_is_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["item"] += " via no_such_probe_script.sh"
        self.assertTrue(name_problems(row, ROOT), "a bare file name with no file slipped through")

    def test_mutant_the_test_folder_name_dropped_is_refused(self):
        row = copy.deepcopy(self.row)
        for item in row["items"]:
            item["evidence"] = item["evidence"].replace(WEB_TESTS, "elsewhere")
        self.assertTrue(lacks_test_folder(row, ROOT), "a row without its test folder name slipped through")

    def test_mutant_password_change_marked_not_built_is_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["evidence"] = "password change is not built"
        self.assertTrue(guarded_not_built(row, ROOT), "password change marked not built slipped through")

    def test_mutant_not_built_added_to_a_done_item_is_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["evidence"] += " (not built)"
        self.assertTrue(not_built_problems(row, ROOT), "not built on a DONE item slipped through")

    def test_mutant_the_first_item_marked_partial_is_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["status"] = "PARTIAL"
        self.assertTrue(built_claim_problems(row, ROOT), "a built claim marked PARTIAL slipped through")

    def test_mutant_the_built_words_removed_from_the_first_item_are_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["item"] = "the website pages"
        self.assertTrue(built_claim_problems(row, ROOT), "a built claim without its words slipped through")

    def test_mutant_a_digit_in_the_prose_is_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][1]["evidence"] += " 1"
        self.assertTrue(digits_in_prose(row, ROOT), "a digit in the prose slipped through")

    def test_mutant_a_count_added_to_prose_is_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["evidence"] += " 20 clips"
        self.assertTrue(numbers_problems(row, ROOT), "a count in the prose slipped through")

    def test_mutant_the_old_dotted_pattern_misses_a_unit_quantity(self):
        row = copy.deepcopy(self.row)
        row["items"][1]["evidence"] += " ran in 11.5 s and used 3.5 GB"
        self.assertEqual(numbers_problems(row, ROOT, dotted=OLD_DOTTED), [], "the old pattern should miss the case")


if __name__ == "__main__":
    unittest.main()
