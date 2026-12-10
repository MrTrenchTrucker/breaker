# Ported from icefall/utils.py at commit 094d213e512b4893e0f8f3b83e9eeee6f56b129a
# (https://github.com/k2-fsa/icefall). Copyright 2021 Xiaomi Corp. (authors: Fangjun Kuang,
# Mingshuang Luo, Zengwei Yao) and the icefall authors. Licensed under the Apache License,
# Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0); changes: only the functions the
# pinned recipe files import are kept, and the torch < 2.3 branches are dropped (the trainer
# pins a newer torch).

import argparse
import inspect
import re
from collections import defaultdict
from contextlib import contextmanager

import k2
import torch


@contextmanager
def torch_autocast(device_type="cuda", **kwargs):
    with torch.amp.autocast(device_type=device_type, **kwargs):
        yield


def str2bool(v):
    if isinstance(v, bool):
        return v
    if v.lower() in ("yes", "true", "t", "y", "1"):
        return True
    if v.lower() in ("no", "false", "f", "n", "0"):
        return False
    raise argparse.ArgumentTypeError("Boolean value expected.")


def concat(ragged, value, direction):
    dtype = ragged.dtype
    device = ragged.device
    assert ragged.num_axes == 2, f"num_axes: {ragged.num_axes}"
    pad_values = torch.full(size=(ragged.tot_size(0), 1), fill_value=value, device=device, dtype=dtype)
    pad = k2.RaggedTensor(pad_values)
    if direction == "left":
        return k2.ragged.cat([pad, ragged], axis=1)
    if direction == "right":
        return k2.ragged.cat([ragged, pad], axis=1)
    raise ValueError(f"Unsupported direction: {direction}")


def add_sos(ragged, sos_id):
    return concat(ragged, sos_id, direction="left")


def make_pad_mask(lengths, max_len=0, pad_left=False):
    assert lengths.ndim == 1, lengths.ndim
    max_len = max(max_len, lengths.max())
    n = lengths.size(0)
    seq_range = torch.arange(0, max_len, device=lengths.device)
    expanded_lengths = seq_range.unsqueeze(0).expand(n, max_len)
    if pad_left:
        return expanded_lengths < (max_len - lengths).unsqueeze(1)
    return expanded_lengths >= lengths.unsqueeze(-1)


def num_tokens(token_table, disambig_pattern=re.compile(r"^#\d+$")):
    ans = [token_table[s] for s in token_table.symbols if not disambig_pattern.match(s)]
    n = len(ans)
    if 0 in ans:
        n -= 1
    return n


def time_warp_impl(features, factor):
    t = features.size(0)
    if t - factor <= factor + 1:
        return features
    center = torch.randint(factor + 1, t - factor, ()).item()
    warped = torch.randint(center - factor, center + factor + 1, ()).item()
    if warped == center:
        return features
    features = features.unsqueeze(0).unsqueeze(0)
    left = torch.nn.functional.interpolate(
        features[:, :, :center, :], size=(warped, features.size(3)), mode="bicubic", align_corners=False
    )
    right = torch.nn.functional.interpolate(
        features[:, :, center:, :], size=(t - warped, features.size(3)), mode="bicubic", align_corners=False
    )
    return torch.cat((left, right), dim=2).squeeze(0).squeeze(0)


def time_warp(features, p=0.9, time_warp_factor=80, supervision_segments=None, feature_lens=None):
    if time_warp_factor is None or time_warp_factor < 1:
        return features
    assert len(features.shape) == 3, f"SpecAugment only supports batches of single-channel feature matrices. {features.shape}"
    features = features.clone()
    if supervision_segments is None and feature_lens is None:
        for i in range(features.size(0)):
            if torch.rand(1).item() > p:
                continue
            features[i] = time_warp_impl(features[i], factor=time_warp_factor)
    elif supervision_segments is not None:
        assert feature_lens is None
        for i, start, num in supervision_segments:
            if torch.rand(1).item() > p:
                continue
            features[i, start:start + num] = time_warp_impl(features[i, start:start + num], factor=time_warp_factor)
    else:
        for i, num in enumerate(feature_lens):
            if torch.rand(1).item() > p:
                continue
            features[i, :num] = time_warp_impl(features[i, :num], factor=time_warp_factor)
    return features


def get_parameter_groups_with_lrs(model, lr, include_names=False, freeze_modules=()):
    flat_lr_scale = defaultdict(lambda: 1.0)
    for name, m in model.named_modules():
        if hasattr(m, "lr_scale"):
            flat_lr_scale[name] = m.lr_scale
    lr_to_params = defaultdict(list)
    for name, parameter in model.named_parameters():
        split_name = name.split(".")
        prefix = split_name[0]
        if prefix in freeze_modules:
            continue
        cur_lr = lr * flat_lr_scale[prefix]
        if prefix != "":
            cur_lr *= flat_lr_scale[""]
        for part in split_name[1:]:
            prefix = ".".join([prefix, part])
            cur_lr *= flat_lr_scale[prefix]
        lr_to_params[cur_lr].append((name, parameter) if include_names else parameter)
    if include_names:
        return [{"named_params": pairs, "lr": lr} for lr, pairs in lr_to_params.items()]
    return [{"params": params, "lr": lr} for lr, params in lr_to_params.items()]


def get_onnx_export_kwargs():
    kwargs = {}
    try:
        sig = inspect.signature(torch.onnx.export)
        if "dynamo" in sig.parameters:
            kwargs["dynamo"] = False
        if "external_data" in sig.parameters:
            kwargs["external_data"] = False
    except (ValueError, TypeError):
        pass
    return kwargs
