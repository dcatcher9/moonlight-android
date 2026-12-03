#!/usr/bin/env python3
"""Apply the two qualified ZipDepth graph rewrites."""
from __future__ import annotations

import argparse
from copy import deepcopy
import importlib.util
import json
import os
from pathlib import Path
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

# These graphs have the original decoder order. The runtime manifest pins the rewritten output.
PROJECTION_INPUTS = {
    "6296d5c2e4f857fd551d854ebf4dd2ab2462c0d7372d526bf0a7463718b8b6d1": 672,
    "31467ab0cd187b74c65b3b20f4850973309d120519b587610e3dd3e27b72df4a": 896,
    "169d5e8802bea9aac839df6acb4a8dd8e92a53728ea6f4e39a4baca453fd34cc": 928,
}
PROJECTION_PAIRS = ((111, 113), (117, 118), (122, 123), (127, 128))
SECOND_PASS_INPUTS = {
    "85d5506edb7cb377b098e85a244567d8af7d68089bc4ca808e2fbd0a56a8db9d": 672,
    "65a3fba7df01fc47e4a14e7df1a4ea2197c5a8ee8d23f1e177079b738b87ce0b": 896,
    "71cee03ca1ad7c706919c4663e41b16847403d7a40483776fc071810afe9d563": 928,
}
CPU_RANGE_NRMSE_LIMIT = 1e-6


def require(condition: bool, reason: str) -> None:
    if not condition:
        raise RewriteError(reason)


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
    require(digest in PROJECTION_INPUTS, "Source is not a pinned pre-projection ZipDepth graph")
    require(source[4:8] == b"TFL3", "Source is not a TFLite FlatBuffer")
    model = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(source, 0))
    require(len(model.subgraphs) == 1, "Expected one subgraph")
    graph = model.subgraphs[0]
    require(len(graph.operators) == 163 and len(graph.inputs) == len(graph.outputs) == 1,
            "Unexpected production graph operator or tensor count")
    width = PROJECTION_INPUTS[digest]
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


def append_constant(model, graph, name: str, values: np.ndarray, tensor_type: int) -> int:
    buffer = schema.BufferT()
    buffer.data = np.frombuffer(values.tobytes(), dtype=np.uint8).copy()
    tensor = schema.TensorT()
    tensor.name = name
    tensor.shape = list(values.shape)
    tensor.type = tensor_type
    tensor.buffer = len(model.buffers)
    model.buffers.append(buffer)
    graph.tensors.append(tensor)
    return len(graph.tensors) - 1


def split_mask(model, graph, dequantize_index: int, conv_index: int,
               first_slice_index: int) -> None:
    """Replace the private mask convolution and slices with four nine-channel convolutions."""
    operators = graph.operators
    slice_indices = range(first_slice_index, first_slice_index + 4)
    conv = operators[conv_index]
    image, weights, bias = map(int, conv.inputs)
    mask, = map(int, conv.outputs)
    dequantize = operators[dequantize_index]
    storage = graph.tensors[int(dequantize.inputs[0])]
    require(COMPAT.builtin_code(model, conv) == schema.BuiltinOperator.CONV_2D
            and int(dequantize.outputs[0]) == weights
            and storage.type == schema.TensorType.FLOAT16
            and tuple(storage.shape) == (36, 1, 1, 8),
            "Unexpected packed convex mask convolution")
    consumers = COMPAT.tensor_consumers(graph)
    require(weights not in graph.outputs and consumers.get(weights) == [conv_index]
            and mask not in graph.outputs and consumers.get(mask) == list(slice_indices),
            "Expected private convex mask weights and output")
    packed = np.frombuffer(bytes(model.buffers[storage.buffer].data), dtype="<f2")
    packed = packed.reshape(36, 1, 1, 8)
    biases = COMPAT.constant_float32(model, graph.tensors[bias])
    new_dequantizes, new_convs = [], []
    for group, slice_index in enumerate(slice_indices):
        channel_slice = operators[slice_index]
        require(COMPAT.builtin_code(model, channel_slice) == schema.BuiltinOperator.SLICE
                and int(channel_slice.inputs[0]) == mask
                and np.array_equal(COMPAT.constant_int32(
                    model, graph.tensors[int(channel_slice.inputs[1])]), [0, 0, 0, group * 9]),
                "Unexpected convex mask slice")
        channels = slice(group * 9, (group + 1) * 9)
        name = f"convex_mask_group_{group}"
        storage_index = append_constant(model, graph, name + "_fp16", packed[channels],
                                        schema.TensorType.FLOAT16)
        unpacked = deepcopy(graph.tensors[weights])
        unpacked.name = name + "_weights"
        unpacked.shape = [9, 1, 1, 8]
        unpacked.shapeSignature = None
        unpacked_index = len(graph.tensors)
        graph.tensors.append(unpacked)
        unpack = deepcopy(dequantize)
        unpack.inputs, unpack.outputs = [storage_index], [unpacked_index]
        new_dequantizes.append(unpack)
        bias_index = append_constant(model, graph, name + "_bias", biases[channels],
                                     schema.TensorType.FLOAT32)
        projection = deepcopy(conv)
        projection.inputs = [image, unpacked_index, bias_index]
        projection.outputs = list(channel_slice.outputs)
        new_convs.append(projection)
    replacements = {dequantize_index: new_dequantizes, conv_index: new_convs}
    graph.operators = [op for index, original in enumerate(operators)
                       if index not in slice_indices
                       for op in replacements.get(index, [original])]


def generate_second_pass(source: bytes, expected_hash: str) -> tuple[bytes, int]:
    digest = COMPAT.sha256_bytes(source)
    require(digest == expected_hash.lower(), "Source SHA-256 mismatch")
    require(digest in SECOND_PASS_INPUTS, "Source is not a pinned four-projection ZipDepth graph")
    model = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(source, 0))
    graph, = model.subgraphs
    require(len(graph.operators) == 163, "Unexpected four-projection operator count")
    before = COMPAT.public_contract(model)
    split_mask(model, graph, dequantize_index=38, conv_index=138, first_slice_index=141)
    candidate = COMPAT.serialize_model(model)
    after = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(candidate, 0))
    require(COMPAT.public_contract(after) == before and len(after.subgraphs[0].operators) == 165,
            "Candidate changed the public tensor contract or has an unexpected operator count")
    return candidate, SECOND_PASS_INPUTS[digest]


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
    parser.add_argument("--rewrite", choices=("commute-decoder-proj-low", "split-mask"),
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
    if args.rewrite == "commute-decoder-proj-low":
        data, width = generate(source_bytes, args.expected_source_sha256, args.final_only)
    else:
        require(not args.final_only, "--final-only requires the projection rewrite")
        data, width = generate_second_pass(source_bytes, args.expected_source_sha256)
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
    graph, = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(data, 0)).subgraphs
    report = {
        "rewrite": args.rewrite, "source_sha256": args.expected_source_sha256.lower(),
        "candidate_sha256": COMPAT.sha256_bytes(data), "output": str(output),
        "shape": [1, 384, width, 1], "operators": len(graph.operators),
        "cpu_range_nrmse": errors, "device_qualified": False,
    }
    if args.rewrite == "commute-decoder-proj-low":
        report["changed_projection_pairs"] = 1 if args.final_only else len(PROJECTION_PAIRS)
    print(json.dumps(report), flush=True)


if __name__ == "__main__":
    main()
