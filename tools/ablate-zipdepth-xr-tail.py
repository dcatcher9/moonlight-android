#!/usr/bin/env python3
"""Fit only a four-neighbor tail on frozen ZipDepth Base and save matched holdout predictions."""
import argparse
import json
from pathlib import Path
import runpy

import numpy as np
import torch
from torch.nn import functional as F

import zipdepth_xr_inputs as evaluator
from zipdepth_xr_model import BUCKET_WIDTHS, QuadConvexUpsample, load_upstream
from zipdepth_xr_warm_start import BASE_SHA256, copy_convex_mask, load_base


ROOT = Path(__file__).resolve().parents[1]
ARTIFACTS = ROOT / "build/zipdepth-xr/ablations"
SHAPES = tuple((width, 384) for width in BUCKET_WIDTHS)


def base_outputs(base, rgb, features):
    depth, activations = features(base, rgb)
    half = activations[-1]
    return depth, half, base.decoder.head_half(half)


def train(args, base, tail, runtime):
    index = runtime["read_manifest"](args.index, verify_archives=True)
    data = runtime["ImageArchiveDataset"](index)
    batches = runtime["BucketBatches"](len(data), args.batch_size, args.steps, args.seed)
    optimizer = torch.optim.AdamW(tail.parameters(), lr=1e-3)
    tail.train()
    tail.features.bn.eval()
    for step, requests in enumerate(batches, 1):
        rgb = torch.stack([data[request] for request in requests]).to(args.device, dtype=torch.float32)
        rgb = rgb.div_(255).contiguous(memory_format=torch.channels_last)
        with torch.no_grad():
            reference, half, coarse = base_outputs(base, rgb, runtime["base_features"])
        depth = tail(half, coarse)
        shape, boundaries = runtime["depth_losses"](depth, reference)
        raw = F.l1_loss(depth, reference)
        loss = shape + boundaries + 0.25 * raw
        if not torch.isfinite(loss):
            raise FloatingPointError(f"Nonfinite tail loss at step {step}")
        optimizer.zero_grad(set_to_none=True)
        loss.backward()
        torch.nn.utils.clip_grad_norm_(tail.parameters(), 1.0)
        optimizer.step()
        if step == 1 or step % 50 == 0 or step == args.steps:
            print(json.dumps({"step": step, "loss": float(loss.detach()), "raw_mae": float(raw.detach())}), flush=True)
    tail.eval()


@torch.inference_mode()
def predict(args, base, tail, runtime):
    frames = evaluator.read_holdout(args.eval_root)
    predictions = args.output / "predictions"
    for number, (clip, path) in enumerate(frames, 1):
        rgb = evaluator.load_rgb(path)
        width, height = evaluator.choose_shape(rgb.shape[1], rgb.shape[0], SHAPES)
        prepared = evaluator.client_model_input(rgb, width, height).astype(np.float32) / 255
        frame = torch.from_numpy(prepared).permute(2, 0, 1).unsqueeze(0).to(args.device)
        reference, half, coarse = base_outputs(base, frame, runtime["base_features"])
        for name, depth in (("stock_eager", reference), ("stock_quad", tail(half, coarse))):
            prediction = depth[0, 0].cpu().numpy()
            if not np.isfinite(prediction).all() or prediction.min() < 0:
                raise ValueError(f"Invalid {name} output on {clip}/{path.stem}")
            evaluator.save_prediction(predictions, name, clip, path, prediction)
        if number % 48 == 0:
            print(f"Predicted {number}/192 held-out frames for each tail", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--base", type=Path, required=True)
    parser.add_argument("--index", type=Path, required=True)
    parser.add_argument("--eval-root", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--steps", type=int, default=500)
    parser.add_argument("--batch-size", type=int, default=4)
    parser.add_argument("--seed", type=int, default=9821)
    parser.add_argument("--device", choices=("cpu", "cuda"), default="cuda")
    args = parser.parse_args()
    args.output = args.output.resolve()
    if not args.output.is_relative_to(ARTIFACTS) or min(args.steps, args.batch_size) < 1:
        parser.error("Use a new output directory under build/zipdepth-xr/ablations and positive counts")
    args.output.mkdir(parents=True, exist_ok=False)
    torch.manual_seed(args.seed)
    torch.set_num_threads(2)
    runtime = runpy.run_path(str(ROOT / "tools/train-zipdepth-xr.py"))
    upstream = load_upstream(args.source)
    base = load_base(upstream, args.base)
    channels = base.decoder.head_half.in_channels
    tail = QuadConvexUpsample(channels, upstream.ConvBN)
    copy_convex_mask(tail, base.decoder.convex_up, torch.arange(channels))
    base = base.to(args.device, memory_format=torch.channels_last)
    tail = tail.to(args.device, memory_format=torch.channels_last)
    train(args, base, tail, runtime)
    weights = args.output / "tail.pt"
    runtime["save_atomic"](tail.state_dict(), weights)
    report = {"seed": args.seed, "steps": args.steps, "batch_size": args.batch_size,
              "base_sha256": BASE_SHA256, "index_sha256": runtime["sha256"](args.index),
              "tail_sha256": runtime["sha256"](weights), "holdout_sha256": evaluator.EVAL_FINGERPRINT,
              "device": args.device, "frozen_backbone": True}
    (args.output / "run.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    predict(args, base, tail, runtime)


if __name__ == "__main__":
    main()
