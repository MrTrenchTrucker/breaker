"""Source checks on the trainer: no plain pickle load anywhere, every package pinned with a hash,
every imported recipe file pinned, and the phone's rules copied without drift.

Run: python3 -m unittest discover -s tests/unit/server/training
"""

import ast
import re
import subprocess
import sys
import tempfile
import tomllib
import unittest
from pathlib import Path

import trainer_support as ts
from breaker_trainer import phrases

KOTLIN_CHECK = ts.REPO_ROOT / "server/modules/training/src/main/kotlin/dev/breaker/server/training/model/ArchiveCheck.kt"
FIXED_PHRASES = ts.REPO_ROOT / "android/modules/stt-ondevice/src/main/kotlin/dev/breaker/dictation/stt/ondevice/FixedPhrases.kt"


def _python_files():
    return sorted(p for p in ts.TRAINER.rglob("*.py"))


def _calls(tree, dotted):
    for node in ast.walk(tree):
        if isinstance(node, ast.Call):
            f = node.func
            name = []
            while isinstance(f, ast.Attribute):
                name.append(f.attr)
                f = f.value
            if isinstance(f, ast.Name):
                name.append(f.id)
            if ".".join(reversed(name)) == dotted:
                yield node


class NoPickleLoadTest(unittest.TestCase):
    def test_every_torch_load_says_weights_only_true(self):
        loads = 0
        for path in _python_files():
            tree = ast.parse(path.read_text(encoding="utf-8"))
            for call in _calls(tree, "torch.load"):
                loads += 1
                kw = {k.arg: k.value for k in call.keywords}
                self.assertIn("weights_only", kw, f"{path.name}:{call.lineno} torch.load without weights_only")
                self.assertTrue(
                    isinstance(kw["weights_only"], ast.Constant) and kw["weights_only"].value is True,
                    f"{path.name}:{call.lineno} torch.load must say weights_only=True",
                )
        self.assertGreater(loads, 0, "the scan found no torch.load at all; it is looking in the wrong place")

    def test_no_plain_pickle_load_anywhere(self):
        for path in _python_files():
            tree = ast.parse(path.read_text(encoding="utf-8"))
            for banned in ("pickle.load", "pickle.loads", "pickle.Unpickler", "torch.jit.load"):
                hits = [c.lineno for c in _calls(tree, banned)]
                self.assertEqual([], hits, f"{path.name} calls {banned}")

    def test_icefall_checkpoint_shim_refuses(self):
        sys.path.insert(0, str(ts.TRAINER / "icefall_shim"))
        try:
            src = (ts.TRAINER / "icefall_shim" / "icefall" / "checkpoint.py").read_text()
            scope = {}
            exec(compile(src, "checkpoint.py", "exec"), scope)
            for name in ("average_checkpoints", "average_checkpoints_with_averaged_model", "find_checkpoints", "load_checkpoint"):
                with self.subTest(name=name), self.assertRaises(RuntimeError):
                    scope[name]("anything.pt")
        finally:
            sys.path.remove(str(ts.TRAINER / "icefall_shim"))

    def test_the_heavy_steps_import_without_torch(self):
        # CI and the service's own checks run without torch: icefall_steps must import no heavy
        # package at module level, so a missing package is a failed job, not a broken trainer.
        code = (
            "import sys; sys.path.insert(0, sys.argv[1]);"
            "import breaker_trainer.icefall_steps as s;"
            "bad=[m for m in ('torch','k2','lhotse','onnx','onnxruntime','numpy') if m in sys.modules];"
            "print(bad); sys.exit(1 if bad else 0)"
        )
        r = subprocess.run([sys.executable, "-I", "-c", code, str(ts.TRAINER)], capture_output=True, text=True)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)


