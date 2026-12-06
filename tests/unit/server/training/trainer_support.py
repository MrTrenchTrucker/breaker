"""Shared helpers for the trainer's unit tests (standard library only; no torch).

The package under test is server/modules/training/trainer/breaker_trainer. The mutant
proofs point TRAINER_SRC at a scratch copy with one guard removed; the default is the real
folder.
"""

import collections
import hashlib
import io
import os
import pickle
import sys
import types
import wave
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[4]
TRAINER = Path(os.environ.get("TRAINER_SRC", str(REPO_ROOT / "server" / "modules" / "training" / "trainer")))
if str(TRAINER) not in sys.path:
    sys.path.insert(0, str(TRAINER))

from breaker_trainer import phrases  # noqa: E402

COMMIT = "0123456789abcdef0123456789abcdef01234567"


def wav_bytes(frames=1600, rate=16000, channels=1, width=2):
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(channels)
        w.setsampwidth(width)
        w.setframerate(rate)
        w.writeframes(b"\x01" * frames * channels * width)
    return buf.getvalue()


def write_input(root, wake=10, send=10):
    root = Path(root)
    for kind, count in (("wake", wake), ("send", send)):
        (root / kind).mkdir(parents=True)
        for i in range(count):
            (root / kind / f"s{i:02d}.wav").write_bytes(wav_bytes())
    return root


def tokens_text(drop=None):
    tokens = ["<blk>", "<sos/eos>", "<unk>"] + sorted(phrases.PHRASE_TOKENS) + ["▁THE", "S"]
    return "".join(f"{t} {i}\n" for i, t in enumerate(tokens) if t != drop)


class _FakeTensor:
    def __reduce__(self):
        return (sys.modules["torch._utils"]._rebuild_tensor_v2, ("storage", 0, (2,), (1,)))


def _with_fake_torch(fn):
    """Runs fn with stand-in torch / torch._utils modules, so pickle can spell their names."""
    torch = types.ModuleType("torch")
    utils = types.ModuleType("torch._utils")

    def _rebuild_tensor_v2(*args):  # never called: the pickle is only written
        raise AssertionError("not to be called")

    _rebuild_tensor_v2.__module__ = "torch._utils"
    _rebuild_tensor_v2.__qualname__ = "_rebuild_tensor_v2"
    utils._rebuild_tensor_v2 = _rebuild_tensor_v2
    torch._utils = utils
    saved = {k: sys.modules.get(k) for k in ("torch", "torch._utils")}
    sys.modules["torch"], sys.modules["torch._utils"] = torch, utils
    try:
        return fn()
    finally:
        for k, v in saved.items():
            if v is None:
                sys.modules.pop(k, None)
            else:
                sys.modules[k] = v


def state_dict_pickle(protocol=4):
    """A pickle shaped like torch.save({"model": OrderedDict(name -> tensor)})."""
    return _with_fake_torch(
        lambda: pickle.dumps({"model": collections.OrderedDict([("w", _FakeTensor()), ("b", _FakeTensor())])}, protocol=protocol)
    )


def checkpoint_zip(path, data_pkl, extra=()):
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("pretrained/data.pkl", data_pkl)
        z.writestr("pretrained/data/0", b"\0" * 16)
        z.writestr("pretrained/version", b"3\n")
        for name, data in extra:
            z.writestr(name, data)
    return Path(path)


class RunsCode:
    """Pickles to a call of os.system. Only ever written, never loaded."""

    def __reduce__(self):
        return (os.system, ("true",))


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def pins_toml(base_dir, recipe_dir, base_names=("pretrained.pt", "tokens.txt"), recipe_names=("zipformer/model.py",), commit=COMMIT):
    lines = ["[base_model]", "files = ["]
    for n in base_names:
        p = Path(base_dir) / n
        lines.append(f'  {{ path = "{n}", sha256 = "{sha(p)}", size = {p.stat().st_size} }},')
    lines += ["]", "", "[icefall]", f'commit = "{commit}"', "files = ["]
    for n in recipe_names:
        p = Path(recipe_dir) / n
        lines.append(f'  {{ path = "{n}", sha256 = "{sha(p)}", size = {p.stat().st_size} }},')
    lines.append("]")
    return "\n".join(lines) + "\n"


def make_base(root, tokens=None):
    """A base folder (pretrained.pt, tokens.txt), a recipe folder, and a pins.toml for both."""
    root = Path(root)
    base = root / "base"
    recipe = root / "recipe"
    (recipe / "zipformer").mkdir(parents=True)
    base.mkdir()
    checkpoint_zip(base / "pretrained.pt", state_dict_pickle())
    (base / "tokens.txt").write_text(tokens if tokens is not None else tokens_text(), encoding="utf-8")
    (recipe / "zipformer" / "model.py").write_text("# recipe stand-in\n", encoding="utf-8")
    pins = root / "pins.toml"
    pins.write_text(pins_toml(base, recipe), encoding="utf-8")
    return base, recipe, pins


class FakeSteps:
    """Stands in for icefall_steps: writes small files and records what it was given."""

    def __init__(self, model_names=None, fail_at=None):
        self.calls = []
        self.model_names = model_names or (phrases.ENCODER, phrases.DECODER, phrases.JOINER)
        self.fail_at = fail_at
        self.targets = None
        self.clip_count = None

    def finetune(self, checkpoint, clips, targets, work):
        self.calls.append("finetune")
        self.targets = targets
        self.clip_count = {k: len(v) for k, v in clips.items()}
        if self.fail_at == "finetune":
            from breaker_trainer.pipeline import StepError

            raise StepError("fake finetune failed")
        out = Path(work) / "tuned.pt"
        out.write_bytes(b"tuned")
        return out

    def export(self, tuned, tokens, work):
        self.calls.append("export")
        return {"encoder": tuned, "decoder": tuned, "joiner": tuned}

    def quantize(self, exported, work):
        self.calls.append("quantize")
        out = {}
        for name in self.model_names:
            p = Path(work) / name
            p.write_bytes(b"onnx-" + name.encode())
            out[name] = p
        return out
