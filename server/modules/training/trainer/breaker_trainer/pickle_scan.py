"""A standard-library check of a PyTorch checkpoint's pickle, before torch ever opens it.

A .pt file is a zip whose `<name>/data.pkl` is a pickle; a plain pickle load runs whatever
callable the file names. The trainer loads with `torch.load(..., weights_only=True)`, which
refuses such callables itself; this scan is a second, independent wall in front of it. It
walks the pickle's opcodes without running any of them and refuses the file unless every
callable it names is one a plain tensor state dict needs.
"""

import pickletools
import zipfile

# The callables a state dict of plain tensors is built from.
ALLOWED_GLOBALS = frozenset(
    [
        ("collections", "OrderedDict"),
        ("torch._utils", "_rebuild_tensor_v2"),
        ("torch._utils", "_rebuild_parameter"),
    ]
    + [
        ("torch", name)
        for name in (
            "FloatStorage",
            "DoubleStorage",
            "HalfStorage",
            "BFloat16Storage",
            "LongStorage",
            "IntStorage",
            "ShortStorage",
            "CharStorage",
            "ByteStorage",
            "BoolStorage",
        )
    ]
)

# Opcodes that look callables up in other ways, or build objects through a class.
REFUSED_OPCODES = frozenset(["EXT1", "EXT2", "EXT4", "INST", "OBJ", "PERSID"])

_STRING_OPS = frozenset(
    ["SHORT_BINUNICODE", "BINUNICODE", "BINUNICODE8", "UNICODE", "STRING", "BINSTRING", "SHORT_BINSTRING"]
)
_NO_PUSH = frozenset(["MEMOIZE", "BINPUT", "LONG_BINPUT", "PUT", "FRAME", "PROTO"])

MAX_PICKLE_BYTES = 16 * 1024 * 1024
MAX_ZIP_ENTRIES = 4096


class UnsafeCheckpoint(Exception):
    """The checkpoint names something a plain tensor state dict does not need."""


def scan_pickle(data):
    """Raises UnsafeCheckpoint unless every callable in the pickle `data` is allowed."""
    memo = {}
    recent = []  # the last pushed values; None for anything that is not a string
    try:
        for op, arg, _pos in pickletools.genops(data):
            name = op.name
            if name in REFUSED_OPCODES:
                raise UnsafeCheckpoint(f"the pickle uses {name}")
            if name == "GLOBAL":
                module, _, attr = str(arg).partition(" ")
                if (module, attr) not in ALLOWED_GLOBALS:
                    raise UnsafeCheckpoint(f"the pickle names {module}.{attr}")
                recent.append(None)
            elif name == "STACK_GLOBAL":
                if len(recent) < 2 or recent[-1] is None or recent[-2] is None:
                    raise UnsafeCheckpoint("the pickle builds a callable name it does not spell out")
                module, attr = recent[-2], recent[-1]
                if (module, attr) not in ALLOWED_GLOBALS:
                    raise UnsafeCheckpoint(f"the pickle names {module}.{attr}")
                recent.append(None)
            elif name == "MEMOIZE":
                memo[len(memo)] = recent[-1] if recent else None
            elif name in ("BINPUT", "LONG_BINPUT", "PUT"):
                memo[int(arg)] = recent[-1] if recent else None
            elif name in ("BINGET", "LONG_BINGET", "GET"):
                recent.append(memo.get(int(arg)))
            elif name in _STRING_OPS:
                recent.append(arg if isinstance(arg, str) else None)
            elif name not in _NO_PUSH:
                recent.append(None)
            del recent[:-2]
    except UnsafeCheckpoint:
        raise
    except Exception as e:  # pickletools raises ValueError and others on a broken stream
        raise UnsafeCheckpoint("the pickle cannot be read") from e


def scan_checkpoint(path):
    """Raises UnsafeCheckpoint unless `path` is a zip-format checkpoint with one safe pickle."""
    try:
        with zipfile.ZipFile(path) as z:
            infos = z.infolist()
            if len(infos) > MAX_ZIP_ENTRIES:
                raise UnsafeCheckpoint("the checkpoint has too many entries")
            pickles = [i for i in infos if i.filename.endswith(".pkl")]
            if len(pickles) != 1 or not pickles[0].filename.endswith("/data.pkl"):
                raise UnsafeCheckpoint("the checkpoint must hold exactly one data.pkl")
            if pickles[0].file_size > MAX_PICKLE_BYTES:
                raise UnsafeCheckpoint("the checkpoint's pickle is too large")
            data = z.read(pickles[0])
    except zipfile.BadZipFile as e:
        raise UnsafeCheckpoint("the checkpoint is not in the zip format") from e
    scan_pickle(data)