class PinsCoverTest(unittest.TestCase):
    def test_every_requirement_is_one_exact_version_with_a_sha256(self):
        text = (ts.TRAINER / "requirements.txt").read_text()
        self.assertIn("read 2026-", text, "requirements.txt must say when its versions were read")
        joined = re.sub(r"\\\n\s*", " ", text)
        reqs = [l.strip() for l in joined.splitlines() if l.strip() and not l.strip().startswith("#")]
        self.assertGreater(len(reqs), 20)
        for line in reqs:
            with self.subTest(line=line[:60]):
                self.assertRegex(line, r"--hash=sha256:[0-9a-f]{64}")
                self.assertTrue(re.match(r"^[A-Za-z0-9_.-]+==[0-9][^ ]* ", line) or " @ https://" in line, line)
        names = [re.split(r"[ =@]", l)[0].lower() for l in reqs]
        self.assertEqual(len(names), len(set(names)), "a package is listed twice")
        for needed in ("torch", "k2", "lhotse", "onnx", "onnxruntime", "numpy"):
            self.assertIn(needed, names)

    def test_every_recipe_module_the_steps_import_is_pinned(self):
        pinned = tomllib.loads((ts.TRAINER / "pins.toml").read_text())
        files = {e["path"] for e in pinned["icefall"]["files"]}
        src = (ts.TRAINER / "breaker_trainer" / "icefall_steps.py").read_text()
        tree = ast.parse(src)
        local = {"decoder", "joiner", "model", "scaling", "subsampling", "zipformer", "optim", "scaling_converter"}
        used = set()
        for node in ast.walk(tree):
            if isinstance(node, ast.ImportFrom) and node.module in local:
                used.add(node.module)
        self.assertEqual(local, used, "the list of recipe modules here is out of date")
        for module in sorted(used) + ["encoder_interface", "export-onnx-streaming"]:
            self.assertIn(f"zipformer/{module}.py", files, f"{module}.py is imported but not pinned")

    def test_no_recipe_pin_is_a_link_text(self):
        # Several icefall recipe files are links upstream; fetched raw, a link gives its target's
        # path (a few dozen bytes), not the code. A pin of that size pins the wrong thing.
        pinned = tomllib.loads((ts.TRAINER / "pins.toml").read_text())
        for entry in pinned["icefall"]["files"]:
            with self.subTest(path=entry["path"]):
                self.assertGreater(entry["size"], 200, f"{entry['path']} looks like a link's text, not the file")


class PhoneRulesCopyTest(unittest.TestCase):
    def test_file_names_and_phrase_tokens_match_the_service_check(self):
        kt = KOTLIN_CHECK.read_text(encoding="utf-8")
        for const, value in (("ENCODER", phrases.ENCODER), ("DECODER", phrases.DECODER), ("JOINER", phrases.JOINER), ("TOKENS", phrases.TOKENS)):
            self.assertIn(f'const val {const} = "{value}"', kt)
        block = kt[kt.index("val PHRASE_TOKENS"): kt.index(")", kt.index("val PHRASE_TOKENS"))]
        kt_tokens = {t.replace("${MARK}", phrases.MARK) for t in re.findall(r'"([^"]+)"', block)}
        self.assertEqual(set(phrases.PHRASE_TOKENS), kt_tokens)

    def test_phrases_match_the_phone(self):
        kt = FIXED_PHRASES.read_text(encoding="utf-8")

        def line(name):
            start = kt.index(f"val {name}: KeywordLine")
            body = kt[start: kt.index(")", kt.index("listOf(", start))]
            return tuple(t.replace("${MARK}", phrases.MARK) for t in re.findall(r'"([^"]+)"', body))

        self.assertEqual(phrases.WAKE, line("WAKE"))
        self.assertEqual(phrases.SEND, line("SEND"))
        self.assertEqual(phrases.SEND_NO_APOSTROPHE, line("SEND_NO_APOSTROPHE"))


class WrapperTest(unittest.TestCase):
    def test_the_wrapper_runs_train_py_isolated_and_refuses_without_a_python(self):
        wrapper = ts.TRAINER / "breaker-trainer"
        self.assertIn('-I "$here/train.py"', wrapper.read_text())
        with tempfile.TemporaryDirectory() as tmp:
            r = subprocess.run(["sh", str(wrapper), tmp, f"{tmp}/out"], capture_output=True, text=True, env={"PATH": "/usr/bin:/bin"})
            self.assertNotEqual(0, r.returncode)
            self.assertIn("BREAKER_TRAINER_PYTHON", r.stderr)


if __name__ == "__main__":
    unittest.main()
