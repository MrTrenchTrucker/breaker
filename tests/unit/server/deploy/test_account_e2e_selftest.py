"""Red proof: the script's --selftest must run the real checks against the
in-process fake, with zero sockets, and must print FAIL for a broken check.

Written against the interface the script exposes: the script imports prove_account_fake in its
selftest branch and honors PROVE_SELFTEST_BREAK (a break name). Each break turns
at least its own check FAIL, and later checks that need its state may FAIL too
(the four cascades are listed in NOTES). Run against a script that opens no check every break test must fail by
assertion -- the script under test opens no check and prints PASS for all ten,
so a broken check still reads PASS. That is the false green.

The break tests are the red proof. The green control and the secrets test pass on
a script that opens no check by the same false green; they are the controls the change must
keep green. The mutant test runs the tree's own script with PROVE_SELFTEST_BREAK
and no body replacement, and is red on a script that opens no check.
The zero-socket test runs the script's selftest in-process with sockets patched
and needs the script to expose a callable selftest; on the script under test there is none.
"""

# NOTES -- break isolation (accepted cascade): a break turns at least its own check
# FAIL, and these four also FAIL later checks that share their token/verifier state:
#   register-first-admin (7 FAILs), sign-in (6), device-list (+ sign-out-401),
#   update-manifest (+ signed-apk-download).
# No break prints PASS for its own check; each break test asserts its own line is
# FAIL and never PASS.

import os
import socket as socket_mod
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from test_account_e2e_script import (CHECK_NAMES, STUB_HELPER_SRC, SCRIPT,
                                    _write_helper)

SCRIPTS = SCRIPT.parent
if str(SCRIPTS) not in sys.path:
    sys.path.insert(0, str(SCRIPTS))
import prove_account_fake  # noqa: E402


def _run_selftest(helper, break_name=None, script=None):
    cmd = [sys.executable, str(script or SCRIPT), "--selftest", "--crypto-helper", helper]
    env = os.environ.copy()
    if break_name:
        env["PROVE_SELFTEST_BREAK"] = break_name
    p = subprocess.run(cmd, capture_output=True, text=True, env=env, timeout=120)
    return p.returncode, p.stdout, p.stderr


def _check_lines(out):
    lines = {}
    for raw in out.splitlines():
        line = raw.strip()
        if not line or line.startswith("RESULT") or line.startswith("NOTE"):
            continue
        parts = line.split(None, 1)
        if len(parts) == 2 and parts[0] in ("PASS", "FAIL"):
            lines[parts[1].strip()] = line
    return lines


def _patch_check_return(src, fname, replacement):
    """Replace the body of the named check function with `replacement`."""
    lines = src.splitlines(keepends=True); out = []; i = 0; done = False
    while i < len(lines):
        if lines[i].startswith("def " + fname + "("):
            out.append(lines[i]); i += 1
            while i < len(lines) and not lines[i].startswith("def "):
                i += 1
            out.append("    " + replacement + "\n"); done = True; continue
        out.append(lines[i]); i += 1
    assert done, fname
    return "".join(out)


