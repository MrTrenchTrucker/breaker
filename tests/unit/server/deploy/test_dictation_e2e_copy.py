"""Tests of the sealed-copy form check of the dictation proof.

The rule tests call the check function on given bytes and need no node. The run tests start the proof
script against FakeDictationServer with a copy of a wrong form.
"""

import base64
import contextlib
import io
import json
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))  # the fixtures sit beside this file; a run under -I skips the script folder
import test_dictation_e2e_script as base  # noqa: E402

sys.path.insert(0, str(base.SCRIPT.parent))
import prove_dictation_e2e as e2e  # noqa: E402
import prove_dictation_lib as dl  # noqa: E402
from dictation_seal import seal  # noqa: E402

TEXT = "words that no reason may hold"
GOOD = {"v": 1, "text": TEXT, "source": "server", "model": "server", "duration_ms": 0,
        "created_at": "2026-12-23T10:15:30.250Z"}
ORDER = "the opened copy does not hold the six body members in order"


def _bytes(body):
    return json.dumps(body, separators=(",", ":")).encode()


def _with(**over):
    return _bytes(dict(GOOD, **over))


class CopyRuleTest(unittest.TestCase):
    def test_the_history_body_has_no_fault(self):
        """Catches a rule that refuses the form both clients accept."""
        self.assertEqual(dl.body_fault(_bytes(GOOD), TEXT), "", "dictation proof: the good body is refused")
        self.assertEqual(dl.body_fault(_with(duration_ms=9007199254740991), TEXT), "",
                         "dictation proof: the largest duration the clients read is refused")

    def test_each_wrong_form_has_its_own_reason_without_the_text(self):
        """Catches a form that is accepted, a shared or wrong reason, or a reason that prints the text."""
        swapped = {key: GOOD[key] for key in ("v", "text", "model", "source", "duration_ms", "created_at")}
        missing = {key: value for key, value in GOOD.items() if key != "duration_ms"}
        cases = [
            (b"not json", "the opened copy is not a JSON object"),
            (_bytes([1]), "the opened copy is not a JSON object"),
            (_bytes({"text": TEXT, "segments": [], "language": "en"}), ORDER),
            (_bytes(swapped), ORDER),
            (_bytes(missing), ORDER),
            (_bytes(dict(GOOD, extra=1)), ORDER),
            (_with(v=2), "the version of the opened copy is not 1"),
            (_with(v=True), "the version of the opened copy is not 1"),
            (_with(source="local"), "the source of the opened copy is not server"),
            (_with(model=None), "the model of the opened copy is not a string"),
            (_with(duration_ms=-1), "duration_ms is not a whole number of at least 0"),
            (_with(duration_ms=1.5), "duration_ms is not a whole number of at least 0"),
            (_with(created_at="2026-12-23T10:15:30Z"), "created_at is not in the millisecond form"),
            (_with(created_at=5), "created_at is not in the millisecond form"),
            (_with(created_at="2026-13-45T00:00:00.000Z"), "created_at is not in the millisecond form"),
            (_with(created_at="1969-12-31T23:59:59.999Z"), "created_at is not in the millisecond form"),
            (_with(duration_ms="5"), "duration_ms is not a whole number of at least 0"),
            (_with(duration_ms=9007199254740992), "duration_ms is above the largest one the clients read"),
            (b'{"v":1,' + _bytes(GOOD)[1:], ORDER),
            (json.dumps(GOOD).encode("utf-16-le"), "the opened copy is not a JSON object"),
            (_with(text=TEXT + "!"), "the opened text differs from the polled result"),
        ]
        for plain, reason in cases:
            with self.subTest(plain=plain):
                found = dl.body_fault(plain, TEXT)
                self.assertEqual(found, reason, "dictation proof: wrong reason")
                self.assertNotIn(TEXT, found, "dictation proof: the reason holds the text")


@unittest.skipUnless(base.NODE_OK, base.SKIP_NODE)
class CopyRunTest(unittest.TestCase):
    longMessage = False

    def test_a_copy_of_a_wrong_form_fails_its_check_and_the_run(self):
        """Catches a proof that passes a copy in the raw answer form, with a changed text, order or member set."""
        cases = {
            "sealed_raw": ORDER,
            "sealed_swapped": ORDER,
            "sealed_missing": ORDER,
            "sealed_other_text": "the opened text differs from the polled result",
        }
        for name, reason in cases.items():
            with self.subTest(case=name):
                server = base.FakeDictationServer(base.PASSWORD, str(base.HELPER), "node")
                self.addCleanup(server.stop)
                server.breaks = {name}
                server.start()
                proc = base._run(server.base)
                self.assertEqual(base._line(proc, "sealed-copy-opened"), "FAIL sealed-copy-opened: " + reason,
                                 base._where(proc))
                self.assertEqual((proc.returncode, base._last(proc)), (1, "RESULT FAIL"), base._where(proc))

    def _selftest(self, row):
        """The exit code and the lines of a selftest on one vector row."""
        out = io.StringIO()
        with patch.object(e2e, "_vector_row", return_value=row), contextlib.redirect_stdout(out):
            code = e2e.main(["--selftest", "--vectors", "unused", "--crypto-helper", str(base.HELPER),
                             "--interval", "0.05", "--timeout", "5"])
        return code, out.getvalue().splitlines()

    def test_the_selftest_refuses_a_vector_of_the_raw_answer_and_one_without_the_agent_result(self):
        """Catches a selftest that passes a copy equal to the agent's answer, or ends in a traceback on a short row."""
        row = json.loads((base.BASE / e2e.VECTOR_REL).read_text(encoding="utf-8"))["rows"][0]
        code, lines = self._selftest(row)
        self.assertEqual((code, lines[-1]), (0, "RESULT PASS"), "dictation proof: control, the vector row: %s" % lines)

        raw = seal(bytes.fromhex(row["recipient_public_hex"]), row["agent_result_utf8"].encode())
        code, lines = self._selftest(dict(row, sealed_b64=base64.b64encode(raw).decode()))
        self.assertIn("FAIL sealed-copy-opened: " + ORDER, lines, "dictation proof: the raw answer: %s" % lines)
        self.assertEqual((code, lines[-1]), (1, "RESULT FAIL"), "dictation proof: the raw answer: %s" % lines)

        short = {key: value for key, value in row.items() if key != "agent_result_utf8"}
        self.assertEqual(self._selftest(short), (1, ["FAIL selftest-vectors: cannot read the vector file", "RESULT FAIL"]),
                         "dictation proof: a row without the agent result")


if __name__ == "__main__":
    unittest.main()
