"""Trainable ZipDepth encoder and decoder candidates for Galaxy XR."""
from __future__ import annotations

from copy import deepcopy
import hashlib
import importlib.util
from pathlib import Path
import sys
from types import ModuleType

import torch
from torch import nn
from torch.nn import functional as F
from torch.nn.utils import fuse_conv_bn_eval


UPSTREAM_ARCHITECTURE = Path("zipdepth/model/architecture.py")
UPSTREAM_ARCHITECTURE_SHA256 = "9fd74fa2053da5bd56b2f2eecfdc3a6bf5e5161da0df05c72da3b89f29b77521"
TIERS = {
    "xr_fast": ((32, 64, 160, 256), (1, 2, 4, 2)),
    "xr_balanced": ((48, 96, 192, 256), (2, 2, 4, 2)),
}
BUCKET_WIDTHS = (672, 896, 928)
BUCKET_HEIGHT = 384


def load_upstream(checkout: Path) -> ModuleType:
    source = checkout / UPSTREAM_ARCHITECTURE
    if hashlib.sha256(source.read_bytes().replace(b"\r\n", b"\n")).hexdigest() != UPSTREAM_ARCHITECTURE_SHA256:
        raise ValueError(f"Unexpected ZipDepth architecture source in {checkout}")
    spec = importlib.util.spec_from_file_location("zipdepth_upstream_architecture", source)
    if spec is None or spec.loader is None:
        raise ImportError(f"Could not load the pinned ZipDepth architecture in {checkout}")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    try:
        spec.loader.exec_module(module)
    except Exception:
        del sys.modules[spec.name]
        raise
    return module


class MultiScaleXR(nn.Module):
    def __init__(self, dim: int, conv_bn):
        super().__init__()
        self.branch1 = conv_bn(dim, dim, g=dim, act=False)
        self.branch2 = conv_bn(dim, dim, g=dim, d=2, act=False)

    def forward(self, x):
        return x + self.branch1(x) + self.branch2(x)


