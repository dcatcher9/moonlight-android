#!/usr/bin/env python3
"""Export and verify static ZipDepth-XR models with the production Client SBS tensor layout."""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
from importlib.metadata import version
from io import BytesIO
import json
from pathlib import Path
import runpy
import subprocess
import sys

from ai_edge_litert.interpreter import Interpreter, OpResolverType
import numpy as np
from PIL import Image, ImageOps
import torch
from torch import nn

from zipdepth_xr_inputs import EVAL_FINGERPRINT
from zipdepth_xr_model import BUCKET_HEIGHT, BUCKET_WIDTHS, TIERS, UPSTREAM_ARCHITECTURE_SHA256
from zipdepth_xr_model import ZipDepthXR, load_upstream


ROOT = Path(__file__).resolve().parents[1]
ARTIFACTS = ROOT / "build/zipdepth-xr"


class BhwcDepth(nn.Module):
    def __init__(self, model, activation_gain):
        super().__init__()
        self.model = model
        self.activation_gain = activation_gain
        if activation_gain != 1:
            scale_fused_activations(model, activation_gain)

    def forward(self, image):
        depth = self.model(image)
        if self.activation_gain != 1:
            depth = depth * (1.0 / self.activation_gain)
        return depth.permute(0, 2, 3, 1).contiguous()


@torch.no_grad()
def scale_fused_activations(model, gain):
    """Raise the homogeneous feature path's magnitude while preserving public depth."""
    # Keep attention and convex-mask logits in their original units before sigmoid/softmax.
    unscale_inputs = [
        model.stage2[-1].fc[0],
        model.stage3[-2].fc[0],
        model.stage3[-1].context_weight,
        *model.convex_up.logits,
    ]
    native_logits = {*unscale_inputs, model.stage2[-1].fc[2], model.stage3[-2].fc[2]}
    # The fused feature path is homogeneous apart from biases and these logits.
    # Start the gain at the first convolution, and restore raw units after the final ReLU.
    model.stem_half.conv.weight.mul_(gain)
    for module in model.modules():
        if isinstance(module, nn.Conv2d) and module not in native_logits and module.bias is not None:
            module.bias.mul_(gain)
    for module in unscale_inputs:
        module.weight.div_(gain)


def digest(path: Path) -> str:
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def verified_training_provenance(run, index_path, weights, tier):
    index_bytes = index_path.read_bytes()
    index = json.loads(index_bytes)
    checks = {"path", "file_sha256", "prepared_rgb", "unpadded_source_rgb"}
    if (index["schema"] != 2 or index["overlap"] != 0 or index["evaluation_frames"] != 192
            or set(index.get("overlap_checks", ())) != checks):
        raise ValueError("Final export requires the decoded-RGB holdout audit")
    if index.get("evaluation_fingerprint") != EVAL_FINGERPRINT:
        raise ValueError("Training index does not match the pinned holdout fingerprint")
    index_sha = hashlib.sha256(index_bytes).hexdigest()
    run_bytes = (run / "run.json").read_bytes()
    configuration = json.loads(run_bytes)
    snapshot_bytes = (run / "latest.pt").read_bytes()
    snapshot = torch.load(BytesIO(snapshot_bytes), map_location="cpu", weights_only=True)
    if (snapshot["metadata"] != configuration or configuration["tier"] != tier
            or configuration["index_sha256"] != index_sha or snapshot["step"] != configuration["steps"]):
        raise ValueError("Expected the completed run on the supplied training index")
    saved = snapshot["student"]
    if saved.keys() != weights.keys() or any(
        saved[name].dtype != weight.dtype or not torch.equal(weight, saved[name])
        for name, weight in weights.items()
    ):
        raise ValueError("Portable weights do not match the completed training snapshot")
    return {
        "training_index_sha256": index_sha,
        "holdout_sha256": index["evaluation_fingerprint"],
        "run_configuration_sha256": hashlib.sha256(run_bytes).hexdigest(),
        "training_snapshot_sha256": hashlib.sha256(snapshot_bytes).hexdigest(),
        "completed_steps": int(snapshot["step"]),
        "teacher_checkpoints": {
            "zipdepth_base": configuration["base_checkpoint_sha256"],
            "depth_anything_v2_large": configuration["dav2_checkpoint_sha256"],
        },
    }


