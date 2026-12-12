#!/usr/bin/env python3
"""Evaluate exported ZipDepth-XR flatbuffers against the pinned Client SBS holdout."""
from __future__ import annotations

import argparse
import hashlib
from importlib.metadata import version
import json
from pathlib import Path
import platform
import runpy

import numpy as np

import zipdepth_xr_inputs as evaluate_models
import zipdepth_xr_reference as reference_checks


ROOT = Path(__file__).resolve().parents[1]
ARTIFACTS = ROOT / "build/zipdepth-xr"
EXPECTED_DATASET = evaluate_models.EVAL_FINGERPRINT
SHAPES = ((672, 384), (896, 384), (928, 384))


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fragment_sdr_input(rgb, width, height, area_axis, bilinear):
    """Simulate the Galaxy XR fragment filter for the pinned landscape SDR holdout."""
    source_height, source_width = rgb.shape[:2]
    if min(source_width / width, source_height / height) < 1.0:
        xs = (np.arange(width, dtype=np.float32) + 0.5) * source_width / width - 0.5
        ys = (np.arange(height, dtype=np.float32) + 0.5) * source_height / height - 0.5
        filtered = bilinear(rgb.astype(np.float32), xs, ys)
    else:
        filtered = area_axis(area_axis(rgb, width, axis=1), height, axis=0)
    return np.rint(filtered).clip(0, 255).astype(np.uint8)


