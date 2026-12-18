"""The training row of docs/module-status.json: its names resolve and its wording holds.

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

REPO_ROOT = Path(__file__).resolve().parent.parent.parent.parent
STATUS_FILE = REPO_ROOT / "docs" / "module-status.json"
ROW_NAME = "server_training"
TRAINER_RUNNER = "trainer-runner"
PROXY_TEST = "test_proxy_training_health.py"
ALWAYS_NAMED = "prove_training_e2e.sh"
SEARCH_DIRS = ("server", "tests", "docs", "shared")
SKIP_DIRS = {".git", "build", "node_modules", ".gradle", "__pycache__"}
# Built from parts so that this file never holds the banned word itself (ruling on the stop check).
BANNED = re.compile("can" + "cel", re.IGNORECASE)
NOT_BUILT = re.compile(r"not built|not yet|planned|to be built", re.IGNORECASE)
PATH_TOKEN = re.compile(r"(?<![A-Za-z0-9_./-])((?:server|tests|shared|docs)/[A-Za-z0-9_./*-]+)")
FILE_TOKEN = re.compile(
    r"(?<![A-Za-z0-9_./*-])((?:[A-Za-z0-9_.*-]+/)*[A-Za-z0-9_*-][A-Za-z0-9_.*-]*"
    r"\.(?:py|sh|kt|mjs|js|json|yml|conf|template))(?![A-Za-z0-9_])")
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

_spec = importlib.util.spec_from_file_location("module_status", REPO_ROOT / "tools" / "module_status.py")
module_status = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(module_status)


def training_row(doc: dict) -> dict | None:
    return next((m for m in doc.get("modules", []) if m.get("name") == ROW_NAME), None)


def _texts(row: dict) -> list[str]:
    return [text for item in row.get("items", []) for text in (item.get("item", ""), item.get("evidence", ""))]


def _item_with(row: dict, needle: str) -> dict:
    for item in row["items"]:
        if needle in item.get("item", "") + " " + item.get("evidence", ""):
            return item
    raise AssertionError("no item of the row contains the text the mutant needs")


def evidence_paths(text: str) -> list[str]:
    return [m.group(1).rstrip(".") for m in PATH_TOKEN.finditer(text)]


def file_tokens(text: str) -> list[str]:
    return [m.group(1) for m in FILE_TOKEN.finditer(text)]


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
    """Every path named in the row's evidence that is not on the tree (a wildcard needs one match)."""
    return [t for item in row.get("items", []) for t in evidence_paths(item.get("evidence", ""))
            if not _resolves_from_root(root, t)]


def name_problems(row: dict, root: Path) -> list[str]:
    """Every file name named in an item's text or evidence that does not resolve on the tree."""
    bases = _basenames(root)
    missing: set[str] = set()
    for text in _texts(row):
        for token in file_tokens(text):
            ok = _resolves_from_root(root, token) if "/" in token else any(fnmatch.fnmatchcase(b, token) for b in bases)
            if not ok:
                missing.add(token)
    return sorted(missing)


def banned_hits(row: dict, root: Path | None = None) -> list[str]:
    return [item.get("item", "") for item in row.get("items", [])
            if BANNED.search(item.get("item", "") + " " + item.get("evidence", ""))]


def names_missing(row: dict, root: Path | None = None) -> list[str]:
    text = " ".join(_texts(row))
    return [msg for msg, name in (("the trainer-runner image is not named", TRAINER_RUNNER),
                                  ("the proxy test is not named", PROXY_TEST)) if name not in text]


def not_built_problems(row: dict, root: Path | None = None) -> list[str]:
    """A DONE item that says it is not built, not yet, planned or to be built contradicts its status."""
    return [item.get("item", "") for item in row.get("items", [])
            if item.get("status") == "DONE" and NOT_BUILT.search(item.get("item", "") + " " + item.get("evidence", ""))]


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


