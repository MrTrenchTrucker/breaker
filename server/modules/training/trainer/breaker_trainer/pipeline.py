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
    """The token-id sequences each kind of clip is trained towards, and the token table's shape."""

    __slots__ = ("wake", "send", "blank_id", "vocab_size")

    def __init__(self, wake, send, blank_id, vocab_size):
        self.wake = wake
        self.send = send
        self.blank_id = blank_id
        self.vocab_size = vocab_size


def phrase_targets(tokens_text):
    """Targets from a tokens.txt, or ValueError when a phrase token or <blk> is missing.

    vocab_size follows icefall's num_tokens + 1: the tokens that are not disambiguation
    symbols (#0, #1, ...), less one when id 0 is among them, plus one.
    """
    ids = phrases.token_ids(tokens_text)
    if phrases.PHRASE_TOKENS - set(ids):
        raise ValueError("the base tokens.txt lacks a phrase token")
    if "<blk>" not in ids:
        raise ValueError("the base tokens.txt has no <blk>")
    real = [i for t, i in ids.items() if not (t.startswith("#") and t[1:].isdigit())]
    vocab_size = len(real) - (1 if 0 in real else 0) + 1
    return Targets([ids[t] for t in phrases.WAKE], [ids[t] for t in phrases.SEND], ids["<blk>"], vocab_size)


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
