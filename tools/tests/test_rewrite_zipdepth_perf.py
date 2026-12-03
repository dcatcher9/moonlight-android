"""Exercise the qualified ZipDepth rewrites on small TFLite graphs."""
from __future__ import annotations

import importlib.util
from pathlib import Path
import unittest

import numpy as np

SCRIPT = Path(__file__).resolve().parents[1] / "rewrite-zipdepth-perf.py"
SPEC = importlib.util.spec_from_file_location("zipdepth_perf", SCRIPT)
TOOL = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(TOOL)
S = TOOL.schema


def fixture():
    model = S.ModelT()
    model.version = 3
    model.operatorCodes = []
    for code in (S.BuiltinOperator.DEQUANTIZE, S.BuiltinOperator.RESIZE_BILINEAR,
                 S.BuiltinOperator.CONV_2D):
        entry = S.OperatorCodeT()
        entry.builtinCode = entry.deprecatedBuiltinCode = code
        entry.version = 1
        model.operatorCodes.append(entry)
    model.buffers = [S.BufferT()]
    for values in (np.array([4, 6], dtype="<i4"),
                   np.array([.25, .5, .75, .125], dtype="<f2").reshape(2, 1, 1, 2),
                   np.zeros(2, dtype="<f4")):
        buffer = S.BufferT()
        buffer.data = np.frombuffer(values.tobytes(), dtype=np.uint8).copy()
        model.buffers.append(buffer)

    graph = S.SubGraphT()
    graph.tensors = []
    for name, shape, dtype, buffer in (
            ("input", [1, 2, 3, 4], S.TensorType.FLOAT32, 0),
            ("output-size", [2], S.TensorType.INT32, 1),
            ("packed-weights", [2, 1, 1, 2], S.TensorType.FLOAT16, 2),
            ("weights", [2, 1, 1, 2], S.TensorType.FLOAT32, 0),
            ("bias", [2], S.TensorType.FLOAT32, 3),
            ("resize", [1, 4, 6, 4], S.TensorType.FLOAT32, 0),
            ("output", [1, 4, 6, 2], S.TensorType.FLOAT32, 0)):
        tensor = S.TensorT()
        tensor.name = name
        tensor.shape = tensor.shapeSignature = shape
        tensor.type, tensor.buffer = dtype, buffer
        graph.tensors.append(tensor)
    dequant = S.OperatorT()
    dequant.opcodeIndex = 0
    dequant.inputs, dequant.outputs = [2], [3]
    resize = S.OperatorT()
    resize.opcodeIndex = 1
    resize.inputs, resize.outputs = [0, 1], [5]
    resize.builtinOptionsType = S.BuiltinOptions.ResizeBilinearOptions
    resize.builtinOptions = S.ResizeBilinearOptionsT()
    resize.builtinOptions.halfPixelCenters = True
    conv = S.OperatorT()
    conv.opcodeIndex = 2
    conv.inputs, conv.outputs = [5, 3, 4], [6]
    conv.builtinOptionsType = S.BuiltinOptions.Conv2DOptions
    conv.builtinOptions = S.Conv2DOptionsT()
    conv.builtinOptions.strideH = conv.builtinOptions.strideW = 1
    graph.operators, graph.inputs, graph.outputs = [dequant, resize, conv], [0], [6]
    model.subgraphs = [graph]
    return model