class TrainingRowPins(unittest.TestCase):
    def setUp(self):
        self.doc = json.loads(STATUS_FILE.read_text(encoding="utf-8"))
        self.row = training_row(self.doc)
        self.assertIsNotNone(self.row, "the training row is missing from the status file")

    def test_the_row_computes_partial_and_its_statuses_are_allowed(self):
        self.assertEqual(module_status.row_status(self.row), "PARTIAL")
        for item in self.row["items"]:
            self.assertIn(item["status"], module_status.STATUSES, item["item"])

    def test_every_evidence_path_exists_on_the_tree(self):
        self.assertEqual(missing_paths(self.row, REPO_ROOT), [], "a path named in the training row is not on the tree")

    def test_every_named_file_resolves_on_the_tree(self):
        self.assertEqual(name_problems(self.row, REPO_ROOT), [], "a file named in the training row does not resolve")

    def test_the_wildcard_path_matches_at_least_one_file(self):
        tokens = [t for item in self.row["items"] for t in evidence_paths(item["evidence"]) if "*" in t]
        self.assertTrue(tokens, "the training row names no wildcard path")
        for token in tokens:
            self.assertTrue(_resolves_from_root(REPO_ROOT, token), token)

    def test_the_row_names_the_trainer_runner_image(self):
        self.assertNotIn("the trainer-runner image is not named", names_missing(self.row, REPO_ROOT),
                         "the training row does not name the trainer-runner image")

    def test_the_row_names_the_proxy_test(self):
        evidence = " ".join(item["evidence"] for item in self.row["items"])
        self.assertIn(PROXY_TEST, evidence, "the training row does not name the proxy test")

    def test_no_item_says_the_banned_word(self):
        self.assertEqual(banned_hits(self.row, REPO_ROOT), [], "an item of the training row carries the banned word")

    def test_a_done_item_never_says_it_is_not_built(self):
        self.assertEqual(not_built_problems(self.row, REPO_ROOT), [], "a DONE item says it is not built")

    def test_no_digit_is_left_in_the_prose(self):
        self.assertEqual(numbers_problems(self.row, REPO_ROOT), [], "a digit is left in the training row prose")

    def test_control_a_planted_missing_path_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["evidence"] = "server/modules/training/no_such_file_anywhere.py"
        self.assertEqual(missing_paths(row, REPO_ROOT), ["server/modules/training/no_such_file_anywhere.py"])

    def test_control_a_planted_unresolved_bare_name_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["item"] = "the probe no_such_probe_script.sh"
        self.assertIn("no_such_probe_script.sh", name_problems(row, REPO_ROOT))

    def test_control_a_planted_banned_item_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"].append({"item": "the stop check " + "can" + "cel" + "s the job", "status": "PARTIAL",
                             "evidence": "tests/unit/server/deploy/test_training_e2e_script.py"})
        self.assertEqual(len(banned_hits(row, REPO_ROOT)), 1)

    def test_control_a_planted_not_built_done_item_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"].append({"item": "a planned extra piece", "status": "DONE", "evidence": "tests/unit/server/training"})
        self.assertEqual(len(not_built_problems(row, REPO_ROOT)), 1)

    def test_control_the_same_words_on_a_partial_item_are_allowed(self):
        row = copy.deepcopy(self.row)
        row["items"].append({"item": "the stop check is not built", "status": "PARTIAL",
                             "evidence": "tests/unit/server/training"})
        self.assertEqual(not_built_problems(row, REPO_ROOT), [])

    def test_control_a_planted_quantity_is_found(self):
        row = copy.deepcopy(self.row)
        row["items"][1]["evidence"] += " ran in 11 s"
        self.assertEqual(len(numbers_problems(row, REPO_ROOT)), 1)

    def test_control_dotted_quantities_with_a_unit_are_found(self):
        for prose in ("ran in 11.5 s", "used 3.5 GB"):
            row = copy.deepcopy(self.row)
            row["items"][1]["evidence"] += " " + prose
            self.assertEqual(len(numbers_problems(row, REPO_ROOT)), 1, prose)

    def test_control_version_tokens_with_dots_are_not_flagged(self):
        row = copy.deepcopy(self.row)
        row["items"][1]["evidence"] = "Python 3.14, Node 20.19, format 1.0"
        self.assertEqual(numbers_problems(row, REPO_ROOT), [])

    def test_control_adr_and_the_named_script_are_not_flagged(self):
        row = copy.deepcopy(self.row)
        row["items"][1]["item"] = "the Python trainer (ADR-057)"
        row["items"][1]["evidence"] = "prove_training_e2e.sh, server/modules/training/trainer"
        self.assertEqual(numbers_problems(row, REPO_ROOT), [])

    def test_control_a_temp_tree_missing_only_the_named_script_reports_exactly_it(self):
        names = sorted({t for text in _texts(self.row) for t in file_tokens(text)})
        self.assertIn(ALWAYS_NAMED, names, "the training row no longer names the script this test checks")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _build_tree(root, names, skip={ALWAYS_NAMED})
            self.assertEqual(name_problems(self.row, root), [ALWAYS_NAMED])
            _build_tree(root, [ALWAYS_NAMED], skip=set())
            self.assertEqual(name_problems(self.row, root), [])

    def test_mutant_a_wildcard_with_no_match_is_refused(self):
        row = copy.deepcopy(self.row)
        _item_with(row, "trainer-runner")["evidence"] = "tests/unit/server/training/test_nothing_here*.py"
        self.assertTrue(missing_paths(row, REPO_ROOT), "a wildcard with no match slipped through")

    def test_mutant_a_typo_in_a_real_path_is_refused(self):
        row = copy.deepcopy(self.row)
        item = _item_with(row, "trainer-runner")
        item["evidence"] = item["evidence"].replace("trainer-runner", "trainer_runner")
        self.assertTrue(missing_paths(row, REPO_ROOT), "a mistyped real path slipped through")

    def test_mutant_a_bare_name_with_no_file_is_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["item"] += " via no_such_probe_script.sh"
        self.assertTrue(name_problems(row, REPO_ROOT), "a bare file name with no file slipped through")

    def test_mutant_a_missing_name_on_the_real_row_is_refused(self):
        row = copy.deepcopy(self.row)
        row["items"][0]["evidence"] += "; tests/unit/server/training/no_such_probe.py"
        self.assertTrue(name_problems(row, REPO_ROOT), "a slash path with no file slipped through")

    def test_mutant_dropping_the_trainer_runner_name_is_refused(self):
        row = copy.deepcopy(self.row)
        for item in row["items"]:
            item["item"] = item["item"].replace(TRAINER_RUNNER, "runner image")
            item["evidence"] = item["evidence"].replace(TRAINER_RUNNER, "runner image")
        self.assertTrue(names_missing(row, REPO_ROOT), "a row without the trainer-runner name slipped through")

    def test_mutant_dropping_the_proxy_test_name_is_refused(self):
        row = copy.deepcopy(self.row)
        for item in row["items"]:
            item["evidence"] = item["evidence"].replace(PROXY_TEST, "test_other.py")
        self.assertTrue(names_missing(row, REPO_ROOT), "a row without the proxy test name slipped through")

    def test_mutant_the_banned_word_in_an_item_is_refused(self):
        row = copy.deepcopy(self.row)
        _item_with(row, "Python trainer")["item"] = "the stop check " + "can" + "cel" + "s the job"
        self.assertTrue(banned_hits(row, REPO_ROOT), "the banned word in an item slipped through")

    def test_mutant_not_built_added_to_a_done_item_is_refused(self):
        row = copy.deepcopy(self.row)
        _item_with(row, "six /v1/training")["evidence"] += " (not built)"
        self.assertTrue(not_built_problems(row, REPO_ROOT), "not built on a DONE item slipped through")

    def test_mutant_a_count_added_to_prose_is_refused(self):
        row = copy.deepcopy(self.row)
        _item_with(row, "six /v1/training")["evidence"] += " 20 clips"
        self.assertTrue(numbers_problems(row, REPO_ROOT), "a count in the prose slipped through")

    def test_mutant_the_old_dotted_pattern_misses_a_unit_quantity(self):
        row = copy.deepcopy(self.row)
        row["items"][1]["evidence"] += " ran in 11.5 s and used 3.5 GB"
        self.assertEqual(numbers_problems(row, REPO_ROOT, dotted=OLD_DOTTED), [], "the old pattern should miss the case")


if __name__ == "__main__":
    unittest.main()
