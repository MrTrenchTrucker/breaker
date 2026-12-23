"""Source pins for the stay-signed-in storage split: which served script may name the browser database and storage.

Only js/session-adapter.js names the browser database factory among the served scripts, apart from js/session-store.js
that uses it. The page, the restore, the sign-out sync and the session module name no database and no storage at
all. Each rule takes a dict of texts (key to text, None when the file is missing). Each rule has a real-tree test and
a firing control: the real text must pass, and the same text with one edit must fail with the rule's message.

Not a `test_*.py` file on purpose: the contract-file bijection counts every `tests/contract/test_*.py` as one
module's contract test. Collected through `test_web_fe_contract.py`.
"""

import os
import unittest

import contract_support

WEB = os.path.join("server", "modules", "web-fe", "src", "main", "resources", "web")
ADAPTER, STORE, PAGE, RESTORE, SYNC, SESSION = (
    "js/session-adapter.js", "js/session-store.js", "js/site-page.js", "js/site-restore.js",
    "js/session-sync.js", "js/web-session.js",
)
DATABASE = "indexedDB"
STORAGE = ["sessionStorage", "localStorage", "document.cookie"]
# The scripts that must not name any browser storage at all.
NO_STORAGE = [PAGE, RESTORE, SYNC, SESSION]
# Served scripts allowed to name the database factory.
DATABASE_OWNERS = (ADAPTER, STORE)


def _read(path):
    try:
        with open(path, encoding="utf-8") as fh:
            return fh.read()
    except (OSError, UnicodeDecodeError):
        return None


def load_inputs(root):
    folder = os.path.join(root, WEB, "js")
    texts = {name: _read(os.path.join(root, WEB, *name.split("/"))) for name in [ADAPTER, STORE, PAGE, RESTORE, SYNC, SESSION]}
    for entry in sorted(os.listdir(folder)):
        if entry.endswith(".js"):
            texts.setdefault("js/" + entry, _read(os.path.join(folder, entry)))
    return texts


def _missing(texts, names):
    return [name + ": missing file" for name in names if texts.get(name) is None]


def rule_database_owners(texts):
    """The adapter names the database factory, and no other served script does except the store."""
    problems = _missing(texts, [ADAPTER])
    if problems:
        return problems
    if DATABASE not in texts[ADAPTER]:
        problems.append(ADAPTER + ": does not name the database factory")
    for name in sorted(texts):
        text = texts[name]
        if text is None or name in DATABASE_OWNERS:
            continue
        if DATABASE in text:
            problems.append(name + ": names the database factory, only the adapter and the store may")
    return problems


def rule_no_storage_in_page(texts):
    """The page, the restore, the sync and the session module name no database and no browser storage."""
    problems = _missing(texts, NO_STORAGE)
    for name in NO_STORAGE:
        text = texts.get(name) or ""
        for token in [DATABASE] + STORAGE:
            if token in text:
                problems.append(name + ": names " + token)
    return problems


def rule_adapter_no_storage(texts):
    """The adapter reads the database factory and the subtle object, and no browser storage."""
    problems = _missing(texts, [ADAPTER])
    if problems:
        return problems
    return [ADAPTER + ": names " + token for token in STORAGE if token in texts[ADAPTER]]


def _append(name, extra):
    def change(texts):
        out = dict(texts)
        out[name] = texts[name] + extra
        return out
    return change


def _replace(name, before, after):
    def change(texts):
        if texts[name].count(before) < 1:
            raise AssertionError("the control anchor is missing: " + before)
        out = dict(texts)
        out[name] = texts[name].replace(before, after)
        return out
    return change


CONTROLS = [
    ("token_added_to_page", rule_no_storage_in_page, _append(PAGE, "\n// indexedDB\n"), "names indexedDB"),
    ("token_removed_from_adapter", rule_database_owners, _replace(ADAPTER, DATABASE, "databaseFactory"),
     "does not name the database factory"),
    ("storage_added_to_adapter", rule_adapter_no_storage, _append(ADAPTER, "\nlocalStorage.getItem('k');\n"),
     "names localStorage"),
    ("database_named_by_sync", rule_database_owners, _append(SYNC, "\n// indexedDB\n"),
     "names the database factory, only the adapter and the store may"),
]

RULES = [rule_database_owners, rule_no_storage_in_page, rule_adapter_no_storage]


def check_keep_sources(root):
    texts = load_inputs(root)
    problems = []
    for rule in RULES:
        problems += rule(texts)
    return problems


def _control_test(rule, change, fragment):
    def test(self):
        self.assertEqual(rule(self.texts), [], "the real text fails the rule")
        problems = rule(change(self.texts))
        self.assertTrue(any(fragment in problem for problem in problems),
                        "the rule did not report the edit: " + repr(problems))
    return test


class WebFeKeepPinsTest(unittest.TestCase):

    def setUp(self):
        self.texts = load_inputs(contract_support.ROOT)

    def test_real_tree_is_clean(self):
        self.assertEqual(check_keep_sources(contract_support.ROOT), [])

    def test_every_file_is_there(self):
        self.assertEqual(_missing(self.texts, [ADAPTER, STORE, PAGE, RESTORE, SYNC, SESSION]), [])

    def test_a_missing_adapter_is_reported(self):
        texts = dict(self.texts)
        texts[ADAPTER] = None
        self.assertIn(ADAPTER + ": missing file", rule_database_owners(texts))


for _name, _rule, _change, _fragment in CONTROLS:
    setattr(WebFeKeepPinsTest, "test_control_" + _name, _control_test(_rule, _change, _fragment))