class RewriteZipDepthProjectionTest(unittest.TestCase):
    def test_commutes_grouped_projection_and_preserves_public_contract(self):
        model = fixture()
        before = TOOL.COMPAT.serialize_model(model)
        contract = TOOL.COMPAT.public_contract(model)
        constants = [bytes(b.data) for b in model.buffers[1:]]
        TOOL.commute_projection(model, 1, 2)
        graph = model.subgraphs[0]
        self.assertEqual([1, 2, 3, 2], list(graph.tensors[5].shape))
        self.assertEqual([1, 2, 3, 2], list(graph.tensors[5].shapeSignature))
        self.assertEqual([0, 3, 4], list(graph.operators[1].inputs))
        self.assertEqual([5, 1], list(graph.operators[2].inputs))
        self.assertEqual(contract, TOOL.COMPAT.public_contract(model))
        self.assertEqual(constants, [bytes(b.data) for b in model.buffers[1:]])
        after = TOOL.COMPAT.serialize_model(model)
        values = np.arange(24, dtype=np.float32).reshape(1, 2, 3, 4) / 23
        errors = TOOL.validate_cpu(before, after, [values, np.flip(values, axis=2).copy()])
        self.assertLessEqual(max(errors), TOOL.CPU_RANGE_NRMSE_LIMIT)

    def test_rejects_shared_resize_output(self):
        model = fixture()
        model.subgraphs[0].outputs.append(5)
        with self.assertRaisesRegex(TOOL.RewriteError, "private intermediate"):
            TOOL.commute_projection(model, 1, 2)

    def test_rejects_crossing_an_intervening_projection_input_producer(self):
        model = fixture()
        intervening = S.OperatorT()
        intervening.outputs = [4]
        model.subgraphs[0].operators.insert(2, intervening)
        with self.assertRaisesRegex(TOOL.RewriteError, "intervening operator"):
            TOOL.commute_projection(model, 1, 3)

    def test_rejects_wrong_resize_geometry_and_nonlinear_projection(self):
        model = fixture()
        model.buffers[1].data = np.array([4, 5], dtype="<i4").view(np.uint8)
        with self.assertRaisesRegex(TOOL.RewriteError, "exact 2× spatial resize"):
            TOOL.commute_projection(model, 1, 2)
        model = fixture()
        model.subgraphs[0].operators[1].builtinOptions.halfPixelCenters = False
        with self.assertRaisesRegex(TOOL.RewriteError, "half-pixel"):
            TOOL.commute_projection(model, 1, 2)
        model = fixture()
        model.subgraphs[0].operators[2].builtinOptions.fusedActivationFunction = (
            S.ActivationFunctionType.RELU)
        with self.assertRaisesRegex(TOOL.RewriteError, "no fused activation"):
            TOOL.commute_projection(model, 1, 2)

    def test_rejects_nonzero_bias(self):
        model = fixture()
        model.buffers[3].data = np.array([.25, 0], dtype="<f4").view(np.uint8)
        with self.assertRaisesRegex(TOOL.RewriteError, "zero bias"):
            TOOL.commute_projection(model, 1, 2)

    def test_release_generator_rejects_unpinned_input(self):
        source = TOOL.COMPAT.serialize_model(fixture())
        with self.assertRaisesRegex(TOOL.RewriteError, "SHA-256 mismatch"):
            TOOL.generate(source, "0" * 64, final_only=False)
        with self.assertRaisesRegex(TOOL.RewriteError, "pinned pre-projection"):
            TOOL.generate(source, TOOL.COMPAT.sha256_bytes(source), final_only=False)


def mask_fixture():
    model = S.ModelT()
    model.version = 3
    model.operatorCodes = []
    for code in (S.BuiltinOperator.DEQUANTIZE, S.BuiltinOperator.CONV_2D,
                 S.BuiltinOperator.SLICE):
        entry = S.OperatorCodeT()
        entry.builtinCode = entry.deprecatedBuiltinCode = code
        entry.version = 1
        model.operatorCodes.append(entry)
    model.buffers = [S.BufferT()]
    graph = S.SubGraphT()
    graph.tensors = []
    graph.operators = []
    graph.outputs = []
    model.subgraphs = [graph]

    def tensor(name, shape, dtype=S.TensorType.FLOAT32, data=None):
        value = S.TensorT()
        value.name = name
        value.shape = shape
        value.type = dtype
        if data is not None:
            buffer = S.BufferT()
            buffer.data = np.frombuffer(data.tobytes(), dtype=np.uint8).copy()
            value.buffer = len(model.buffers)
            model.buffers.append(buffer)
        graph.tensors.append(value)
        return len(graph.tensors) - 1

    image = tensor("image", [1, 2, 3, 8])
    graph.inputs = [image]
    filter_shape = [36, 1, 1, 8]
    weight_data = ((np.arange(288) % 19 - 9) / 8).astype("<f2").reshape(filter_shape)
    packed = tensor("packed-weights", filter_shape, S.TensorType.FLOAT16, weight_data)
    weights = tensor("weights", filter_shape)
    bias = tensor("bias", [36], data=np.arange(36, dtype="<f4") / 16)
    mask = tensor("mask", [1, 2, 3, 36])

    unpack = S.OperatorT()
    unpack.opcodeIndex = 0
    unpack.inputs, unpack.outputs = [packed], [weights]
    conv = S.OperatorT()
    conv.opcodeIndex = 1
    conv.inputs, conv.outputs = [image, weights, bias], [mask]
    conv.builtinOptionsType = S.BuiltinOptions.Conv2DOptions
    conv.builtinOptions = S.Conv2DOptionsT()
    conv.builtinOptions.strideH = conv.builtinOptions.strideW = 1
    graph.operators.extend((unpack, conv))

    size = tensor("slice-size", [4], S.TensorType.INT32, np.array([1, 2, 3, 9], dtype="<i4"))
    for group in range(4):
        begin = tensor(f"begin-{group}", [4], S.TensorType.INT32,
                       np.array([0, 0, 0, group * 9], dtype="<i4"))
        output = tensor(f"logits-{group}", [1, 2, 3, 9])
        channel_slice = S.OperatorT()
        channel_slice.opcodeIndex = 2
        channel_slice.inputs, channel_slice.outputs = [mask, begin, size], [output]
        channel_slice.builtinOptionsType = S.BuiltinOptions.SliceOptions
        channel_slice.builtinOptions = S.SliceOptionsT()
        graph.operators.append(channel_slice)
        graph.outputs.append(output)
    return model


