#!/usr/bin/env python3
"""Build a deterministic research training index disjoint from the Client SBS evaluation suite."""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
from io import BytesIO
import json
from pathlib import Path, PurePosixPath
import random
import zipfile

from PIL import Image, ImageOps

from zipdepth_xr_inputs import EVAL_FINGERPRINT, read_holdout


ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "build/zipdepth-xr/data"


def file_sha256(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def rgb_sha256(image):
    return hashlib.sha256(image.convert("RGB").tobytes()).hexdigest()


def holdout_rgb_hashes(frames):
    """Index prepared frames and their losslessly recovered source pixels by image size."""
    variants = {}
    preparation = {}
    for clip, path in frames:
        if clip not in preparation:
            metadata = json.loads((path.parent / "meta.json").read_text(encoding="utf-8"))
            geometry = metadata["preparation_geometry"]
            if geometry["method"] not in ("identity", "center-pad-black-no-resize"):
                raise ValueError(f"Cannot verify source-pixel identity for {clip}")
            preparation[clip] = geometry
        geometry = preparation[clip]
        with Image.open(path) as source:
            rgb = source.convert("RGB")
            variants.setdefault(rgb.size, set()).add(rgb_sha256(rgb))
            if geometry["method"] == "center-pad-black-no-resize":
                size = geometry["source_shape"]
                offset = geometry["content_offset"]
                x, y = offset["x"], offset["y"]
                right, bottom = x + size["width"], y + size["height"]
                if not (0 <= x < right <= rgb.width and 0 <= y < bottom <= rgb.height):
                    raise ValueError(f"Invalid source-pixel rectangle for {clip}")
                content = rgb.crop((x, y, right, bottom))
                variants.setdefault(content.size, set()).add(rgb_sha256(content))
    return variants


def matches_heldout_rgb(encoded, heldout_rgb):
    with Image.open(BytesIO(encoded)) as source:
        # An EXIF orientation can swap the axes. Other sizes cannot match these exact RGB arrays.
        if source.size not in heldout_rgb and source.size[::-1] not in heldout_rgb:
            return False
        image = ImageOps.exif_transpose(source)
        return rgb_sha256(image) in heldout_rgb.get(image.size, ())


def index_data(args):
    args.eval_root = args.eval_root.resolve()
    holdout = read_holdout(args.eval_root)
    heldout_hashes = {file_sha256(path) for _, path in holdout}
    heldout_rgb = holdout_rgb_hashes(holdout)
    heldout_names = {clip.casefold() for clip, _ in holdout}
    source_paths = {"coco2017": args.coco.resolve(), "synthetic": args.synthetic.resolve()}
    archives = {}
    seen = set()
    rows = []
    duplicates = 0
    for dataset, path in source_paths.items():
        if path.is_relative_to(args.eval_root):
            raise ValueError(f"{path} overlaps the evaluation tree")
        print(f"Indexing {dataset}", flush=True)
        archives[dataset] = {"path": str(path), "sha256": file_sha256(path)}
        with zipfile.ZipFile(path) as archive:
            for entry in sorted(archive.infolist(), key=lambda info: info.filename):
                member = PurePosixPath(entry.filename)
                if member.suffix.lower() not in (".jpg", ".jpeg", ".png"):
                    continue
                if member.is_absolute() or ".." in member.parts:
                    raise ValueError(f"Unexpected source path {entry.filename!r}")
                if dataset == "coco2017" and member.parts[0] != "train2017":
                    raise ValueError(f"Unexpected source path {entry.filename!r}")
                if not heldout_names.isdisjoint(part.casefold() for part in member.parts):
                    raise ValueError(f"Training path matches a held-out clip: {entry.filename}")
                encoded = archive.read(entry)
                digest = hashlib.sha256(encoded).hexdigest()
                if digest in heldout_hashes:
                    raise ValueError(f"Training image matches a held-out frame: {entry.filename}")
                if digest in seen:
                    duplicates += 1
                    continue
                if matches_heldout_rgb(encoded, heldout_rgb):
                    raise ValueError(f"Training RGB matches a held-out source frame: {entry.filename}")
                seen.add(digest)
                rows.append({"dataset": dataset, "image": entry.filename,
                             "sha256": digest, "overlay_seed": None})
    if not 100_000 <= len(rows) <= 250_000:
        raise ValueError("Expected 100,000–250,000 unique source images")
    # Original procedural window borders, fine lines and labels simulate streamed desktop UI.
    randomizer = random.Random(args.seed)
    synthetic = [dict(row, overlay_seed=randomizer.randrange(2**31))
                 for row in randomizer.sample(rows, args.desktop_overlays)]
    counts = Counter(row["dataset"] for row in rows)
    report = {"schema": 2, "seed": args.seed, "purpose": "personal/research",
              "evaluation_fingerprint": EVAL_FINGERPRINT, "evaluation_frames": len(holdout),
              "holdout_rgb_variants": sum(len(hashes) for hashes in heldout_rgb.values()),
              "overlap_checks": ["path", "file_sha256", "prepared_rgb", "unpadded_source_rgb"],
              "overlap": 0, "training_duplicates_removed": duplicates,
              "unique_sources": len(rows), "counts": dict(counts),
              "desktop_overlay_samples": len(synthetic), "archives": archives,
              "samples": rows + synthetic}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.output.with_suffix(".partial")
    temporary.write_text(json.dumps(report, sort_keys=True, separators=(",", ":")) + "\n", encoding="utf-8")
    temporary.replace(args.output)
    print(json.dumps({key: value for key, value in report.items() if key != "samples"}, indent=2))
    print(f"SHA-256 {file_sha256(args.output)}  {args.output}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--coco", type=Path, required=True)
    parser.add_argument("--synthetic", type=Path, required=True, help="ZIP of independently sourced synthetic images")
    parser.add_argument("--eval-root", type=Path, required=True)
    parser.add_argument("--output", type=Path, default=DATA / "training-index-disjoint.json")
    parser.add_argument("--desktop-overlays", type=int, default=4096)
    parser.add_argument("--seed", type=int, default=9821)
    args = parser.parse_args()
    args.output = args.output.resolve()
    if not args.output.is_relative_to(DATA):
        parser.error(f"--output must stay under {DATA}")
    index_data(args)
