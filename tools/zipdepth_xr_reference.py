"""Identities and qualification checks shared by the ZipDepth-XR research tools."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path, PureWindowsPath
import re


MANIFEST = (Path(__file__).resolve().parents[1]
            / "app/src/main/java/com/limelight/utils/ClientSbsModelManifest.java")

# Portable digest of the stock host_hybrid_fused audit. The keys are clip/filename,
# and each value is [byte count, SHA-256]. No drive names or absolute paths are hashed.
HOST_MANIFEST_SHA256 = "4a318f5cd7257adbddcdaef261c21918d347276d8008dcb93387e1f10eed86cf"


def stock_graphs() -> dict[str, str]:
    """Read the graph identities from the app's production manifest."""
    source = MANIFEST.read_text(encoding="utf-8")
    matches = re.findall(
        r'(ZIPDEPTH_BASE_STATIC_\d+_\d+)_ASSET\s*=\s*"zipdepth-base-static-(\d+)x384-fp16weights\.tflite\.model";',
        source)
    hashes = dict(re.findall(r'(ZIPDEPTH_BASE_STATIC_\d+_\d+)_SHA256\s*=\s*"([0-9a-f]{64})";', source))
    if len(matches) != 3 or {width for _, width in matches} != {"672", "896", "928"}:
        raise ValueError("Could not identify the three shipped ZipDepth graphs")
    return {width: hashes[name] for name, width in matches}


def quality_checks(summary):
    return {
        "polarity": summary["frames"] == summary["polarity_pass_frames"] == 192,
        "nrmse": 0 <= summary["macro_clip_affine_nrmse_pct"] <= 16.5,
        "qualified_edges": (summary["edge_f1_qualified_frames"] == 129
                            and 42 <= summary["macro_clip_edge_f1_qualified"] <= 100),
        "spearman": 82 <= summary["macro_clip_spearman_pct"] <= 100,
        "ordinal": 85.8 <= summary["macro_clip_ordinal_accuracy_pct"] <= 100,
    }


def validate_reference(reference, fingerprint, scoring, input_filter):
    if (reference.get("dataset_sha256") != fingerprint or reference.get("scoring") != scoring
            or reference.get("input_filter") != input_filter or reference.get("graphs") != stock_graphs()):
        raise ValueError("Reference must use the shipped graphs and the same holdout, filter and scoring code")
    routed = [value for key, value in reference["overall"].items() if key.endswith("_routed")]
    if len(routed) != 1:
        raise ValueError("Expected exactly one routed stock result")
    checks = quality_checks(routed[0])
    if (not all(checks.values()) or reference.get("routed_quality_checks") != checks
            or reference.get("calibration_passed", True) is not True):
        raise ValueError("The stock reference did not pass all routed quality checks")


def check_host_manifest(files):
    digest = hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest()
    if len(files) != 192 or digest != HOST_MANIFEST_SHA256:
        raise ValueError("Host predictions differ from the pinned stock calibration")


def validate_host_directory(directory):
    files = {}
    for path in directory.glob("*/frame_*.npy"):
        with path.open("rb") as stream:
            files[path.relative_to(directory).as_posix()] = (
                path.stat().st_size, hashlib.file_digest(stream, "sha256").hexdigest())
    check_host_manifest(files)


def validate_audit(audit, shape):
    rows = [row for row in audit["prediction_files"] if row["producer"] == "host"]
    if len(rows) != 192 or audit["frames"] != 192:
        raise ValueError("Incomplete calibration audit")
    check_host_manifest({f'{row["clip"]}/{PureWindowsPath(row["path"]).name}': (row["bytes"], row["sha256"])
                         for row in rows})
    group = audit["groups"][shape]
    for producer in ("zipdepth", "host_native"):
        if group[producer]["usable_frames"] != 192:
            raise ValueError(f"Unusable {producer} depth in {shape} calibration")
