"""Project the pinned unfused ZipDepth Base checkpoint into a trainable XR student."""
from __future__ import annotations

from copy import deepcopy
from contextlib import contextmanager
import hashlib
from pathlib import Path

import torch
from torch import nn
from torch.nn import functional as F


BASE_SHA256 = "a55910bb0b99c8c5e641cb9206e810b269690ad94e8a2ef08c827c4679391a65"


def load_base(upstream, checkpoint: Path):
    with checkpoint.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != BASE_SHA256:
            raise ValueError("Expected the pinned unfused ZipDepth Base checkpoint")
    teacher = upstream.ZipDepth(variant="base", global_mode="balanced", upsample_unfold=True)
    teacher.load_state_dict(torch.load(checkpoint, weights_only=True, map_location="cpu"))
    return teacher.eval().requires_grad_(False)


def select_channels(weight, count, groups=1):
    """Select high-energy rows within each original group, preserving channel order."""
    original = weight.shape[0]
    if original % groups or count % groups or count > original:
        raise ValueError("Incompatible grouped channel projection")
    if count == original:
        return torch.arange(original, device=weight.device)
    score = weight.float().flatten(1).square().sum(1).reshape(groups, -1)
    # Stable ties map to the earlier channel so identical branches remain reproducible.
    chosen = torch.argsort(score, dim=1, descending=True, stable=True)[:, :count // groups]
    chosen = chosen.sort(dim=1).values
    offsets = torch.arange(groups, device=weight.device).unsqueeze(1) * (original // groups)
    return (chosen + offsets).flatten()


def dense_weight(source):
    if source.groups == 1:
        return source.weight
    expanded = source.weight.new_zeros(source.out_channels, source.in_channels, *source.kernel_size)
    rows, cols = source.out_channels // source.groups, source.in_channels // source.groups
    for group in range(source.groups):
        out_range = slice(group * rows, (group + 1) * rows)
        expanded[out_range, group * cols:(group + 1) * cols] = source.weight[out_range]
    return expanded


def copy_conv(target, source, inputs, outputs):
    if source.groups == source.in_channels == source.out_channels and target.groups == target.in_channels:
        if not torch.equal(inputs, outputs):
            raise ValueError("Depthwise projections must use the same input and output channels")
        values = source.weight[outputs]
    else:
        selected = dense_weight(source)[outputs][:, inputs]
        if target.groups == 1:
            values = selected
        else:
            blocks = selected.chunk(target.groups, dim=0)
            values = torch.cat([block.chunk(target.groups, dim=1)[group]
                                for group, block in enumerate(blocks)], dim=0)
    target.weight.copy_(values)
    if source.bias is not None:
        target.bias.copy_(source.bias[outputs])


def copy_bn(target, source, channels):
    target.weight.copy_(source.weight[channels])
    target.bias.copy_(source.bias[channels])
    target.running_mean.copy_(source.running_mean[channels])
    target.running_var.copy_(source.running_var[channels])
    target.num_batches_tracked.copy_(source.num_batches_tracked)


def copy_conv_bn(target, source, inputs, outputs):
    copy_conv(target.conv, source.conv, inputs, outputs)
    copy_bn(target.bn, source.bn, outputs)


def copy_rep(target, source, inputs, outputs):
    for branch in ("branch_3x3", "branch_1x1"):
        copy_conv(getattr(target, branch)[0], getattr(source, branch)[0], inputs, outputs)
        copy_bn(getattr(target, branch)[1], getattr(source, branch)[1], outputs)


def set_batch_norm_scale(target, source, channels):
    """Put the shared affine offset on the first branch and only the scale on the second."""
    scale = source.weight[channels] / torch.sqrt(source.running_var[channels] + source.eps)
    target.weight.copy_(scale * (1 + target.eps) ** 0.5)


def copy_decoder_fusion(target, source, high, low, out):
    copy_conv(target.proj_high.conv, source.proj_high, high, out)
    copy_conv(target.proj_low.conv, source.proj_low, low, out)
    copy_bn(target.proj_high.bn, source.bn, out)
    set_batch_norm_scale(target.proj_low.bn, source.bn, out)


@torch.no_grad()
def copy_convex_mask(target, source, inputs):
    mask = source.mask_pred
    hidden = torch.arange(mask[0].out_channels, device=inputs.device)
    copy_conv(target.features.conv, mask[0], inputs, hidden)
    copy_bn(target.features.bn, mask[1], hidden)
    for phase, projection in enumerate(target.logits):
        sy, sx = 2 * (phase // 2) - 1, 2 * (phase % 2) - 1
        neighbors = (torch.arange(9, device=inputs.device) if target.neighbors == 9 else
                     torch.tensor([4, 4 + sx, 4 + 3 * sy, 4 + 3 * sy + sx], device=inputs.device))
        copy_conv(projection, mask[-1], hidden, neighbors * 4 + phase)


def initialize_inverted_block(target, source, channels):
    """Seed the depthwise diagonal and low-rank pointwise residual from the original 3×3."""
    reference = deepcopy(source)
    reference.fuse()
    width = len(channels)
    local = torch.arange(width, device=channels.device)
    kernel = reference.fused_conv.weight[channels][:, channels].clone()
    # Both the full block and the depthwise stage already have an identity term.
    kernel[local, local, 1, 1] -= 1
    target.expand.conv.weight.zero_()
    target.expand.conv.weight[local, local, 0, 0] = 1
    target.spatial.branch_5x5.conv.weight.zero_()
    target.spatial.branch_3x3.conv.weight.zero_()
    diagonal = kernel[local, local].clone()
    diagonal[:, 1, 1].sub_(1)
    target.spatial.branch_3x3.conv.weight[:width, 0].copy_(diagonal)
    kernel[local, local] = 0
    target.project.conv.weight.zero_()
    target.project.conv.weight[local, local, 0, 0] = 1
    target.project.bn.bias.copy_(reference.fused_conv.bias[channels])
    # Represent a signed rank-k pointwise residual after the expansion's ReLU.
    rank = (target.expand.conv.out_channels - width) // 2
    left, scale, right = torch.linalg.svd(kernel.sum(dim=(2, 3)), full_matrices=False)
    target.expand.conv.weight[width:width + rank, :, 0, 0].copy_(right[:rank])
    target.expand.conv.weight[width + rank:, :, 0, 0].copy_(-right[:rank])
    pointwise = left[:, :rank] * scale[:rank]
    target.project.conv.weight[:, width:width + rank, 0, 0].copy_(pointwise)
    target.project.conv.weight[:, width + rank:, 0, 0].copy_(-pointwise)


@torch.inference_mode()
def rank_stage3(teacher, calibration):
    stage = teacher.encoder.stage3
    references = [teacher(image) for image in calibration]
    scores = []
    for index in range(len(stage) - 2):
        block = stage[index]
        stage[index] = nn.Identity()
        try:
            score = sum(float((teacher(image) - depth).square().mean().sqrt()
                              / (depth.max() - depth.min()).clamp_min(1e-6))
                        for image, depth in zip(calibration, references)) / len(calibration)
        finally:
            stage[index] = block
        scores.append(score)
    return scores


def deep_channel_selection(student, encoder):
    return {
        "s3": select_channels(encoder.down3.branch_3x3[0].weight, student.down3.out_ch, 4),
        "s4": select_channels(encoder.down4.branch_3x3[0].weight, student.down4.out_ch, 4),
    }


@contextmanager
def probe_features(encoder):
    outputs = {}
    layers = {"s3": encoder.stage3, "s4_blocks": encoder.stage4, "s4": encoder.spp}

    def save_as(name):
        def save(_module, _inputs, output):
            outputs[name] = output
        return save

    handles = [layer.register_forward_hook(save_as(name)) for name, layer in layers.items()]
    try:
        yield outputs
    finally:
        for handle in handles:
            handle.remove()


def align_deep_features(student, teacher, images):
    """Calibrate the projected late encoder while preserving its fused model structure."""
    targets = deep_channel_selection(student, teacher.encoder)
    tuned_layers = (student.down3, student.stage3, student.down4, student.stage4,
                    student.spp, student.cross_scale)
    weights = [weight for layer in tuned_layers for weight in layer.parameters()]
    optimizer = torch.optim.AdamW(weights, lr=2e-4)
    previous_grad = {weight: weight.requires_grad for weight in student.parameters()}
    previous_training = student.training
    student.eval().requires_grad_(False)
    for weight in weights:
        weight.requires_grad_(True)
    observations = []
    try:
        with probe_features(teacher.encoder) as reference, probe_features(student) as actual:
            for batch in images:
                with torch.no_grad():
                    _, (_, _, reference["s3_cross"], reference["s4_cross"]) = teacher.encoder(
                        (batch - teacher.mean) / teacher.std)
                optimizer.zero_grad(set_to_none=True)
                _, (_, actual["s3_cross"], actual["s4_cross"], _, _) = student(batch, return_features=True)
                losses = []
                for name, output in actual.items():
                    expected = reference[name][:, targets[name[:2]]]
                    level = expected.square().mean(dim=(0, 2, 3), keepdim=True).sqrt().clamp_min(0.02)
                    losses.append(((output - expected) / level).abs().mean())
                loss = torch.stack(losses).mean()
                if not torch.isfinite(loss):
                    raise FloatingPointError("Nonfinite warm-start feature loss")
                loss.backward()
                nn.utils.clip_grad_norm_(weights, 1.0)
                optimizer.step()
                observations.append(float(loss.detach()))
    finally:
        student.train(previous_training)
        for weight, required in previous_grad.items():
            weight.requires_grad_(required)
            weight.grad = None
    return observations


@torch.no_grad()
def warm_start(student, teacher, calibration):
    encoder, decoder = teacher.encoder, teacher.decoder
    device = student.head_half.weight.device
    rgb = torch.arange(3, device=device)
    half = select_channels(encoder.stem_half.conv.weight, student.stem_half.conv.out_channels)
    s1 = select_channels(encoder.stem_quarter.conv.weight, student.stem_quarter.conv.out_channels, 4)
    s2 = select_channels(encoder.down2.branch_3x3[0].weight, student.down2.out_ch, 4)
    deep = deep_channel_selection(student, encoder)
    s3, s4 = deep["s3"], deep["s4"]
    copy_conv_bn(student.stem_half, encoder.stem_half, rgb, half)
    copy_conv_bn(student.stem_quarter, encoder.stem_quarter, half, s1)
    for target, source in zip(student.stage1, encoder.stage1):
        copy_rep(target, source, s1, s1)
    copy_rep(student.down2, encoder.down2, s1, s2)
    for target, source in zip(student.stage2[:-2], encoder.stage2[:-2]):
        copy_rep(target, source, s2, s2)
    multiscale = encoder.stage2[-2]
    copy_conv(student.stage2[-2].branch1.conv, multiscale.branch1, s2, s2)
    copy_conv(student.stage2[-2].branch2.conv, multiscale.branch2, s2, s2)
    copy_bn(student.stage2[-2].branch1.bn, multiscale.bn, s2)
    set_batch_norm_scale(student.stage2[-2].branch2.bn, multiscale.bn, s2)

    copy_rep(student.down3, encoder.down3, s2, s3)
    sensitivity = rank_stage3(teacher, calibration)
    ranked = sorted(range(len(sensitivity)), key=lambda index: -sensitivity[index])
    selected = sorted(ranked[:len(student.stage3) - 2])
    for target, index in zip(student.stage3[:-2], selected):
        copy_rep(target, encoder.stage3[index], s3, s3)
    source_attention, target_attention = encoder.stage3[-2], student.stage3[-2]
    attention = select_channels(source_attention.fc[0].weight, target_attention.fc[0].out_channels)
    copy_conv(target_attention.fc[0], source_attention.fc[0], s3, attention)
    copy_conv(target_attention.fc[2], source_attention.fc[2], attention, s3)
    source_context, target_context = encoder.stage3[-1], student.stage3[-1]
    one = torch.arange(1, device=device)
    context = select_channels(source_context.transform[0].weight, target_context.transform[0].out_channels)
    copy_conv(target_context.context_weight, source_context.context_weight, s3, one)
    copy_conv(target_context.transform[0], source_context.transform[0], s3, context)
    copy_bn(target_context.transform[1], source_context.transform[1], context)
    copy_conv(target_context.transform[3], source_context.transform[3], context, s3)

    copy_rep(student.down4, encoder.down4, s3, s4)
    for target, source in zip(student.stage4, encoder.stage4):
        initialize_inverted_block(target, source, s4)
    pool = select_channels(encoder.spp.cv1.conv.weight, student.spp.cv1.conv.out_channels)
    pool_inputs = torch.cat([pool + k * encoder.spp.cv1.conv.out_channels for k in range(4)])
    copy_conv_bn(student.spp.cv1, encoder.spp.cv1, s4, pool)
    copy_conv_bn(student.spp.cv2, encoder.spp.cv2, pool_inputs, s4)
    copy_conv(student.cross_scale.low_to_high, encoder.cross_scale.low_to_high, s4, s3)
    copy_conv(student.cross_scale.high_to_low, encoder.cross_scale.high_to_low, s3, s4)

    f4 = select_channels(decoder.proj4.conv.weight, student.proj4.conv.out_channels)
    copy_conv_bn(student.proj4, decoder.proj4, s4, f4)
    low = f4
    for name, high in (("fuse3", s3), ("fuse2", s2), ("fuse1", s1), ("fuse_half", half)):
        source, target = getattr(decoder, name), getattr(student, name)
        importance = torch.cat((source.proj_high.weight, source.proj_low.weight), dim=1)
        out = select_channels(importance, target.proj_high.conv.out_channels)
        copy_decoder_fusion(target, source, high, low, out)
        low = out
    copy_conv(student.head_half, decoder.head_half, low, one)
    copy_convex_mask(student.convex_up, decoder.convex_up, low)
    return {"kept_stage3_blocks": selected, "stage3_drop_range_nrmse": sensitivity}
