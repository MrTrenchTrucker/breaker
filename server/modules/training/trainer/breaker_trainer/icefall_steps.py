"""The heavy steps: fine-tune, export to streaming ONNX, quantise (torch, k2, lhotse, onnxruntime).

Imported only for a real job, after pipeline.run has checked the base model and the recipe
files against their pins and scanned the checkpoint's pickle. The model is the gigaspeech
KWS recipe's 3.3M zipformer (egs/gigaspeech/KWS/zipformer/train.py defaults), built here
from the pinned librispeech zipformer files rather than through the recipe's train.py, which
imports a data pipeline, tensorboard and the full icefall package that the trainer does not
need. Every checkpoint is read with torch.load(weights_only=True); there is no fallback to a
plain pickle load.

Run once on a separate build host on tiny synthetic fixtures (2 steps); not run on real recordings.
It needs the trainer's venv (requirements.txt), so CI tests the parts around it with fakes.
"""

import importlib.util
import math
import random
import shutil
import sys
import wave
from pathlib import Path

from . import phrases
from .pipeline import StepError

# egs/gigaspeech/KWS/zipformer/train.py defaults, plus finetune.py's settings.
MODEL_ARGS = {
    "num_encoder_layers": "1,1,1,1,1,1",
    "downsampling_factor": "1,2,4,8,4,2",
    "feedforward_dim": "192,192,192,192,192,192",
    "num_heads": "4,4,4,8,4,4",
    "encoder_dim": "128,128,128,128,128,128",
    "query_head_dim": "32",
    "value_head_dim": "12",
    "pos_head_dim": "4",
    "pos_dim": 48,
    "encoder_unmasked_dim": "128,128,128,128,128,128",
    "cnn_module_kernel": "31,31,15,15,15,31",
    "decoder_dim": 320,
    "joiner_dim": 320,
    "causal": True,
    "chunk_size": "16,32,64,-1",
    "left_context_frames": "64,128,256,-1",
    "use_transducer": True,
    "use_ctc": False,
    "context_size": 2,
    "feature_dim": 80,
}
# The shipped model's names say chunk 16, left context 64; the export uses exactly those.
EXPORT_CHUNK = "16"
EXPORT_LEFT = "64"
BASE_LR = 0.0005  # finetune.py
LR_BATCHES = 100000  # finetune.py
LR_EPOCHS = 100  # finetune.py
PRUNE_RANGE = 5
LM_SCALE = 0.25
AM_SCALE = 0.0
SIMPLE_LOSS_SCALE = 0.5  # fully warmed up: the base model is already trained
BATCH_CLIPS = 8
LOG_EPS = math.log(1e-10)  # lhotse's padding value for log-mel features
OPSET = 13
SEED = 42


def _int_tuple(s):
    return tuple(int(x) for x in str(s).split(","))


class _Params(dict):
    __getattr__ = dict.__getitem__

    def __setattr__(self, k, v):
        self[k] = v


