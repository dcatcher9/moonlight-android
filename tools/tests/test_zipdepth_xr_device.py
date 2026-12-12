"""Offline Galaxy XR benchmark safety and evidence checks. No device or APK is installed."""
from __future__ import annotations

import hashlib
import importlib.util
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch


def load(name):
    path = Path(__file__).resolve().parents[1] / (name + ".py")
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


bench = load("benchmark-zipdepth-xr")
verify = load("verify-zipdepth-xr-device")
manifest = f'''E: manifest (line=2)
  A: package="{bench.TEST_PACKAGE}"
  E: instrumentation (line=9)
    A: android:name(0x01010003)="androidx.test.runner.AndroidJUnitRunner"
    A: android:targetPackage(0x01010021)="{bench.PACKAGE}"
'''


class DeviceChecks(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.apk = self.root / "test.apk"
        self.apk.write_bytes(b"example instrumentation")
        self.digest = hashlib.sha256(self.apk.read_bytes()).hexdigest()
        self.args = SimpleNamespace(adb=Path("adb"), serial="xr:5555", aapt="aapt",
                                    test_apk=self.apk, width=[672], tier=["xr_fast"],
                                    warmups=12, runs=50, case="natural", fixtures=self.root)

    def test_compiled_manifest_checked_before_any_adb_command(self):
        with patch.object(bench.shutil, "which", return_value="adb"), \
                patch.object(bench.subprocess, "run") as run, patch.object(bench, "measure") as measure:
            for wrong in (manifest.replace(bench.TEST_PACKAGE, bench.PACKAGE),
                          manifest.replace(f'="{bench.PACKAGE}"', '="other.app"'),
                          manifest.replace("AndroidJUnitRunner", "OtherRunner"), manifest + manifest):
                run.return_value.stdout = wrong
                with self.assertRaises(ValueError):
                    bench.benchmark(self.args)
                measure.assert_not_called()
            run.return_value.stdout = manifest
            bench.benchmark(self.args)
            self.assertEqual(measure.call_args.args[2], self.digest)
            self.assertNotEqual(measure.call_args.args[1], self.apk)
            self.assertTrue(all(c.args[0][0:3] == ["aapt", "dump", "xmltree"] for c in run.call_args_list))

    def test_serial_and_existing_package_or_retained_data(self):
        for serial in ("", "-d", "two devices"):
            with self.assertRaises(ValueError):
                bench.Headset("adb", serial, "tag")
        headset = bench.Headset("adb", "xr:5555", "tag")
        with patch.object(bench.subprocess, "run") as run:
            run.return_value.returncode = 0
            run.return_value.stdout = f"package:{bench.PACKAGE}\npackage:{bench.TEST_PACKAGE}"
            self.assertTrue(headset.test_package_present())
            self.assertEqual(run.call_args.args[0], [
                "adb", "-s", "xr:5555", "shell", "pm", "list", "packages", "-u", bench.PACKAGE])
            run.return_value.stdout = ""
            with self.assertRaises(RuntimeError):
                headset.test_package_present()

    def test_cleanup_only_owns_a_verified_and_unchanged_test_install(self):
        for mode in ("existing", "failed", "changed", "interrupted"):
            with self.subTest(mode=mode), patch.object(bench, "REPORTS", self.root / mode), \
                    patch.object(bench, "Headset") as factory, patch.object(bench, "stage_stock_models"):
                headset = factory.return_value
                headset.owned = ["/owned"]
                headset.test_package_present.side_effect = [mode == "existing", False]
                headset.persistent_hashes.return_value = ["preserved"]
                headset.apk_hash.side_effect = lambda package=None: (
                    "main" if package is None else self.digest)

                def command(*args, **kwargs):
                    if args[0] == "install":
                        self.assertEqual(args, ("install", "-R", "-t", str(self.apk)))
                        return "Failure" if mode == "failed" else "Success"
                    if args[:2] == ("shell", "mkdir"):
                        if mode == "changed":
                            headset.apk_hash.side_effect = lambda package=None: "other" if package else "main"
                        raise RuntimeError("interrupted")
                    return "SM-I610"

                headset.run.side_effect = command
                with self.assertRaises(RuntimeError):
                    bench.measure(self.args, self.apk, self.digest)
                commands = [c.args for c in headset.run.call_args_list]
                self.assertEqual([a for a in commands if a[0] == "uninstall"],
                                 [("uninstall", bench.TEST_PACKAGE)] if mode == "interrupted" else [])
                if mode == "existing":
                    self.assertFalse(any(a[0] == "install" for a in commands))
                if mode == "interrupted":
                    self.assertIn(("shell", "rm", "-f", "/owned"), commands)
                    self.assertEqual(headset.persistent_hashes.call_count, 2)

    def test_instrumentation_counts_and_output_must_match_the_same_process(self):
        headset = bench.Headset("adb", "xr:5555", "zdxr-test")
        sample = ("12-04 14:47:58.701 137 140 I ClientSbsDav2Bisect: "
                  "result model=dav2-checkpoint-example.tflite-fp16 backend=LITERT_OPENCL_FP16_GL_IO "
                  "shape=[1, 384, 672, 3]->[1, 384, 672, 1] warmups=12 runs=50 thermal=0->0 "
                  "liteRtRunWallMs={median=4.2} invokeToOutputReadyMs={median=4.8} outputPrefill=NaN output={}")
        partition = ("12-04 14:47:55.417 137 142 I tflite : Replacing 133 out of 133 node(s) "
                     "with delegate (LITERT_CL) node, yielding 1 partitions")
        output = ("12-04 14:47:58.735 137 140 I ClientSbsDav2Bisect: "
                  "wrote checkpoint output=/files/zdxr-test-leg-fp16.f32le bytes=1032192")

        def command(*args, **kwargs):
            if args[:3] == ("shell", "am", "instrument"):
                self.assertEqual(args[-1], bench.RUNNER)
                self.assertEqual(args[args.index("input_file") + 1], "example.f32le")
                self.assertEqual(args[args.index("runs") + 1], "50")
                return "OK (1 test)"
            if args[0] == "logcat":
                return logs
            if args[0] == "pull":
                Path(args[2]).write_bytes(bytes(1032192))
            return ""

        with patch.object(headset, "run", side_effect=command):
            args = (headset, self.root, 672, "leg", ("example.tflite", self.digest), "example.f32le", 12, 50)
            logs = "\n".join((partition, sample, output))
            row = bench.run_leg(*args)
            self.assertEqual((row["warmups"], row["runs"], row["wall_ms"]), (12, 50, 4.2))
            for invalid in (sample.replace("runs=50", "runs=1"), sample.replace("137", "138")):
                logs = "\n".join((partition, invalid, output))
                self.assertIn("error", bench.run_leg(*args))

    def test_qualification_needs_both_legs_and_the_exact_graph_and_fixture(self):
        row = dict(sha256="stock", input_sha256="rgb", warmups=12, runs=50, thermal=[0, 0],
                   nodes=11, delegated=11, partitions=1, nan_prefill_verified=True,
                   wall_ms=4.5, output_ready_ms=5)
        candidate = dict(row, sha256="candidate")
        profile = dict(candidate, winograd_convolutions=4)
        results = {"672": {"stock": [row, row], "xr_fast": [candidate, candidate]}}
        args = (672, "xr_fast", 4.8, "candidate", results, {"672": {"xr_fast": profile}}, "stock", "rgb")
        self.assertTrue(verify.verify_latency(*args)["pass"])
        for mismatch in (dict(warmups=1), dict(runs=1), dict(sha256="other"), dict(input_sha256="other")):
            with patch.dict(row, mismatch), self.assertRaises(ValueError):
                verify.verify_latency(*args)
            with patch.dict(candidate, mismatch), self.assertRaises(ValueError):
                verify.verify_legs([candidate], "candidate", "rgb", 1)

    def test_relabelled_fixture_is_not_qualification_evidence(self):
        archived = self.root / "archived.f32le"
        archived.write_bytes(bytes(672 * 384 * 3 * 4))
        other = self.root / "trusted.f32le"
        other.write_bytes(b"expected")
        for case in ("natural", "thin_lines"):
            record = dict(case=case, filename=archived.name, sha256=hashlib.sha256(archived.read_bytes()).hexdigest())
            (self.root / "inputs.json").write_text(json.dumps({"672": record}), encoding="utf-8")
            self.assertEqual(verify.measured_input(self.root, case, 672, other)[1], record["sha256"])
            with self.assertRaises(ValueError):
                verify.measured_input(self.root, case, 672, other, qualify=True)


if __name__ == "__main__":
    unittest.main()