class GlobalContextXR(nn.Module):
    def __init__(self, dim: int):
        super().__init__()
        self.context_weight = nn.Conv2d(dim, 1, 1)
        self.transform = nn.Sequential(
            nn.Conv2d(dim, dim // 4, 1),
            nn.BatchNorm2d(dim // 4),
            nn.ReLU(),
            nn.Conv2d(dim // 4, dim, 1),
        )

    def forward(self, x):
        batch, _, height, width = x.shape
        weights = self.context_weight(x).reshape(batch, 1, height * width)
        weights = weights.softmax(dim=-1).reshape(batch, 1, height, width)
        # Upscale the product before the reduction to keep small FP16 terms representable.
        context = (x * (weights * 1024.0)).sum(dim=(2, 3), keepdim=True) * (1.0 / 1024.0)
        return x + self.transform(context)


class RepDepthwise(nn.Module):
    def __init__(self, dim: int, conv_bn):
        super().__init__()
        self.branch_5x5 = conv_bn(dim, dim, k=5, g=dim, act=False)
        self.branch_3x3 = conv_bn(dim, dim, k=3, g=dim, act=False)
        self.fused = None

    def forward(self, x):
        if self.fused is not None:
            return F.relu(self.fused(x))
        return F.relu(self.branch_5x5(x) + self.branch_3x3(x) + x)

    @torch.no_grad()
    def fuse(self):
        large = fuse_conv_bn_eval(self.branch_5x5.conv, self.branch_5x5.bn)
        small = fuse_conv_bn_eval(self.branch_3x3.conv, self.branch_3x3.bn)
        large.weight.add_(F.pad(small.weight, (1, 1, 1, 1)))
        large.weight[:, 0, 2, 2].add_(1)
        large.bias.add_(small.bias)
        self.fused = large
        del self.branch_5x5, self.branch_3x3


class InvertedBottleneckXR(nn.Module):
    def __init__(self, dim: int, conv_bn):
        super().__init__()
        expanded = dim * 3 // 2
        self.expand = conv_bn(dim, expanded, k=1)
        self.spatial = RepDepthwise(expanded, conv_bn)
        self.project = conv_bn(expanded, dim, k=1, act=False)

    def forward(self, x):
        return x + self.project(self.spatial(self.expand(x)))


class FusionXR(nn.Module):
    def __init__(self, high: int, low: int, out: int, conv_bn):
        super().__init__()
        self.proj_high = conv_bn(high, out, k=1, act=False)
        self.proj_low = conv_bn(low, out, k=1, act=False)

    def forward(self, high, low):
        low = F.interpolate(self.proj_low(low), scale_factor=2, mode="bilinear", align_corners=False)
        return F.relu(self.proj_high(high) + low)


class QuadConvexUpsample(nn.Module):
    """Reconstruct each fine-grid phase from a replicated coarse neighborhood."""
    def __init__(self, feature_channels: int, conv_bn, neighbors: int = 4):
        super().__init__()
        if neighbors not in (4, 9):
            raise ValueError("Expected a four- or nine-neighbor stencil")
        self.neighbors = neighbors
        self.features = conv_bn(feature_channels, 8)
        self.logits = nn.ModuleList(nn.Conv2d(8, neighbors, 1) for _ in range(4))
        self.register_buffer("sum_weights", torch.ones(1, neighbors, 1, 1))
        scatter = torch.zeros(4, 1, 2, 2)
        for phase, (dy, dx) in enumerate(((0, 0), (0, 1), (1, 0), (1, 1))):
            sy, sx = 2 * dy - 1, 2 * dx - 1
            if neighbors == 4:
                offsets = ((0, 0), (0, sx), (sy, 0), (sy, sx))
                gather = torch.zeros(4, 1, 3, 3)
                for channel, (dy_coarse, dx_coarse) in enumerate(offsets):
                    gather[channel, 0, 1 + dy_coarse, 1 + dx_coarse] = 1
                self.register_buffer(f"gather_{phase}", gather)
            scatter[phase, 0, dy, dx] = 1
        if neighbors == 9:
            self.register_buffer("gather_full", torch.eye(9).reshape(9, 1, 3, 3))
        self.register_buffer("scatter", scatter)

    def forward(self, features, depth):
        features = self.features(features)
        # Slice/concat gives the same replicate boundary as the shipped convex tail.
        horizontal = torch.cat((depth[:, :, :, :1], depth, depth[:, :, :, -1:]), dim=3)
        padded = torch.cat((horizontal[:, :, :1], horizontal, horizontal[:, :, -1:]), dim=2)
        full = F.conv2d(padded, self.gather_full) if self.neighbors == 9 else None
        subpixels = []
        for phase, logits in enumerate(self.logits):
            neighbors = full if full is not None else F.conv2d(padded, getattr(self, f"gather_{phase}"))
            subpixels.append(F.conv2d(logits(features).softmax(dim=1) * neighbors, self.sum_weights))
        return F.relu(F.conv_transpose2d(torch.cat(subpixels, dim=1), self.scatter, stride=2))


class ZipDepthXR(nn.Module):
    def __init__(self, upstream: ModuleType, tier: str, stage3_channels: int | None = None,
                 upsample_neighbors: int = 4):
        super().__init__()
        dims, depths = TIERS[tier]
        c1, c2, c3, c4 = dims
        if stage3_channels is not None:
            c3 = stage3_channels
        conv_bn = upstream.ConvBN
        rep = upstream.QARepBlock

        self.register_buffer("mean", torch.tensor([0.485, 0.456, 0.406]).view(1, 3, 1, 1))
        self.register_buffer("std", torch.tensor([0.229, 0.224, 0.225]).view(1, 3, 1, 1))
        self.stem_half = conv_bn(3, c1 // 2, s=2)
        self.stem_quarter = conv_bn(c1 // 2, c1, s=2)
        self.stage1 = nn.Sequential(*(rep(c1, c1) for _ in range(depths[0])))
        self.down2 = rep(c1, c2, stride=2)
        self.stage2 = nn.Sequential(*(rep(c2, c2) for _ in range(depths[1])),
                                    MultiScaleXR(c2, conv_bn), upstream.ChannelAttention(c2))
        self.down3 = rep(c2, c3, stride=2)
        self.stage3 = nn.Sequential(*(rep(c3, c3) for _ in range(depths[2])),
                                    upstream.ChannelAttention(c3), GlobalContextXR(c3))
        self.down4 = rep(c3, c4, stride=2)
        self.stage4 = nn.Sequential(*(InvertedBottleneckXR(c4, conv_bn) for _ in range(depths[3])))
        self.spp = upstream.LightweightSPPF(c4, c4)
        self.cross_scale = upstream.MinimalCrossScale(c3, c4)

        self.proj4 = conv_bn(c4, 192, k=1)
        self.fuse3 = FusionXR(c3, 192, 128, conv_bn)
        self.fuse2 = FusionXR(c2, 128, 96, conv_bn)
        self.fuse1 = FusionXR(c1, 96, 64, conv_bn)
        self.fuse_half = FusionXR(c1 // 2, 64, 24, conv_bn)
        self.head_half = nn.Conv2d(24, 1, 3, padding=1)
        nn.init.normal_(self.head_half.weight, std=0.02)
        nn.init.constant_(self.head_half.bias, 0.5)
        self.convex_up = QuadConvexUpsample(24, conv_bn, upsample_neighbors)

    def forward(self, image, return_features=False, return_coarse=False):
        s_half = self.stem_half((image - self.mean) / self.std)
        s1 = self.stage1(self.stem_quarter(s_half))
        s2 = self.stage2(self.down2(s1))
        s3 = self.stage3(self.down3(s2))
        s4 = self.spp(self.stage4(self.down4(s3)))
        cross = self.cross_scale
        # All three supported buckets have exact 2:1 stage-3/4 grids.
        s3, s4 = (s3 + F.interpolate(cross.low_to_high(s4), scale_factor=2, mode="nearest") * 0.3,
                  s4 + F.avg_pool2d(cross.high_to_low(s3), 2) * 0.3)
        f3 = self.fuse3(s3, self.proj4(s4))
        f2 = self.fuse2(s2, f3)
        f1 = self.fuse1(s1, f2)
        half = self.fuse_half(s_half, f1)
        coarse = self.head_half(half)
        depth = self.convex_up(half, coarse)
        if return_coarse:
            return depth, (s2, s3, s4, f1, half), coarse
        return (depth, (s2, s3, s4, f1, half)) if return_features else depth

    def fuse_for_inference(self):
        """Return an equivalent eval copy while leaving the trainable branches intact."""
        model = deepcopy(self).eval()
        for module in list(model.modules()):
            if isinstance(module, RepDepthwise) or type(module).__name__ == "QARepBlock":
                module.fuse()
            if hasattr(module, "conv") and hasattr(module, "bn"):
                module.conv = fuse_conv_bn_eval(module.conv, module.bn)
                module.bn = nn.Identity()
        gc = model.stage3[-1].transform
        gc[0] = fuse_conv_bn_eval(gc[0], gc[1])
        gc[1] = nn.Identity()
        return model
