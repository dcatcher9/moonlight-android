"""Score ZipDepth-XR predictions at the common 640-wide Client SBS evaluation raster."""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import statistics
import sys
from typing import Any

import numpy as np

import zipdepth_xr_inputs as ev


# Only scoring needs Apollo. Indexing and training can run with just the Android tree.
SBSBENCH_DIR = Path(os.environ.get(
    "APOLLO_SBSBENCH_DIR", Path(__file__).resolve().parents[2] / "Apollo-3D/tools/sbsbench"
)).resolve()
if not (SBSBENCH_DIR / "sbsbench.py").is_file():
    raise ImportError(f"Set APOLLO_SBSBENCH_DIR to Apollo's tools/sbsbench directory (tried {SBSBENCH_DIR})")
sys.path.insert(0, str(SBSBENCH_DIR))
import sbsbench  # noqa: E402

if Path(sbsbench.__file__).resolve() != SBSBENCH_DIR / "sbsbench.py":
    raise ImportError("An already loaded sbsbench conflicts with APOLLO_SBSBENCH_DIR")


def deterministic_rng(*parts: str) -> np.random.Generator:
    digest = hashlib.sha256("/".join(parts).encode("utf-8")).digest()
    return np.random.default_rng(int.from_bytes(digest[:8], "little"))


def sampled_indices(valid: np.ndarray, clip: str, frame: str, maximum: int = 32768) -> np.ndarray:
    indices = np.flatnonzero(valid.ravel())
    if indices.size <= maximum:
        return indices
    return np.sort(deterministic_rng("pixels", clip, frame).choice(indices, size=maximum, replace=False))


def average_ranks(values: np.ndarray) -> np.ndarray:
    """Equivalent to scipy.stats.rankdata(values, method='average'), ranks start at one."""
    values = np.asarray(values)
    order = np.argsort(values, kind="mergesort")
    sorted_values = values[order]
    ranks = np.empty(values.size, dtype=np.float64)
    starts = np.r_[0, np.flatnonzero(sorted_values[1:] != sorted_values[:-1]) + 1]
    ends = np.r_[starts[1:], values.size]
    for start, end in zip(starts, ends):
        ranks[order[start:end]] = 0.5 * (start + 1 + end)
    return ranks


def spearman_from_values(pred: np.ndarray, target: np.ndarray) -> float:
    pred_rank = average_ranks(pred)
    target_rank = average_ranks(target)
    pred_rank -= pred_rank.mean()
    target_rank -= target_rank.mean()
    denominator = float(np.linalg.norm(pred_rank) * np.linalg.norm(target_rank))
    return 0.0 if denominator <= 1e-12 else float(np.dot(pred_rank, target_rank) / denominator)


def ordinal_accuracy(
    pred: np.ndarray,
    target: np.ndarray,
    clip: str,
    frame: str,
    target_range: float,
    pairs: int = 32768,
) -> tuple[float, int]:
    if pred.size < 2:
        return 0.0, 0
    rng = deterministic_rng("pairs", clip, frame)
    scores: list[np.ndarray] = []
    accepted = 0
    attempts = 0
    while accepted < pairs and attempts < 8:
        batch = max(pairs - accepted, 4096) * 2
        first = rng.integers(0, pred.size, size=batch)
        second = rng.integers(0, pred.size, size=batch)
        delta_target = target[first] - target[second]
        keep = (first != second) & (np.abs(delta_target) >= 0.02 * max(target_range, 1e-6))
        if keep.any():
            delta_pred = pred[first[keep]] - pred[second[keep]]
            delta_target = delta_target[keep]
            score = np.where(
                delta_pred == 0.0,
                0.5,
                (np.sign(delta_pred) == np.sign(delta_target)).astype(np.float64),
            )
            take = min(score.size, pairs - accepted)
            scores.append(score[:take])
            accepted += take
        attempts += 1
    return (0.0, 0) if accepted == 0 else (float(np.mean(np.concatenate(scores))), accepted)


def mean(values: list[float]) -> float:
    return float(statistics.fmean(values)) if values else float("nan")


