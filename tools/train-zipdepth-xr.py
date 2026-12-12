#!/usr/bin/env python3
"""Distill the Galaxy XR student from the pinned personal/research teachers."""
from __future__ import annotations

import argparse
from dataclasses import asdict
import hashlib
import inspect
from io import BytesIO
import json
import math
from pathlib import Path
import random
import runpy
import sys
import time
from types import MethodType
import zipfile

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageOps
import torch
from torch import nn
from torch.nn import functional as F
from torch.utils.data import DataLoader, Dataset

from zipdepth_xr_inputs import EVAL_FINGERPRINT
from zipdepth_xr_model import BUCKET_HEIGHT, BUCKET_WIDTHS, TIERS, ZipDepthXR, load_upstream
from zipdepth_xr_warm_start import BASE_SHA256, align_deep_features, load_base, warm_start
from zipdepth_xr_ablation import (ARM_NAMES, EARLY_ENCODER, boundary_shape_loss, calibrate_stage4,
                                  moment_loss, set_normalization, settings)


ROOT = Path(__file__).resolve().parents[1]
ARTIFACTS = ROOT / "build/zipdepth-xr"
LARGE_SHA256 = "a7ea19fa0ed99244e67b624c72b8580b7e9553043245905be58796a608eb9345"
ROI_SHADER = ROOT / "app/src/main/java/com/limelight/utils/ClientSbsShaders.java"


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def shader_rooks():
    import re

    shader = ROI_SHADER.read_text(encoding="utf-8")
    pairs = tuple((float(x), float(y)) for x, y in re.findall(
        r"loadRook\(lo \+ u_downsampleRatio \* vec2\(([0-9.]+), ([0-9.]+)\)\)", shader))
    if len(pairs) != 4:
        raise ValueError("Could not read the production 4-Rooks offsets")
    return pairs


def downsample(source, width, height, rooks):
    """Simulate the SDR shader's area or four bilinear taps and RGBA8 quantization."""
    height_in, width_in, _ = source.shape
    ratio_x, ratio_y = width_in / width, height_in / height
    if min(ratio_x, ratio_y) < 1.0:
        value = cv2.resize(source.astype(np.float32), (width, height), interpolation=cv2.INTER_LINEAR)
    elif not rooks or max(ratio_x, ratio_y) > 7.5:
        value = cv2.resize(source.astype(np.float32), (width, height), interpolation=cv2.INTER_AREA)
    else:
        value = np.zeros((height, width, 3), dtype=np.float32)
        for offset_x, offset_y in rooks:
            x = np.clip((np.arange(width, dtype=np.float32) + offset_x) * ratio_x - 0.5, 0, width_in - 1)
            y = np.clip((np.arange(height, dtype=np.float32) + offset_y) * ratio_y - 0.5, 0, height_in - 1)
            x0, y0 = x.astype(np.intp), y.astype(np.intp)
            x1, y1 = np.minimum(x0 + 1, width_in - 1), np.minimum(y0 + 1, height_in - 1)
            wx, wy = (x - x0).astype(np.float32)[None, :, None], (y - y0).astype(np.float32)[:, None, None]
            top = (1 - wx) * source[y0[:, None], x0] + wx * source[y0[:, None], x1]
            bottom = (1 - wx) * source[y1[:, None], x0] + wx * source[y1[:, None], x1]
            value += (1 - wy) * top + wy * bottom
        value *= 0.25
    return np.rint(value).clip(0, 255).astype(np.uint8)