class IcefallSteps:
    def __init__(self, recipe_dir, steps, threads):
        self.recipe = Path(recipe_dir) / "zipformer"
        self.steps = steps
        self.threads = threads
        self._ready = False

    # -- setup -------------------------------------------------------------------------------

    def _import(self):
        """Puts the shim and the pinned recipe on the path and imports the model modules."""
        if self._ready:
            return
        shim = Path(__file__).resolve().parent.parent / "icefall_shim"
        for p in (str(self.recipe), str(shim)):
            if p not in sys.path:
                sys.path.insert(0, p)
        import torch

        torch.set_num_threads(self.threads)
        torch.manual_seed(SEED)
        random.seed(SEED)
        # export-onnx-streaming.py imports get_model and friends from the recipe's train.py;
        # this module stands in for it, so the recipe's train.py is never imported.
        sys.modules["train"] = sys.modules[__name__]
        self._ready = True

    def _params(self, targets, chunk=None, left=None):
        p = _Params(MODEL_ARGS)
        p.vocab_size = targets.vocab_size
        p.blank_id = targets.blank_id
        if chunk is not None:
            p.chunk_size = chunk
            p.left_context_frames = left
        return p

    def _load(self, model, path):
        import torch

        state = torch.load(str(path), map_location="cpu", weights_only=True)
        if not isinstance(state, dict) or not isinstance(state.get("model"), dict):
            raise StepError("the checkpoint holds no model state dict")
        model.load_state_dict(state["model"], strict=True)

    # -- features ----------------------------------------------------------------------------

    @staticmethod
    def _features(clip):
        import numpy as np
        from lhotse.features.kaldi.extractors import Fbank, FbankConfig

        with wave.open(str(clip.path), "rb") as w:
            pcm = w.readframes(w.getnframes())
        samples = np.frombuffer(pcm, dtype="<i2").astype(np.float32) / 32768.0
        return Fbank(FbankConfig(num_mel_bins=80)).extract(samples, 16000)

    # -- the three steps ---------------------------------------------------------------------

    def finetune(self, checkpoint, clips, targets, work):
        self._import()
        import k2
        import torch
        from optim import Eden, ScaledAdam

        from icefall.utils import get_parameter_groups_with_lrs

        params = self._params(targets)
        model = get_model(params)
        self._load(model, checkpoint)

        data = []
        for clip in clips["wake"] + clips["send"]:
            feats = torch.from_numpy(self._features(clip))
            data.append((feats, targets.wake if clip.kind == "wake" else targets.send))

        optimizer = ScaledAdam(
            get_parameter_groups_with_lrs(model, lr=BASE_LR, include_names=True),
            lr=BASE_LR,
            clipping_scale=2.0,
        )
        scheduler = Eden(optimizer, LR_BATCHES, LR_EPOCHS, warmup_start=1.0)
        model.train()
        rng = random.Random(SEED)
        for step in range(self.steps):
            batch = rng.sample(data, min(BATCH_CLIPS, len(data)))
            lens = torch.tensor([f.size(0) for f, _ in batch], dtype=torch.int64)
            x = torch.full((len(batch), int(lens.max()), 80), LOG_EPS)
            for i, (f, _) in enumerate(batch):
                x[i, : f.size(0)] = f
            y = k2.RaggedTensor([list(t) for _, t in batch])
            set_batch_count(model, 1e9)  # past every warm-up schedule: the base model is trained
            simple, pruned = model(x=x, x_lens=lens, y=y, prune_range=PRUNE_RANGE, am_scale=AM_SCALE, lm_scale=LM_SCALE)[:2]
            loss = SIMPLE_LOSS_SCALE * simple + pruned
            if not torch.isfinite(loss):
                raise StepError("the training loss is not finite")
            optimizer.zero_grad()
            loss.backward()
            optimizer.step()
            scheduler.step_batch(step + 1)

        out = Path(work) / "tuned.pt"
        torch.save({"model": model.state_dict()}, str(out))
        return out

    def export(self, tuned, tokens, work):
        self._import()
        import torch

        exporter = _load_exporter(self.recipe / "export-onnx-streaming.py")
        from scaling_converter import convert_scaled_to_non_scaled

        from .pipeline import phrase_targets

        targets = phrase_targets(Path(tokens).read_text(encoding="utf-8"))
        params = self._params(targets, chunk=EXPORT_CHUNK, left=EXPORT_LEFT)
        model = get_model(params)
        self._load(model, tuned)
        model.to("cpu")
        model.eval()
        convert_scaled_to_non_scaled(model, inplace=True)
        encoder = exporter.OnnxEncoder(
            encoder=model.encoder, encoder_embed=model.encoder_embed, encoder_proj=model.joiner.encoder_proj
        )
        decoder = exporter.OnnxDecoder(decoder=model.decoder, decoder_proj=model.joiner.decoder_proj)
        joiner = exporter.OnnxJoiner(output_linear=model.joiner.output_linear)
        out = Path(work) / "export"
        out.mkdir()
        files = {"encoder": out / "encoder.onnx", "decoder": out / "decoder.onnx", "joiner": out / "joiner.onnx"}
        with torch.no_grad():
            exporter.export_encoder_model_onnx(encoder, str(files["encoder"]), opset_version=OPSET, feature_dim=80)
            exporter.export_decoder_model_onnx(decoder, str(files["decoder"]), opset_version=OPSET)
            exporter.export_joiner_model_onnx(joiner, str(files["joiner"]), opset_version=OPSET)
        return files

    def quantize(self, exported, work):
        from onnxruntime.quantization import QuantType, quantize_dynamic

        out = Path(work)
        files = {
            phrases.ENCODER: out / phrases.ENCODER,
            phrases.DECODER: out / phrases.DECODER,
            phrases.JOINER: out / phrases.JOINER,
        }
        # As export-onnx-streaming.py does: int8 MatMul weights for the encoder and joiner. The
        # phone takes the decoder in float, as the shipped model's file names say.
        quantize_dynamic(
            model_input=str(exported["encoder"]),
            model_output=str(files[phrases.ENCODER]),
            op_types_to_quantize=["MatMul"],
            weight_type=QuantType.QInt8,
        )
        quantize_dynamic(
            model_input=str(exported["joiner"]),
            model_output=str(files[phrases.JOINER]),
            op_types_to_quantize=["MatMul"],
            weight_type=QuantType.QInt8,
        )
        shutil.copyfile(exported["decoder"], files[phrases.DECODER])
        return files


