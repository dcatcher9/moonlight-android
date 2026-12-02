"""Run the decoder projection rewrite on small TFLite graphs."""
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


if __name__ == "__main__":
    unittest.main()
