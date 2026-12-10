"""Source scan for the spawn seam of runner.py: one drop site, no setuid family, one id literal.

spawn_findings is a function over source text. The real test applies it to runner.py; the control
tests plant each forbidden shape and check that the scan reports it.

Run from the repository root:
    TMPDIR=/var/tmp PYTHONDONTWRITEBYTECODE=1 python3 -B -m pytest -p no:cacheprovider -q tests/unit/server/training/test_runner_ids_scan.py
"""

import ast
import unittest

import test_runner

ID_KEYWORDS = frozenset({"user", "group", "extra_groups"})
BANNED_OS = frozenset({
    "setuid", "setgid", "seteuid", "setegid", "setreuid", "setregid",
    "setresuid", "setresgid", "setgroups", "initgroups",
})
IDS_NAME = "TRAINER_IDS"
IDS_LITERAL = 10004

CLEAN = (
    "import subprocess\n"
    "TRAINER_IDS = (10004, 10004)\n"
    "subprocess.Popen(['a'], user=TRAINER_IDS[0], group=TRAINER_IDS[1], extra_groups=[])\n"
)


def spawn_findings(source):
    """The forbidden items in a Python source, as tuples. Clean code gives []."""
    tree = ast.parse(source)
    findings = []
    spawns = [
        node for node in ast.walk(tree)
        if isinstance(node, ast.Call) and any(k.arg in ID_KEYWORDS for k in node.keywords)
    ]
    if len(spawns) != 1:
        findings.append(("spawn-call-count", len(spawns), sorted(n.lineno for n in spawns)))
    for node in ast.walk(tree):
        if isinstance(node, ast.Attribute) and node.attr in BANNED_OS:
            if isinstance(node.value, ast.Name) and node.value.id == "os":
                findings.append(("banned-os-call", node.attr, node.lineno))
        if isinstance(node, ast.ImportFrom) and node.module == "os":
            for alias in node.names:
                if alias.name in BANNED_OS:
                    findings.append(("banned-os-import", alias.name, node.lineno))
    owned = set()
    for node in tree.body:
        if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == IDS_NAME for t in node.targets):
            owned.update(id(inner) for inner in ast.walk(node))
    for node in ast.walk(tree):
        if isinstance(node, ast.Constant) and type(node.value) is int and node.value == IDS_LITERAL:
            if id(node) not in owned:
                findings.append(("stray-id-literal", node.lineno))
    return findings


class IdsScanTest(unittest.TestCase):
    def test_runner_has_one_drop_site_no_setuid_family_and_no_stray_id(self):
        source = test_runner.RUNNER_FILE.read_text(encoding="utf-8")
        self.assertEqual(spawn_findings(source), [], str(test_runner.RUNNER_FILE))

    def test_control_clean_skeleton_passes(self):
        self.assertEqual(spawn_findings(CLEAN), [])

    def test_control_a_second_spawn_with_ids_is_reported(self):
        planted = CLEAN + "subprocess.Popen(['b'], user=TRAINER_IDS[0])\n"
        found = spawn_findings(planted)
        self.assertTrue(any(f[0] == "spawn-call-count" and f[1] == 2 for f in found), found)

    def test_control_a_setuid_call_is_reported(self):
        found = spawn_findings("import os\nos.setuid(0)\n")
        self.assertIn(("banned-os-call", "setuid", 2), found)

    def test_control_a_stray_id_literal_is_reported(self):
        found = spawn_findings(CLEAN + "STRAY = 10004\n")
        self.assertIn(("stray-id-literal", 4), found)


if __name__ == "__main__":
    unittest.main()
