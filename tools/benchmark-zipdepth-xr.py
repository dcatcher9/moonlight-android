#!/usr/bin/env python3
"""Measure static ZipDepth-XR candidates using Galaxy XR's installed debug client."""
from __future__ import annotations

import argparse
from datetime import datetime
import hashlib
import json
from pathlib import Path
import re
import shlex
import shutil
from statistics import median
import subprocess
import tarfile
from tempfile import TemporaryDirectory

import numpy as np


ROOT = Path(__file__).resolve().parents[1]
REPORTS = ROOT / "build/zipdepth-xr"
PACKAGE = "com.limelight.moonlight3ddebug"
TEST_PACKAGE = PACKAGE + ".test"
RUNNER = TEST_PACKAGE + "/androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS = "com.limelight.utils.ClientSbsGpuInferenceEngineInstrumentedTest"
DEVICE_FILES = f"/sdcard/Android/data/{PACKAGE}/files/client-sbs-checkpoints"
TIERS = ("xr_fast", "xr_balanced")
WIDTHS = (672, 896, 928)


def validate_test_apk(apk, adb, aapt=None):
    """Check the compiled manifest of the private copy that will actually be installed."""
    if aapt is None:
        tools = adb.resolve().parent.parent / "build-tools"
        installed = sorted(tools.glob("*/aapt" + adb.suffix), reverse=True)
        aapt = installed[0] if installed else shutil.which("aapt")
    if not aapt:
        raise ValueError("Provide --aapt from the Android SDK build-tools")
    manifest = subprocess.run([str(aapt), "dump", "xmltree", str(apk), "AndroidManifest.xml"],
                              check=True, capture_output=True, encoding="utf-8", timeout=30).stdout
    # Restrict attributes to their owning element. An unrelated activity can also have android:name.
    def attributes(element, name):
        values = []
        owner = None
        for line in manifest.splitlines():
            if line.strip().startswith("E: "):
                owner = line.split()[1]
            elif owner == element and (match := re.match(
                    rf'\s*A: {re.escape(name)}(?:\(0x[0-9a-fA-F]+\))?="([^"]*)"', line)):
                values.append(match[1])
        return values

    if (attributes("manifest", "package") != [TEST_PACKAGE]
            or attributes("instrumentation", "android:targetPackage") != [PACKAGE]
            or attributes("instrumentation", "android:name") != [RUNNER.split("/")[1]]
            or len(re.findall(r"^\s*E: instrumentation\b", manifest, re.M)) != 1
            or "A: android:sharedUserId" in manifest):
        raise ValueError(f"Expected only {RUNNER} targeting {PACKAGE}")
    return hashlib.sha256(apk.read_bytes()).hexdigest()


class Headset:
    def __init__(self, adb, serial, tag):
        if not re.fullmatch(r"(?!-)[A-Za-z0-9_.:\[\]%-]+", serial):
            raise ValueError("An explicit adb serial is required")
        self.command = [str(adb), "-s", serial]
        self.tag = tag
        self.owned = []

    def run(self, *args, timeout=45):
        result = subprocess.run(self.command + list(args), capture_output=True,
                                encoding="utf-8", errors="replace", timeout=timeout)
        if result.returncode:
            raise RuntimeError(result.stderr.strip() or result.stdout.strip())
        return result.stdout.strip()

    def apk_hash(self, package=PACKAGE):
        paths = self.run("shell", "pm", "path", package).splitlines()
        if len(paths) != 1 or not paths[0].startswith("package:"):
            raise RuntimeError(f"Expected one installed APK for {package}")
        path = paths[0].removeprefix("package:")
        digest = self.run("shell", "sha256sum", shlex.quote(path)).split()[0]
        if not re.fullmatch(r"[0-9a-f]{64}", digest):
            raise RuntimeError(f"Invalid APK digest for {package}")
        return digest

    def persistent_hashes(self):
        scan = ('for d in shared_prefs databases files; do '
                'if [ -d "$d" ]; then find "$d" -type f -exec sha256sum {} +; fi; done')
        entries = self.run("shell", f"run-as {PACKAGE} sh -c {shlex.quote(scan)}").splitlines()
        if not entries or not all(re.fullmatch(r"[a-f0-9]{64}\s+.+", line) for line in entries):
            raise RuntimeError("Could not verify persistent app data")
        return sorted(line for line in entries if line.split(maxsplit=1)[1] != "files/profileInstalled")

    def test_package_present(self):
        # Include uninstalled packages with retained data. A failed listing is not proof of absence.
        packages = self.run("shell", "pm", "list", "packages", "-u", PACKAGE).splitlines()
        if f"package:{PACKAGE}" not in packages:
            raise RuntimeError("Could not verify installed debug client and test package state")
        return f"package:{TEST_PACKAGE}" in packages

    def claim_file(self, suffix):
        name = f"{self.tag}-{suffix}"
        if not re.fullmatch(r"[A-Za-z0-9._-]+", name):
            raise ValueError("Invalid remote checkpoint name")
        path = f"{DEVICE_FILES}/{name}"
        self.run("shell", "test", "!", "-e", path)
        self.owned.append(path)
        return name, path

    def push(self, file):
        name, path = self.claim_file(file.name)
        digest = hashlib.sha256(file.read_bytes()).hexdigest()
        self.run("push", str(file), path)
        if self.run("shell", "sha256sum", path).split()[0] != digest:
            raise RuntimeError(f"Device hash mismatch for {name}")
        return name, digest


