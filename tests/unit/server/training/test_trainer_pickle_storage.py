"""The checkpoint pickle scan accepts a tensor storage's BINPERSID and refuses every other BINPERSID.

A torch.save checkpoint refers to each tensor storage with one BINPERSID whose persistent id is
('storage', <storage type>, '<key>', '<location>', <numel>). The streams here are built by hand
from bytes, so the main tests need no torch. No pickle here is ever loaded.
"""

import importlib.util
import io
import tempfile
import unittest
from pathlib import Path

import trainer_support as ts  # noqa: F401  (puts the trainer package on sys.path)
from breaker_trainer import pickle_scan

NOT_A_TUPLE = "BINPERSID whose id is not a tuple"
WRONG_LENGTH = "BINPERSID whose id has the wrong length"
NOT_A_STORAGE = "BINPERSID whose id does not name a storage"
NOT_ALLOWED_STORAGE = "BINPERSID whose id names a type that is not an allowed storage"
NOT_SPELLED_OUT = "BINPERSID whose id is not spelled out in the pickle"


def _x(payload):
    """A BINUNICODE (opcode X): 4-byte little-endian length, then the UTF-8 bytes."""
    return b"X" + len(payload).to_bytes(4, "little") + payload


def _pid_items(first=b"storage", storage=b"ctorch\nFloatStorage\n", numel=b"K\x0c", extra=b""):
    """The items of a torch storage id, in the order torch writes them."""
    return _x(first) + storage + _x(b"0") + _x(b"cpu") + numel + extra


def _persid(**kwargs):
    """PROTO 2, MARK, the id's items, TUPLE, BINPERSID, STOP."""
    return b"\x80\x02(" + _pid_items(**kwargs) + b"tQ."


GOOD = _persid()

# A torch storage id whose numel is None-padded to six items (the sixth is None).
GOOD_SIX = _persid(extra=b"N")

# A tuple of four items: the numel is missing.
FOUR_ITEMS = _persid(numel=b"")

# A tuple of seven items.
SEVEN_ITEMS = _persid(extra=b"NK\x01")

# A storage id reused through the memo, the way a real checkpoint reuses its strings and classes.
# Protocol 2: the id is memoised with BINPUT (q) and read back with BINGET (h) twice.
MEMO_PROTO2 = b"\x80\x02(" + _pid_items() + b"tq\x00Q" + b"h\x00Q" + b"h\x00Q."

# Protocol 4: the same, with MEMOIZE (\x94) and STACK_GLOBAL (\x93).
MEMO_PROTO4 = (
    b"\x80\x04("
    + b"\x8c\x07storage"
    + b"\x8c\x05torch\x8c\x0cFloatStorage\x93"
    + b"\x8c\x010\x8c\x03cpu"
    + b"K\x0c"
    + b"t\x94Q"
    + b"h\x00Q"
    + b"h\x00Q."
)

# The storage string and the storage class are memoised apart, then read back into a new id.
MEMO_PARTS = (
    b"\x80\x02("
    + _x(b"storage")
    + b"q\x00"
    + b"ctorch\nFloatStorage\n"
    + b"q\x01"
    + _x(b"0")
    + _x(b"cpu")
    + b"K\x0c"
    + b"tQ"
    + b"("
    + b"h\x00"
    + b"h\x01"
    + _x(b"1")
    + _x(b"cpu")
    + b"K\x02"
    + b"tQ."
)

# Each refused stream, with the reason it must give.
REFUSED = (
    ("a tuple of four items", FOUR_ITEMS, WRONG_LENGTH),
    ("a tuple of seven items", SEVEN_ITEMS, WRONG_LENGTH),
    ("first string is not 'storage'", _persid(first=b"storag"), NOT_A_STORAGE),
    ("a numel that is not an int", _persid(numel=b"X\x01\x00\x00\x00n"), NOT_A_STORAGE),
    ("an allowed global that is not a storage (collections.OrderedDict)", _persid(storage=b"ccollections\nOrderedDict\n"), NOT_ALLOWED_STORAGE),
    ("an allowed global that is not a storage (torch._utils)", _persid(storage=b"ctorch._utils\n_rebuild_tensor_v2\n"), NOT_ALLOWED_STORAGE),
    ("an id built by REDUCE", b"\x80\x02ccollections\nOrderedDict\n)R" + b"Q.", NOT_SPELLED_OUT),
    ("a bare string as the id", b"\x80\x02" + _x(b"storage") + b"Q.", NOT_A_TUPLE),
    ("a None as the id", b"\x80\x02NQ.", NOT_A_TUPLE),
    ("an int as the id", b"\x80\x02K\x01Q.", NOT_A_TUPLE),
    ("a BINGET of a memo slot never set", b"\x80\x02h\x05Q.", NOT_SPELLED_OUT),
)


class PersistentStorageIdTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)

    def tearDown(self):
        self._tmp.cleanup()

    def test_a_storage_id_of_five_items_passes_the_scan(self):
        pickle_scan.scan_pickle(GOOD)

    def test_a_storage_id_of_six_items_with_none_last_passes_the_scan(self):
        pickle_scan.scan_pickle(GOOD_SIX)

    def test_a_checkpoint_with_a_storage_id_passes_the_scan(self):
        pickle_scan.scan_checkpoint(ts.checkpoint_zip(self.root / "storage.pt", GOOD))

    def test_a_storage_id_reused_through_the_memo_passes_the_scan(self):
        for name, data in (("protocol 2", MEMO_PROTO2), ("protocol 4", MEMO_PROTO4), ("memoised parts", MEMO_PARTS)):
            with self.subTest(case=name):
                pickle_scan.scan_pickle(data)

    def test_an_id_that_is_not_a_storage_is_refused_with_its_own_reason(self):
        for case, data, reason in REFUSED:
            with self.subTest(case=case):
                with self.assertRaises(pickle_scan.UnsafeCheckpoint) as caught:
                    pickle_scan.scan_pickle(data)
                self.assertIn(reason, str(caught.exception))

    def test_a_storage_of_a_type_that_is_not_allowed_is_refused_by_the_global_check(self):
        # The shape is right; the GLOBAL check refuses torch.LongTensor (only LongStorage is allowed).
        data = _persid(storage=b"ctorch\nLongTensor\n")
        with self.assertRaises(pickle_scan.UnsafeCheckpoint) as caught:
            pickle_scan.scan_pickle(data)
        self.assertIn("torch.LongTensor", str(caught.exception))


@unittest.skipUnless(importlib.util.find_spec("torch") is not None, "torch is not installed")
class RealTorchCheckpointTest(unittest.TestCase):
    def _scan_saved(self, state):
        import torch  # noqa: F401  (the state dict is built from torch tensors by the caller)

        buf = io.BytesIO()
        torch.save(state, buf)
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "saved.pt"
            path.write_bytes(buf.getvalue())
            pickle_scan.scan_checkpoint(path)

    def test_a_real_tensor_passes_the_scan(self):
        import torch

        self._scan_saved({"w": torch.zeros(2)})

    def test_a_real_view_of_a_tensor_passes_the_scan(self):
        import torch

        self._scan_saved({"w": torch.zeros(4)[1:3]})

    def test_two_real_tensors_sharing_one_storage_pass_the_scan(self):
        import torch

        base = torch.zeros(4)
        self._scan_saved({"a": base[:2], "b": base[2:]})


if __name__ == "__main__":
    unittest.main()
