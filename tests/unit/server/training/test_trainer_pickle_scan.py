"""The checkpoint pickle scan: a checkpoint that names any callable a tensor state dict does
not need is refused before torch opens it. No pickle here is ever loaded.

Run: python3 -m unittest discover -s tests/unit/server/training
"""

import builtins
import pickle
import tempfile
import unittest
from pathlib import Path

import trainer_support as ts
from breaker_trainer import pickle_scan


class _Eval:
    def __reduce__(self):
        return (builtins.eval, ("1",))


class PickleScanTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def test_a_plain_state_dict_passes_in_every_protocol(self):
        for protocol in (2, 3, 4, 5):
            with self.subTest(protocol=protocol):
                pickle_scan.scan_pickle(ts.state_dict_pickle(protocol))
        pickle_scan.scan_checkpoint(ts.checkpoint_zip(self.root / "ok.pt", ts.state_dict_pickle()))

    def test_a_pickle_that_runs_code_is_refused_in_every_protocol(self):
        for protocol in (0, 1, 2, 3, 4, 5):
            for payload in (ts.RunsCode(), _Eval()):
                with self.subTest(protocol=protocol, payload=type(payload).__name__):
                    data = pickle.dumps({"model": {"w": payload}}, protocol=protocol)
                    with self.assertRaises(pickle_scan.UnsafeCheckpoint) as caught:
                        pickle_scan.scan_pickle(data)
                    self.assertTrue(
                        "names" in str(caught.exception) or "uses" in str(caught.exception),
                        str(caught.exception),
                    )

    def test_a_checkpoint_that_runs_code_is_refused(self):
        bad = pickle.dumps({"model": {"w": ts.RunsCode()}}, protocol=4)
        with self.assertRaises(pickle_scan.UnsafeCheckpoint):
            pickle_scan.scan_checkpoint(ts.checkpoint_zip(self.root / "bad.pt", bad))

    def test_a_callable_name_built_from_a_non_string_is_refused(self):
        # STACK_GLOBAL whose module comes from something the scan cannot read as a string.
        # PROTO 4, BININT1 1, SHORT_BINUNICODE "eval", STACK_GLOBAL, STOP
        data = b"\x80\x04" + b"K\x01" + b"\x8c\x04eval" + b"\x93" + b"."
        with self.assertRaises(pickle_scan.UnsafeCheckpoint):
            pickle_scan.scan_pickle(data)

    def test_a_legacy_or_odd_checkpoint_file_is_refused(self):
        legacy = self.root / "legacy.pt"
        legacy.write_bytes(ts.state_dict_pickle())
        with self.assertRaises(pickle_scan.UnsafeCheckpoint) as caught:
            pickle_scan.scan_checkpoint(legacy)
        self.assertIn("zip format", str(caught.exception))
        two = ts.checkpoint_zip(self.root / "two.pt", ts.state_dict_pickle(), extra=[("other/data.pkl", b"")])
        with self.assertRaises(pickle_scan.UnsafeCheckpoint) as caught:
            pickle_scan.scan_checkpoint(two)
        self.assertIn("exactly one data.pkl", str(caught.exception))

    def test_a_broken_pickle_is_refused(self):
        with self.assertRaises(pickle_scan.UnsafeCheckpoint):
            pickle_scan.scan_pickle(b"\x80\x04\x95garbage")

    def test_a_persistent_id_load_is_refused(self):
        # Control: a plain state-dict-shaped pickle still passes, so the scan is not refusing everything.
        pickle_scan.scan_pickle(pickle.dumps({"a": 1}, 2))
        # PROTO 2, NONE, BINPERSID, STOP: BINPERSID loads an object through the persistent-id hook.
        data = b"\x80\x02" + b"N" + b"Q" + b"."
        with self.assertRaises(pickle_scan.UnsafeCheckpoint) as caught:
            pickle_scan.scan_pickle(data)
        self.assertIn("BINPERSID", str(caught.exception))

    def test_a_path_that_cannot_be_opened_is_refused_as_an_unsafe_checkpoint(self):
        """Catches an unreadable checkpoint path escaping scan_checkpoint as a raw OS error instead of a refusal."""
        for case, path in (("a directory", self.root), ("a missing file", self.root / "absent.pt")):
            with self.subTest(case=case):
                with self.assertRaises(
                    pickle_scan.UnsafeCheckpoint,
                    msg="scan_checkpoint must refuse an unreadable path as UnsafeCheckpoint (pickle_scan.py; see AGENTS.md)",
                ):
                    pickle_scan.scan_checkpoint(path)


if __name__ == "__main__":
    unittest.main()
