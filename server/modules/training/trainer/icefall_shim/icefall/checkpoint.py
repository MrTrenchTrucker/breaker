# The names export-onnx-streaming.py imports from icefall.checkpoint. The trainer never calls
# them: it loads its own checkpoints with torch.load(weights_only=True) after a pickle scan.
# icefall's own versions use weights_only=False (a plain pickle load), so each one here
# refuses instead of loading anything.


def _refuse(*_args, **_kwargs):
    raise RuntimeError("icefall.checkpoint is not used by the breaker trainer")


average_checkpoints = _refuse
average_checkpoints_with_averaged_model = _refuse
find_checkpoints = _refuse
load_checkpoint = _refuse
