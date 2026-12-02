#!/usr/bin/env python3
"""Generate a guarded ZipDepth decoder projection candidate for device qualification."""
from __future__ import annotations

import argparse
import importlib.util
import json
import os
from pathlib import Path
import re
import tempfile

import numpy as np


SPEC = importlib.util.spec_from_file_location(
    "zipdepth_gpu_compat", Path(__file__).with_name("rewrite-zipdepth-gpu-compat.py"))
if SPEC is None or SPEC.loader is None:
    raise RuntimeError("Unable to load the shared ZipDepth graph utilities")
COMPAT = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(COMPAT)
schema = COMPAT.schema
RewriteError = COMPAT.ZipDepthRewriteError

MANIFEST = (Path(__file__).resolve().parents[1]
            / "app/src/main/java/com/limelight/utils/ClientSbsModelManifest.java")
PROJECTION_PAIRS = ((111, 113), (117, 118), (122, 123), (127, 128))
CPU_RANGE_NRMSE_LIMIT = 1e-6


def require(condition: bool, reason: str) -> None:
    if not condition:
        raise RewriteError(reason)


def production_pins() -> dict[str, int]:
    fields = re.findall(
        r'ZIPDEPTH_BASE_STATIC_(\d+_\d+)_ASSET\s*=\s*'
        r'"zipdepth-base-static-(\d+)x384-fp16weights\.tflite\.model";\s*'
        r'private static final String ZIPDEPTH_BASE_STATIC_\1_SHA256\s*=\s*"([0-9a-f]{64})";',
        MANIFEST.read_text(encoding="utf-8"))
    pins = {digest: int(width) for _, width, digest in fields}
    require(len(pins) == len(fields) == 3, "Expected three pinned ZipDepth Base graphs")
    return pins