def evaluate(args):
    if args.host_predictions and args.routed_only:
        raise ValueError("Host calibration requires all three fixed buckets, not --routed-only")
    if args.reference_score and args.reference_score.resolve() == (args.output / "quality.json").resolve():
        raise ValueError("Choose a separate output directory for the candidate")
    from ai_edge_litert.interpreter import Interpreter, OpResolverType
    import zipdepth_xr_scoring as scorer

    frames = evaluate_models.frame_paths(args.eval_root.resolve())
    fingerprint = evaluate_models.dataset_fingerprint(frames)
    if len(frames) != 192 or fingerprint != EXPECTED_DATASET:
        raise ValueError("The pinned Client SBS holdout did not verify")
    calibration_path = ROOT / "tools/calibrate-zipdepth-v2-scale.py"
    scoring = {
        "sources": {
            "quality_tool": sha256(Path(__file__)),
            "reference_checks": sha256(Path(reference_checks.__file__)),
            "converted_model_scorer": sha256(Path(scorer.__file__)),
            "client_model_inputs": sha256(Path(evaluate_models.__file__)),
            "apollo_metrics": sha256(Path(scorer.sbsbench.__file__)),
            "v2_calibration": sha256(calibration_path),
        },
        "runtime": {"python": platform.python_version(), "numpy": np.__version__,
                    "pillow": version("Pillow"), "litert": version("ai-edge-litert"), "threads": args.threads},
    }
    reference_score_sha = None
    if args.reference_score:
        reference_bytes = args.reference_score.read_bytes()
        reference = json.loads(reference_bytes)
        reference_checks.validate_reference(reference, fingerprint, scoring, args.input_filter)
        reference_score_sha = hashlib.sha256(reference_bytes).hexdigest()
    if args.host_predictions:
        reference_checks.validate_host_directory(args.host_predictions)

    calibration = runpy.run_path(str(calibration_path))
    prepare_rgb = evaluate_models.client_model_input
    if args.input_filter == "fragment-sdr":
        def prepare_rgb(rgb, width, height):
            return fragment_sdr_input(rgb, width, height, calibration["_axis_area_resize"],
                                      evaluate_models._bilinear_sample)

    args.output.mkdir(parents=True, exist_ok=True)
    predictions_root = args.output / "predictions"

    models = {}
    for width, height in SHAPES:
        path = args.models / args.tier / f"{width}x{height}" / f"{args.tier}-{width}x{height}_fp16weights.tflite"
        packed = path.read_bytes()
        interpreter = Interpreter(model_content=packed, num_threads=args.threads, experimental_op_resolver_type=
                                  OpResolverType.BUILTIN_WITHOUT_DEFAULT_DELEGATES)
        interpreter.allocate_tensors()
        input_tensor, = interpreter.get_input_details()
        output_tensor, = interpreter.get_output_details()
        if (tuple(input_tensor["shape"]), tuple(output_tensor["shape"]),
                input_tensor["dtype"], output_tensor["dtype"]) != (
                    (1, height, width, 3), (1, height, width, 1), np.float32, np.float32):
            raise ValueError(f"Invalid public tensor contract in {path}")
        models[(width, height)] = interpreter, input_tensor["index"], output_tensor["index"], hashlib.sha256(packed).hexdigest()

    routed_name = f"{args.tier}_routed"
    families = {routed_name: SHAPES}
    if not args.routed_only:
        families.update({f"{args.tier}_{width}": ((width, height),) for width, height in SHAPES})
    for frame_number, (clip, path) in enumerate(frames, 1):
        rgb = evaluate_models.load_rgb(path)
        routed = evaluate_models.choose_shape(rgb.shape[1], rgb.shape[0], SHAPES)
        for width, height in ((routed,) if args.routed_only else SHAPES):
            interpreter, source, output, _ = models[(width, height)]
            image = prepare_rgb(rgb, width, height).astype(np.float32) / 255
            interpreter.set_tensor(source, image[None])
            interpreter.invoke()
            depth = interpreter.get_tensor(output)[0, :, :, 0]
            if not np.isfinite(depth).all() or depth.min() < 0 or np.ptp(depth) <= 0:
                raise ValueError(f"Invalid exported depth on {clip}/{path.name} at {width}×{height}")
            if not args.routed_only:
                evaluate_models.save_prediction(predictions_root, f"{args.tier}_{width}", clip, path, depth)
            if (width, height) == routed:
                evaluate_models.save_prediction(predictions_root, routed_name, clip, path, depth)
        if frame_number % 24 == 0:
            print(f"Computed {frame_number}/192 held-out frames", flush=True)

    scored = scorer.score(frames, families, predictions_root)
    checks = reference_checks.quality_checks(scored["overall"][routed_name])
    report = {"dataset_sha256": fingerprint, "input_filter": args.input_filter,
              "scoring": scoring, "reference_score_sha256": reference_score_sha,
              "graphs": {str(width): models[(width, height)][3] for width, height in SHAPES},
              "routed_quality_checks": checks, **scored}
    print(json.dumps({"overall": scored["overall"], "checks": checks}, indent=2), flush=True)

    calibration_passed = True
    if args.host_predictions:
        shipped_floors = calibration["production_floors"]()
        for width, height in SHAPES:
            predictions = predictions_root / f"{args.tier}_{width}"
            shape = (height, width)
            expected = (shape,)
            result = {
                "dataset_sha256": fingerprint,
                "graph_sha256": models[(width, height)][3],
                "input_filter": args.input_filter,
                "shipped_raw_amplitude_floor": shipped_floors[shape],
            }
            try:
                result["adaptive_audit"] = calibration["audit_adaptive"](
                    predictions, args.host_predictions, expected_shapes=expected)
                reference_checks.validate_audit(result["adaptive_audit"], f"{width}x{height}")
                historical = calibration["calibrate"](predictions, args.host_predictions, expected_shapes=expected)
                fitted_floor = historical["groups"][f"{width}x{height}"]["scale"]
                result["host_amplitude_fit"] = historical
                result["fitted_raw_amplitude_floor"] = fitted_floor
                result["adaptive_audit_with_fitted_floor"] = calibration["audit_adaptive"](
                    predictions, args.host_predictions, floors={shape: fitted_floor}, expected_shapes=expected)
                reference_checks.validate_audit(result["adaptive_audit_with_fitted_floor"], f"{width}x{height}")
            except (calibration["CalibrationError"], ValueError) as error:
                result["error"] = str(error)
                calibration_passed = False
                print(f"V2 calibration at {width}×{height} did not pass: {error}", flush=True)
            (args.output / f"v2-calibration-{width}.json").write_text(
                json.dumps(result, indent=2, allow_nan=False) + "\n", encoding="utf-8")
        report["host_manifest_sha256"] = reference_checks.HOST_MANIFEST_SHA256
        report["calibration_passed"] = calibration_passed
    (args.output / "quality.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    return all(checks.values()) and calibration_passed


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--models", required=True, type=Path)
    parser.add_argument("--tier", default="xr_fast", choices=("xr_fast", "xr_balanced"))
    parser.add_argument("--eval-root", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--host-predictions", type=Path)
    parser.add_argument("--reference-score", type=Path, help="Passing stock score with matching evaluation provenance")
    parser.add_argument("--input-filter", choices=("historical-3x3", "fragment-sdr"), default="historical-3x3")
    parser.add_argument("--routed-only", action="store_true")
    parser.add_argument("--threads", type=int, default=2)
    args = parser.parse_args()
    args.output = args.output.resolve()
    if not args.output.is_relative_to(ARTIFACTS):
        parser.error(f"--output must stay under {ARTIFACTS}")
    raise SystemExit(0 if evaluate(args) else 2)