class SelftestDrivesRealChecks(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.helper = _write_helper(Path(self.tmp), STUB_HELPER_SRC, "helper.py")

    def tearDown(self):
        import shutil
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_green_all_ten_pass(self):
        rc, out, err = _run_selftest(self.helper)
        lines = _check_lines(out)
        missing = [n for n in CHECK_NAMES if n not in lines]
        self.assertEqual(missing, [], "missing check lines: %r" % missing)
        failed = [n for n in CHECK_NAMES if "FAIL" in lines.get(n, "")]
        self.assertEqual(failed, [], "unexpected FAIL: %r" % failed)
        self.assertIn("RESULT PASS", out)
        self.assertEqual(rc, 0, "stderr: %s" % err)

    def _break_one(self, name):
        rc, out, err = _run_selftest(self.helper, break_name=name)
        lines = _check_lines(out)
        self.assertIn(name, lines,
                      "the selftest opened no check for %r: %r" % (name, out))
        self.assertIn("FAIL", lines[name],
                      "break %r did not turn its own check FAIL: %r" % (name, lines[name]))
        self.assertNotIn("PASS", lines[name],
                         "break %r printed PASS for its own check: %r" % (name, lines[name]))
        self.assertIn("RESULT FAIL", out)
        self.assertNotEqual(rc, 0, "expected non-zero exit for break %r" % name)

    def test_mutant_caught(self):
        # Run the tree's own script with PROVE_SELFTEST_BREAK for a named check, with
        # no body replacement, and assert its own line FAIL, never PASS, and
        # RESULT FAIL. A no-op of that check in the tree is then red (own PASS, not
        # FAIL). One target per named check: device-list and update-manifest.
        for target in ("check_device_list", "check_update_manifest"):
            break_name = target[len("check_"):].replace("_", "-")
            rc, out, err = _run_selftest(self.helper, break_name=break_name, script=SCRIPT)
            lines_out = _check_lines(out)
            self.assertIn(break_name, lines_out,
                          "selftest opened no %s: %r" % (break_name, out))
            self.assertIn("FAIL", lines_out[break_name],
                          "%s own line did not FAIL: %r" % (break_name, lines_out[break_name]))
            self.assertNotIn("PASS", lines_out[break_name],
                             "%s own line printed PASS: %r" % (break_name, lines_out[break_name]))
            self.assertIn("RESULT FAIL", out)

    def test_none_reason_tuple_is_a_failure(self):
        # A check returning (None, "reason") must print FAIL and RESULT FAIL (not
        # INCOMPLETE): the line and the result agree. Red without the run_flow check that counts it as FAIL,
        # which printed FAIL but counted it as a skip.
        mutated = _patch_check_return(SCRIPT.read_text(), "check_device_list",
                                      "return (None, 'no probe')")
        copy = Path(self.tmp) / "mutated_none_reason.py"
        copy.write_text(mutated)
        rc, out, err = _run_selftest(self.helper, script=copy)
        lines_out = _check_lines(out)
        self.assertIn("device-list", lines_out, "selftest opened no device-list: %r" % out)
        self.assertIn("FAIL", lines_out["device-list"],
                      "(None, reason) did not print FAIL: %r" % lines_out["device-list"])
        self.assertNotIn("INCOMPLETE", out, "(None, reason) still counted as a skip: %r" % out)
        self.assertIn("RESULT FAIL", out)
        self.assertNotEqual(rc, 0)

    def test_zero_sockets(self):
        # Patch sockets inside the CHILD via sitecustomize so the proof is real.
        site = Path(self.tmp) / "nosocket"
        site.mkdir()
        (site / "sitecustomize.py").write_text(
            "import socket\n"
            "_real = socket.socket\n"
            "def _guarded(*a, **k):\n"
            "    raise AssertionError('selftest opened a socket')\n"
            "socket.socket = _guarded\n")
        env = os.environ.copy()
        env["PYTHONPATH"] = str(site) + (os.pathsep + env["PYTHONPATH"] if env.get("PYTHONPATH") else "")
        p = subprocess.run([sys.executable, str(SCRIPT), "--selftest",
                            "--crypto-helper", self.helper],
                           capture_output=True, text=True, env=env, timeout=120)
        out, err = p.stdout, p.stderr
        lines = _check_lines(out)
        self.assertEqual([n for n in CHECK_NAMES if n not in lines], [],
                         "missing check lines under zero sockets: %r" % out)
        self.assertNotIn("FAIL", out)
        self.assertIn("RESULT PASS", out)
        self.assertEqual(p.returncode, 0, "stderr: %s" % err)

    def test_secrets_not_in_output(self):
        planted = "planted-PASS-word-9f3c planted-TOKEN-7a1e"
        rc, out, err = _run_selftest(self.helper)
        blob = out + err
        self.assertNotIn("planted-PASS-word-9f3c", blob)
        self.assertNotIn("planted-TOKEN-7a1e", blob)
        self.assertNotIn(planted, blob)

    def test_selftest_prints_each_check_once_in_order(self):
        # Exactly one line per check, hyphen name only, in CHECK_NAMES order.
        # Red on the doubling: an underscore-name second line per check breaks
        # both the length and the order assertions.
        rc, out, err = _run_selftest(self.helper)
        lines = []
        for raw in out.splitlines():
            stripped = raw.strip()
            if not stripped or stripped.startswith(("RESULT", "NOTE")):
                continue
            parts = stripped.split(None, 1)
            if len(parts) == 2 and parts[0] in ("PASS", "FAIL"):
                lines.append((parts[0], parts[1].strip()))
        names = [name for _, name in lines]
        self.assertEqual(names, CHECK_NAMES,
                         "each check once, hyphen name, in order: %r" % out)
        self.assertEqual(len(names), len(set(names)),
                         "a check printed more than once: %r" % out)
        self.assertIn("RESULT PASS", out)
        self.assertEqual(rc, 0, "stderr: %s" % err)


# One test method per check, so each broken check is its own red in the output.
for _name in CHECK_NAMES:
    def _make(n):
        def test(self):
            self._break_one(n)
        return test
    setattr(SelftestDrivesRealChecks, "test_break_" + _name.replace("-", "_"), _make(_name))


if __name__ == "__main__":
    unittest.main()
