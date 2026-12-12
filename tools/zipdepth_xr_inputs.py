"""Pinned 192-frame Client SBS corpus, sampling and prediction files for ZipDepth-XR."""
from __future__ import annotations

import hashlib
import math
from pathlib import Path
from typing import Any

import numpy as np
from PIL import Image


EVAL_FINGERPRINT = "b5ae05688c5341b80609bc2203847f40a1fee6ea13374d17ef9d974cc638ec59"
GT_CLIPS = (
    "bonn_person_close",
    "bonn_person_walk",
    "sintel_ambush",
    "sintel_market",
    "tartanair_house_easy",
    "tartanair_house_motion",
    "vkitti_drive_clone",
    "vkitti_drive_rain",
)


def dataset_fingerprint(frames: list[tuple[str, Path]]) -> str:
    """Hash source/GT identities so reports cannot silently mix prepared suites."""
    digest = hashlib.sha256()
    included: set[Path] = set()
    for clip, source_path in frames:
        source_dir = source_path.parent
        paths = [source_path, source_dir / "meta.json"]
        for directory in ("gt_depth", "gt_depth_valid"):
            sidecar = _find_frame_sidecar(
                source_dir / directory, source_path.stem
            )
            if sidecar is not None:
                paths.append(sidecar)
        for path in paths:
            if path in included:
                continue
            included.add(path)
            relative = path.relative_to(source_dir.parent).as_posix().encode("utf-8")
            digest.update(len(relative).to_bytes(4, "little"))
            digest.update(relative)
            with path.open("rb") as handle:
                for block in iter(lambda: handle.read(1024 * 1024), b""):
                    digest.update(block)
    return digest.hexdigest()


def frame_paths(dataset_root: Path) -> list[tuple[str, Path]]:
    found: list[tuple[str, Path]] = []
    for clip in GT_CLIPS:
        paths = sorted((dataset_root / clip).glob("frame_*.png"))
        if len(paths) != 24:
            raise RuntimeError(f"Expected 24 frames for {clip}, found {len(paths)}")
        found.extend((clip, path) for path in paths)
    return found


def read_holdout(path: Path) -> list[tuple[str, Path]]:
    frames = frame_paths(path.resolve())
    if len(frames) != 192 or dataset_fingerprint(frames) != EVAL_FINGERPRINT:
        raise ValueError("Pinned 192-frame Client SBS holdout did not verify")
    return frames


def choose_shape(source_width: int, source_height: int, shapes: Any) -> tuple[int, int]:
    aspect = source_width / source_height
    return min(
        ((int(item[0]), int(item[1])) for item in shapes),
        key=lambda shape: abs(math.log((shape[0] / shape[1]) / aspect)),
    )


def _bilinear_sample(image: np.ndarray, xs: np.ndarray, ys: np.ndarray) -> np.ndarray:
    height, width = image.shape[:2]
    xs = np.clip(xs, 0.0, width - 1.0)
    ys = np.clip(ys, 0.0, height - 1.0)
    x0 = np.floor(xs).astype(np.int32)
    y0 = np.floor(ys).astype(np.int32)
    x1 = np.minimum(x0 + 1, width - 1)
    y1 = np.minimum(y0 + 1, height - 1)
    wx = (xs - x0)[None, :, None]
    wy = (ys - y0)[:, None, None]
    return (
        (1.0 - wx) * (1.0 - wy) * image[y0[:, None], x0[None, :]]
        + wx * (1.0 - wy) * image[y0[:, None], x1[None, :]]
        + (1.0 - wx) * wy * image[y1[:, None], x0[None, :]]
        + wx * wy * image[y1[:, None], x1[None, :]]
    )


def client_model_input(rgb_u8: np.ndarray, width: int, height: int) -> np.ndarray:
    """Approximate ClientSbsShaders' 3x3 footprint filter and RGBA8 quantization."""
    source_height, source_width = rgb_u8.shape[:2]
    base_x = (np.arange(width, dtype=np.float32) + 0.5) * source_width / width - 0.5
    base_y = (np.arange(height, dtype=np.float32) + 0.5) * source_height / height - 0.5
    ratio_x = source_width / width
    ratio_y = source_height / height
    image = rgb_u8.astype(np.float32)
    if ratio_x <= 1.0 and ratio_y <= 1.0:
        filtered = _bilinear_sample(image, base_x, base_y)
    else:
        step_x = max(ratio_x, 1.0) / 3.0
        step_y = max(ratio_y, 1.0) / 3.0
        filtered = np.zeros((height, width, 3), dtype=np.float32)
        for oy in (-step_y, 0.0, step_y):
            for ox in (-step_x, 0.0, step_x):
                filtered += _bilinear_sample(image, base_x + ox, base_y + oy)
        filtered /= 9.0
    # The renderer first writes RGBA8, then packs its quantized texels into Float32 NHWC.
    return np.clip(np.floor(filtered + 0.5), 0.0, 255.0).astype(np.uint8)


def load_rgb(path: Path) -> np.ndarray:
    with Image.open(path) as image:
        return np.asarray(image.convert("RGB"), dtype=np.uint8)


def prediction_path(predictions: Path, candidate: str, clip: str, frame_path: Path) -> Path:
    return predictions / candidate / clip / f"{frame_path.stem}.npy"


def save_prediction(predictions: Path, candidate: str, clip: str, frame_path: Path, depth: np.ndarray) -> None:
    destination = prediction_path(predictions, candidate, clip, frame_path)
    destination.parent.mkdir(parents=True, exist_ok=True)
    np.save(destination, np.asarray(depth, dtype=np.float32), allow_pickle=False)


def _find_frame_sidecar(directory: Path, stem: str) -> Path | None:
    matches = sorted(directory.glob(f"{stem}.*"))
    return matches[0] if matches else None


def _load_validity(path: Path | None) -> np.ndarray | None:
    if path is None:
        return None
    with Image.open(path) as image:
        return np.asarray(image.convert("L"), dtype=np.uint8) >= 128


def _common_eval_shape(source_path: Path) -> tuple[int, int]:
    with Image.open(source_path) as image:
        width, height = image.size
    eval_width = min(width, 640)
    return eval_width, max(1, round(height * eval_width / width))
