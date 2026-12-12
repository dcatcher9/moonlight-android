#!/usr/bin/env python3
"""Score saved ablation predictions using the pinned Client SBS ground-truth scorer."""
import argparse
import json
from pathlib import Path
from statistics import fmean

import numpy as np

import zipdepth_xr_inputs as evaluator


SHAPES = ((672, 384), (896, 384), (928, 384))


def aligned_gradients(aligned, valid, target_range):
    depth = aligned / max(float(target_range), 1e-6)
    horizontal = np.abs(np.diff(depth, axis=1, prepend=depth[:, :1]))
    vertical = np.abs(np.diff(depth, axis=0, prepend=depth[:1, :]))
    horizontal *= valid & np.concatenate((valid[:, :1], valid[:, :-1]), axis=1)
    vertical *= valid & np.concatenate((valid[:1, :], valid[:-1, :]), axis=0)
    return np.maximum(horizontal, vertical)


def equal_edge_count(gradient, count):
    values = gradient.ravel()
    available = np.flatnonzero(values > 0)
    mask = np.zeros_like(values, dtype=bool)
    if len(available) > count:
        available = available[np.argpartition(values[available], -count)[-count:]]
    mask[available] = True
    return mask.reshape(gradient.shape)


def support_recall_coarse(coarse, valid, truth, scale, trange, neighbors, bench):
    if scale <= 0:
        return 0.0
    height, width = coarse.shape
    padded = np.pad(coarse, 1, mode="edge")
    stencil = {(y, x): padded[1 + y:1 + y + height, 1 + x:1 + x + width]
               for y in (-1, 0, 1) for x in (-1, 0, 1)}
    lower = np.empty((2 * height, 2 * width), np.float32)
    upper = np.empty_like(lower)
    for y in (0, 1):
        for x in (0, 1):
            dy, dx = 2 * y - 1, 2 * x - 1
            offsets = ((0, 0), (dy, 0), (0, dx), (dy, dx)) if neighbors == 4 else stencil
            values = [stencil[offset] for offset in offsets]
            lower[y::2, x::2] = np.maximum(np.minimum.reduce(values), 0)
            upper[y::2, x::2] = np.maximum(np.maximum.reduce(values), 0)
    height, width = valid.shape
    lo = bench.resize_depth(lower, width, height)
    hi = bench.resize_depth(upper, width, height)
    x = np.maximum(hi[:, 1:] - lo[:, :-1], hi[:, :-1] - lo[:, 1:])
    y = np.maximum(hi[1:, :] - lo[:-1, :], hi[:-1, :] - lo[1:, :])
    threshold = 0.04 * max(trange, 1e-6) / scale
    possible = np.zeros_like(valid)
    possible[:, 1:] |= valid[:, 1:] & valid[:, :-1] & (x >= threshold)
    possible[1:, :] |= valid[1:, :] & valid[:-1, :] & (y >= threshold)
    return float(bench.dilate2d(possible, 1)[truth].mean() * 100)


def boundary_diagnostics(dataset, frames, report, predictions, bench):
    from collections import defaultdict

    paths = {(clip, path.stem): path for clip, path in frames}
    by_model = defaultdict(lambda: defaultdict(list))
    for row in report["per_frame"]:
        if row["depth_gt_edge_support_pct"] < 1:
            continue
        model, clip, stem = row["candidate"], row["clip"], row["frame"]
        path = paths[(clip, stem)]
        width, height = evaluator._common_eval_shape(path)
        depth = np.load(evaluator.prediction_path(predictions, model, clip, path), allow_pickle=False)
        source = dataset / clip
        kind = json.loads((source / "meta.json").read_text()).get("gt_depth_kind", "disparity")
        ground_truth = bench.load_depth(str(evaluator._find_frame_sidecar(source / "gt_depth", stem)))
        validity = evaluator._load_validity(evaluator._find_frame_sidecar(source / "gt_depth_valid", stem))
        aligned, target, valid, trange, _, scale = bench.prepare_depth_ground_truth(
            bench.resize_depth(depth, width, height), ground_truth, kind, validity)
        edge, truth = bench.depth_ground_truth_edges(aligned, target, valid, trange, threshold_factor=0.04)
        gradient = aligned_gradients(aligned, valid, trange)
        kept = equal_edge_count(gradient, int(truth.sum()))
        recall = float(bench.dilate2d(edge, 1)[truth].mean() * 100)
        metrics = {"aligned_p99": float(np.quantile(gradient[valid], .99)),
                   "equal_count_f1_pct": bench._boundary_f1(kept, truth, tolerance=1), "recall_pct": recall}
        coarse_path = predictions.parent / "coarse" / model / clip / f"{stem}.npy"
        if (predictions.parent / "coarse" / model).is_dir():
            coarse = np.load(coarse_path, allow_pickle=False)
            for neighbors in (4, 9):
                metrics[f"k{neighbors}_coarse_recall_ceiling_pct"] = support_recall_coarse(
                    coarse, valid, truth, scale, trange, neighbors, bench)
        by_model[model][clip].append(metrics)
    return {model: {name: fmean(fmean(row[name] for row in values) for values in clips.values())
                    for name in next(iter(clips.values()))[0]} for model, clips in by_model.items()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run", type=Path, required=True)
    parser.add_argument("--eval-root", type=Path, required=True)
    parser.add_argument("--name", action="append", help="Prediction directory name, repeat for each model")
    args = parser.parse_args()
    import zipdepth_xr_scoring as scorer

    run = args.run.resolve()
    dataset = args.eval_root.resolve()
    predictions = run / "predictions"
    frames = evaluator.read_holdout(dataset)
    candidates = args.name or ["stock_eager", "stock_quad"]
    report = scorer.score(frames, {name: SHAPES for name in candidates}, predictions)
    report["boundary_diagnostics"] = boundary_diagnostics(dataset, frames, report, predictions, scorer.sbsbench)
    report["dataset_sha256"] = evaluator.EVAL_FINGERPRINT
    (run / "ablation-score.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print(json.dumps({name: report[name] for name in ("overall", "boundary_diagnostics")}, indent=2), flush=True)


if __name__ == "__main__":
    main()