def aggregate(rows: list[dict[str, Any]]) -> dict[str, Any]:
    qualified = [row["depth_gt_edge_f1"] for row in rows if row["depth_gt_edge_support_pct"] >= 1.0]
    return {
        "frames": len(rows),
        "affine_nrmse_pct": mean([row["depth_gt_affine_nrmse_pct"] for row in rows]),
        "edge_f1_qualified": mean(qualified),
        "edge_f1_qualified_frames": len(qualified),
        "polarity_pass_frames": sum(row["depth_gt_polarity_ok"] == 100.0 for row in rows),
        "spearman_pct": mean([row["spearman"] for row in rows]) * 100.0,
        "ordinal_accuracy_pct": mean([row["ordinal_accuracy"] for row in rows]) * 100.0,
    }


def score(
    frames: list[tuple[str, Path]],
    families: dict[str, tuple[tuple[int, int], ...]],
    predictions: Path,
) -> dict[str, Any]:
    rows: list[dict[str, Any]] = []
    for candidate, shapes in families.items():
        for clip, frame_path in frames:
            meta = json.loads((frame_path.parent / "meta.json").read_text(encoding="utf-8"))
            gt_path = ev._find_frame_sidecar(frame_path.parent / "gt_depth", frame_path.stem)
            validity_path = ev._find_frame_sidecar(frame_path.parent / "gt_depth_valid", frame_path.stem)
            if gt_path is None:
                raise FileNotFoundError(f"No GT for {clip}/{frame_path.stem}")
            prediction = np.asarray(
                np.load(ev.prediction_path(predictions, candidate, clip, frame_path), allow_pickle=False), dtype=np.float32
            )
            eval_width, eval_height = ev._common_eval_shape(frame_path)
            prediction = sbsbench.resize_depth(prediction, eval_width, eval_height)
            ground_truth = sbsbench.load_depth(str(gt_path))
            validity = ev._load_validity(validity_path)
            kind = meta.get("gt_depth_kind", "disparity")
            metrics = sbsbench.depth_ground_truth_metrics(prediction, ground_truth, kind, validity)
            prepared = sbsbench.prepare_depth_ground_truth(prediction, ground_truth, kind, validity)
            if metrics is None or prepared is None:
                raise RuntimeError(f"Insufficient GT for {candidate}/{clip}")
            _aligned, target, valid, target_range, _norm, _scale = prepared
            indices = sampled_indices(valid, clip, frame_path.stem)
            pred_values = prediction.ravel()[indices].astype(np.float64)
            target_values = target.ravel()[indices].astype(np.float64)
            spearman = spearman_from_values(pred_values, target_values)
            ordinal, ordinal_pairs = ordinal_accuracy(
                pred_values, target_values, clip, frame_path.stem, float(target_range)
            )
            rgb = ev.load_rgb(frame_path)
            shape = ev.choose_shape(rgb.shape[1], rgb.shape[0], shapes)
            rows.append(
                {
                    "candidate": candidate,
                    "clip": clip,
                    "frame": frame_path.stem,
                    "input_shape": list(shape),
                    **{key: float(value) for key, value in metrics.items()},
                    "spearman": spearman,
                    "ordinal_accuracy": ordinal,
                    "ordinal_pairs": ordinal_pairs,
                }
            )

    by_clip: dict[str, Any] = {}
    overall: dict[str, Any] = {}
    for candidate in families:
        candidate_rows = [row for row in rows if row["candidate"] == candidate]
        by_clip[candidate] = {
            clip: aggregate([row for row in candidate_rows if row["clip"] == clip])
            for clip in ev.GT_CLIPS
        }
        clip_records = list(by_clip[candidate].values())
        overall[candidate] = {
            "frames": len(candidate_rows),
            "macro_clip_affine_nrmse_pct": mean([record["affine_nrmse_pct"] for record in clip_records]),
            "macro_clip_edge_f1_qualified": mean([record["edge_f1_qualified"] for record in clip_records]),
            "edge_f1_qualified_frames": sum(record["edge_f1_qualified_frames"] for record in clip_records),
            "polarity_pass_frames": sum(record["polarity_pass_frames"] for record in clip_records),
            "macro_clip_spearman_pct": mean([record["spearman_pct"] for record in clip_records]),
            "macro_clip_ordinal_accuracy_pct": mean(
                [record["ordinal_accuracy_pct"] for record in clip_records]
            ),
        }
    return {"overall": overall, "by_clip": by_clip, "per_frame": rows}
