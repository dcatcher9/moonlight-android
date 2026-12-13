#!/usr/bin/env python3
"""Run saved student weights or the frozen-Base tail probe on the pinned scoring inputs."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
import torch

import zipdepth_xr_inputs as evaluator
from zipdepth_xr_model import BUCKET_WIDTHS, ZipDepthXR, load_upstream
from zipdepth_xr_warm_start import load_base


@torch.inference_mode()
def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run", type=Path, required=True)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--eval-root", type=Path, required=True)
    parser.add_argument("--base", type=Path, help="Stock Base checkpoint for the frozen tail probe")
    parser.add_argument("--checkpoint-step", type=int, help="Write an intermediate score in its own checkpoint directory")
    parser.add_argument("--device", choices=("cpu", "cuda"), default="cpu")
    args = parser.parse_args()
    run = args.run.resolve()
    meta = json.loads((run / "run.json").read_text(encoding="utf-8"))
    output_root = run
    if args.checkpoint_step is not None:
        if args.base or not 0 < args.checkpoint_step < meta["steps"]:
            parser.error("Choose a saved intermediate student step within the scheduled run")
        output_root = run / f"checkpoint-{args.checkpoint_step:06d}"
    torch.set_num_threads(2)
    upstream = load_upstream(args.source)
    if args.base:
        if not meta.get("frozen_backbone"):
            raise ValueError("The Base checkpoint is only used for the frozen tail probe")
        base = load_base(upstream, args.base).to(args.device, memory_format=torch.channels_last)

        def predict(image):
            captured = []
            handle = base.decoder.head_half.register_forward_hook(lambda _, __, out: captured.append(out))
            try:
                base(image)
            finally:
                handle.remove()
            coarse = captured[0]
            return (("stock_eager", coarse, None), ("stock_quad", coarse, None))
    else:
        arm = meta["ablation"]
        model = ZipDepthXR(upstream, meta["tier"], upsample_neighbors=arm["neighbors"])
        step = args.checkpoint_step if args.checkpoint_step is not None else meta["steps"]
        path = run / f"student-{step:06d}.pth"
        model.load_state_dict(torch.load(path, map_location="cpu", weights_only=True))
        model.eval().to(args.device, memory_format=torch.channels_last)

        def predict(image):
            depth, _, coarse = model(image, return_coarse=True)
            return ((arm["arm"], coarse, depth),)

    frames = evaluator.read_holdout(args.eval_root)
    if args.checkpoint_step is not None:
        output_root.mkdir(exist_ok=False)
    predictions = output_root / "predictions"
    shapes = tuple((width, 384) for width in BUCKET_WIDTHS)
    for number, (clip, path) in enumerate(frames, 1):
        rgb = evaluator.load_rgb(path)
        width, height = evaluator.choose_shape(rgb.shape[1], rgb.shape[0], shapes)
        prepared = evaluator.client_model_input(rgb, width, height).astype(np.float32) / 255
        image = torch.from_numpy(prepared).permute(2, 0, 1).unsqueeze(0).to(args.device)
        for name, coarse, depth in predict(image):
            output = output_root / "coarse" / name / clip / f"{path.stem}.npy"
            output.parent.mkdir(parents=True, exist_ok=True)
            np.save(output, coarse[0, 0].cpu().numpy(), allow_pickle=False)
            if depth is not None:
                predicted = depth[0, 0].cpu().numpy()
                if not np.isfinite(predicted).all() or predicted.min() < 0:
                    raise ValueError(f"Invalid predicted depth on {clip}/{path.stem}")
                evaluator.save_prediction(predictions, name, clip, path, predicted)
        if number % 48 == 0:
            print(f"Computed {number}/192 held-out frames", flush=True)

    if args.checkpoint_step is not None:
        with (run / f"student-{args.checkpoint_step:06d}.pth").open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        metadata = {"arm": arm["arm"], "checkpoint_step": args.checkpoint_step, "scheduled_steps": meta["steps"],
                    "weights_sha256": digest, "holdout_sha256": evaluator.EVAL_FINGERPRINT, "device": args.device}
        (output_root / "checkpoint.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
