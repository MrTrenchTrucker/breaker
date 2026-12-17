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
# BINPERSID is not here: it loads a tensor storage, and only the id of one exact shape is allowed (see _check_persid).
REFUSED_OPCODES = frozenset(["EXT1", "EXT2", "EXT4", "INST", "OBJ", "PERSID"])

_STRING_OPS = frozenset(
    ["SHORT_BINUNICODE", "BINUNICODE", "BINUNICODE8", "UNICODE", "STRING", "BINSTRING", "SHORT_BINSTRING"]
)
_INT_OPS = frozenset(["BININT", "BININT1", "BININT2", "LONG1", "LONG4", "INT", "LONG", "NEWTRUE", "NEWFALSE"])
_MEMO_STORE = frozenset(["MEMOIZE", "BINPUT", "LONG_BINPUT", "PUT"])
_MEMO_GET = frozenset(["BINGET", "LONG_BINGET", "GET"])

# What the scan knows about a value on its abstract stack. Anything not modelled is UNKNOWN.
UNKNOWN = ("unknown",)
_MARK = object()  # pushed by MARK; never a value a pickle can load
_UNREADABLE = "the pickle cannot be read"

MAX_PICKLE_BYTES = 16 * 1024 * 1024
MAX_ZIP_ENTRIES = 4096


class UnsafeCheckpoint(Exception):
    """The checkpoint names something a plain tensor state dict does not need."""


def _kind(value):
    return "mark" if value is _MARK else value[0]


def _take(stack, n):
    """Pops the top `n` values, bottom first."""
    if n > len(stack):
        raise UnsafeCheckpoint(_UNREADABLE)
    if n == 0:
        return []
    values = stack[-n:]
    del stack[-n:]
    return values


def _take_to_mark(stack):
    """Pops the nearest mark and everything above it; returns what was above it, bottom first."""
    for i in range(len(stack) - 1, -1, -1):
        if stack[i] is _MARK:
            values = stack[i + 1 :]
            del stack[i:]
            return values
    raise UnsafeCheckpoint(_UNREADABLE)


def _generic(op, stack):
    """An opcode the scan does not model: pops and pushes the counts its table entry gives, all unknown."""
    before = [s.name for s in op.stack_before]
    if "mark" in before:
        _take_to_mark(stack)
        _take(stack, len(before) - before.count("mark") - before.count("stackslice"))
    else:
        _take(stack, len(before))
    stack.extend([UNKNOWN] * len(op.stack_after))


def _check_global(module, attr):
    if (module, attr) not in ALLOWED_GLOBALS:
        raise UnsafeCheckpoint(f"the pickle names {module}.{attr}")


def _check_persid(pid):
    """Raises UnsafeCheckpoint unless the id of a BINPERSID is a tensor storage's id.

    torch writes ('storage', <storage type>, '<key>', '<location>', <numel>), with an optional sixth
    item (None or a tuple). Every item must be spelled out in the pickle, not built by an unmodelled opcode.
    """
    kind = _kind(pid)
    if kind == "unknown":
        raise UnsafeCheckpoint("the pickle uses a BINPERSID whose id is not spelled out in the pickle")
    if kind != "tuple":
        raise UnsafeCheckpoint("the pickle uses a BINPERSID whose id is not a tuple")
    items = pid[1]
    if len(items) not in (5, 6):
        raise UnsafeCheckpoint("the pickle uses a BINPERSID whose id has the wrong length")
    if any(_kind(v) == "unknown" for v in items):
        raise UnsafeCheckpoint("the pickle uses a BINPERSID whose id is not spelled out in the pickle")
    if _kind(items[0]) != "str" or items[0][1] != "storage":
        raise UnsafeCheckpoint("the pickle uses a BINPERSID whose id does not name a storage")
    if _kind(items[1]) != "global":
        raise UnsafeCheckpoint("the pickle uses a BINPERSID whose id names a type that is not an allowed storage")
    module, attr = items[1][1]
    if module != "torch" or not attr.endswith("Storage") or (module, attr) not in ALLOWED_GLOBALS:
        raise UnsafeCheckpoint("the pickle uses a BINPERSID whose id names a type that is not an allowed storage")
    if _kind(items[2]) != "str" or _kind(items[3]) != "str" or _kind(items[4]) != "int":
        raise UnsafeCheckpoint("the pickle uses a BINPERSID whose id does not name a storage")
    if len(items) == 6 and _kind(items[5]) not in ("none", "tuple"):
        raise UnsafeCheckpoint("the pickle uses a BINPERSID whose id does not name a storage")


def scan_pickle(data):
    """Raises UnsafeCheckpoint unless every callable in the pickle `data` is allowed.

    The opcodes are followed on an abstract stack; none is run. A value the scan does not model is
    UNKNOWN, and an UNKNOWN can never be taken as a storage id.
    """
    memo = {}
    stack = []
    try:
        for op, arg, _pos in pickletools.genops(data):
            name = op.name
            if name in REFUSED_OPCODES:
                raise UnsafeCheckpoint(f"the pickle uses {name}")
            if name == "GLOBAL":
                module, _, attr = str(arg).partition(" ")
                _check_global(module, attr)
                stack.append(("global", (module, attr)))
            elif name == "STACK_GLOBAL":
                module, attr = _take(stack, 2)
                if _kind(module) != "str" or _kind(attr) != "str" or module[1] is None or attr[1] is None:
                    raise UnsafeCheckpoint("the pickle builds a callable name it does not spell out")
                _check_global(module[1], attr[1])
                stack.append(("global", (module[1], attr[1])))
            elif name == "BINPERSID":
                _check_persid(_take(stack, 1)[0])
                stack.append(UNKNOWN)  # the loaded storage: the scan does not model it
            elif name == "MARK":
                stack.append(_MARK)
            elif name in _STRING_OPS:
                stack.append(("str", arg if isinstance(arg, str) else None))
            elif name in _INT_OPS:
                stack.append(("int",))
            elif name == "NONE":
                stack.append(("none",))
            elif name == "EMPTY_TUPLE":
                stack.append(("tuple", []))
            elif name in ("TUPLE1", "TUPLE2", "TUPLE3"):
                stack.append(("tuple", _take(stack, int(name[-1]))))
            elif name == "TUPLE":
                stack.append(("tuple", _take_to_mark(stack)))
            elif name in _MEMO_STORE:
                key = len(memo) if name == "MEMOIZE" else int(arg)
                if not stack:
                    raise UnsafeCheckpoint(_UNREADABLE)
                memo[key] = stack[-1]
            elif name in _MEMO_GET:
                stack.append(memo.get(int(arg), UNKNOWN))
            else:
                _generic(op, stack)
    except UnsafeCheckpoint:
        raise
    except Exception as e:  # pickletools raises ValueError and others on a broken stream
        raise UnsafeCheckpoint(_UNREADABLE) from e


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
    except OSError as e:
        raise UnsafeCheckpoint("the checkpoint cannot be read") from e
    scan_pickle(data)