def run_leg(headset, directory, width, label, model, fixture, warmups, runs, profile=False):
    name, digest = model
    method = "externallyPushedModelOpenClProfile" if profile else "externallyPushedCheckpointFp16VsFp32"
    class_name = f"{TEST_CLASS}#{method}"
    extra = []
    if not profile:
        prefix, snapshot_path = headset.claim_file(label + "-fp16.f32le")
        extra = ["-e", "input_file", fixture, "-e", "warmups", str(warmups), "-e", "runs", str(runs),
                 "-e", "output_prefix", prefix.removesuffix("-fp16.f32le")]
    timestamp = headset.run("shell", "date '+%m-%d %H:%M:%S.000'")
    report = headset.run(
        "shell", "am", "instrument", "-w", "-e", "class", class_name,
        "-e", "checkpoint", name, "-e", "sha256", digest, "-e", "precision", "fp16",
        "-e", "input_shape", f"1x384x{width}x3", "-e", "output_shape", f"1x384x{width}x1",
        *extra, RUNNER, timeout=90)
    (directory / f"{label}-test.txt").write_text(report + "\n", encoding="utf-8")
    logs = headset.run("logcat", "-d", "-T", timestamp, "-v", "threadtime", "-s", "ClientSbsDav2Bisect:I",
                       "ClientSbsGpu:I", "tflite:I", "LiteRT:I", "AndroidRuntime:E", "*:S")
    (directory / f"{label}-logcat.txt").write_text(logs + "\n", encoding="utf-8")
    expected_tag = f"profile model=dav2-profile-{name}" if profile else f"result model=dav2-checkpoint-{name}"
    measured = [line for line in logs.splitlines() if expected_tag + "-fp16 " in line]
    if not measured:
        return {"error": "missing FP16 measurement"}
    line = measured[-1]
    # -T starts at the beginning of a second and can include the preceding instrumentation process.
    pid = line.split()[2]
    logs = "\n".join(row for row in logs.splitlines() if row.split()[2:3] == [pid])
    partitions = re.findall(r"Replacing (\d+) out of (\d+) node\(s\) with delegate \(LITERT_CL\)"
                            r" node, yielding (\d+) partitions", logs)
    if not re.search(r"^OK \(1 test\)", report, re.M) or len(partitions) != 1:
        print(f"{label} failed. See {directory}", flush=True)
        return {"error": "missing successful test, measurement, or delegation"}
    delegated, total, count = map(int, partitions[-1])
    thermal = re.search(r"thermal=(\d+)->(\d+)", line)
    details = {"sha256": digest, "nodes": total, "delegated": delegated, "partitions": count,
               "thermal": [int(value) for value in thermal.groups()] if thermal else None}
    if not profile:
        if (f" warmups={warmups} runs={runs} " not in line
                or " backend=LITERT_OPENCL_FP16_GL_IO " not in line
                or f"shape=[1, 384, {width}, 3]->[1, 384, {width}, 1]" not in line
                or f"/{prefix} bytes={width * 384 * 4}" not in logs):
            return {"error": "unexpected sample count, precision, tensor shape or output path"}
        details.update(warmups=warmups, runs=runs)
        snapshot = directory / f"{label}-depth.f32le"
        headset.run("pull", snapshot_path, str(snapshot))
        depth = np.fromfile(snapshot, dtype="<f4")
        if depth.size != width * 384 or not np.isfinite(depth).all() or depth.min() < 0:
            return {"error": "incomplete, nonfinite, or negative depth"}
        timings = re.findall(r"median=([\d.]+)", line)
        if len(timings) != 2:
            return {"error": "could not parse time to inference and output readiness"}
        details.update(zip(("wall_ms", "output_ready_ms"), map(float, timings)))
        details["nan_prefill_verified"] = " outputPrefill=NaN " in line
        details["snapshot"] = snapshot.name
        details["snapshot_sha256"] = hashlib.sha256(depth.tobytes()).hexdigest()
    else:
        events = [json.loads(event) for event in re.findall(r"PROFILE_EVENT (\{.*\})", logs)]
        if not events:
            return {"error": "missing OpenCL profile events"}
        details["winograd_convolutions"] = sum(
            event["tag"].startswith("convolution_winograd_3x3") for event in events)
        details["events"] = len(events)
    print(label, details, flush=True)
    return details