def _load_exporter(path):
    spec = importlib.util.spec_from_file_location("breaker_icefall_export", str(path))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


# -- what the recipe's train.py provides, for this module and export-onnx-streaming.py ----------


def set_batch_count(model, batch_count):
    for name, module in model.named_modules():
        if hasattr(module, "batch_count"):
            module.batch_count = batch_count
        if hasattr(module, "name"):
            module.name = name


def add_model_arguments(parser):  # imported by export-onnx-streaming.py, never called
    raise RuntimeError("not used by the breaker trainer")


def get_params():  # imported by export-onnx-streaming.py, never called
    raise RuntimeError("not used by the breaker trainer")


def get_model(params):
    """The recipe's get_model (egs/gigaspeech/KWS/zipformer/train.py), transducer only."""
    from decoder import Decoder
    from joiner import Joiner
    from model import AsrModel
    from scaling import ScheduledFloat
    from subsampling import Conv2dSubsampling
    from zipformer import Zipformer2

    encoder_dim = _int_tuple(params.encoder_dim)
    encoder_embed = Conv2dSubsampling(
        in_channels=params.feature_dim,
        out_channels=encoder_dim[0],
        dropout=ScheduledFloat((0.0, 0.3), (20000.0, 0.1)),
    )
    encoder = Zipformer2(
        output_downsampling_factor=2,
        downsampling_factor=_int_tuple(params.downsampling_factor),
        num_encoder_layers=_int_tuple(params.num_encoder_layers),
        encoder_dim=encoder_dim,
        encoder_unmasked_dim=_int_tuple(params.encoder_unmasked_dim),
        query_head_dim=_int_tuple(params.query_head_dim),
        pos_head_dim=_int_tuple(params.pos_head_dim),
        value_head_dim=_int_tuple(params.value_head_dim),
        pos_dim=params.pos_dim,
        num_heads=_int_tuple(params.num_heads),
        feedforward_dim=_int_tuple(params.feedforward_dim),
        cnn_module_kernel=_int_tuple(params.cnn_module_kernel),
        dropout=ScheduledFloat((0.0, 0.3), (20000.0, 0.1)),
        warmup_batches=4000.0,
        causal=params.causal,
        chunk_size=_int_tuple(params.chunk_size),
        left_context_frames=_int_tuple(params.left_context_frames),
    )
    decoder = Decoder(
        vocab_size=params.vocab_size,
        decoder_dim=params.decoder_dim,
        blank_id=params.blank_id,
        context_size=params.context_size,
    )
    joiner = Joiner(
        encoder_dim=max(encoder_dim),
        decoder_dim=params.decoder_dim,
        joiner_dim=params.joiner_dim,
        vocab_size=params.vocab_size,
    )
    return AsrModel(
        encoder_embed=encoder_embed,
        encoder=encoder,
        decoder=decoder,
        joiner=joiner,
        encoder_dim=max(encoder_dim),
        decoder_dim=params.decoder_dim,
        vocab_size=params.vocab_size,
        use_transducer=True,
        use_ctc=False,
    )
