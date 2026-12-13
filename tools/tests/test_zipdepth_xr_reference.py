"""Exercise the stock control and calibration checks without running inference."""
import hashlib
import json
from pathlib import Path
import runpy
import sys
from types import SimpleNamespace
import unittest
from unittest.mock import patch

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))
import zipdepth_xr_reference as reference


class ZipDepthXrReferenceTest(unittest.TestCase):
    def setUp(self):
        self.summary = {
            "frames": 192, "polarity_pass_frames": 192, "edge_f1_qualified_frames": 129,
            "macro_clip_affine_nrmse_pct": 16.265, "macro_clip_edge_f1_qualified": 43.495,
            "macro_clip_spearman_pct": 82.449, "macro_clip_ordinal_accuracy_pct": 86.082,
        }
        self.stock = {
            "dataset_sha256": "holdout", "input_filter": "historical-3x3",
            "scoring": {"sources": {"apollo_metrics": "a"}, "runtime": {"threads": 2}},
            "graphs": reference.stock_graphs(), "overall": {"stock_routed": self.summary},
            "routed_quality_checks": {key: True for key in
                                      ("polarity", "nrmse", "qualified_edges", "spearman", "ordinal")},
        }

    def validate(self, **changes):
        reference.validate_reference({**self.stock, **changes}, "holdout", self.stock["scoring"], "historical-3x3")

    def test_reference_binds_shipped_graphs_holdout_filter_and_scorer(self):
        self.assertEqual({"672", "896", "928"}, set(self.stock["graphs"]))
        self.validate()
        for field, value in [
            ("graphs", {**self.stock["graphs"], "896": "0" * 64}),
            ("dataset_sha256", "other"), ("input_filter", "fragment-sdr"),
            ("scoring", {**self.stock["scoring"], "sources": {"apollo_metrics": "b"}}),
            ("scoring", {**self.stock["scoring"], "runtime": {"threads": 4}}),
            ("overall", {**self.stock["overall"], "other_routed": self.summary}),
            ("routed_quality_checks", {}), ("calibration_passed", False),
        ]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.validate(**{field: value})

    def test_stale_passing_flags_cannot_hide_a_failed_metric(self):
        for metric, value in [
            ("frames", 191), ("polarity_pass_frames", 191), ("edge_f1_qualified_frames", 128),
            ("macro_clip_affine_nrmse_pct", 16.51), ("macro_clip_edge_f1_qualified", 41.99),
            ("macro_clip_spearman_pct", 81.99), ("macro_clip_ordinal_accuracy_pct", 85.79),
        ]:
            with self.subTest(metric=metric), self.assertRaises(ValueError):
                self.validate(overall={"stock_routed": {**self.summary, metric: value}})

    def test_calibration_requires_every_host_file_and_usable_pair(self):
        files = {f"clip/frame_{i}.npy": [1024, f"{i:064x}"] for i in range(192)}
        expected = hashlib.sha256(json.dumps(files, sort_keys=True).encode()).hexdigest()
        rows = [{"producer": "host", "clip": "clip", "path": f"/new/root/{name}",
                 "bytes": size, "sha256": digest} for name, (size, digest) in files.items()]
        shape = "896x384"
        group = {producer: {"usable_frames": 192} for producer in ("zipdepth", "host_native")}
        audit = {"frames": 192, "prediction_files": rows, "groups": {shape: group}}
        with patch.object(reference, "HOST_MANIFEST_SHA256", expected):
            reference.validate_audit(audit, shape)
            for key, value in [("clip", "other"), ("bytes", 1023), ("sha256", "f" * 64)]:
                with patch.dict(rows[0], {key: value}), self.assertRaises(ValueError):
                    reference.validate_audit(audit, shape)
            for producer in group:
                with patch.dict(group[producer], usable_frames=191), self.assertRaises(ValueError):
                    reference.validate_audit(audit, shape)
            with self.assertRaises(ValueError):
                reference.validate_audit({**audit, "prediction_files": rows[:-1]}, shape)

    def test_rejects_incomplete_calibration_or_overwriting_the_control_before_inference(self):
        evaluate = runpy.run_path(str(TOOLS / "evaluate-zipdepth-xr.py"))["evaluate"]
        with self.assertRaisesRegex(ValueError, "three fixed buckets"):
            evaluate(SimpleNamespace(host_predictions=Path("host"), routed_only=True))
        with self.assertRaisesRegex(ValueError, "separate output"):
            evaluate(SimpleNamespace(host_predictions=None, reference_score=Path("stock/quality.json"),
                                     output=Path("stock")))


if __name__ == "__main__":
    unittest.main()