def commute_projection(model, resize_index: int, projection_index: int) -> None:
    """Commute one bias-free 1×1 projection with its private 2× half-pixel resize."""
    require(len(model.subgraphs) == 1, "Expected one subgraph")
    graph = model.subgraphs[0]
    operators, tensors = graph.operators, graph.tensors
    resize, projection = operators[resize_index], operators[projection_index]
    require(COMPAT.builtin_code(model, resize) == schema.BuiltinOperator.RESIZE_BILINEAR
            and resize.builtinOptionsType == schema.BuiltinOptions.ResizeBilinearOptions
            and COMPAT.builtin_code(model, projection) == schema.BuiltinOperator.CONV_2D
            and projection.builtinOptionsType == schema.BuiltinOptions.Conv2DOptions
            and len(resize.inputs) == 2 and len(resize.outputs) == 1
            and len(projection.inputs) == 3 and len(projection.outputs) == 1,
            "Unexpected resize or projection operator")
    image, size = map(int, resize.inputs)
    scratch, = map(int, resize.outputs)
    projected_input, weight, bias = map(int, projection.inputs)
    output, = map(int, projection.outputs)
    require(all(op.outputs is None
                or set(op.outputs).isdisjoint((image, projected_input, weight, bias))
                for op in operators[resize_index + 1:projection_index]),
            "An intervening operator produces a projection input")
    consumers = COMPAT.tensor_consumers(graph)
    require(projected_input == scratch and consumers.get(scratch) == [projection_index]
            and scratch not in graph.inputs and scratch not in graph.outputs
            and int(tensors[scratch].buffer) == 0,
            "Resize output must be a private intermediate")
    require(all(tensors[i].type == schema.TensorType.FLOAT32
                for i in (image, scratch, output, weight, bias)),
            "Projection activations and dequantized weights must be Float32")

    input_shape = tuple(tensors[image].shape)
    output_shape = tuple(tensors[output].shape)
    filter_shape = tuple(tensors[weight].shape)
    require(len(input_shape) == len(output_shape) == len(filter_shape) == 4
            and min(input_shape) > 0 and min(output_shape) > 0,
            "Projection tensors must be static NHWC")
    n, height, width, channels = map(int, input_shape)
    out_channels = int(output_shape[-1])
    require(n == 1 and tuple(tensors[scratch].shape) == (1, height * 2, width * 2, channels)
            and output_shape == (1, height * 2, width * 2, out_channels)
            and np.array_equal(COMPAT.constant_int32(model, tensors[size]), (height * 2, width * 2)),
            "Expected an exact 2× spatial resize without changing the source channels")
    require(not resize.builtinOptions.alignCorners and resize.builtinOptions.halfPixelCenters,
            "Expected half-pixel bilinear sampling")
    _, filter_height, filter_width, group_channels = map(int, filter_shape)
    require(filter_shape[0] == out_channels and (filter_height, filter_width) == (1, 1)
            and group_channels > 0 and channels % group_channels == 0
            and out_channels % (channels // group_channels) == 0,
            "Unexpected shape for the grouped 1×1 weights")

    options = projection.builtinOptions
    bias_values = COMPAT.constant_float32(model, tensors[bias])
    require(options.fusedActivationFunction == schema.ActivationFunctionType.NONE
            and options.strideH == options.strideW == 1
            and options.dilationHFactor == options.dilationWFactor == 1
            and bias_values.shape == (out_channels,) and np.all(bias_values == 0),
            "Projection must have no fused activation and exactly zero bias")
    producers = [(index, op) for index, op in enumerate(operators) if weight in op.outputs]
    require(len(producers) == 1 and consumers.get(weight) == [projection_index],
            "Expected a private dequantized weight tensor")
    producer_index, producer = producers[0]
    require(producer_index < resize_index and len(producer.inputs) == 1
            and COMPAT.builtin_code(model, producer) == schema.BuiltinOperator.DEQUANTIZE,
            "FP16 weights must be dequantized before the projection")
    storage = tensors[int(producer.inputs[0])]
    require(storage.type == schema.TensorType.FLOAT16 and tuple(storage.shape) == filter_shape,
            "Expected the matching FP16 weight storage")
    require(image in graph.inputs or any(image in op.outputs for op in operators[:resize_index]),
            "Projection input is not defined before the resize")

    shape = [1, height, width, out_channels]
    tensors[scratch].shape = shape
    if tensors[scratch].shapeSignature is not None:
        tensors[scratch].shapeSignature = shape
    projection.inputs, projection.outputs = [image, weight, bias], [scratch]
    resize.inputs, resize.outputs = [scratch, size], [output]
    operators[resize_index], operators[projection_index] = projection, resize


def generate(source: bytes, expected_hash: str, final_only: bool) -> tuple[bytes, int]:
    digest = COMPAT.sha256_bytes(source)
    require(digest == expected_hash.lower(), "Source SHA-256 mismatch")
    pins = production_pins()
    require(digest in pins, "Source is not a pinned production ZipDepth graph")
    require(source[4:8] == b"TFL3", "Source is not a TFLite FlatBuffer")
    model = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(source, 0))
    require(len(model.subgraphs) == 1, "Expected one subgraph")
    graph = model.subgraphs[0]
    require(len(graph.operators) == 163 and len(graph.inputs) == len(graph.outputs) == 1,
            "Unexpected production graph operator or tensor count")
    width = pins[digest]
    for index, channels in ((graph.inputs[0], 3), (graph.outputs[0], 1)):
        public = graph.tensors[int(index)]
        require(tuple(public.shape) == (1, 384, width, channels)
                and public.type == schema.TensorType.FLOAT32,
                "Unexpected production Float32 public shapes")
    before = COMPAT.public_contract(model)
    pairs = PROJECTION_PAIRS[-1:] if final_only else PROJECTION_PAIRS
    for resize_index, projection_index in pairs:
        commute_projection(model, resize_index, projection_index)
    candidate = COMPAT.serialize_model(model)
    after = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(candidate, 0))
    require(COMPAT.public_contract(after) == before
            and len(after.subgraphs[0].operators) == 163,
            "Candidate changed the public tensor contract or operator count")
    return candidate, width