def add_desktop_overlay(image, seed):
    rng = random.Random(seed)
    width, height = image.size
    draw = ImageDraw.Draw(image)
    left, top = rng.randrange(max(1, width // 4)), rng.randrange(max(1, height // 4))
    right, bottom = left + width // 3, top + height // 4
    line_width = max(1, width // 1000)
    dark = (20, 24, 34)
    light = (241, 244, 252)
    draw.rectangle((left, top, right, bottom), fill=dark, outline=light, width=line_width)
    text_size = max(9, height // 28)
    font = ImageFont.load_default(size=text_size)
    draw.text((left + 4, top + 2), f"Render {rng.randrange(1, 300):03d}", font=font, fill=light)
    for line in range(1, 5):
        y = top + (bottom - top) * line // 5
        draw.line((left + 4, y, right - rng.randrange(4, max(5, (right - left) // 2)), y),
                  fill=light, width=line_width)


class ImageArchiveDataset(Dataset):
    def __init__(self, manifest):
        self.records = manifest["samples"]
        self.paths = {name: item["path"] for name, item in manifest["archives"].items()}
        self.archives = {}
        self.rooks = shader_rooks()

    def __len__(self):
        return len(self.records)

    def __getitem__(self, request):
        index, width, seed = request
        cv2.setNumThreads(1)
        row = self.records[index]
        name = row["dataset"]
        if name not in self.archives:
            self.archives[name] = zipfile.ZipFile(self.paths[name])
        with Image.open(BytesIO(self.archives[name].read(row["image"]))) as file:
            image = ImageOps.exif_transpose(file).convert("RGB")
        rng = random.Random(seed)
        input_w, input_h = image.size
        crop_w = min(input_w, max(1, round(input_h * width / BUCKET_HEIGHT)))
        crop_h = min(input_h, max(1, round(input_w * BUCKET_HEIGHT / width)))
        left, top = rng.randint(0, input_w - crop_w), rng.randint(0, input_h - crop_h)
        image = image.crop((left, top, left + crop_w, top + crop_h))
        if row["overlay_seed"] is not None:
            add_desktop_overlay(image, row["overlay_seed"])
        pixels = downsample(np.asarray(image), width, BUCKET_HEIGHT,
                            self.rooks if rng.getrandbits(1) else ())
        if rng.getrandbits(1):
            pixels = pixels[:, ::-1].copy()
        return torch.from_numpy(pixels).permute(2, 0, 1)


class BucketBatches:
    def __init__(self, samples, batch_size, steps, seed, start=0):
        self.samples, self.batch_size, self.steps, self.seed = samples, batch_size, steps, seed
        self.start = start

    def __iter__(self):
        batches_per_epoch = math.ceil(self.samples / self.batch_size)
        epoch = -1
        for step in range(self.start, self.steps):
            current_epoch, batch = divmod(step, batches_per_epoch)
            if current_epoch != epoch:
                epoch = current_epoch
                order = list(range(self.samples))
                random.Random(self.seed + epoch).shuffle(order)
            width = BUCKET_WIDTHS[step % len(BUCKET_WIDTHS)]
            yield [(order[(batch * self.batch_size + index) % self.samples], width,
                    self.seed + step * self.batch_size + index) for index in range(self.batch_size)]

    def __len__(self):
        return self.steps - self.start


def read_manifest(path, verify_archives):
    index = json.loads(path.read_text(encoding="utf-8"))
    required = {"path", "file_sha256", "prepared_rgb", "unpadded_source_rgb"}
    if (index["schema"] != 2 or set(index.get("overlap_checks", ())) != required
            or index["overlap"] != 0 or index["evaluation_frames"] != 192):
        raise ValueError("Expected a training manifest verified against prepared and unpadded holdout RGB")
    if index.get("evaluation_fingerprint") != EVAL_FINGERPRINT:
        raise ValueError("Training index does not match the pinned holdout fingerprint")
    if verify_archives:
        for source in index["archives"].values():
            if sha256(Path(source["path"])) != source["sha256"]:
                raise ValueError(f"Training archive hash changed: {source['path']}")
    return index


def scaled_attention(self, x, attn_bias=None):
    if attn_bias is not None:
        raise ValueError("Expected dense DINOv2 inference input")
    batch, tokens, channels = x.shape
    q, k, v = self.qkv(x).reshape(batch, tokens, 3, self.num_heads, channels // self.num_heads) \
        .permute(2, 0, 3, 1, 4).unbind(0)
    output = F.scaled_dot_product_attention(q, k, v, scale=self.scale)
    return self.proj_drop(self.proj(output.transpose(1, 2).reshape(batch, tokens, channels)))


def load_large(source, checkpoint):
    if sha256(checkpoint) != LARGE_SHA256:
        raise ValueError("Expected the pinned Depth Anything V2 Large checkpoint")
    sys.path.insert(0, str(source.resolve()))
    from depth_anything_v2.dpt import DepthAnythingV2
    from depth_anything_v2.dinov2_layers.attention import MemEffAttention

    if not Path(inspect.getfile(DepthAnythingV2)).resolve().is_relative_to(source.resolve()):
        raise ValueError("Unexpected Depth Anything V2 implementation")
    model = DepthAnythingV2(encoder="vitl", features=256, out_channels=[256, 512, 1024, 1024])
    model.load_state_dict(torch.load(checkpoint, map_location="cpu", weights_only=True))
    model.eval().requires_grad_(False)
    for module in model.modules():
        if isinstance(module, MemEffAttention):
            module.forward = MethodType(scaled_attention, module)
    return model


@torch.no_grad()
def base_features(model, image, return_coarse=False):
    half, features = model.encoder((image - model.mean) / model.std)
    s1, s2, s3, s4 = features
    decoder = model.decoder
    f3 = decoder.fuse3(s3, decoder.proj4(s4))
    f1 = decoder.fuse1(s1, decoder.fuse2(s2, f3))
    f_half = decoder.fuse_half(half, f1)
    coarse = decoder.head_half(f_half)
    depth = decoder.convex_up(f_half, coarse)
    if return_coarse:
        return depth, (s2, s3, s4, f1, f_half), coarse
    return depth, (s2, s3, s4, f1, f_half)


@torch.no_grad()
def fit_feature_adapters(student, teacher, adapters, calibration):
    """Initialize the existing 1×1 adapters from paired spatial activations."""
    pairs = [(student(image, return_features=True)[1], base_features(teacher, image)[1])
             for image in calibration]
    for index, adapter in enumerate(adapters):
        matrices = []
        for side in (0, 1):
            features = [pair[side][index] for pair in pairs]
            rows = [value.permute(0, 2, 3, 1).reshape(-1, value.shape[1])[::4] for value in features]
            matrices.append(torch.cat(rows).double())
        source, target = matrices
        source_mean, target_mean = source.mean(0), target.mean(0)
        source -= source_mean
        target -= target_mean
        gram = (source.T @ source) / len(source)
        cross = (source.T @ target) / len(source)
        ridge = gram.trace().div(gram.shape[0]).clamp_min(1e-6) * 0.01
        gram.diagonal().add_(ridge)
        coefficients = torch.linalg.solve(gram, cross)
        adapter.weight.copy_(coefficients.T[:, :, None, None])
        adapter.bias.copy_(target_mean - source_mean @ coefficients)


def large_depth(model, image, mean, std, align_corners=True):
    height, width = image.shape[2:]
    teacher_height = 518
    teacher_width = 14 * round(teacher_height * width / (14 * height))
    resized = F.interpolate(image, (teacher_height, teacher_width), mode="bicubic", align_corners=False)
    depth = model((resized - mean) / std).unsqueeze(1)
    return F.interpolate(depth.float(), (height, width), mode="bilinear", align_corners=align_corners)


def base_supervision(model, images, chunk_size, coarse_supervision):
    if chunk_size >= images.shape[0]:
        result = base_features(model, images, return_coarse=coarse_supervision)
        return result if coarse_supervision else (*result, None)
    rows = [base_features(model, chunk, return_coarse=coarse_supervision) for chunk in images.split(chunk_size)]
    depth = torch.cat([row[0] for row in rows])
    features = tuple(torch.cat(layer) for layer in zip(*(row[1] for row in rows), strict=True))
    coarse = torch.cat([row[2] for row in rows]) if coarse_supervision else None
    return depth, features, coarse


def large_supervision(model, images, base, chunk_size, align_corners):
    if chunk_size >= images.shape[0]:
        return large_depth(model, images, base.mean, base.std, align_corners=align_corners)
    return torch.cat([large_depth(model, chunk, base.mean, base.std, align_corners=align_corners)
                      for chunk in images.split(chunk_size)])


def dense_normalize(value):
    center = value.flatten(2).median(dim=2).values[..., None, None]
    centered = value - center
    return centered / centered.abs().mean(dim=(2, 3), keepdim=True).clamp_min(1e-6)


def gradient_pair(depth):
    return depth[..., 1:] - depth[..., :-1], depth[..., 1:, :] - depth[..., :-1, :]


def depth_losses(prediction, reference):
    prediction = dense_normalize(prediction)
    reference = dense_normalize(reference)
    ssi = F.l1_loss(prediction, reference)
    grad = prediction.new_zeros(())
    boundary = prediction.new_zeros(())
    for stride in (1, 2, 4, 8):
        pred = prediction if stride == 1 else F.avg_pool2d(prediction, stride)
        target = reference if stride == 1 else F.avg_pool2d(reference, stride)
        pred_x, pred_y = gradient_pair(pred)
        target_x, target_y = gradient_pair(target)
        grad += (F.l1_loss(pred_x, target_x) + F.l1_loss(pred_y, target_y)) * 0.5
        if stride == 1:
            magnitudes = torch.cat((target_x.abs().flatten(2), target_y.abs().flatten(2)), dim=-1)
            threshold = magnitudes.kthvalue(math.ceil(magnitudes.shape[-1] * 0.90), dim=-1).values
            threshold = threshold[..., None, None]
            for a, b in ((pred_x, target_x), (pred_y, target_y)):
                border = b.abs() >= threshold
                boundary += ((a - b).abs() * border).sum() / (border.sum() + 1e-6)
    return ssi + 2.0 * grad / 4, boundary


def save_atomic(obj, path):
    temporary = path.with_suffix(".partial")
    torch.save(obj, temporary)
    temporary.replace(path)


def recover_student_weights(checkpoint, output):
    # A stop between the two atomic writes can leave only latest.pt at the final step.
    portable = output / f"student-{checkpoint['step']:06d}.pth"
    if not portable.exists():
        save_atomic(checkpoint["student"], portable)


def calibration_images(fixtures):
    return [torch.from_numpy(np.fromfile(fixtures / f"zip-ab-real-{width}x384.f32le", dtype="<f4")
                             .reshape(1, BUCKET_HEIGHT, width, 3)).permute(0, 3, 1, 2)
            for width in BUCKET_WIDTHS]


def feature_alignment_batches(index, steps, seed):
    dataset = ImageArchiveDataset(index)
    indices = random.Random(seed).sample(range(len(dataset)), 2 * steps)
    try:
        for step in range(steps):
            width = BUCKET_WIDTHS[step % len(BUCKET_WIDTHS)]
            batch = [dataset[indices[position], width, seed + position]
                     for position in range(2 * step, 2 * step + 2)]
            yield torch.stack(batch).float().div_(255)
    finally:
        for archive in dataset.archives.values():
            archive.close()


def train(args):
    torch.manual_seed(args.seed)
    torch.set_num_threads(4)
    random.seed(args.seed)
    np.random.seed(args.seed)
    torch.set_float32_matmul_precision("high")
    if not torch.cuda.is_available() or not torch.cuda.is_bf16_supported():
        raise RuntimeError("CUDA and bfloat16 are required for the training run")
    measured = json.loads(args.silicon_report.read_text(encoding="utf-8"))
    thresholds = {"xr_fast": (4.8, 6.0, 6.3), "xr_balanced": (5.5, 6.8, 7.1)}
    for width, maximum in zip(BUCKET_WIDTHS, thresholds[args.tier]):
        legs = measured[str(width)][args.tier]
        if len(legs) < 2 or not all(leg["wall_ms"] <= maximum and leg["thermal"] == [0, 0]
                                    and leg["delegated"] == leg["nodes"] and leg["partitions"] == 1
                                    for leg in legs):
            raise RuntimeError(f"{args.tier} did not clear the latency/delegation gate at {width}×384")
    ablation = settings(args.ablation, args.winning_objective, args.winning_neighbors)
    use_coarse = ablation.objective != "original"
    use_large = ablation.objective != "base-coarse"
    chunk_size = args.teacher_batch_size or args.batch_size
    index = read_manifest(args.index, verify_archives=True)
    data = ImageArchiveDataset(index)
    upstream = load_upstream(args.zipdepth_source)
    base = load_base(upstream, args.zipdepth_checkpoint)
    student = ZipDepthXR(upstream, args.tier, upsample_neighbors=ablation.neighbors)
    calibration = calibration_images(args.fixtures)
    warm = warm_start(student, base, calibration)
    if args.feature_alignment_steps:
        seed = args.seed + 71082
        batches = feature_alignment_batches(index, args.feature_alignment_steps, seed)
        losses = align_deep_features(student, base, batches)
        print(json.dumps({"warm_feature_alignment_steps": len(losses), "seed": seed,
                          "first_loss": losses[0], "last_loss": losses[-1]}), flush=True)
    with torch.inference_mode():
        student.eval()
        correction = torch.stack([(base(image).mean() - student(image).mean()) for image in calibration]).median()
        student.head_half.bias.add_(correction)
        warm["head_bias_correction"] = float(correction)
        _, student_features = student(calibration[0], return_features=True)
        _, teacher_features = base_features(base, calibration[0])
    adapters = nn.ModuleList(nn.Conv2d(x.shape[1], y.shape[1], 1)
                             for x, y in zip(student_features, teacher_features))
    if args.feature_alignment_steps:
        fit_feature_adapters(student, base, adapters, calibration)
    base = base.cuda().to(memory_format=torch.channels_last)
    large = load_large(args.dav2_source, args.dav2_checkpoint).cuda() if use_large else None
    student = student.train().cuda().to(memory_format=torch.channels_last)
    adapters = adapters.cuda().to(memory_format=torch.channels_last)

    early = ("stem_half.", "stem_quarter.", "stage1.", "down2.", "stage2.0.", "stage2.1.",
             "stage2.2.", "down3.", "stage3.")
    transferred, modified, temporarily_frozen = [], [], []
    for name, weight in student.named_parameters():
        if ablation.freeze_early_steps and name.startswith(EARLY_ENCODER):
            temporarily_frozen.append(weight)
        else:
            (transferred if name.startswith(early) else modified).append(weight)
    parameter_groups = [
        {"params": transferred, "lr": 1e-4}, {"params": modified + list(adapters.parameters()), "lr": 1e-3}
    ]
    if temporarily_frozen:
        parameter_groups.append({"params": temporarily_frozen, "lr": 5e-5})
    optimizer = torch.optim.AdamW(parameter_groups, weight_decay=0.01)
    scheduler = torch.optim.lr_scheduler.OneCycleLR(optimizer, max_lr=[group["lr"] for group in parameter_groups],
                                                     total_steps=args.steps, pct_start=0.15,
                                                     anneal_strategy="cos")
    metadata = {"tier": args.tier, "steps": args.steps, "batch_size": args.batch_size, "seed": args.seed,
                "torch": str(torch.__version__), "cuda": torch.version.cuda, "gpu": torch.cuda.get_device_name(),
                "index_sha256": sha256(args.index), "silicon_report_sha256": sha256(args.silicon_report),
                "base_checkpoint_sha256": BASE_SHA256, "dav2_checkpoint_sha256": LARGE_SHA256 if use_large else None,
                "warm_start": warm, "teacher_license": "personal/research", "compile": args.compile}
    if args.ablation:
        metadata["ablation"] = {"arm": args.ablation, **asdict(ablation), "teacher_batch_size": chunk_size,
                                "stage4_moment_batches": 64 if ablation.normalization == "fixed" else 0}
    if args.feature_alignment_steps:
        metadata["warm_feature_alignment"] = {
            "steps": args.feature_alignment_steps, "seed": seed, "adapter_initialization": "ridge",
        }
    latest = args.output / "latest.pt"
    start = 0
    if args.resume:
        checkpoint = torch.load(latest, weights_only=True, map_location="cpu")
        if checkpoint["metadata"] != metadata:
            raise ValueError("Checkpoint provenance or schedule changed")
        student.load_state_dict(checkpoint["student"])
        adapters.load_state_dict(checkpoint["adapters"])
        optimizer.load_state_dict(checkpoint["optimizer"])
        scheduler.load_state_dict(checkpoint["scheduler"])
        torch.set_rng_state(checkpoint["rng"])
        torch.cuda.set_rng_state_all(checkpoint["cuda_rng"])
        start = checkpoint["step"]
        recover_student_weights(checkpoint, args.output)
        if start == args.steps:
            return
    elif latest.exists():
        raise ValueError("A training checkpoint already exists. Use --resume or another output path.")
    if ablation.normalization == "fixed" and not args.resume:
        batches = (batch.cuda().contiguous(memory_format=torch.channels_last)
                   for batch in feature_alignment_batches(index, 64, args.seed + 223501))
        calibrate_stage4(student, batches)
    set_normalization(student, ablation.normalization)
    for parameter in temporarily_frozen:
        parameter.requires_grad_(start >= ablation.freeze_early_steps)
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "run.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    batches = BucketBatches(len(data), args.batch_size, args.steps, args.seed, start=start)
    loader = DataLoader(data, batch_sampler=batches, num_workers=args.workers, pin_memory=True,
                        persistent_workers=args.workers > 0)
    forward = torch.compile(student, backend=args.compile, dynamic=False) if args.compile else student
    warmup_end = max(1, round(args.steps * 0.15))
    started = time.perf_counter()
    for step, host_rgb in enumerate(loader, start=start + 1):
        rgb = host_rgb.cuda(non_blocking=True).float().div_(255).contiguous(memory_format=torch.channels_last)
        if temporarily_frozen and step > ablation.freeze_early_steps:
            if step == ablation.freeze_early_steps + 1:
                for parameter in temporarily_frozen:
                    parameter.requires_grad_(True)
            optimizer.param_groups[-1]["lr"] = 5e-5
        if step == 1 and ablation.normalization == "fixed":
            with torch.no_grad(), torch.autocast("cuda", dtype=torch.bfloat16):
                in_train_mode = student(rgb)
                student.eval()
                in_eval_mode = student(rgb)
                student.train()
                set_normalization(student, "fixed")
                if not torch.equal(in_train_mode, in_eval_mode):
                    raise ValueError("Fixed-stat training and inference forwards differ on the first batch")
        optimizer.zero_grad(set_to_none=True)
        with torch.no_grad(), torch.autocast("cuda", dtype=torch.bfloat16):
            base_depth, base_acts, base_coarse = base_supervision(base, rgb, chunk_size, use_coarse)
            large_guidance = ablation.objective == "large-coarse" or (
                ablation.objective == "original" and step > warmup_end)
            guidance = large_supervision(large, rgb, base, chunk_size, align_corners=not use_coarse) \
                if large_guidance else base_depth
        with torch.autocast("cuda", dtype=torch.bfloat16):
            outputs = forward(rgb, return_features=True, return_coarse=use_coarse)
            depth, features = outputs[:2]
            pairs = list(zip(adapters, features, base_acts, strict=True))
            if ablation.objective == "large-coarse":
                pairs = pairs[:-1]
            feature_loss = torch.stack([
                (1 - F.cosine_similarity(layer(x).float(), y.float(), dim=1)).mean()
                for layer, x, y in pairs
            ]).mean()
        depth = depth.float()
        if use_coarse:
            coarse = outputs[2].float()
            shape_loss, boundary = boundary_shape_loss(depth, guidance.float())
            coarse_target = F.avg_pool2d(guidance.float(), 2) if large_guidance else base_coarse.float()
            half_shape, half_boundary = boundary_shape_loss(coarse, coarse_target)
            shape_loss += 0.5 * half_shape
            boundary += 0.5 * half_boundary
            anchor = moment_loss if large_guidance else F.l1_loss
            scale = anchor(depth, base_depth.float()) + anchor(coarse, base_coarse.float())
        else:
            shape_loss, boundary = depth_losses(depth, guidance.float())
            scale = F.l1_loss(depth, base_depth.float())
        loss = shape_loss + boundary + 0.25 * scale + (0.5 if step <= warmup_end else 0.10) * feature_loss
        if not torch.isfinite(loss):
            raise FloatingPointError(f"Nonfinite training loss at step {step}")
        loss.backward()
        nn.utils.clip_grad_norm_(list(student.parameters()) + list(adapters.parameters()), 1.0)
        optimizer.step()
        scheduler.step()
        if step <= 3 or step % args.log_every == 0:
            print(json.dumps({"step": step, "loss": loss.item(), "shape": shape_loss.item(),
                              "edge": boundary.item(), "raw_scale": scale.item(),
                              "elapsed_s": time.perf_counter() - started, "width": rgb.shape[-1],
                              "stage": "alignment" if step <= warmup_end else "distillation"}), flush=True)
        if step == args.steps or step == warmup_end or step % args.save_every == 0:
            weights = student.state_dict()
            save_atomic({"metadata": metadata, "student": weights, "adapters": adapters.state_dict(),
                         "optimizer": optimizer.state_dict(), "scheduler": scheduler.state_dict(),
                         "rng": torch.get_rng_state(), "cuda_rng": torch.cuda.get_rng_state_all(),
                         "step": step}, latest)
            save_atomic(weights, args.output / f"student-{step:06d}.pth")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--zipdepth-source", type=Path, required=True)
    parser.add_argument("--zipdepth-checkpoint", type=Path, required=True)
    parser.add_argument("--dav2-source", type=Path, required=True)
    parser.add_argument("--dav2-checkpoint", type=Path, required=True)
    parser.add_argument("--index", type=Path, required=True)
    parser.add_argument("--silicon-report", type=Path, required=True)
    parser.add_argument("--fixtures", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--tier", choices=tuple(TIERS), default="xr_fast")
    parser.add_argument("--steps", type=int, required=True)
    parser.add_argument("--batch-size", type=int, default=4)
    parser.add_argument("--workers", type=int, default=3)
    parser.add_argument("--seed", type=int, default=9821)
    parser.add_argument("--compile", choices=("inductor", "aot_eager"))
    parser.add_argument("--log-every", type=int, default=50)
    parser.add_argument("--save-every", type=int, default=500)
    parser.add_argument("--feature-alignment-steps", type=int, default=0,
                        help="Calibrate the projected late encoder before adapter alignment")
    parser.add_argument("--resume", action="store_true")
    parser.add_argument("--ablation", choices=ARM_NAMES)
    parser.add_argument("--teacher-batch-size", type=int)
    parser.add_argument("--winning-objective", choices=("base-coarse", "large-coarse"))
    parser.add_argument("--winning-neighbors", type=int, choices=(4, 9))
    args = parser.parse_args()
    args.output = args.output.resolve()
    if not args.output.is_relative_to(ARTIFACTS) or min(args.steps, args.batch_size, args.log_every,
                                                         args.save_every) <= 0:
        parser.error("Expected a build/zipdepth-xr output and positive training counts")
    if args.feature_alignment_steps < 0:
        parser.error("Feature alignment steps must be nonnegative")
    if args.teacher_batch_size is not None and (args.teacher_batch_size <= 0 or not args.ablation):
        parser.error("Use a positive teacher batch size with an ablation arm")
    if args.ablation:
        tier = "xr_balanced" if args.ablation == "A5" else "xr_fast"
        if args.tier != tier or not args.output.is_relative_to(ARTIFACTS / "ablations"):
            parser.error(f"{args.ablation} requires {tier} and a separate build/zipdepth-xr/ablations output")
        try:
            settings(args.ablation, args.winning_objective, args.winning_neighbors)
        except ValueError as error:
            parser.error(str(error))
    train(args)