def stage_stock_models(destination, widths):
    import zstandard
    from zipdepth_xr_reference import stock_graphs

    expected = stock_graphs()
    path = ROOT / "app/src/nonRoot_game/assets/client-sbs-zipdepth-models.tar.zst"
    selected = {f"zipdepth-base-static-{width}x384-fp16weights.tflite.model": width for width in widths}
    output = {}
    with path.open("rb") as compressed, zstandard.ZstdDecompressor().stream_reader(compressed) as reader:
        with tarfile.open(fileobj=reader, mode="r|") as archive:
            for entry in archive:
                if entry.name in selected and entry.isfile():
                    width = selected[entry.name]
                    file = destination / f"stock-{width}x384.tflite"
                    data = archive.extractfile(entry).read()
                    if hashlib.sha256(data).hexdigest() != expected[str(width)]:
                        raise ValueError(f"Stock graph differs from the client manifest at {width}×384")
                    file.write_bytes(data)
                    output[width] = file
    if set(output) != set(widths):
        raise RuntimeError("Could not extract all requested stock aspect buckets")
    return output


def benchmark(args):
    if args.warmups < 1 or args.runs < 1:
        raise ValueError("Warmups and runs must be positive")
    if args.adb.name.lower() not in {"adb", "adb.exe"} or not shutil.which(str(args.adb)):
        raise ValueError("Provide the Android SDK adb executable")
    with TemporaryDirectory() as temporary:
        apk = Path(temporary) / "instrumentation.apk"
        shutil.copyfile(args.test_apk, apk)
        digest = validate_test_apk(apk, args.adb, getattr(args, "aapt", None))
        return measure(args, apk, digest)


