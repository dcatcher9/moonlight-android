"""Training controls for the matched-view ZipDepth XR experiment ladder."""
from dataclasses import dataclass

import torch
from torch import nn
from torch.nn import functional as F


DECODER = ("proj4.", "fuse3.", "fuse2.", "fuse1.", "fuse_half.", "convex_up.")
EARLY_ENCODER = ("stem_half.", "stem_quarter.", "stage1.", "down2.", "stage2.")
ARM_NAMES = ("A1", "A2a", "A2b", "A3a", "A3b", "A4", "A5")


@dataclass(frozen=True)
class Ablation:
    normalization: str = "batch"
    objective: str = "original"
    neighbors: int = 4
    freeze_early_steps: int = 0


def settings(name, winning_objective=None, winning_neighbors=None):
    if name is None or name == "A1":
        return Ablation()
    if name in ("A4", "A5") and winning_objective not in ("base-coarse", "large-coarse"):
        raise ValueError(f"{name} needs the objective selected after A3a and A3b")
    if name == "A4":
        return Ablation("fixed", winning_objective, 9)
    if name == "A5":
        if winning_neighbors not in (4, 9):
            raise ValueError("A5 needs the stencil selected after A4")
        return Ablation("fixed", winning_objective, winning_neighbors, 1000)
    return {
        "A2a": Ablation(normalization="decoder-fixed"),
        "A2b": Ablation(normalization="fixed"),
        "A3a": Ablation("fixed", "base-coarse"),
        "A3b": Ablation("fixed", "large-coarse"),
    }[name]


def set_normalization(student, policy):
    for name, module in student.named_modules():
        if isinstance(module, nn.BatchNorm2d) and (
            policy == "fixed" or (policy == "decoder-fixed" and name.startswith(DECODER))
        ):
            module.eval()


@torch.no_grad()
def calibrate_stage4(student, batches):
    """Update only the new Stage 4 BatchNorm moments, then lock the training policy."""
    selected = [module for module in student.stage4.modules() if isinstance(module, nn.BatchNorm2d)]
    momenta = [module.momentum for module in selected]
    student.eval()
    try:
        for module in selected:
            module.reset_running_stats()
            module.momentum = None
            module.train()
        for images in batches:
            student(images)
    finally:
        for module, momentum in zip(selected, momenta, strict=True):
            module.momentum = momentum
        student.train()
        set_normalization(student, "fixed")


def raw_moments(depth):
    center = depth.flatten(2).median(dim=2).values[..., None, None]
    return center, (depth - center).abs().mean(dim=(2, 3), keepdim=True)


def moment_loss(prediction, reference):
    pred_center, pred_mad = raw_moments(prediction)
    target_center, target_mad = raw_moments(reference)
    return F.l1_loss(pred_center, target_center) + F.l1_loss(pred_mad, target_mad)


def finite_difference(depth, stride, axis):
    if axis == -1:
        return depth[..., stride:] - depth[..., :-stride]
    return depth[..., stride:, :] - depth[..., :-stride, :]


def boundary_shape_loss(prediction, reference):
    pred_center, pred_mad = raw_moments(prediction)
    target_center, target_mad = raw_moments(reference)
    pred = (prediction - pred_center) / pred_mad.clamp_min(1e-6)
    target = (reference - target_center) / target_mad.clamp_min(1e-6)
    flattened = reference.flatten(2)
    size = flattened.shape[-1]
    lo = flattened.kthvalue(max(1, round(size * .05)), dim=-1).values[..., None, None]
    hi = flattened.kthvalue(max(1, round(size * .95)), dim=-1).values[..., None, None]
    threshold = 0.035 * (hi - lo).clamp_min(1e-6)
    gradients, boundaries = [], []
    for stride in (1, 2):
        for axis in (-1, -2):
            error = (finite_difference(pred, stride, axis) - finite_difference(target, stride, axis)).abs()
            edge = finite_difference(reference, stride, axis).abs() >= threshold
            gradients.append(error.mean())
            boundaries.append((error * edge).sum() / edge.sum().clamp_min(1))
    return F.l1_loss(pred, target) + 2 * torch.stack(gradients).mean(), 4 * torch.stack(boundaries).mean()
