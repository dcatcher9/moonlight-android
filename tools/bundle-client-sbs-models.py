#!/usr/bin/env python3
"""Bundle the ZipDepth Client SBS graphs into one deterministic solid tar.zst file.

The family is one ordinary USTAR stream compressed as a single Zstandard frame.
A 64 MiB window and long-distance matching reuse data across complete graphs.
There is no custom manifest, delta encoding, or cross-model reconstruction format.
"""

from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import tarfile
import tempfile

import zstandard


ZIPDEPTH_ARCHIVE_FILENAME = "client-sbs-zipdepth-models.tar.zst"
COPY_CHUNK_BYTES = 1024 * 1024
ZSTD_LEVEL = 15
ZSTD_WINDOW_LOG = 26

# Tuple order defines the USTAR entry order.
ZIPDEPTH_MODELS = (
    "zipdepth-base-static-672x384-fp16weights.tflite.model",
    "zipdepth-base-static-896x384-fp16weights.tflite.model",
    "zipdepth-base-static-928x384-fp16weights.tflite.model",
)


class ModelBundleError(RuntimeError):
    """Raised when inputs violate the production model-bundle contract."""


def _path_has_apollo_component(path: Path) -> bool:
    return any(part.casefold() == "apollo-3d" for part in path.parts)


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(COPY_CHUNK_BYTES), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _tar_info(entry_name: str, size: int) -> tarfile.TarInfo:
    """Return platform-independent USTAR metadata for a root regular file."""
    info = tarfile.TarInfo(entry_name)
    info.size = size
    info.mtime = 0
    info.mode = 0o644
    info.uid = 0
    info.gid = 0
    info.uname = ""
    info.gname = ""
    info.type = tarfile.REGTYPE
    info.linkname = ""
    return info


def _validate_paths(
    input_directory: Path,
    output_directory: Path,
) -> dict[str, Path]:
    input_directory = input_directory.resolve()
    output_directory = output_directory.resolve()
    if _path_has_apollo_component(input_directory) or _path_has_apollo_component(
        output_directory
    ):
        raise ModelBundleError("Client model files must never use the Apollo-3D tree")
    if not input_directory.is_dir():
        raise ModelBundleError(f"Input model directory does not exist: {input_directory}")
    if output_directory.exists() and not output_directory.is_dir():
        raise ModelBundleError(
            f"Output model archive path is not a directory: {output_directory}"
        )

    model_paths: dict[str, Path] = {}
    for name in ZIPDEPTH_MODELS:
        model_path = (input_directory / name).resolve()
        if _path_has_apollo_component(model_path):
            raise ModelBundleError("Client model files must never use the Apollo-3D tree")
        if not model_path.is_file():
            raise ModelBundleError(f"Missing production Client SBS model: {name}")
        if model_path.stat().st_size <= 0:
            raise ModelBundleError(f"Production Client SBS model is empty: {name}")
        model_paths[name] = model_path
    return model_paths


def _write_archive(archive_path: Path, model_paths: dict[str, Path]) -> None:
    # Stage the USTAR stream so its exact padded size is available before compression.
    with tempfile.TemporaryFile() as tar_stream:
        with tarfile.open(fileobj=tar_stream, mode="w", format=tarfile.USTAR_FORMAT) as archive:
            for name in ZIPDEPTH_MODELS:
                model_path = model_paths[name]
                with model_path.open("rb") as source:
                    archive.addfile(_tar_info(name, model_path.stat().st_size), source)
        size = tar_stream.tell()
        tar_stream.seek(0)
        params = zstandard.ZstdCompressionParameters.from_level(
            ZSTD_LEVEL, source_size=size, window_log=ZSTD_WINDOW_LOG, enable_ldm=True
        )
        with archive_path.open("wb") as output:
            zstandard.ZstdCompressor(compression_params=params).copy_stream(
                tar_stream, output, size=size
            )


def bundle_models(
    input_directory: Path,
    output_directory: Path,
) -> tuple[dict[str, object], ...]:
    """Validate and build the archive, then atomically replace the archive file."""
    model_paths = _validate_paths(input_directory, output_directory)
    output_directory = output_directory.resolve()
    output_directory.mkdir(parents=True, exist_ok=True)

    with tempfile.NamedTemporaryFile(
        prefix=f".{ZIPDEPTH_ARCHIVE_FILENAME}.",
        suffix=".partial",
        dir=output_directory,
        delete=False,
    ) as temporary:
        temporary_path = Path(temporary.name)
    try:
        _write_archive(temporary_path, model_paths)
        os.replace(temporary_path, output_directory / ZIPDEPTH_ARCHIVE_FILENAME)
    finally:
        # A successful replace already moved the file; this removes only a failed partial.
        temporary_path.unlink(missing_ok=True)

    return tuple(
        {
            "filename": name,
            "sha256": _sha256(model_paths[name]),
            "size": model_paths[name].stat().st_size,
        }
        for name in ZIPDEPTH_MODELS
    )


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--input-dir",
        required=True,
        type=Path,
        help="directory containing the three packaged ZipDepth graph files",
    )
    parser.add_argument(
        "--output-dir",
        required=True,
        type=Path,
        help="directory that will receive the solid ZipDepth model-family tar.zst archive",
    )
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    models = bundle_models(args.input_dir, args.output_dir)
    archive_path = args.output_dir / ZIPDEPTH_ARCHIVE_FILENAME
    print(
        f"Wrote {archive_path} ({archive_path.stat().st_size} bytes, "
        f"sha256={_sha256(archive_path)}, {len(models)} complete models, "
        f"solid Zstandard level {ZSTD_LEVEL}, long-distance matching, "
        f"{1 << (ZSTD_WINDOW_LOG - 20)} MiB window limit)"
    )


if __name__ == "__main__":
    main()
