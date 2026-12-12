#!/usr/bin/env python3
"""Check Galaxy XR FP16 depth snapshots against the same flatbuffer on CPU."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import runpy
from statistics import fmean, median

import numpy as np


ROOT = Path(__file__).resolve().parents[1]
WIDTHS = (672, 896, 928)
MAX_WALL_MS = {"xr_fast": (4.8, 6.0, 6.3), "xr_balanced": (5.5, 6.8, 7.1)}


def read_measurements(directory, require_device_verification):
    before = directory / "device-before.json"
    after = directory / "device-after.json"
    if require_device_verification and not before.exists():
        raise ValueError(f"Missing device verification for {directory}")
    if before.exists() and (not after.exists() or before.read_bytes() != after.read_bytes()):
        raise ValueError(f"Device teardown did not verify for {directory}")
    return json.loads((directory / "results.json").read_text(encoding="utf-8"))


def verified_apk(directory):
    record = json.loads((directory / "device-before.json").read_text(encoding="utf-8"))
    apk = record["apk_sha256"]
    if len(bytes.fromhex(apk)) != hashlib.sha256().digest_size or not record["persistent_hashes"]:
        raise ValueError(f"Incomplete headset APK or app data evidence in {directory}")
    return apk


def measured_input(directory, case, width, legacy_path, qualify=False):
    manifest = directory / "inputs.json"
    if not manifest.exists():
        if qualify:
            raise ValueError(f"Missing archived model input in {directory}")
        packed = legacy_path.read_bytes()
        return packed, hashlib.sha256(packed).hexdigest()
    record = json.loads(manifest.read_text(encoding="utf-8"))[str(width)]
    fixture = directory / record["filename"]
    if record["case"] != case or fixture.parent != directory:
        raise ValueError(f"Measured input did not verify for {case} at {width}×384")
    packed = fixture.read_bytes()
    digest = hashlib.sha256(packed).hexdigest()
    if digest != record["sha256"]:
        raise ValueError(f"Measured input did not verify for {case} at {width}×384")
    if qualify:
        if case == "natural":
            expected = legacy_path.read_bytes()
        else:
            lines = np.zeros((1, 384, width, 3), dtype="<f4")
            lines[:, :, ::41, 0] = 1
            lines[:, ::29, :, 1] = 1
            lines[:, :, width // 3:width // 2, 2] = 1
            expected = lines.tobytes()
        if packed != expected or len(packed) != width * 384 * 3 * 4:
            raise ValueError(f"Archived input differs from the {case} fixture at {width}×384")
    return packed, digest


def verify_legs(observations, graph, input_sha256, count):
    if len(observations) != count or any(
        row.get("sha256") != graph or row.get("input_sha256") != input_sha256
        or type(row.get("warmups")) is not int or row["warmups"] < 12
        or type(row.get("runs")) is not int or row["runs"] < 50
        or row.get("nan_prefill_verified") is not True
        or row.get("thermal") != [0, 0] or not 0 < row["wall_ms"] <= row["output_ready_ms"] < np.inf
        or not 0 < row["nodes"] == row["delegated"] or row["partitions"] != 1
        for row in observations
    ):
        raise ValueError("Expected verified graph, fixture, 12 warmups and 50 timed samples per leg")


def verify_latency(width, tier, limit, graph, results, profiles, stock_graph, input_sha256):
    bucket = results[str(width)]
    stock = bucket["stock"]
    candidate = bucket[tier]
    profile = profiles[str(width)][tier]
    verify_legs(stock, stock_graph, input_sha256, 2)
    verify_legs(candidate, graph, input_sha256, 2)
    if len({(row["warmups"], row["runs"]) for row in stock + candidate}) != 1:
        raise ValueError(f"Unmatched benchmark sample counts at {width}×384")
    if (profile["sha256"] != graph or profile["nodes"] != candidate[0]["nodes"]
            or profile["nodes"] != profile["delegated"] or profile["partitions"] != 1
            or profile["winograd_convolutions"] != 4):
        raise ValueError(f"Expected one OpenCL partition and four Winograd convolutions at {width}×384")
    wall = median(row["wall_ms"] for row in candidate)
    return {"sha256": graph, "wall_ms": wall, "wall_limit_ms": limit,
            "output_ready_ms": median(row["output_ready_ms"] for row in candidate),
            "winograd_convolutions": profile["winograd_convolutions"], "pass": wall <= limit}


def verify_snapshot_evidence(directory, observations, snapshots):
    if not (directory / "inputs.json").is_file():
        raise ValueError(f"Missing archived model input in {directory}")
    expected = {row.get("snapshot"): row for row in observations}
    if len(expected) != len(observations) or set(expected) != {path.name for path in snapshots}:
        raise ValueError(f"Unmatched measured output snapshots in {directory}")
    for path in snapshots:
        observation = expected[path.name]
        if (observation.get("nan_prefill_verified") is not True
                or hashlib.sha256(path.read_bytes()).hexdigest() != observation.get("snapshot_sha256")):
            raise ValueError(f"Snapshot did not verify a complete write after NaN prefill: {path}")


def verify(args):
    from ai_edge_litert.interpreter import Interpreter, OpResolverType

    calibrate = runpy.run_path(str(ROOT / "tools/calibrate-zipdepth-v2-scale.py"))
    floors = calibrate["production_floors"]()
    collapse = calibrate["production_collapse_floor"]()
    natural_legs = read_measurements(args.natural, args.qualify)
    thin_legs = read_measurements(args.thin_lines, args.qualify)
    apk = None
    if args.qualify:
        from zipdepth_xr_reference import stock_graphs

        stock = stock_graphs()
        apk = verified_apk(args.natural)
        if apk != verified_apk(args.thin_lines):
            raise ValueError("Natural and thin-line evidence used different client APKs")
        profiles = json.loads((args.natural / "profiles.json").read_text(encoding="utf-8"))
    latency = {}
    rows = []
    for width, limit in zip(WIDTHS, MAX_WALL_MS[args.tier]):
        model = args.models / args.tier / f"{width}x384" / f"{args.tier}-{width}x384_fp16weights.tflite"
        data = model.read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        runner = Interpreter(model_content=data, num_threads=1, experimental_op_resolver_type=
                             OpResolverType.BUILTIN_WITHOUT_DEFAULT_DELEGATES)
        runner.allocate_tensors()
        input_tensor, = runner.get_input_details()
        output_tensor, = runner.get_output_details()
        cases = (
            ("natural", args.natural, natural_legs, args.fixtures / f"zip-ab-real-{width}x384.f32le"),
            ("thin_lines", args.thin_lines, thin_legs, args.thin_lines / f"thin-lines-{width}x384.f32le"),
        )
        for case, directory, legs, legacy_fixture in cases:
            observations = legs[str(width)][args.tier]
            if not observations or not all(
                row["sha256"] == digest and 0 < row["nodes"] == row["delegated"] and row["partitions"] == 1
                for row in observations
            ):
                raise ValueError(f"Unverified graph identity or OpenCL partition for {case} at {width}×384")
            packed, input_sha256 = measured_input(directory, case, width, legacy_fixture, args.qualify)
            if args.qualify:
                if case == "natural":
                    latency[str(width)] = verify_latency(
                        width, args.tier, limit, digest, natural_legs, profiles, stock[str(width)], input_sha256)
                    verify_snapshot_evidence(directory, legs[str(width)]["stock"],
                                             list(directory.glob(f"{width}-*-stock-depth.f32le")))
                else:
                    verify_legs(observations, digest, input_sha256, 1)
            image = np.frombuffer(packed, dtype="<f4").reshape(1, 384, width, 3)
            runner.set_tensor(input_tensor["index"], image)
            runner.invoke()
            cpu = runner.get_tensor(output_tensor["index"])[0, :, :, 0]
            if not np.isfinite(cpu).all() or cpu.min() < 0 or np.ptp(cpu) <= 0:
                raise ValueError(f"Invalid CPU reference for {case} at {width}×384")
            snapshots = sorted(directory.glob(f"{width}-*-{args.tier}-depth.f32le"))
            if len(snapshots) != len(observations):
                raise ValueError(f"Missing depth snapshots for {case} at {width}×384")
            if args.qualify:
                verify_snapshot_evidence(directory, observations, snapshots)
            for path in snapshots:
                gpu = np.fromfile(path, dtype="<f4").reshape(384, width)
                if not np.isfinite(gpu).all() or gpu.min() < 0:
                    raise ValueError(f"Incomplete or invalid device depth in {path}")
                delta = gpu.astype(np.float64) - cpu
                error = float(np.sqrt(np.mean(delta ** 2)) / np.ptp(cpu))
                raw = calibrate["raw_geometry_statistics"](gpu, floors[(384, width)], collapse)
                rows.append({"case": case, "width": width, "sha256": digest,
                             "input_sha256": input_sha256,
                             "snapshot_sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
                             "range_nrmse": error, "v2_raw_usable": raw["geometry_usable"]})
    mean = fmean(row["range_nrmse"] for row in rows)
    passed = mean <= 0.005 and all(row["v2_raw_usable"] for row in rows)
    passed = passed and all(bucket["pass"] for bucket in latency.values())
    report = {"mean_range_nrmse": mean, "pass": passed, "qualified": args.qualify and passed,
              "apk_sha256": apk, "latency": latency, "observations": rows}
    print(json.dumps(report, indent=2), flush=True)
    return passed


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--models", type=Path, required=True)
    parser.add_argument("--natural", type=Path, required=True, help="Galaxy XR natural-input run directory")
    parser.add_argument("--thin-lines", type=Path, required=True, help="Galaxy XR thin-line run directory")
    parser.add_argument("--fixtures", type=Path, required=True)
    parser.add_argument("--tier", choices=("xr_fast", "xr_balanced"), required=True)
    parser.add_argument("--qualify", action="store_true",
                        help="Require archived NaN-prefill evidence and profiled Galaxy XR latency gates")
    raise SystemExit(0 if verify(parser.parse_args()) else 2)
