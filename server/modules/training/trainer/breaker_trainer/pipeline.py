"""The trainer's run, in order, with the heavy steps behind a small interface.

1. Read and check the input clips (inputs).
2. Check the base model and recipe files against their pins (pins), and scan the base
   checkpoint's pickle (pickle_scan) before anything loads it.
3. Check the base tokens.txt holds every phrase token, and map the phrases to token ids.
4. Fine-tune, export to streaming ONNX, quantise (the `steps` object; icefall_steps in a
   real run, a fake in the tests).
5. Write the archive in the phone's layout and check it (archive).

Every failure is an exception of a known kind; `train.py` turns each into an exit code.
"""

from pathlib import Path

from . import archive, inputs, phrases, pickle_scan, pins

CHECKPOINT = "pretrained.pt"
BASE_TOKENS = "tokens.txt"


class StepError(Exception):
    """A fine-tune, export or quantise step failed."""


class Targets:
    """The token-id sequences each kind of clip is trained towards."""

    __slots__ = ("wake", "send")

    def __init__(self, wake, send):
        self.wake = wake
        self.send = send


def phrase_targets(tokens_text):
    """Targets from a tokens.txt, or ValueError when a phrase token is missing."""
    ids = phrases.token_ids(tokens_text)
    missing = phrases.PHRASE_TOKENS - set(ids)
    if missing:
        raise ValueError("the base tokens.txt lacks a phrase token")
    return Targets([ids[t] for t in phrases.WAKE], [ids[t] for t in phrases.SEND])


def run(input_dir, output, base_dir, recipe_dir, pinned, steps, work_dir):
    """Trains one user model from `input_dir` into `output`. Raises on any failure."""
    clips = inputs.read_clips(input_dir)
    base = pins.verify_all(base_dir, pinned.base_files)
    if CHECKPOINT not in base or BASE_TOKENS not in base:
        raise pins.PinError(f"the base model pins must name {CHECKPOINT} and {BASE_TOKENS}")
    pins.verify_all(recipe_dir, pinned.icefall_files)
    pickle_scan.scan_checkpoint(base[CHECKPOINT])
    tokens_text = base[BASE_TOKENS].read_text(encoding="utf-8")
    targets = phrase_targets(tokens_text)

    work = Path(work_dir)
    tuned = steps.finetune(base[CHECKPOINT], clips, targets, work)
    exported = steps.export(tuned, base[BASE_TOKENS], work)
    model = steps.quantize(exported, work)
    names = {phrases.ENCODER, phrases.DECODER, phrases.JOINER}
    if set(model) != names:
        raise StepError("the steps did not give the three model files")
    files = dict(model)
    files[phrases.TOKENS] = base[BASE_TOKENS]
    archive.write(files, output)
