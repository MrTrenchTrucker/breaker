"""Entry point: `train.py <input-folder> <output-file>` (ADR-057, proposed).

Run with `python3 -I`, so neither the environment's PYTHONPATH nor the current folder adds
code; this file puts only its own folder on the path, for the breaker_trainer package.

Exit codes: 0 the archive was written; 2 the input folder is wrong; 3 a pinned file is
missing, does not match, or the checkpoint is unsafe; 4 a training step or the archive
failed; 5 the trainer's own settings are wrong. The service treats every non-zero exit the
same (training_error); the codes are for whoever reads the trainer's own run by hand. Output
names no clip and no content: events only (F32).

Settings, from the environment:
  BREAKER_TRAINER_BASE_DIR    folder with the base model's pretrained.pt and tokens.txt
  BREAKER_TRAINER_RECIPE_DIR  folder with the pinned icefall recipe files
  BREAKER_TRAINER_PINS        pins.toml (default: the one next to this file)
  BREAKER_TRAINER_STEPS       fine-tune steps, 1..100000 (default 200, not measured)
  BREAKER_TRAINER_THREADS     torch CPU threads, 1..64 (default 2)
"""

import os
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

from breaker_trainer import archive, inputs, pickle_scan, pins, pipeline  # noqa: E402

EXIT_OK = 0
EXIT_INPUT = 2
EXIT_PINS = 3
EXIT_STEP = 4
EXIT_SETTINGS = 5


class SettingsError(Exception):
    pass


def _int_setting(env, name, default, low, high):
    raw = env.get(name)
    if raw is None or raw == "":
        return default
    if not raw.isdigit() or not low <= int(raw) <= high:
        raise SettingsError(f"{name} must be a whole number from {low} to {high}")
    return int(raw)


def _dir_setting(env, name):
    raw = env.get(name)
    if not raw or not Path(raw).is_dir():
        raise SettingsError(f"{name} must name an existing folder")
    return Path(raw)


def settings(env):
    return {
        "base_dir": _dir_setting(env, "BREAKER_TRAINER_BASE_DIR"),
        "recipe_dir": _dir_setting(env, "BREAKER_TRAINER_RECIPE_DIR"),
        "pins": Path(env.get("BREAKER_TRAINER_PINS") or HERE / "pins.toml"),
        "steps": _int_setting(env, "BREAKER_TRAINER_STEPS", 200, 1, 100000),
        "threads": _int_setting(env, "BREAKER_TRAINER_THREADS", 2, 1, 64),
    }


def say(event):
    print(f"breaker-trainer: {event}", file=sys.stderr, flush=True)


def main(argv, env, make_steps):
    if len(argv) != 3:
        say("usage: train.py <input-folder> <output-file>")
        return EXIT_SETTINGS
    input_dir, output = Path(argv[1]), Path(argv[2])
    try:
        conf = settings(env)
        pinned = pins.load(conf["pins"])
        steps = make_steps(conf, pinned)
    except SettingsError as e:
        say(f"settings refused: {e}")
        return EXIT_SETTINGS
    except pins.PinError as e:
        say(f"pins refused: {e}")
        return EXIT_PINS
    if not output.parent.is_dir() or output.exists():
        say("the output must be a new file in an existing folder")
        return EXIT_SETTINGS
    try:
        with tempfile.TemporaryDirectory(prefix="work-", dir=output.parent) as work:
            pipeline.run(input_dir, output, conf["base_dir"], conf["recipe_dir"], pinned, steps, work)
    except inputs.InputError as e:
        say(f"input refused: {e}")
        return EXIT_INPUT
    except (pins.PinError, pickle_scan.UnsafeCheckpoint) as e:
        say(f"base model refused: {e}")
        return EXIT_PINS
    except (pipeline.StepError, archive.ArchiveError, ValueError) as e:
        say(f"training failed: {e}")
        return EXIT_STEP
    say("archive written")
    return EXIT_OK


def _real_steps(conf, pinned):
    from breaker_trainer import icefall_steps

    return icefall_steps.IcefallSteps(conf["recipe_dir"], conf["steps"], conf["threads"])


if __name__ == "__main__":
    try:
        code = main(sys.argv, os.environ, _real_steps)
    except Exception as e:  # anything unexpected, from torch or k2 included, is a failed step
        say(f"training failed: {type(e).__name__}")
        code = EXIT_STEP
    sys.exit(code)