def inputs(width: int, seed: int, rgb: Path, *, packed: bool) -> dict[str, np.ndarray]:
    shape = (1, BUCKET_HEIGHT, width, 3)
    if packed:
        natural = np.fromfile(rgb, dtype="<f4")
    else:
        with Image.open(rgb) as fixture:
            resized = ImageOps.exif_transpose(fixture).convert("RGB").resize(
                (width, BUCKET_HEIGHT), Image.Resampling.BILINEAR)
            natural = np.asarray(resized, dtype=np.float32) / 255
    if natural.size != int(np.prod(shape)) or not np.isfinite(natural).all() \
            or natural.min() < 0.0 or natural.max() > 1.0:
        raise ValueError(f"Expected one finite NHWC RGB input in [0, 1] from {rgb}")
    random = np.random.default_rng(seed).random(shape, dtype=np.float32)
    lines = np.zeros(shape, dtype=np.float32)
    lines[:, :, ::41, 0] = 1
    lines[:, ::29, :, 1] = 1
    lines[:, :, width // 3:width // 2, 2] = 1
    return {"natural": natural.reshape(shape), "random": random, "thin_lines": lines}


def range_nrmse(reference: np.ndarray, actual: np.ndarray) -> float:
    if reference.shape != actual.shape or not np.isfinite(actual).all() or actual.min() < 0:
        raise ValueError("Expected a finite nonnegative depth output with the reference shape")
    reference = reference.astype(np.float64)
    span = np.ptp(reference)
    if span <= 0 or np.ptp(actual) <= 0:
        raise ValueError("Parity requires non-flat depth")
    return float(np.sqrt(np.mean((actual.astype(np.float64) - reference) ** 2)) / span)


def check_tflite(path, images, references, width):
    runner = Interpreter(model_path=str(path), num_threads=1,
                         experimental_op_resolver_type=OpResolverType.BUILTIN_WITHOUT_DEFAULT_DELEGATES)
    runner.allocate_tensors()
    rgb, = runner.get_input_details()
    depth, = runner.get_output_details()
    if (tuple(rgb["shape"]), tuple(depth["shape"]), rgb["dtype"], depth["dtype"]) != (
        (1, BUCKET_HEIGHT, width, 3), (1, BUCKET_HEIGHT, width, 1), np.float32, np.float32
    ):
        raise ValueError(f"Unexpected public tensor contract in {path}")
    scores = {}
    for name, image in images.items():
        runner.set_tensor(rgb["index"], image)
        runner.invoke()
        scores[name] = range_nrmse(references[name], runner.get_tensor(depth["index"]))
    return scores


def export_bucket(args, model, tier, width, conversion, checkpoint):
    destination = args.output_dir / tier / f"{width}x{BUCKET_HEIGHT}"
    destination.mkdir(parents=True, exist_ok=True)
    name = f"{tier}-{width}x{BUCKET_HEIGHT}"
    packed = args.fixtures is not None
    rgb = args.fixtures / f"zip-ab-real-{width}x{BUCKET_HEIGHT}.f32le" if packed else args.fixture_image
    images = inputs(width, args.seed, rgb, packed=packed)
    wrapper = BhwcDepth(model.fuse_for_inference(), args.fp16_activation_gain).eval()
    traced = destination / f"{name}-traced.onnx"
    onnx = destination / f"{name}.onnx"
    references = {}
    with torch.inference_mode():
        for label, image in images.items():
            nchw = torch.from_numpy(image).permute(0, 3, 1, 2).contiguous()
            fused = wrapper(nchw).numpy()
            original = model(nchw).permute(0, 2, 3, 1).numpy()
            error = range_nrmse(original, fused)
            if error > 1e-5:
                raise ValueError(f"{name} {label} reparameterization range NRMSE {error:.8g}")
            references[label] = fused
        torch.onnx.export(wrapper,
                          torch.from_numpy(images["natural"]).permute(0, 3, 1, 2).contiguous(),
                          str(traced), input_names=["image"], output_names=["depth"],
                          opset_version=18, dynamo=False)
    np.savez_compressed(destination / "eager-depth.npz", **references)
    with (destination / "onnxsim.log").open("wb") as log:
        subprocess.run([str(args.converter_python), "-m", "onnxsim", str(traced), str(onnx),
                        "--overwrite-input-shape", f"image:1,3,{BUCKET_HEIGHT},{width}"],
                       stdout=log, stderr=subprocess.STDOUT, check=True)
    with (destination / "onnx2tf.log").open("wb") as log:
        subprocess.run([str(args.converter_python), "-m", "onnx2tf", "-i", str(onnx),
                        "-o", str(destination), "-tb", "flatbuffer_direct", "-roc", "-n"],
                       stdout=log, stderr=subprocess.STDOUT, check=True)

    fp32 = destination / f"{name}_float32.tflite"
    fp16 = destination / f"{name}_fp16weights.tflite"
    # Use the same checked FP16-weight conversion as the packaged model tooling.
    source_sha = digest(fp32)
    conversion["convert_file"](fp32, fp16, source_sha, conversion["DEFAULT_MINIMUM_BUFFER_BYTES"])
    fp32_errors = check_tflite(fp32, images, references, width)
    fp16_errors = check_tflite(fp16, images, references, width)
    fp32_error = np.mean(list(fp32_errors.values()))
    fp16_error = (max(fp16_errors.values()) if args.checkpoint is None
                  else np.mean(list(fp16_errors.values())))
    fp16_limit = 1e-3 if args.checkpoint is None else 2e-3
    if fp32_error > 1e-5 or fp16_error > fp16_limit:
        raise ValueError(f"{name} CPU range NRMSE failed: FP32={fp32_error:.8g}, FP16={fp16_error:.8g}")
    result = {
        "tier": tier, "width": width, "height": BUCKET_HEIGHT, "seed": args.seed,
        **checkpoint,
        "fp16_activation_gain": args.fp16_activation_gain,
        "fixture_sha256": digest(rgb), "fixture_input_sha256": hashlib.sha256(
            images["natural"].astype("<f4", copy=False).tobytes()).hexdigest(),
        "upstream_architecture_sha256": UPSTREAM_ARCHITECTURE_SHA256,
        "torch": torch.__version__, "onnx": version("onnx"), "lite_rt_cpu": version("ai-edge-litert"),
        "onnx_sha256": digest(onnx), "fp32_sha256": source_sha, "fp16_sha256": digest(fp16),
        "fused_parameters": sum(parameter.numel() for parameter in wrapper.parameters()),
        "fp32_range_nrmse": fp32_errors, "fp16_range_nrmse": fp16_errors,
    }
    schema = conversion["schema"]
    exported = conversion["load_model"](fp16)
    graph, = exported.subgraphs
    op_names = {value: name for name, value in vars(schema.BuiltinOperator).items()
                if isinstance(value, int)}
    result["operators"] = dict(Counter(op_names[exported.operatorCodes[op.opcodeIndex].builtinCode]
                                       for op in graph.operators))
    (destination / "export.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zipdepth-source", type=Path, required=True)
    parser.add_argument("--converter-python", type=Path, required=True)
    fixture = parser.add_mutually_exclusive_group(required=True)
    fixture.add_argument("--fixtures", type=Path, help="Directory of the three captured Float32 RGB fixtures")
    fixture.add_argument("--fixture-image", type=Path, help="A natural SDR image for standalone parity checks")
    parser.add_argument("--output-dir", type=Path, default=ARTIFACTS)
    parser.add_argument("--tier", choices=tuple(TIERS), action="append")
    parser.add_argument("--width", type=int, choices=BUCKET_WIDTHS, action="append")
    parser.add_argument("--stage3-channels", type=int, choices=(160, 192))
    parser.add_argument("--upsample-neighbors", type=int, choices=(4, 9), default=4)
    parser.add_argument("--checkpoint", type=Path, help="Unfused student state dict")
    parser.add_argument("--training-run", type=Path, help="Directory with the final training snapshot and configuration")
    parser.add_argument("--training-index", type=Path, help="Verified data index used for the completed run")
    parser.add_argument("--fp16-activation-gain", type=int, choices=(1, 8), default=1,
                        help="Feature scaling for OpenCL FP16 while preserving the raw depth contract")
    parser.add_argument("--seed", type=int, default=9821)
    args = parser.parse_args()
    args.output_dir = args.output_dir.resolve()
    if not args.output_dir.is_relative_to(ARTIFACTS):
        parser.error(f"--output-dir must stay under {ARTIFACTS}")
    tiers = args.tier or tuple(TIERS)
    if args.checkpoint and len(tiers) != 1:
        parser.error("--checkpoint requires one --tier")
    if bool(args.training_run) != bool(args.training_index) or args.training_run and not args.checkpoint:
        parser.error("Use --training-run and --training-index together with --checkpoint")
    upstream = load_upstream(args.zipdepth_source)
    torch.set_num_threads(4)
    torch.use_deterministic_algorithms(True)
    conversion = runpy.run_path(str(ROOT / "tools/convert-tflite-fp16-weights.py"))
    checkpoint = {"weights": "untrained"}
    weights = None
    if args.checkpoint:
        packed = args.checkpoint.read_bytes()
        weights = torch.load(BytesIO(packed), map_location="cpu", weights_only=True)
        checkpoint["weights"] = hashlib.sha256(packed).hexdigest()
        if args.training_run:
            checkpoint["training_provenance"] = verified_training_provenance(
                args.training_run, args.training_index, weights, tiers[0])
    for tier in tiers:
        torch.manual_seed(args.seed)
        model = ZipDepthXR(upstream, tier, args.stage3_channels, args.upsample_neighbors).eval()
        if weights is not None:
            model.load_state_dict(weights)
        for width in args.width or BUCKET_WIDTHS:
            export_bucket(args, model, tier, width, conversion, checkpoint)


if __name__ == "__main__":
    main()