def measure(args, apk, digest):
    tiers = args.tier or TIERS
    widths = args.width or WIDTHS
    tag = "zdxr-" + datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    headset = Headset(args.adb, args.serial, tag)
    directory = REPORTS / tag
    directory.mkdir(parents=True)
    if headset.run("shell", "getprop", "ro.product.model") != "SM-I610" or headset.test_package_present():
        raise RuntimeError("Expected Galaxy XR with no existing Moonlight 3D instrumentation APK")
    activities = headset.run("shell", "dumpsys", "activity", "activities")
    if not activities or "/com.limelight.Game" in activities or f"{PACKAGE}/.Game" in activities:
        raise RuntimeError("The headset is running a stream")
    original_apk = headset.apk_hash()
    before = headset.persistent_hashes()
    (directory / "device-before.json").write_text(
        json.dumps({"apk_sha256": original_apk, "persistent_hashes": before}, indent=2) + "\n",
        encoding="utf-8")
    calibration = stage_stock_models(directory, widths)
    results = {}
    profiles = {}
    inputs = {}
    installed_test = False
    try:
        # Never replace an existing installation or infer ownership after a failed install.
        result = headset.run("install", "-R", "-t", str(apk), timeout=90)
        if "Success" not in result.splitlines() or headset.apk_hash(TEST_PACKAGE) != digest:
            raise RuntimeError("Could not verify the new instrumentation APK")
        installed_test = True
        headset.run("shell", "mkdir", "-p", DEVICE_FILES)
        for width in widths:
            rgb = args.fixtures / f"zip-ab-real-{width}x384.f32le"
            if args.case == "thin_lines":
                pixels = np.zeros((1, 384, width, 3), dtype="<f4")
                pixels[:, :, ::41, 0] = 1
                pixels[:, ::29, :, 1] = 1
                pixels[:, :, width // 3:width // 2, 2] = 1
                rgb = directory / f"thin-lines-{width}x384.f32le"
                pixels.tofile(rgb)
            else:
                snapshot = directory / f"natural-{width}x384.f32le"
                shutil.copyfile(rgb, snapshot)
                rgb = snapshot
            fixture, fixture_sha256 = headset.push(rgb)
            inputs[width] = {"case": args.case, "filename": rgb.name, "sha256": fixture_sha256}
            models = {"stock": headset.push(calibration[width])}
            for tier in tiers:
                model = args.models / tier / f"{width}x384" / f"{tier}-{width}x384_fp16weights.tflite"
                models[tier] = headset.push(model)
            arms = list(models)
            order = list(tiers) if args.smoke else arms + list(reversed(arms))
            timings = {arm: [] for arm in models}
            for index, arm in enumerate(order, 1):
                row = run_leg(headset, directory, width, f"{width}-{index}-{arm}", models[arm],
                              fixture, args.warmups, args.runs)
                row["input_sha256"] = fixture_sha256
                timings[arm].append(row)
            if not args.smoke:
                profiles[width] = {tier: run_leg(
                    headset, directory, width, f"{width}-{tier}-profile", models[tier],
                    fixture, args.warmups, args.runs, profile=True) for tier in tiers}
            results[width] = timings
    finally:
        try:
            if headset.owned:
                headset.run("shell", "rm", "-f", *headset.owned)
        finally:
            try:
                if installed_test:
                    if headset.apk_hash(TEST_PACKAGE) != digest:
                        raise RuntimeError("Refusing to uninstall a different instrumentation APK")
                    headset.run("uninstall", TEST_PACKAGE)
                    if headset.test_package_present():
                        raise RuntimeError("Instrumentation APK or retained data still present")
            finally:
                installed = headset.apk_hash()
                after = headset.persistent_hashes()
                (directory / "device-after.json").write_text(
                    json.dumps({"apk_sha256": installed, "persistent_hashes": after}, indent=2) + "\n",
                    encoding="utf-8")
                if installed != original_apk or after != before:
                    raise RuntimeError("Installed client or its persistent app data changed")
        print(f"Verified the original APK and {len(before)} persistent files", flush=True)
    # An interrupted or unverified teardown cannot leave a qualifying results file.
    for stem, data in (("inputs", inputs), ("profiles", profiles), ("results", results)):
        (directory / f"{stem}.json").write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
    for width, timings in results.items():
        for arm, legs in timings.items():
            if legs and all("wall_ms" in leg for leg in legs):
                print(width, arm, "wall_ms", median(leg["wall_ms"] for leg in legs),
                      "output_ready_ms", median(leg["output_ready_ms"] for leg in legs))
    print(directory, flush=True)
    return (all("error" not in leg for bucket in results.values() for legs in bucket.values() for leg in legs)
            and all("error" not in profile for bucket in profiles.values() for profile in bucket.values()))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", type=Path, required=True)
    parser.add_argument("--aapt", type=Path, help="SDK build-tools aapt (auto-detected beside platform-tools)")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--test-apk", type=Path, required=True)
    parser.add_argument("--models", type=Path, required=True)
    parser.add_argument("--fixtures", type=Path, required=True)
    parser.add_argument("--tier", action="append", choices=TIERS)
    parser.add_argument("--width", type=int, action="append", choices=WIDTHS)
    parser.add_argument("--warmups", type=int, default=12)
    parser.add_argument("--runs", type=int, default=50)
    parser.add_argument("--case", choices=("natural", "thin_lines"), default="natural")
    parser.add_argument("--smoke", action="store_true", help="Measure one leg per candidate")
    raise SystemExit(0 if benchmark(parser.parse_args()) else 1)
