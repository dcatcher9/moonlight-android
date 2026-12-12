"""Verify the ZipDepth-XR tail geometry, branch fusion and training input contracts."""
from __future__ import annotations

import hashlib
import importlib.util
import inspect
from io import BytesIO
import json
from pathlib import Path
import runpy
import sys
from types import SimpleNamespace
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch


TOOLS = Path(__file__).resolve().parents[1]
TORCH_AVAILABLE = importlib.util.find_spec("torch") is not None
IMAGE_IO_AVAILABLE = (importlib.util.find_spec("cv2") is not None
                      and importlib.util.find_spec("PIL") is not None)
if TORCH_AVAILABLE:
    import torch
    from torch import nn

    sys.path.insert(0, str(TOOLS))
    from zipdepth_xr_ablation import boundary_shape_loss, calibrate_stage4, set_normalization, settings
    from zipdepth_xr_model import QuadConvexUpsample, RepDepthwise
    from zipdepth_xr_warm_start import copy_convex_mask, probe_features, select_channels

    class ConvBN(nn.Module):
        def __init__(self, in_channels, out_channels, k=3, g=1, act=True):
            super().__init__()
            self.conv = nn.Conv2d(in_channels, out_channels, k, padding=k // 2, groups=g, bias=False)
            self.bn = nn.BatchNorm2d(out_channels)
            self.activation = nn.ReLU() if act else nn.Identity()

        def forward(self, x):
            return self.activation(self.bn(self.conv(x)))


@unittest.skipUnless(TORCH_AVAILABLE, "PyTorch is needed for XR model tests")
class ZipDepthXrModelTest(unittest.TestCase):
    def test_quad_average_at_each_subpixel_and_replicated_border(self):
        model = QuadConvexUpsample(3, ConvBN).eval()
        with torch.no_grad():
            for projection in model.logits:
                projection.weight.zero_()
                projection.bias.zero_()
            coarse = torch.arange(1, 7, dtype=torch.float32).reshape(1, 1, 2, 3)
            result = model(torch.zeros(1, 3, 2, 3), coarse)[0, 0]
        expected = torch.tensor([
            [1.0, 1.5, 1.5, 2.5, 2.5, 3.0],
            [2.5, 3.0, 3.0, 4.0, 4.0, 4.5],
            [2.5, 3.0, 3.0, 4.0, 4.0, 4.5],
            [4.0, 4.5, 4.5, 5.5, 5.5, 6.0],
        ])
        torch.testing.assert_close(result, expected, atol=0, rtol=0)

    def test_quad_logit_lanes_select_the_correct_neighbor(self):
        model = QuadConvexUpsample(2, ConvBN).eval()
        coarse = torch.tensor([[[[1., 2.], [3., 4.]]]])
        with torch.no_grad():
            for projection in model.logits:
                projection.weight.zero_()
                projection.bias.fill_(-100)
                projection.bias[3] = 100
            actual = model(torch.zeros(1, 2, 2, 2), coarse)[0, 0]
        # Lane 3 is the diagonal neighbor, clamped at the edge.
        expected = coarse[0, 0][torch.tensor([0, 1, 0, 1])[:, None], torch.tensor([0, 1, 0, 1])]
        torch.testing.assert_close(actual, expected, atol=0, rtol=0)

    def test_nine_neighbor_split_mask_matches_upstream_layout(self):
        torch.manual_seed(23)
        source = SimpleNamespace(mask_pred=nn.Sequential(nn.Conv2d(3, 8, 3, padding=1, bias=False),
                                                         nn.BatchNorm2d(8), nn.ReLU(), nn.Conv2d(8, 36, 1)).eval())
        model = QuadConvexUpsample(3, ConvBN, neighbors=9).eval()
        copy_convex_mask(model, source, torch.arange(3))
        features = torch.randn(2, 3, 3, 5)
        coarse = torch.randn(2, 1, 3, 5)
        weights = source.mask_pred(features).reshape(2, 9, 4, 3, 5).softmax(dim=1)
        padded = nn.functional.pad(coarse, (1, 1, 1, 1), mode="replicate")
        values = nn.functional.unfold(padded, 3).reshape(2, 9, 1, 3, 5)
        expected = nn.functional.pixel_shuffle((weights * values).sum(dim=1), 2).relu()
        torch.testing.assert_close(model(features, coarse), expected, atol=2e-7, rtol=1e-6)

    def test_fixed_normalization_calibrates_only_stage4_and_keeps_affine_trainable(self):
        class Fixture(nn.Module):
            def __init__(self):
                super().__init__()
                self.stage1 = nn.BatchNorm2d(2)
                self.stage4 = nn.BatchNorm2d(2)
                self.fuse3 = nn.Sequential(nn.BatchNorm2d(2))

            def forward(self, values):
                return self.fuse3(self.stage4(self.stage1(values)))

        model = Fixture().train()
        set_normalization(model, "decoder-fixed")
        self.assertTrue(model.stage4.training)
        self.assertFalse(model.fuse3[0].training)
        values = torch.linspace(1, 4, 32).reshape(2, 2, 2, 4)
        calibrate_stage4(model, (values, values + 1))
        self.assertEqual(2, model.stage4.num_batches_tracked.item())
        self.assertEqual(0, model.stage1.num_batches_tracked.item())
        self.assertEqual(0, model.fuse3[0].num_batches_tracked.item())
        train = model(values)
        model.eval()
        torch.testing.assert_close(model(values), train, rtol=0, atol=0)
        self.assertTrue(model.stage4.weight.requires_grad)

    def test_coarse_boundary_loss_backpropagates_through_negative_depth(self):
        pred = torch.tensor([[[[-2., -1., -2., -1.], [-1., -2., -1., -2.]]]], requires_grad=True)
        reference = torch.tensor([[[[0., 0., 1., 1.], [0., 0., 1., 1.]]]])
        shape, boundary = boundary_shape_loss(pred, reference)
        (shape + boundary).backward()
        self.assertTrue(torch.isfinite(pred.grad).all())
        self.assertGreater(float(pred.grad.abs().sum()), 0.0)
        self.assertEqual(settings("A4", "base-coarse").neighbors, 9)
        with self.assertRaises(ValueError):
            settings("A5", "base-coarse")

    def test_depthwise_reparameterization_preserves_nontrivial_batch_norm(self):
        torch.manual_seed(171)
        model = RepDepthwise(4, ConvBN)
        model(torch.randn(3, 4, 8, 12))
        model.eval()
        source = torch.randn(2, 4, 4, 7)
        with torch.no_grad():
            expected = model(source)
            model.fuse()
            actual = model(source)
        torch.testing.assert_close(actual, expected, rtol=1e-5, atol=1e-6)

    def test_grouped_importance_selection_retains_order_and_group_counts(self):
        weight = torch.tensor([[1.], [3.], [3.], [2.], [5.], [6.], [2.], [1.]])
        self.assertEqual(select_channels(weight, 4, groups=2).tolist(), [1, 2, 4, 5])

    def test_feature_probe_removes_only_its_hooks_on_interruption(self):
        encoder = SimpleNamespace(stage3=nn.Identity(), stage4=nn.Identity(), spp=nn.Identity())
        called = []
        original = encoder.stage3.register_forward_hook(lambda *_: called.append(True))
        with self.assertRaisesRegex(RuntimeError, "fixture interruption"):
            with probe_features(encoder) as output:
                encoder.stage3(torch.tensor(1.))
                raise RuntimeError("fixture interruption")
        encoder.stage3(torch.tensor(2.))
        original.remove()
        self.assertEqual(called, [True, True])
        self.assertEqual(output["s3"].item(), 1.0)


def audited_index(fingerprint):
    return {
        "schema": 2, "overlap": 0, "evaluation_frames": 192, "evaluation_fingerprint": fingerprint,
        "overlap_checks": ["path", "file_sha256", "prepared_rgb", "unpadded_source_rgb"],
    }


@unittest.skipUnless(TORCH_AVAILABLE and IMAGE_IO_AVAILABLE, "Training image dependencies are required")
class ZipDepthXrTrainingInputTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.training = runpy.run_path(str(TOOLS / "train-zipdepth-xr.py"))

    def test_resume_after_final_checkpoint_recovers_missing_portable_weights(self):
        recover = self.training["recover_student_weights"]
        checkpoint = {"student": {"bias": torch.tensor([1.5])}, "step": 4000}
        with TemporaryDirectory() as directory:
            recover(checkpoint, Path(directory))
            path = Path(directory) / "student-004000.pth"
            torch.testing.assert_close(torch.load(path, weights_only=True), checkpoint["student"])
            with patch.dict(recover.__globals__, save_atomic=self.fail):
                recover(checkpoint, Path(directory))

    def test_bucket_sampler_covers_all_samples_and_resumes_at_same_batch(self):
        batches = self.training["BucketBatches"]
        plan = list(batches(17, 4, 5, 9821))
        self.assertEqual({index for batch in plan for index, _, _ in batch}, set(range(17)))
        self.assertEqual([batch[0][1] for batch in plan], [672, 896, 928, 672, 896])
        self.assertEqual(list(batches(17, 4, 5, 9821, start=3)), plan[3:])

    def test_rooks_keeps_constant_code_values_and_quantizes_result(self):
        import numpy as np

        rooks = self.training["shader_rooks"]()
        downsample = self.training["downsample"]
        source = np.broadcast_to([7, 128, 254], (32, 48, 3)).astype(np.uint8)
        expected = np.broadcast_to([7, 128, 254], (8, 12, 3))
        output = downsample(source, 12, 8, rooks)
        self.assertEqual(output.dtype, np.uint8)
        np.testing.assert_array_equal(output, expected)

    def test_feature_adapter_fits_affine_targets_with_a_constant_input_channel(self):
        ramp = torch.linspace(-1., 1., 64).reshape(1, 1, 8, 8)
        calibration = torch.cat((ramp, torch.full_like(ramp, 2.0)), dim=1)
        adapter = nn.Conv2d(2, 2, 1)
        fit = self.training["fit_feature_adapters"]

        def targets(_teacher, image):
            varying = image[:, :1]
            return None, (torch.cat((1.5 * varying + 2.0, 1.0 - varying), dim=1),)

        with patch.dict(inspect.unwrap(fit).__globals__, {"base_features": targets}):
            fit(lambda image, **_: (None, (image,)), None, [adapter], [calibration])
        probe = calibration.flip(-1)
        torch.testing.assert_close(adapter(probe), targets(None, probe)[1][0], rtol=0, atol=0.02)

    def test_legacy_byte_only_split_cannot_start_training(self):
        with TemporaryDirectory() as directory:
            old = Path(directory) / "training-index.json"
            old.write_text('{"schema":1,"overlap":0,"evaluation_frames":192}', encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "unpadded holdout RGB"):
                self.training["read_manifest"](old, verify_archives=False)

    def test_training_requires_the_pinned_holdout_even_with_192_audited_frames(self):
        read = self.training["read_manifest"]
        with TemporaryDirectory() as directory:
            index = Path(directory) / "training-index.json"
            manifest = audited_index(self.training["EVAL_FINGERPRINT"])
            index.write_text(json.dumps(manifest), encoding="utf-8")
            self.assertEqual(read(index, verify_archives=False), manifest)
            manifest["evaluation_fingerprint"] = "a" * 64
            for case in ("different", "missing"):
                with self.subTest(case=case):
                    if case == "missing":
                        del manifest["evaluation_fingerprint"]
                    index.write_text(json.dumps(manifest), encoding="utf-8")
                    with self.assertRaisesRegex(ValueError, "pinned holdout fingerprint"):
                        read(index, verify_archives=False)


@unittest.skipUnless(importlib.util.find_spec("PIL") is not None and importlib.util.find_spec("numpy") is not None,
                     "Pillow and NumPy are required")
class ZipDepthXrHoldoutIndexTest(unittest.TestCase):
    def test_preserves_hidden_source_identity_when_holdout_canvas_is_padded(self):
        from PIL import Image

        with patch.object(sys, "path", [str(TOOLS), *sys.path]):
            indexer = runpy.run_path(str(TOOLS / "index-zipdepth-xr-data.py"))
        original = Image.new("RGB", (3, 2), (193, 42, 78))
        padded = Image.new("RGB", (7, 4))
        padded.paste(original, (2, 1))
        raw = BytesIO()
        original.save(raw, format="PNG")
        with TemporaryDirectory() as directory:
            folder = Path(directory)
            frame = folder / "frame_00000.png"
            padded.save(frame)
            metadata = {"preparation_geometry": {
                "method": "center-pad-black-no-resize",
                "source_shape": {"width": 3, "height": 2},
                "content_offset": {"x": 2, "y": 1},
            }}
            (folder / "meta.json").write_text(json.dumps(metadata), encoding="utf-8")
            self.assertNotEqual(raw.getvalue(), frame.read_bytes())
            fingerprints = indexer["holdout_rgb_hashes"]([("padded", frame)])
        self.assertTrue(indexer["matches_heldout_rgb"](raw.getvalue(), fingerprints))
        original.putpixel((0, 0), (194, 42, 78))
        changed = BytesIO()
        original.save(changed, format="PNG")
        self.assertFalse(indexer["matches_heldout_rgb"](changed.getvalue(), fingerprints))


@unittest.skipUnless(TORCH_AVAILABLE and importlib.util.find_spec("ai_edge_litert") is not None
                     and importlib.util.find_spec("PIL") is not None,
                     "The model export environment is required")
class ZipDepthXrExportProvenanceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.export = runpy.run_path(str(TOOLS / "export-zipdepth-xr.py"))

    def completed_run(self, run, fingerprint):
        index = run / "index.json"
        index.write_text(json.dumps(audited_index(fingerprint)), encoding="utf-8")
        meta = {"tier": "xr_fast", "steps": 20, "index_sha256": hashlib.sha256(index.read_bytes()).hexdigest(),
                "base_checkpoint_sha256": "b" * 64, "dav2_checkpoint_sha256": "c" * 64}
        (run / "run.json").write_text(json.dumps(meta), encoding="utf-8")
        snapshot = {"metadata": meta, "step": 20, "student": {"bias": torch.tensor([0.25])}}
        torch.save(snapshot, run / "latest.pt")
        return index, snapshot

    def test_final_export_binds_portable_weights_to_the_verified_run(self):
        check = self.export["verified_training_provenance"]
        with TemporaryDirectory() as directory:
            run = Path(directory)
            index, snapshot = self.completed_run(run, self.export["EVAL_FINGERPRINT"])
            weights = snapshot["student"]
            provenance = check(run, index, weights, "xr_fast")
            self.assertEqual(provenance["training_index_sha256"], snapshot["metadata"]["index_sha256"])
            self.assertEqual(provenance["holdout_sha256"], self.export["EVAL_FINGERPRINT"])
            with self.assertRaisesRegex(ValueError, "Portable weights do not match"):
                check(run, index, {"bias": torch.tensor([0.125])}, "xr_fast")
            snapshot["step"] = 19
            torch.save(snapshot, run / "latest.pt")
            with self.assertRaisesRegex(ValueError, "completed run"):
                check(run, index, weights, "xr_fast")

    def test_export_rejects_a_completed_run_audited_against_another_holdout(self):
        check = self.export["verified_training_provenance"]
        with TemporaryDirectory() as directory:
            run = Path(directory)
            index, snapshot = self.completed_run(run, "a" * 64)
            with self.assertRaisesRegex(ValueError, "pinned holdout fingerprint"):
                check(run, index, snapshot["student"], "xr_fast")


if __name__ == "__main__":
    unittest.main()
