"""Runs the node tests of the website's About layout (about-layout.test.mjs) with the Python unit tests.

It never skips: without node, or when the number of tests is another one, it fails.
Run: python3 -m unittest discover -s tests/unit/shared/info-pages
"""
import os
import re
import subprocess
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
PASSED = 10


class AboutLayoutJsTest(unittest.TestCase):

    def test_the_node_tests_of_the_about_layout_pass(self):
        done = subprocess.run(["node", "--test", "--test-reporter=tap", os.path.join(HERE, "about-layout.test.mjs")],
                              capture_output=True, text=True, timeout=120)
        counts = dict(re.findall(r"^# (tests|pass|fail|skipped|cancelled|todo) (\d+)$", done.stdout, re.M))
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)
        self.assertEqual(counts, {"tests": str(PASSED), "pass": str(PASSED), "fail": "0", "skipped": "0",
                                  "cancelled": "0", "todo": "0"})


if __name__ == "__main__":
    unittest.main()
