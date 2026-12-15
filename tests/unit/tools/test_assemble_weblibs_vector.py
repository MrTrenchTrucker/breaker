#!/usr/bin/env python3
"""Tests for the sealed copy vector step of tools/assemble_weblibs_test_tree.py.

The assemble step copies the one vector file into test/vectors/ of the temp
tree, where the node test reads it. When the source file is missing the step
prints the path, returns 1, and never runs node.

node is replaced by a fake in every test, so these tests never need node on
the PATH: they assert on the copy step only.

Run: python3 -m unittest tests.unit.tools.test_assemble_weblibs_vector -v
"""

import importlib.util
import io
import os
import tempfile
import unittest
from unittest.mock import MagicMock, patch

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
HELPER_PATH = os.path.join(ROOT, "tools", "assemble_weblibs_test_tree.py")

_spec = importlib.util.spec_from_file_location(
    "assemble_weblibs_test_tree_vector_under_test", HELPER_PATH
)
helper = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(helper)

COPY_NAME = "sealed_copy_vector.json"


def _fake_node(seen):
    """Stand-in for subprocess.run: records what the temp tree holds when node would run."""

    def fake_run(args, cwd=None, capture_output=False):
        copy = os.path.join(cwd, "test", "vectors", COPY_NAME)
        seen["exists"] = os.path.isfile(copy)
        if seen["exists"]:
            with open(copy, "rb") as fh:
                seen["bytes"] = fh.read()
        seen["in_web"] = os.path.exists(os.path.join(cwd, "main", "resources", "web", COPY_NAME))
        result = MagicMock()
        result.returncode = 0
        return result

    return fake_run


class SealedCopyVectorLandsInTempTree(unittest.TestCase):
    def test_vector_copy_is_at_test_vectors_with_the_source_bytes(self):
        seen = {}
        with patch.object(helper.subprocess, "run", side_effect=_fake_node(seen)):
            code = helper.assemble_and_run()
        with open(helper.VECTOR_SRC, "rb") as fh:
            source = fh.read()
        self.assertEqual(code, 0, "assemble_weblibs_test_tree: the fake node returns 0, so the assemble step must return 0")
        self.assertTrue(seen.get("exists"), "assemble_weblibs_test_tree: test/vectors/%s is not in the temp tree when node runs" % COPY_NAME)
        self.assertEqual(seen.get("bytes"), source, "assemble_weblibs_test_tree: the copied vector is not byte-identical to the source")

    def test_vector_copy_is_not_placed_under_web(self):
        seen = {}
        with patch.object(helper.subprocess, "run", side_effect=_fake_node(seen)):
            helper.assemble_and_run()
        self.assertFalse(seen.get("in_web", True), "assemble_weblibs_test_tree: the vector must not be served under main/resources/web")


class MissingVectorFailsTheAssembleStep(unittest.TestCase):
    def test_missing_source_returns_1_names_the_file_and_never_runs_node(self):
        with tempfile.TemporaryDirectory() as folder:
            missing = os.path.join(folder, "no_such_" + COPY_NAME)
            node = MagicMock()
            err = io.StringIO()
            with patch.object(helper, "VECTOR_SRC", missing):
                with patch.object(helper.subprocess, "run", node):
                    with patch("sys.stderr", err):
                        code = helper.assemble_and_run()
        self.assertEqual(code, 1, "assemble_weblibs_test_tree: a missing vector must make the assemble step return 1")
        self.assertFalse(node.called, "assemble_weblibs_test_tree: node must not run when the vector is missing")
        self.assertIn(missing, err.getvalue(), "assemble_weblibs_test_tree: the message must name the missing file")


if __name__ == "__main__":
    unittest.main()
