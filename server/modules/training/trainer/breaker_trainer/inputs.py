"""Reads the job's input folder: `wake/*.wav` and `send/*.wav`, written by the training service.

The service has already dropped clips that are not 16 kHz mono 16-bit PCM WAV and counted
them; this is the trainer's own check, so a wrong folder fails here and not in the middle of
training. Nothing else may be in the folder: no other file, no subfolder, no link.
"""

import os
import stat
import wave
from pathlib import Path

KINDS = ("wake", "send")
MIN_CLIPS = 10  # TrainingContract.MIN_SAMPLES_PER_KIND
MAX_CLIPS = 20  # TrainingContract.MAX_SAMPLES_PER_KIND
MAX_CLIP_BYTES = 131072  # TrainingContract.MAX_SAMPLE_BYTES
SAMPLE_RATE = 16000


class InputError(Exception):
    """The input folder is not what the service writes. The message names no clip content."""


class Clip:
    __slots__ = ("kind", "path", "frames")

    def __init__(self, kind, path, frames):
        self.kind = kind
        self.path = path
        self.frames = frames

    @property
    def seconds(self):
        return self.frames / SAMPLE_RATE


def _regular(path):
    mode = os.lstat(path).st_mode
    return stat.S_ISREG(mode)


def _check_wav(path):
    """The number of frames in a 16 kHz mono 16-bit PCM WAV, or InputError."""
    if os.lstat(path).st_size > MAX_CLIP_BYTES + 4096:
        raise InputError(f"{path.parent.name}/{path.name} is larger than a sample")
    try:
        with wave.open(str(path), "rb") as w:
            ok = (
                w.getnchannels() == 1
                and w.getsampwidth() == 2
                and w.getframerate() == SAMPLE_RATE
                and w.getcomptype() == "NONE"
            )
            frames = w.getnframes()
    # The wave module raises RuntimeError, not its own Error, for a chunk that claims a size past its parent: a refusal too.
    except (wave.Error, EOFError, RuntimeError) as e:
        raise InputError(f"{path.parent.name}/{path.name} is not a readable WAV") from e
    if not ok:
        raise InputError(f"{path.parent.name}/{path.name} is not 16 kHz mono 16-bit PCM")
    if frames < 1:
        raise InputError(f"{path.parent.name}/{path.name} holds no audio")
    return frames


def read_clips(input_dir):
    """{kind: [Clip]} sorted by file name, or InputError."""
    root = Path(input_dir)
    if not root.is_dir() or root.is_symlink():
        raise InputError("the input folder does not exist")
    names = sorted(os.listdir(root))
    if names != sorted(KINDS):
        raise InputError("the input folder must hold exactly wake/ and send/")
    clips = {}
    for kind in KINDS:
        folder = root / kind
        if folder.is_symlink() or not folder.is_dir():
            raise InputError(f"{kind}/ is not a folder")
        found = []
        for name in sorted(os.listdir(folder)):
            path = folder / name
            if not name.endswith(".wav") or not _regular(path):
                raise InputError(f"{kind}/ holds something that is not a .wav file")
            found.append(Clip(kind, path, _check_wav(path)))
        if len(found) < MIN_CLIPS:
            raise InputError(f"{kind}/ holds {len(found)} clips, fewer than {MIN_CLIPS}")
        if len(found) > MAX_CLIPS:
            raise InputError(f"{kind}/ holds {len(found)} clips, more than {MAX_CLIPS}")
        clips[kind] = found
    return clips