def validation_inputs(width: int, rgb_paths: list[Path]) -> list[np.ndarray]:
    shape = (1, 384, width, 3)
    inputs = [np.random.default_rng(5938 + width).random(shape, dtype=np.float32)]
    edges = np.zeros(shape, dtype=np.float32)
    edges[:, :, :width // 2, 0] = 1
    edges[:, ::2, :, 1] = 1
    edges[:, :, ::3, 2] = 1
    inputs.append(edges)
    for path in rgb_paths:
        require(path.stat().st_size == 384 * width * 3 * 4,
                "--input-rgb must be one exact-size little-endian Float32 NHWC tensor")
        tensor = np.fromfile(path, dtype="<f4").reshape(shape)
        require(np.isfinite(tensor).all() and tensor.min() >= 0 and tensor.max() <= 1,
                "--input-rgb must contain finite RGB values in [0,1]")
        inputs.append(tensor)
    return inputs


def validate_cpu(source: bytes, candidate: bytes, inputs: list[np.ndarray]) -> list[float]:
    runners = []
    for data in (source, candidate):
        runner = COMPAT.Interpreter(
            model_content=data, num_threads=1,
            experimental_op_resolver_type=COMPAT.OpResolverType.BUILTIN_WITHOUT_DEFAULT_DELEGATES)
        runner.allocate_tensors()
        runners.append((runner, int(runner.get_input_details()[0]["index"]),
                        int(runner.get_output_details()[0]["index"])))
    errors = []
    for tensor in inputs:
        outputs = []
        for runner, input_index, output_index in runners:
            runner.set_tensor(input_index, tensor)
            runner.invoke()
            outputs.append(runner.get_tensor(output_index))
        reference, output = outputs
        require(output.shape == reference.shape and output.dtype == reference.dtype == np.float32
                and np.isfinite(reference).all() and np.isfinite(output).all()
                and output.min() >= 0 and np.ptp(output) > 0 and np.ptp(reference) > 0,
                "CPU validation requires complete finite, non-flat depth")
        delta = output.astype(np.float64) - reference
        error = float(np.sqrt(np.mean(delta ** 2)) / np.ptp(reference))
        require(error <= CPU_RANGE_NRMSE_LIMIT, f"CPU range-normalized RMSE too high: {error:.9g}")
        errors.append(error)
    return errors


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rewrite", choices=["commute-decoder-proj-low"],
                        default="commute-decoder-proj-low")
    parser.add_argument("--final-only", action="store_true")
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--expected-source-sha256", required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--input-rgb", type=Path, action="append", default=[])
    parser.add_argument("--force", action="store_true")
    args = parser.parse_args()
    source, output = COMPAT.validate_paths(args.source, args.output)
    require(not output.exists() or args.force, "Output exists; use --force to replace after validation")
    source_bytes = source.read_bytes()
    data, width = generate(source_bytes, args.expected_source_sha256, args.final_only)
    inputs = validation_inputs(width, args.input_rgb)
    errors = validate_cpu(source_bytes, data, inputs)
    output.parent.mkdir(parents=True, exist_ok=True)
    descriptor, name = tempfile.mkstemp(prefix=f".{output.name}.", suffix=".tmp", dir=output.parent)
    temporary = Path(name)
    try:
        with os.fdopen(descriptor, "wb") as stream:
            stream.write(data)
        if args.force:
            os.replace(temporary, output)
        else:
            os.link(temporary, output)
    finally:
        temporary.unlink(missing_ok=True)
    print(json.dumps({
        "rewrite": args.rewrite, "source_sha256": args.expected_source_sha256.lower(),
        "candidate_sha256": COMPAT.sha256_bytes(data), "output": str(output),
        "shape": [1, 384, width, 1], "operators": 163,
        "changed_projection_pairs": 1 if args.final_only else len(PROJECTION_PAIRS),
        "cpu_range_nrmse": errors, "device_qualified": False,
    }), flush=True)


if __name__ == "__main__":
    main()
