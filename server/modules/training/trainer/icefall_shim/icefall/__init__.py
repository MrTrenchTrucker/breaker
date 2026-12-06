# A stand-in for the `icefall` package, holding only what the pinned recipe files import.
#
# The real package's __init__ and utils.py import kaldialign, pypinyin, sentencepiece,
# tensorboard and more, none of which the trainer needs. The recipe files the trainer runs
# (pins.toml, [icefall]) import only the names in utils.py and checkpoint.py here; those are
# ported from icefall at the pinned commit. icefall is Apache-2.0 (Copyright Xiaomi Corp.
# and the icefall authors); see https://github.com/k2-fsa/icefall/blob/master/LICENSE.