class RewriteZipDepthSplitMaskTest(unittest.TestCase):
    def test_splits_weights_and_biases_in_slice_order_and_preserves_output(self):
        model = mask_fixture()
        graph, = model.subgraphs
        contract = TOOL.COMPAT.public_contract(model)
        stock = TOOL.COMPAT.serialize_model(model)
        unpack, conv = graph.operators[:2]
        packed_weights = graph.tensors[unpack.inputs[0]]
        weight_data = np.frombuffer(model.buffers[packed_weights.buffer].data, dtype="<f2")
        weight_data = weight_data.reshape(packed_weights.shape)
        biases = TOOL.COMPAT.constant_float32(model, graph.tensors[conv.inputs[2]])

        TOOL.split_mask(model, graph, dequantize_index=0, conv_index=1, first_slice_index=2)
        self.assertEqual(contract, TOOL.COMPAT.public_contract(model))
        self.assertEqual([S.BuiltinOperator.DEQUANTIZE] * 4 + [S.BuiltinOperator.CONV_2D] * 4,
                         [TOOL.COMPAT.builtin_code(model, op) for op in graph.operators])
        for group, (unpack, conv) in enumerate(zip(graph.operators[:4], graph.operators[4:])):
            with self.subTest(group=group):
                channels = slice(group * 9, (group + 1) * 9)
                packed = graph.tensors[unpack.inputs[0]]
                self.assertEqual(S.TensorType.FLOAT16, packed.type)
                self.assertEqual([9, 1, 1, 8], packed.shape)
                self.assertEqual(weight_data[channels].tobytes(),
                                 bytes(model.buffers[packed.buffer].data))
                bias = graph.tensors[conv.inputs[2]]
                np.testing.assert_array_equal(
                    biases[channels], TOOL.COMPAT.constant_float32(model, bias))
                self.assertEqual([graph.inputs[0], unpack.outputs[0]], conv.inputs[:2])
                self.assertEqual([graph.outputs[group]], conv.outputs)

        values = ((np.arange(48) % 17 - 8) / 16).astype(np.float32).reshape(1, 2, 3, 8)
        outputs = []
        for data in (stock, TOOL.COMPAT.serialize_model(model)):
            runner = TOOL.COMPAT.Interpreter(
                model_content=data, num_threads=1,
                experimental_op_resolver_type=TOOL.COMPAT.OpResolverType.BUILTIN_WITHOUT_DEFAULT_DELEGATES)
            runner.allocate_tensors()
            runner.set_tensor(runner.get_input_details()[0]["index"], values)
            runner.invoke()
            outputs.append([runner.get_tensor(t["index"]) for t in runner.get_output_details()])
        np.testing.assert_array_equal(outputs[0], outputs[1])

    def test_rejects_shared_mask_output(self):
        model = mask_fixture()
        graph, = model.subgraphs
        graph.outputs.append(graph.operators[1].outputs[0])
        with self.assertRaisesRegex(TOOL.RewriteError, "private convex mask"):
            TOOL.split_mask(model, graph, dequantize_index=0, conv_index=1, first_slice_index=2)

    def test_rejects_wrong_channel_slice_offset(self):
        model = mask_fixture()
        graph, = model.subgraphs
        begin = graph.tensors[graph.operators[3].inputs[1]]
        model.buffers[begin.buffer].data = np.array([0, 0, 0, 8], dtype="<i4").view(np.uint8)
        with self.assertRaisesRegex(TOOL.RewriteError, "Unexpected convex mask slice"):
            TOOL.split_mask(model, graph, dequantize_index=0, conv_index=1, first_slice_index=2)

    def test_second_pass_rejects_unpinned_input(self):
        source = TOOL.COMPAT.serialize_model(mask_fixture())
        with self.assertRaisesRegex(TOOL.RewriteError, "SHA-256 mismatch"):
            TOOL.generate_second_pass(source, "0" * 64)
        with self.assertRaisesRegex(TOOL.RewriteError, "pinned four-projection"):
            TOOL.generate_second_pass(source, TOOL.COMPAT.sha256_bytes(source))


if __name__ == "__main__":
    unittest.main()
