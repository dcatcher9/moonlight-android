# Client SBS evaluation

This is the reproducible evaluation entry point for Moonlight 3D Client SBS. Production has one
depth backend—the native LiteRT 2.x GPU path—and one model family: original ZipDepth Base with
three fixed short-side-384 aspect graphs. DA-V2 Small, MiDaS v2.1 Small, and DepthART S448 evidence
is retained below only as historical model-selection data; those families are not selectable and
their archives are not packaged in the APK. The guide separates four questions:

1. Do the model, shader, and frame-ownership contracts pass on the JVM?
2. Does the supported Android XR APK assemble?
3. Does the real model execute through shared GL buffers on Galaxy XR and produce non-flat depth?
4. Does the complete decode-to-stereo path remain responsive during a sustained stream?

Run commands from the Moonlight 3D checkout root. Keep generated APKs, reports, and captures in this
repository's build directories, the device app directory, or a temporary directory. Do not write
client artifacts into the Apollo checkout.

## Current reuse and measurement scope

Client SBS has one local content-driven Near reuse path. It compares every admitted finite model
pixel with the retained real-inference input using the existing medium/strong/local thresholds.
Positive source identity must advance and capture time must not move backward relative to that
owner; neither 100 ms nor four callbacks forces refresh. Reused frames never replace the reference,
so cumulative change beyond the retained owner's thresholds still requires real inference.
Generation and model/input-contract changes clear the owner, and a real inference whose raw field
is invalid or collapsed invalidates it; only a V2-valid real inference commits its input and owns
reuse. The client scene-cut pipeline and its reliable-history holds were removed on 2026-11-14.
The separate Exact equality/raw-model-cache tier has been removed.

Stats remains available, including its visible-only native wall timings, GL timer queries, device
sampling and asynchronous depth health. The performance-logging switch, background typed
`ClientSbsPerf`/`DecoderPerf` logging, audio level meter, temporary publication/hide/black debug
broadcasts and opt-in classifier timing method have been removed. Operational startup, transition,
failure and playback-recovery logs remain. Existing offline evaluation, Dump3D and production-model
benchmark tooling is retained; retired experimental APIs must not be assumed available.

Current correctness gates include `ClientSbsGpuNearReuseShadersTest`,
`ClientSbsGpuNearReuseClassifierTest`,
`ClientSbsComputeProgramConsistencyTest`, and the actual-GLES
`ClientSbsGpuNearReuseDecisionInstrumentedTest`. Its long-lived reuse case exercises more than
a day and a 64-bit source gap, unchanged/lazy inputs, cumulative change against a fixed owner,
new real-owner replacement, reset invalidation and authenticated decision tokens; its history case
checks that only a V2-valid real inference commits input and owns reuse. The native
`nearReusePreservesSlotsAndLazyPackingHandlesEveryInferenceFallback` gate checks the corresponding
slot/fence/fallback path. Build and device qualification for this latest cleanup must be recorded
separately; the historical test totals and timings below are not results for the new implementation.

## Adaptive geometry migration, 2026-10-23

> **2026-11-14:** the client scene-cut pipeline was removed; scene-cut statements in this
> section are historical. See [Depth health](android-xr-sbs.md#depth-health).

Client AI now uses the current Host AI mean-zero/robust-amplitude controller and linear signed
displacement, followed by the shared Host/Game slope and unique-inverse design. Per-graph
ZipDepth calibration remains the amplitude floor. The current policy and remaining model,
sampling and UI-source differences are owned by [Android XR SBS](android-xr-sbs.md#adaptive-client-sbs-depth-coordinate-v2)
and the [three-path audit](client-host-sbs-parity.md).

The final review gate passed on JDK 25 with no skips: all 1,191 JVM tests across 144 suites,
both debug ABI APKs, and the instrumentation APK. Building the instrumentation APK does not run
instrumentation or install anything on the headset.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot'
.\gradlew.bat :app:testNonRoot_gameDebugUnitTest :app:assembleNonRoot_gameDebug :app:assembleNonRoot_gameDebugAndroidTest --console=plain
```

Local evidence is under `app/build/client-sbs-adaptive-validation/`, including
`full-review-final-gradle.log`, the exact Java shader exporter, exported `.comp` sources and hashes,
the local `validate_adaptive.py` harness, and `results-opengl.json` / `results-vulkan.json`.
The harness used the installed VS Code ANGLE libraries to create an offscreen GLES 3.1 context
on the RTX 5080. All 14 exported production compute variants compiled and linked; all 21 cases
passed on each of its OpenGL and Vulkan backends. Both reports bind the same ordered shader
closure SHA-256 `d1893fc1233257e8a19a4a25769581713b9a94d8be9076f7b6c8dd442bee372d`
and record source and compiled-class hashes.

The GPU cases execute the real six-dispatch depth chain and the disparity conditioner. They
cover immediate initialization, graph amplitude floors, independent P05/P95 geometry statistics,
source-time damping/rate limits, the 250 ms boundary, invalid/repeated/regressed clocks,
64-bit clock rollover, NaN/infinite/negative/collapsed depth and recovery, signed zero,
sparse outliers, cuts retaining the camera, linear displacement and hard bounds, unavailable
profiles producing flat output, complete histogram populations at all three production model
sizes, and reflected-padding exclusion with partial workgroups and invalid-interior recovery.
Updated device fixtures publish the new inverse-amplitude profile field and use
deterministic source observations; ready checker inputs must produce stereo so flat fallback
cannot silently pass their comparison.

This is PC shader correctness evidence. It does not execute LiteRT, MediaCodec or SceneCore and
does not establish Adreno behavior, sustained throughput, comfort or thermal improvement. Before
claiming headset acceptance, update-install the built APKs using the data-preserving procedure
below, run the depth/disparity and inverse-render instrumentation gates manually, then inspect
moving foreground, scene cuts, static reuse and long-gap recovery during a sustained stream.
No device installation or instrumentation was run for the evidence above.

### Model calibration and Stats review

> **2026-11-14:** the client scene-cut pipeline was removed; scene-cut statements in this
> section are historical. See [Depth health](android-xr-sbs.md#depth-health).

The October 23 follow-up reproduced all three historical graph scales and audited 192 saved
paired predictions from eight clips. `tools/calibrate-zipdepth-v2-scale.py --mode adaptive-audit`
now reports native-grid raw statistics, robust amplitude targets, floor activation and collapse
margins without fitting replacement constants or inventing observation clocks. Its ten focused
tests passed using `E:\ApolloDev\modelopt-py312\Scripts\python.exe` (Python 3.12.14,
NumPy 2.5.1). Host percentiles are measured before any area resize used for coordinate comparison.

| Client graph | Observations | Amplitude floor active | Minimum raw standard deviation / current collapse epsilon |
|---|---:|---:|---:|
| `672 x 384` | 96 | 4 | 32,282 |
| `896 x 384` | 48 | 8 | 29,893 |
| `928 x 384` | 48 | 0 | 48,323 |

Thus the inherited floor controls only 12/192 instantaneous targets in this corpus. The ultrawide
corpus does not identify a smaller floor at all: every observation already uses its measured
robust half-span. These results do not prove that the current floors are optimal, and none of
the clips is a near-collapse/noise control. No amplitude prior, collapse epsilon, cut threshold,
display bound or controller time constant was changed from this audit.

The client predictions came from source PyTorch FP32 CPU with the old 3x3-footprint/RGBA8 input
preprocessing. Their metadata is in
`build/client-sbs-model-eval/results/zipdepth-official384/quality.json`. The saved host derivative
metadata identifies the September native fused model run, but its original authenticated capture
directory is no longer present. Current exact-area LiteRT/decoded inputs, HDR, inference/reuse
clocks and labelled cut/exposure sequences are absent. A fresh matched-input run on every client
graph is therefore required before claiming adaptive recalibration, temporal acceptance, or
model/grid-specific collapse or cut retuning. Shared display-space and time-domain policies are
not raw-model-unit calibration parameters.

Reports are under `app/build/client-sbs-adaptive-validation/calibration-review/`:
`adaptive-raw-observation-audit.json` and `historical-scale-reproduction.json`. The audit records
the interpreter, production-owner files, supplied metadata and all 384 paired file hashes;
its ordered prediction manifest SHA-256 is
`acdd3c5524ffa2de6d27e89d439b01160f3b47ab320ad9dc7a37b2a65def3ddb`.

The code review covered the raw statistics/controller, split source clock, reset/cut/reuse
ownership, append-only GPU state, cached inverse and sampled Stats. It corrected the obsolete
calibration-tool/manifest claims, the documented health-state size, Host's misleading fixed-pop
and current-geometry labels, and a Client Stats target which could remain visible for a rejected
observation. Applied zero/inverse remain visible as held values; rejected targets and percentiles
are unavailable. Host telemetry v2 cannot supply the new camera numbers or identify its geometry
policy, so the pane explicitly reports that limitation rather than interpreting legacy fields.

## Physical Galaxy XR GPU gate, 2026-10-24

> **2026-11-14:** the client scene-cut pipeline was removed; scene-cut statements in this
> section are historical. See [Depth health](android-xr-sbs.md#depth-health).

The current arm64 client passed 20 GPU instrumentation tests on the SM-I610 through ten manually
selected invocations, with zero failures or ignored tests. The main APK already matched the
installed SHA-256 `89acdb0609d7c392a278d112409df6a08e8b0d99953950ef5e1f16be799463ab`,
so it did not need another install. Only the test APK was update-installed and removed.

| Coverage | Passing tests |
|---|---:|
| Production ZipDepth graphs, all three aspect sizes | 3 |
| Native Near reuse, slot/fence ownership and lazy-packing fallback | 1 |
| Adaptive depth, cut/history ownership, validity and diagnostic recovery | 7 |
| Disparity conditioning, scratch equivalence and production shapes | 2 |
| Exact inverse seed, refinement and packed offscreen composition | 1 |
| Scene-cut decisions and long-lived Near ownership | 2 |
| Reliable-history parity and missing-detector fallback | 2 |
| Source ordinals, partial tiles and exposure before area resize | 2 |

All three graphs reported 163/163 delegated nodes in one OpenCL partition, Float32 GL buffers,
FP16 compute and CL/GL interoperability. The packed inverse/refinement check produced the
expected left/right center samples. The logs contained no unexpected Client GPU shader,
context, fence, native-slot, teardown or crash errors. Two Near warnings came from deliberate
malformed-record/authentication cases and their required real-inference fallback. The diagnostic
copy test intentionally injected a GL error, consumed it and verified recovery. Unrelated system
and other-package errors in the full device log were not attributed to the client.

Log inspection found a test-only diagnostic bug: the raw-mean test logged reused health views
after reset, printing zeroed values even though the earlier assertions had passed. The test now
copies its observed scalars before reset. Its additional on-device recheck passed and logged
`zero first=1.046500 adapted=1.052007 currentMean=1.056500 invalidReady=false`. This changed no
production geometry.

The main app was stopped consistently for before/after private-data snapshots. All 11 settings,
database, certificate/key and identity files retained identical hashes, including host pairings
and current-session/view preferences. The sole difference among the 12 persistent files was
`files/profileInstalled`: the 24-byte AndroidX `ProfileVerifier.Cache` marker, independently
identified from the installed dependency. The raw runner therefore correctly records
`persistent_data_unchanged=false`; `review.json` classifies that runtime metadata and confirms
settings/pairings unchanged. No preference, database or credential restoration was needed.
Temporary recovery archives containing credentials were deleted after verification. The main
package was never uninstalled or cleared; only `.test` was removed, and the launcher was reopened.

Evidence is under `app/build/client-sbs-headset-gpu-2026-10-24/`: individual instrumentation
outputs, `device-logcat.txt`, the corrected diagnostic recheck, before/after/final hash manifests,
`summary.json`, and the classified `review.json`. The manual selectors below now name the current
methods and omit external-model diagnostics. This passes the physical Adreno/CL-GL correctness
gate; it does not qualify sustained MediaCodec-to-SceneCore streaming, temporal model calibration,
visual comfort or thermal performance.

## Interrupted Client AI 3D streaming capture, 2026-10-24

The requested 15-minute streaming test was interrupted when the headset reported `xr_doff` and slept at
18:03:23.201 device local time. The user chose to report the interrupted capture rather than
restart it. There were 659.6 seconds (10 minutes 59.6 seconds) of active observation, followed by
157.7 seconds of asleep/stopped-stream collection. Idle GPU readings and cooling are excluded
from active statistics. This is partial live evidence, not a completed 15-minute qualification.

The unchanged session was Client AI 3D, 1920 x 1080 at 30 FPS, HDR/full-range HEVC Main 10,
Qualcomm `c2.qti.hevc.decoder`, lowest-latency/latest-frame pacing and the
`zipdepth-base-static-672x384` complete OpenCL FP16 graph. Two accessible Stats snapshots,
about 171 and 453 seconds into the capture, each showed sender/receive, decoder
output/release/surface and SBS output at 30 FPS, with 0.00% sampled network loss. Their
latch/infer/reuse/output rates were respectively `30 / 0 / 30 / 30` and
`30 / 15.5 / 14.5 / 30`. These are mixed reuse/inference windows, not continuous worst-case
inference load. The second window reported LiteRT call-wall average/maximum 16.63/20.04 ms
and depth age 22.24/26.43 ms. Both showed valid, ready geometry and zero exceptional fault
counters. A zero-inference window and rounded `0.00 ms` GPU timer do not mean inference or
depth processing is free.

The `ClientSbsEgl` producer averaged about 29.8 swap returns per second, but its timing was
uneven: median interval about 33.0 ms, P95 56.8 ms, P99 64.8 ms and maximum 295.2 ms.
The pre-sleep result excludes 17 teardown returns: 2,185/19,662 intervals (11.1%) exceeded
50 ms, including 30 over 100 ms. Twenty-nine of those long gaps clustered around 113–122
seconds and one occurred near 459 seconds; their cause is not established. This is producer-call
cadence, including reused depth, rather than real-inference FPS or measured eye-buffer
presentation. The compositor marker ran at 72 Hz. The sparse app FrameTimeline layers do
not identify the SceneCore video surface, so no headset video dropped-frame percentage is
derived from them.

Across 641 active GPU samples, whole-device busy averaged 59.5%, ranged from 45% to 77%,
and P95 was 69%; sampled clocks ranged from 421 to 788 MHz. All 22 active health probes
observed the same app PID, an awake/resumed Game and Android thermal status Severe (3).
The headset was already Severe at the beginning. Current HAL readings, cached readings and
vendor AP/skin policy sensors must remain distinct; these do not establish physical contact
temperature. Current HAL GPU0 ranged from 72.0 to 84.9 °C; the AP/skin policy value ranged
from 70.8 to 76.9 °C. There is no cold baseline, matched Normal/Host comparison or per-app GPU
execution trace, so these results establish neither thermal improvement nor the cause of
clock changes.

The app PID had no error/fatal entries, crash, shader, context or fence failure in this log
window. The log was not clean: it contained 275 non-JNI-local-reference warnings and six
`CPM.Node.close` warnings in the app, plus many SystemUI XR swapchain call-order errors and
compositor empty-buffer errors. Their source and effect remain unresolved. An out-of-order
audio observation disabled fast FEC recovery near 611 seconds; it does not itself prove an
underrun or backlog. The speculative RFI mode message
near 145 seconds only re-enables the transport policy; no actual speculative or unrecoverable
RFI request was observed. Sampled zero loss does not prove a loss-free whole run.

The saved trace spans 816.7 seconds and retains scheduler coverage across the active period.
Its parser reports 26 negative-timestamp drops of unidentified cause. All 28 ftrace-setup
notices identify unknown vendor tracepoints; decoded setup statistics have no failed-enable,
atrace or raw-ftrace-parse error. Preserve the timestamp caveat rather than calling the
capture lossless. There is no complete start/middle/end Stats
set or final awake window, and visual quality/comfort were not measured. Longer moving-content
inspection and a complete sustained run remain open.

The independent trace review also retains six skipped compact scheduler-switch records,
17 skipped compact waking records and one FrameTimeline parser error. No nonzero buffer
overwrite/discard or ftrace overrun counter was reported, and all 161 requested flushes succeeded.

All 12 persistent-file fingerprints matched the pre-capture baseline exactly, including
preferences, pairing database, certificates and identity files. No settings, pairing, package
or app-data reset was performed. Capture processes were stopped; the local trace hash was
verified against the device before removing only the temporary capture files.

Evidence is under `app/build/client-sbs-stream-15m-2026-10-24/`, including `REPORT.md`,
`capture-summary.json`, `resource-analysis.json`, raw GPU/thermal/log data, Stats snapshots,
the trace and reproducible SQL. The directory name records the requested duration, not a pass.

## Client pacing and XR layout follow-up, 2026-10-24

The interrupted trace's decoder output queues already have 32 intervals over 100 ms, with
P95/P99 spacing 41.13/48.05 ms, compared with 56.83/64.83 ms at the SBS producer. The worst
295 ms swap-return gap includes three decoder queues and acquisitions; the EGL owner spends
about 289.5 ms sleeping and only 4.4 ms running. It is not a 295 ms swap or demonstrated
`updateTexImage`/CPU-priority stall. The old trace lacks inference and authenticated-retention
markers, so it cannot distinguish all native waits from intentional source-repeat retention.
An unchanged retained picture must not be counted as a dropped changed frame.

The client follow-up fixes unconditional EGL swaps after renderer callbacks that did not
populate a back buffer, and holds ordinary no-adoption wakes without redrawing the previous
pair. New results, flat fallback, stale-depth deadlines and pending two-draw presentation
proofs retain their existing behavior. The renderer's one-shot submission authorization is
consumed by the EGL owner; context-loss recovery and post-swap capture remain guarded by the
same generation/attachment contract.

The input/layout SurfaceView now remains INVISIBLE in Client mode too. It has no producer;
the old capture's CPM messages identify this empty Game BLAST layer separately from the
SceneCore video surface. Attached, positive View bounds now provide deferred created-before-
changed input metadata, with unchanged sizes suppressed. Unexpected active child/container
detachment still stops native streaming before renderer cleanup; acknowledged mode exit does
not stop the stream. Stats/settings positioning also skips identical cached PARENT poses.

Static system-trace sections `ClientSbs.native`, `ClientSbs.adopt`, `ClientSbs.compose` and
`ClientSbs.sourceRepeat` distinguish native call-wall work, result-adoption attempts/composition calls
and accepted retained-source events in future captures. They enable no background performance
logging, inference timer, quality change or tensor readback. They measure CPU call regions,
not pure GPU execution time.

The warning investigation audited current app-owned JNI reference cleanup and the resolved
SceneCore/Impress 1.0.0 artifacts. Both Impress 1.0.0 and the available 1.1.0-alpha01 retain
the incoming-transform-array cleanup seen in the earlier direct warning-site stack. ART treats
that transition-reference deletion as a no-op while warning under CheckJNI; this is not proof
of an app reference leak. A fresh current stack remains a confirmation step. The SDK also owns
its private Node cleanup; the app's public Entity disposal is already recursive. No native
rebinding, private Node close, binary patch, warning suppression or speculative SDK upgrade is
used. SystemUI swapchain call-order errors remain a separate unresolved platform issue.

Evidence is under `app/build/client-sbs-pacing-fix-2026-10-24/`, including `INVESTIGATION.md`,
stage-correlation SQL/JSON, test/build and deployment evidence. SDK evidence is under
`app/build/jni-warning-review-2026-10-24/` and `app/build/xr-warning-review-2026-10-24/`.
These fixes do not themselves establish a reduction in frame-gap, GPU, thermal or warning rates;
an awake moving-content capture is required for that comparison.

The final JDK 25 gate passed all 1,209 JVM tests in 145 suites with no failures, errors or skips,
and assembled the debug APKs. The arm64 APK was update-installed and read-back hash verified as
`00a5301d9b3a4254e69aa454b12942bd51c3abf2cc2923e88f4ad68254a25719`. Launcher startup had
no crash, but retained a HWUI swap-preservation mismatch and framework warnings; it is not a
Client SBS stream test. The headset remained asleep, so fresh live pacing/warning qualification
was not performed.

All 12 persistent files matched immediately after installation. Startup then updated only the
24-byte AndroidX profile cache and `android.app.ActivityThread.IDS.xml`'s single `IDSCount` integer.
The device framework's `android.app.IdsController` bytecode identifies the latter as UI-observation/
training state, not a Moonlight setting. All ten settings/database/certificate/identity files
retained exact hashes. The raw all-files-unchanged result remains false; the classified settings/
pairings-preserved result is true. No runtime metadata was restored, and the private recovery
archive was removed after verification. `FIX-REPORT.md`, `deployment.json`, `startup-check.json`
and `fingerprint-review.json` retain the exact evidence and remaining limitations.

### Five-minute post-deployment stream verification, 2026-10-24

The same installed arm64 build completed 300 seconds of awake/resumed Client AI 3D at the saved
1080p30 HDR/full-range HEVC settings, with Stats visible. The user reported smooth moving
content with no black flashes. All 12 before/after persistent fingerprints matched exactly.
No app error/fatal entry, serious GPU/crash pattern, non-JNI-local-reference warning or empty
Game SurfaceView buffer warning appeared within the active interval. Eight app Node-close
warnings and 21,600 SystemUI XR call-order error entries remain. Headset doff/sleep occurred
after the timed window; later teardown warnings are classified separately.

The trace covers 299.700 seconds of the active interval: its automatic stop precedes the
resource timer's end by 300 ms. The retained overlap has 8,926 native calls, adoption attempts,
composition markers and EGL swaps, with 8,927 decoder queue/input-acquire markers. Producer
first-to-last cadence is 29.782/s; median/P95/P99 intervals are 33.460/52.714/61.612 ms.
There are 636/8,925 intervals over 50 ms and one 119.360 ms gap over 100 ms. That gap begins
about 174 ms after the middle UI observation ends; excluding intersecting UI observations
does not remove it. No host-source-repeat marker was observed. Equal totals support no
duplicate submissions in this sample, not guaranteed per-frame pairing or final eye-buffer FPS.

Near-start/middle/near-end Stats output was 30/30/29.9 FPS; real inference was respectively
8.7/0/3.4 FPS, with reuse supplying the rest. All sampled geometry was ready/valid and all
sampled exceptional fault counters were zero. These are short windows, not whole-run inference
statistics or continuous worst-case load. Whole-device GPU busy averaged 48.82% over 291
active reads, range 31–63%, at 421–788 MHz. Thermal moved Light→Moderate→Severe by about
91 seconds. The earlier run began Severe and used different moving/reuse workloads, so the
lower observed tails and GPU readings do not establish a controlled improvement.

All 59 flushes succeeded and all scheduling bins retained events, with the known short tail.
The trace retains one negative-timestamp drop, six/three skipped compact sched-switch/waking
records, five service-global discarded chunks and 28 unknown-vendor-hook setup notices; raw
setup packets have no failed-enable, atrace or ftrace-parse error. It is not lossless evidence.
The owning artifact record is `app/build/client-sbs-postfix-verify-2026-10-24/REPORT.md`, with
raw data, reproducible SQL, independent reviews and identical manifests. The temporary device
trace and capture helpers were removed after hash verification. This passes the short entry/continuous-output/
data-preservation check; uninterrupted 15-minute, thermal and final-presentation qualification
remain separate.

## Audio startup and unused XR holder, 2026-09-07

The 11:45 session exposed an empty AudioTrack start during native audio's initial 500 ms
resync/discard interval. Playback now waits for current-generation PCM to prime the existing
actual device start threshold. Focus loss, stop and replacement clear priming; backlog recovery
uses the actual output-buffer duration. No audio buffer, overload ceiling or retry deadline grew.
The later 11:45:18.182 underrun and 11:45:36.316 backlog recovery are not proven to share this
startup cause; no matching Wi-Fi scan or causal Cinema event was established.

Normal/Host direct SceneCore presentation no longer exposes the paused, producerless Android
GLSurfaceView holder. Client SBS enables it after decoder parking and disables it after the
acknowledged EGL detach/direct rebind. Intentional removal preserves the connection; unexpected
Client holder loss retains stop-before-cleanup. This addresses the unused layer behind 60 empty
buffer reports, but requires a fresh live capture to verify runtime behavior and any GPU saving.

A separate native video-array local-reference leak is fixed. Failed growth preserves the prior
buffer, and allocation failures are reported without leaving a pending exception on the video
thread. The native fixture passed 512 growth/reuse cycles, allocation failures and final cleanup;
it is part of the transport-contract CI workflow. All 120 focused JVM tests across 16 suites
passed with no skips, including audio priming/backpressure/focus, holder lifecycle/ownership,
connection/input, Cinema, Stats and blending-request regressions. Both debug ABI APKs assembled.

At that initial review, the 261 non-JNI-local-reference warnings remained unresolved: all emitting threads were
identified as Binder workers, but no warning-site stack identifies the offending library. The
independent local-reference leak must not be called a fix for those warnings. Device API 3 also
rejects native media-blending control even when the SDK preference getter retains OPAQUE.
[SceneCore's release page](https://developer.android.com/jetpack/androidx/releases/xr-scenecore)
still lists the already-used beta02 as latest on September 7. No warning suppression or speculative
dependency substitution was introduced.

Build/test/deployment evidence is under `app/build/runtime-audio-fixes-2026-09-07/`. Original logs
and Binder/native investigation remain under `app/build/log-review-2026-09-07-1148/`. No host,
model or shader change was needed. Live playback qualification was pending at that build stage;
the subsequent captures and final qualification are recorded below.

The subsequent update-install verified SHA-256
`b98c20e80b8b78bd8b9dd1a36ed9c7eee700f78ced144019a4f180b85a551711`. The new Host 3D
session confirms the unused Android holder is absent and its empty-buffer reports stop; it does
not quantify GPU savings or qualify physical Client 3D transitions. Startup priming succeeds, but
the platform explicitly rejects FAST and forces XR_SPATIALIZER deep-buffer output (5130 frames
at 48 kHz). This is the actual platform buffer, not the 1920-byte/10-ms request. Shared audio/video
disturbances recur about 120 seconds apart; a separate burst has Wi-Fi scan-completion evidence.
Neither complete short trace includes a periodic disturbance. A longer attempt began after
headset doff/sleep and is excluded from playback evidence. The complete system bug report and
capture qualifications are under `app/build/system-capture-2026-09-07/`; its `capture-summary.md`
distinguishes finalized healthy traces, partial/asleep traces and the still-pending warning-site
JNI stack. No production changes were introduced during capture.

After the wearer reconnected, a finalized 150-second trace (host 14:25:59.417–14:28:29.557)
captured the periodic disturbance at device 14:27:13. Audio and video receive threads wait for
incoming data together, and Qualcomm packet-delivery threads sleep before waking both receivers.
The decoder workers are not starved of CPU, the mixer keeps its cadence while queued PCM drains,
and no overlapping app GC explains the event. The evidence places the pause before application
decoding but cannot separate host transmission, access-point delivery, or headset radio/firmware.
See `audio-live-cycle.pftrace` and its companion review in the same capture directory. Two later
native debugger attempts attached but failed during stop/resume handling; both cleaned up and
left the app untraced and resumed. They occurred after the timing trace and yielded no JNI stack.

## Audio route request and opacity reporting, 2026-09-07

The first routing experiment preserved game audio usage while identifying the PCM as an audiovisual
soundtrack. API 32+ stereo opted out of optional platform spatialization; multichannel retained
platform surround rendering. Setup, fallback, focus and replacement shared these attributes.
One-time audio configuration logs now separate requests from the native-granted performance
mode and existing buffer/start threshold. The audio write path and recovery limits are unchanged.
This targeted the observed forced spatializer/deep-buffer route. The live qualification below
established its result and the final removal of that experimental opt-out.

The opaque-video adapter no longer reads the cached SDK blending value or returns it as native
success. It retains the best-effort request and independent visibility transitions. This corrects
an acceptance assumption; it cannot add the missing media-blending capability to device API 3.
There is no measured GPU improvement from this change and no warning suppression.

The 58 focused audio, opacity and surface-handoff JVM tests passed with no failures/errors/skips;
both ABI APKs assembled. The arm64 APK was update-installed and its on-device SHA-256 matched
`96e057fe520d4d90d159968504190d2fddf2851544c6febbf4051412d1667572`.
Evidence is under `app/build/runtime-route-fixes-2026-09-07/`. The headset was asleep during
deployment; live audio route qualification and identification of the JNI warning caller remain
pending. Host source was not changed in this iteration.

Subsequent inspection of the saved bugreport's audio policy shows a broader platform constraint:
the built-in Speaker routes through `deep_buffer` or the voice-call path, and the configured
output profiles expose no FAST/MMAP media output. Output 13 reports `PRIMARY|DEEP_BUFFER` with
110 ms policy latency. Properties include `audio.deep_buffer.media=true` and
`vendor.audio.feature.deepbuffer_as_primary.enable=true`. The scoped excerpt is
`app/build/system-capture-2026-09-07/audio-policy-evidence.txt`. Thus the earlier forced deep-buffer
observation must not be attributed solely to optional spatialization. The stereo opt-out cannot
create a missing fast output; the hardware test must report its actual effect. The policy latency
is not an acoustic end-to-end measurement, and the voice-call path is not a valid media workaround.

The wearer then reconnected on the treatment build. At 15:13:16, the log confirms `NEVER` reached
the policy, but the granted performance mode stayed `NONE` and the buffer/start threshold stayed
5130 frames. The active track still used output 13 / XR_SPATIALIZER / PRIMARY|DEEP_BUFFER. The
snapshot's 194.23 ms track latency versus the earlier 163.47 ms is explained approximately by
different queued PCM (2906 versus 1424 frames); it does not establish a regression or improvement.
Output write-latency averages were essentially unchanged (134.50 versus 134.24 ms). The initial
four-block/~16 ms recovery overlapped HAL speaker initialization, with no subsequent backlog
warning in the pre-debugger sample and zero current-track underruns in its snapshot. Evidence is
`app/build/runtime-route-fixes-2026-09-07/live/`.

Because the spatialization opt-out gave no demonstrated route benefit, it was removed. The final
implementation keeps GAME/MOVIE media classification, platform-default spatialization and truthful
performance-mode reporting. Its 57 focused tests passed; both ABIs built. The final arm64 APK was
update-installed and the device hash matched
`ad0b6eb7f9f04729c97b36214f88851306dd4fce5b17a280e20dc4eea52b8224` at 15:25:47.
No additional live session was required from the wearer after that cleanup installation; no
latency or GPU improvement is claimed for the final build.

The warning-site JNI capture succeeded during reconnect in
`app/build/system-capture-2026-09-07/jni-warning-20260907-152111/`. It identifies the captured
warning's caller as Impress beta03 `SplitEngineSubspaceManager.nForwardSubspaceTransform`, whose
cleanup calls `DeleteLocalRef` on its incoming transform-array reference. JNI permits deletion of
local argument references; ART's transition-reference implementation warns and performs a
successful no-op here. This establishes the source of this compatibility warning, not a leak or
use-after-free. The qualified stack/disassembly report is `jni-impress-root-cause.md` in the same
capture root. No newer published Impress version or supported app control was found. No warning
suppression, private JNI rebinding or binary patch was introduced. The successful capture took
63 ms for the raw stack and detached cleanly; cleanup verified `TracerPid: 0` and a running app.
All debugger intervals are excluded from performance claims.

## Cinema environment subpanel, 2026-09-07

Cinema now follows the existing tile/subpanel pattern: first tap enters using the saved background,
and an active tile tap toggles the shared lower panel. Its connected choices are Black, System
environment and Passthrough; Exit Cinema restores the previous transform/preferences and closes
the panel. The presentation and environment ownership contract lives in `android-xr-sbs.md`.

All 96 focused JVM tests across nine suites passed. They cover the three environment modes,
capability and asynchronous state changes, partial SDK failures, preference restoration, durable
defaults, actual subpanel interactions, late/hidden choice callbacks, and shared panel/control
regressions. Both debug ABI APKs assembled. Seven new strings are synchronized across English and
all 28 existing translations; XML and array IDs were checked. No model, shader or host change was
needed for this iteration.

The arm64 APK was update-installed with app data and pairing preserved. Installed/local SHA-256:
`039604252ef3fd6d1c83e3d692e14fab4c4f8701286be4679f87a34bf35ed1b3`.
Evidence is under `app/build/cinema-environments-2026-09-07/`. Live headset verification of all
three backgrounds and the shared panel remains pending; mocked SceneCore tests establish request
and restoration behavior, not device compositor acceptance.

## Expanded Host Stats and fixed dock, 2026-09-07

The host/client pair now uses one 240-byte version-2 telemetry body. Original Sunshine/Apollo
connections remain capability-gated; the unpublished custom version-1 format is not supported.
Stats shows independent GPU infer/reuse/invalid and output rates, publication/copy freshness,
and eight cumulative CPU/GPU stage means with sample counts. Performance-only updates may advance
without advancing the health chart. The host contract in `host-sbs.md` owns wire fields and
measurement semantics; `android-xr-sbs.md` owns client presentation and lifecycle behavior.

The dock has no secondary-action expander. End session stays visible immediately before the debug
Dump 3D button, and the panel width follows its actual tile count. All 24 new Stats strings are
translated into the 28 existing locales; the obsolete expander labels were removed. XML, unique
keys, format placeholders and preservation of unrelated resource entries were checked.

All 93 focused JVM tests across 11 suites passed, including strict V2 parsing, host-clock rates,
reset/wrap/stale cases, independent health/performance updates, original-host capability gating,
subscription lifecycle, real Stats tables, dock collapse/reveal and tile sizing. Both debug ABI
APKs assembled on Temurin 25.0.3+9. Native control and encrypted packet/FEC fixtures passed. The
companion optimized host built and passed 135 focused tests across 28 suites.

The arm64 APK was update-installed without clearing app data or pairing. Installed and local
SHA-256 match: `d5cd9957a867f78e16e42e0dddf1abe8cc6e9f99f8100c6dad4a65bfffcf32ee`.
Evidence is under `app/build/host-stats-2026-09-07/` and
`app/build/host-stats-v2-2026-09-07/`. The new host executable has not been started; final-pair
headset layout, telemetry cadence and runtime latency remain to be live-qualified. No shader,
model or rendering-policy change was made in this telemetry/dock iteration.

## Host Stats and negotiated source repeats, 2026-09-06

Host Stats subscriptions now follow visible Stats ownership. Hiding cancels retries, unsubscribes
and clears local chart history; reopening requests fresh samples, and late packets cannot restore
hidden history. The host also fixes its GPU-opaque snapshot admission, repeated cut-pulse reporting
and the separate processing-latency/content-age fields. Host implementation and wire semantics are
owned by the companion host documentation.

Client SBS can additionally retain already-presented output for negotiated unchanged encoder input.
It attributes tokens through exact input PTS and output Surface timestamps, with bounded metadata
rings and codec/surface epochs. The ordinary decoder and SurfaceTexture drain continue. A valid
GPU-authenticated Near adoption is required before retention; successful texture allocation cannot
authorize retention of invalid depth or unresolved geometry history. The initial codec-settling
heuristic and its lossy-quality limitation are defined in `android-xr-sbs.md`; no recurring Near
age limit or pixel-equality reduction was restored.

All 156 focused JVM tests across 19 suites passed, covering decoder attribution, epoch/PTS failures,
long static retention, unknown/changed/cropped sources, GPU-owner validity and presentation conflicts,
Stats hide/reopen/retry ownership, existing decoder recovery and renderer scheduling. The eight new
renderer tests exercise the real renderer state with a mocked view. Initial JVM reflection failed
on unavailable legacy GL types; targeted method-handle lookup fixed test resolution without changing
production visibility or relaxing assertions. Both debug ABI APKs assembled on Temurin 25.0.3+9.
The native packet/FEC gate passed encrypted HEVC/AV1, capability negotiation, zero/legacy/long headers,
short-header truncation and recovery cases. Evidence is under
`app/build/source-identity-review-2026-09-06/`.

The new Stats row is localized in English and all 28 existing translation files. Both keys and
format placeholders were validated, existing entries were unchanged, and all 16 relevant UI tests
passed again after the resource update. The final APKs assembled and the arm64 APK was
update-installed with app data and pairing preserved. Installed and local SHA-256 match:
`9daf18937ebeb8a21d8ee5cd5a472889da9a43cbda87a3b51802b925e2d50c4c`.

This qualification does not measure live repeat rate, display quality after stopping motion,
Host Stats refresh cadence, end-to-end latency or whole-device GPU utilization. A headset stream
must still confirm those behaviors with the final host/client pair.

## Processor setup and Stats review, 2026-09-06

The current depth/disparity processors initialize fixed uniforms once per private program,
removing 21 steady-state uploads per normal real-inference/postprocess cycle. Decoder Stats avoid
hidden-window snapshot/histogram allocation; visible rows retain unchanged text and coalesce
panel-sizing callbacks. Rendering contracts remain in `android-xr-sbs.md`.

Both debug APKs assembled on Temurin 25.0.3+9. All 258 focused JVM tests and nine Galaxy XR
depth/disparity GLES tests passed. The new fixed-uniform test checks program isolation, temporal
resets, repeated raw output and disparity dispatch. Its initial sampler float-query assertion
failed; using the integer sampler getter passed with the production APK unchanged. No assertion
was relaxed. The existing output and production-shape tests also passed.

Evidence is under `app/build/perf-review-2026-09-06-*`; the final GLES log is
`perf-review-2026-09-06-gles-retry.log`. The update-installed arm64 APK SHA-256 is
`b8f6d76d4af9e91f49fc2c2fd8454021094ef4fca995e575c83a908d1cbe261d`.
Saved app data/pairing were preserved, and only the `.test` package was removed after testing.
These gates establish correctness and removed redundant work; live FPS, latency and device GPU
utilization improvements have not yet been measured.

## Audio recovery and runtime follow-up, 2026-09-06

The 12:03 live Host SBS session's client snapshot is under `app/build/log-review-2026-09-06-1203/`.
It confirms the preceding optimized APK and 7680x2160 HDR direct decode, with the physical display
at 90 Hz. Operational logs do not establish actual decoded FPS or dropped video frames.

Eight audio-backlog recoveries at headset time 12:05:33.676–12:05:34.911 discarded about 410 ms of
PCM across the burst. The measured headset clock was about 3356 ms ahead of the host. A separate
code review reproduced premature recovery reporting: native backlog could reach its target, but
the next PCM write could still fail or stop early after the drop totals had already been cleared.
Two real-renderer tests first failed, then passed with reporting/reset after a complete write on the
same active playback generation. The fix adds no native-queue reads, waits or stricter discard
policy. It fixes accounting; it is not evidence that the audio gaps have been eliminated.

Three legacy migration readers now avoid opening absent databases. Tests also create and migrate
all three real historical schemas alongside a current computer and verify preservation after
reopening. All 31 focused audio, priority and database tests passed; the non-root debug APK assembled
and was update-installed with app data preserved. SHA-256:
`203d144eedf2961703b6175e588f74951802d6495d1f12a3ff5e409c937debff`.
Evidence is under `app/build/audio-cadence-2026-09-06-*`. The main app was not uninstalled or cleared.

Read-only Wi-Fi service history records scan completions at 12:05:35.206, 12:07:36.864, 12:09:38.520,
12:11:40.174 and 12:13:41.832, about 121.7 seconds apart. Later audio recoveries align with these
too; the last reported recovery at 12:13:41.825 precedes scan completion by about 7 ms. This repeats
the earlier scan correlation but does not identify the requesting module or radio failure mechanism.
`AllSingleScanListener` also receives scans initiated by other modules; associated network selection
was already disabled, external-app one-shot scan requests were zero, and scan throttling was enabled.
The service dump and device context are under `app/build/wifi-scan-review-2026-09-06/`.

The saved link used 6295 MHz and Android Wi-Fi standard 8 (802.11be). Samsung acknowledges Galaxy XR
PC-streaming stutter on Wi-Fi 7/6 GHz and recommends temporarily using Wi-Fi 6/5 GHz while an update
rolls out. A matched test should keep stream settings fixed and span several scan cycles. The notice
does not name our exact periodic symptom or a fixed firmware version, so the observed
`I610UEU2AZF3`/June 2026 security patch cannot be classified from that notice alone.
[Samsung guidance](https://www.samsung.com/us/support/troubleshoot/TSG10007646/),
[Android Wi-Fi standard constants](https://developer.android.com/reference/android/net/wifi/ScanResult#WIFI_STANDARD_11BE).

Keep scan throttling enabled: it limits app `startScan()` calls, not all system scans. The generic
Wi-Fi-scanning setting is not a reliable connected-scan shutdown switch. Disabling Location Accuracy
is a lower-confidence controlled test only if that service is the requester; XR availability is
unverified and location-dependent features can lose accuracy. No device setting was changed during
this review. [Android scan throttling](https://developer.android.com/develop/connectivity/wifi/wifi-scan),
[Google Location Accuracy](https://support.google.com/android/answer/3467281?hl=en),
[AOSP scan listener](https://android.googlesource.com/platform/packages/modules/Wifi/+/c6e2a6083b342a9196091f17ab5276cac8f4d2b3/service/java/com/android/server/wifi/WifiConnectivityManager.java).

The capture also contains 181 non-JNI-local-reference warnings, eight subview messages during the
stereo commit, and 28 startup pose warnings. There is no fatal exception. The subview messages come
from SceneCore's native media-material path; application head-pose reads use published runtime
state. The JNI warning lacks a native stack to identify its exact library. No warning suppression
or unverified dependency replacement was made; official SceneCore releases still listed beta02
when checked. Dependency sources are retained under `app/build/xr-warning-review-2026-09-06/`.

## Historical client reuse and model-internal review, 2026-09-05

> **2026-11-14:** the client scene-cut pipeline was removed; scene-cut statements in this
> section are historical. See [Depth health](android-xr-sbs.md#depth-health).

The [six client reuse changes](client-performance-reuse-review-2026-09-05.md) were built on JDK 25
and tested on the physical Galaxy XR SM-I610, Android 14/API 34. All 853 non-root debug JVM tests
passed, both APKs assembled, and seven focused output-scatter tool tests passed. Host production
code and model assets were not changed by this client optimization pass.

The offscreen/device gates passed for sparse OES ordinal sampling (2 tests), R32F conditioner
differential/production shapes (2), reliable-history parity (2), classifier ownership/expiry/lazy
packing (4), real native inference/cache/fallback (1), and archive retention/corruption (1).
The additional opt-in classifier timing fixture also passed. Its supplied depth-state flags isolate
classifier behavior; it does not establish a full decoded-video temporal trajectory.

The initial native test used a real 672×384 production model, asymmetric RGBA8 textures, shared EGL
contexts, and the actual JNI fence protocol. It verifies all-pixel RGB packing with the vertical
row conversion, untouched input on EXACT, bit-identical cross-slot raw output, replacement real
owners, same-slot retention, and fresh packing after malformed authentication/reasons, CPU bypass,
the then-current owner expiry, invalid record ranges, and disabled record reads. The implementation aliases
the last real output slot, avoiding a separate raw buffer and every-inference copy. Sparse ordinal
and conditioner tests compare against the preceding dense-sample/RGBA32F horizontal paths.

The archive test uses a uniquely created disposable cache directory, opens the real packaged
archive only twice for A → B → A, then verifies that corrupted speculative C is extracted again.
All three final files pass their manifest hashes. The live production cache and saved settings
are outside that test directory.

At 672×384, 20 native warmups and 50 measured invocations per path with a partial wake lock gave:

| Native path | Median invoke-to-output-ready | p95 |
| --- | ---: | ---: |
| Real inference, including deferred pack | 10.927 ms | 11.385 ms |
| Exact raw reuse, alternating output slots | 0.894 ms | 1.608 ms |

These timings include the JNI/worker/fence path, but exclude classification, matched-color capture,
depth/profile/geometry processing, and XR presentation. They do not predict whole-stream FPS.
An earlier run without a wake lock had large inference outliers and is not used for the table.
Before raw-slot aliasing, the same bounded wake-lock fixture measured 11.588/1.244 ms medians;
these sequential runs are supporting evidence, not a randomized sustained A/B.

Before exact-input expiry was removed, the separate classifier fixture ran 8 warmups and 32 samples
per leg, with eager/lazy order reversed
on its second round. Moving inputs produced 32 INFER decisions in every leg. Identical inputs gave
6 near, 24 exact, and 2 refresh-infer decisions in every leg under synthetic 30 fps capture clocks.
Moving eager/lazy medians were 1.568/1.405 ms and 1.617/1.290 ms; identical eager/lazy medians were
1.251/1.217 ms and 1.254/1.199 ms. These are CPU submission plus `glFinish` wall times, not pure GPU
times. Input uploads, decision reads, commits, native deferred packing, inference, color, and XR
are excluded. Do not add measurements from separate fixtures to claim total pipeline latency.

The [model-internal experiment](../tools/zipdepth-output-scatter.md#galaxy-xr-result-2026-09-05-no-measurable-gain)
replaced only the identity output scatter with `DEPTH_TO_SPACE`. Complete CPU outputs were
bit-exact on three inputs for each shape; real-frame GPU outputs were also bit-exact on all three
shapes. Six normal benchmark legs (20 warmups/100 samples, thermal status 0) and two separate
kernel-profile runs passed. There was no measurable speedup, so the packaged graphs and hashes
remain unchanged. Profiles prioritize moving the final linear channel projection before resize
and reducing learned-tail intermediate branches for future experiments; those are not shipped.

Artifacts, logs, numerical-runtime fingerprint, and model outputs are under the ignored
`build/client-reuse-2026-09-05/`. Every numerical comparison used
`E:\ApolloDev\modelopt-py312\Scripts\python.exe` (Python 3.12.14, NumPy 2.5.1, Pillow 12.3.0,
ONNX 1.21.0). Update-install/manual instrumentation preserved the existing app data. The final
arm64 APK SHA-256 is `34cc88868897e32476dc3403385e93e24f38c080942441280294e400d8019624`.

The Exact/native-cache and classifier-timing methods used for these measurements are retired.
Use the current correctness filters above through the data-preserving manual procedure below;
`ClientSbsModelAssetCacheInstrumentedTest` continues to cover archive retention and corruption.

Sustained default-1080p30 streaming, moving-content hit rates, visible depth/cut quality, real panel
refresh, and headset thermals remain physical live-test work. Canvas/OES SDR/PQ shader coverage
does not qualify the complete hardware 10-bit HDR decoder path.

## Historical live-log fixes and static-input reuse, 2026-09-05

The 17:20 paused-video retest used the preceding APK. It reported approximately 23 latched
frames/s, 8 real inferences/s, and 61–69% total reuse, with no steady-state raw-field or flat-output
faults. Its log format did not include the exact tier or per-texel equality evidence, so those
records cannot establish why the visible Exact counter remained zero. An owner-age rejection
does not establish unchanged pixels: the old classifier skipped near comparison after expiry.

The historical diagnostic control added the exact counter and sampled pre-commit equality evidence to
`ClientSbsPerf`. It passed all 878 non-root debug JVM tests and assembled both APKs. The physical
Galaxy XR test `ClientSbsGpuDepthProcessorInstrumentedTest#exactReuseHealthCopiesPrecommitEvidenceAndRejectsMissingOrShortProbe`
passed: the existing asynchronous health readback preserved the copied candidate/owner pair and
rejected missing or undersized evidence. Update-install and removal of only the test package
preserved application data. Control arm64 SHA-256:
`cbc66d29045ff6628051dd1359ded3a30c7009f2aa7e141356720337052cb57e`.

This control also contains the playback backpressure/priority fixes and API-34 window refresh
fallback. Its successful tests establish request/lifecycle behavior, not achieved panel refresh,
elimination of live backlog, or thermal improvement.

The subsequent expiry-removal build passed all 879 non-root debug JVM tests and both APK builds.
Four data-preserving instrumentation invocations passed on the Galaxy XR: the two health-copy
tests, the classifier decision/ownership class, and the real native model/cache fixture. The
classifier's opt-in timing method was not enabled. The GPU classifier accepted exact input with
capture timestamps more than a minute beyond its owner, rejected a one-code RGB change after
ordinary reuse expired, and retained reset/new-owner/token checks. The native fixture waited
750 ms without real inference and then required an exact hit, untouched input storage, zero
LiteRT run time, and bit-identical cached raw depth. Diagnostic copy failure left production depth
running, and repaired staging recovered only through a fresh sample.

The native fixture's 50 repeated samples measured median/p95 invoke-to-output-ready times of
10.882/11.323 ms for real inference and 0.935/1.465 ms for exact reuse. These isolated correctness
fixture timings exclude classification, color, postprocessing, and XR presentation; they are not
a sustained performance comparison. The final arm64 APK was update-installed and only the test
package removed. SHA-256:
`9a1c5e9c428c07b3bf1b61a08ac20155d62cd05d97ad7f9c2392cb3af674c4ff`.

The current reuse policy is owned by
[the scheduling contract](android-xr-sbs.md#colordepth-scheduling-and-input-reuse). Live paused-input
pixel evidence, achieved refresh rate, playback stability, and thermal behavior were still
unverified at installation.

The subsequent 18:12–18:18 live session confirmed static-input memoization on this APK. With the
user-confirmed paused video, telemetry retained real owner frame 3907 for over 149 seconds,
reported zero inference and LiteRT call time, 100% exact reuse, and zero changed/nonfinite model
texels. Current stereo output continued around 21–24 FPS without flat or invalid-depth faults.
The display service explicitly rejected the 60 Hz window request, and the physical/compositor
rate remained 90 Hz. Device GPU clock fell from roughly 788 MHz during moving content to 421 MHz
while static; whole-device busy percentage remained high and thermal status remained SEVERE.
Those utilization samples include system/XR work and are not a controlled power comparison.
The user confirmed audio was muted; no recurring backlog error appeared, but sustained audible
playback remains unqualified. Local evidence is under `build/log-review-2026-09-05-1814/`.

Local build logs, APKs, and the data-preserving device result are under the ignored
`build/log-review-2026-09-05-1657/`. Raw streaming logs may contain credentials and remain local.

## Hidden-panel idle investigation, 2026-09-05

A saved Perfetto trace spans 18:25:09.546–18:25:19.577 PDT with Stats closed. The app's Android
RenderThread repainted a 42×42 vector drawable 877 times in 10.031 seconds, while its video GL
thread drew 231 frames. The drawable size, centered panel bounds, and source hierarchy identify
the depth-loading spinner: SceneCore hid the entity while the hosted Android root remained
visible. This panel is also created in Normal 2D. Its visibility lifecycle is now governed by
[the Spatial UI contract](android-xr-sbs.md#spatial-ui-learnings).

The RenderThread used 1.792 scheduled CPU seconds, compared with 0.625 for the video GL thread.
Its 7.375 seconds inside named buffer-dequeue slices are inclusive wall waits, not GPU execution.
The trace has no GPU execution slices, so it cannot assign a fraction of whole-device GPU usage
to the spinner, inference, or XR compositor. Its overlapping stream log reports 6.2 inferences/s
and a small number of changed model texels; this is distinct from the earlier zero-inference,
100% exact-reuse interval. Thermal status was SEVERE. The later Normal 2D sample uses 4K/90
instead of 1080p/30, so it is a separate workload rather than a matched performance control.

The refresh preference now follows the publicly advertised mode described in
[the presentation contract](android-xr-sbs.md#reconnect-and-saved-view-contract). GPU diagnostic logs
also retain six decimal places and a sample count for each stage; unavailable samples report
`n/a`. The old rounded `depth_cut=0.00` field alone did not establish zero postprocessing cost.

The final JDK-25 build passed all 891 non-root debug JVM tests with no failures or skips and
assembled both main and instrumentation APKs. Eight spinner lifecycle cases across API 34/35
verify real drawable start/stop, initially hidden attachment, delayed-show cancellation, mode
reset, and destruction. The fixture supplies the window-manager visibility event omitted by its
Robolectric window; it does not stub the ProgressBar's visibility or animation. The refresh
fixtures now use the suite's default mock engine, removing a mixed-engine registration conflict
that caused order-dependent failures in unrelated tests. The Wi-Fi fixture uses resettable
Robolectric network objects instead of framework mocks. The first failing runs remain in the local
artifact directory alongside the successful gate log.

The main arm64 APK was update-installed at 18:53:35, preserving the existing application data,
and its installed SHA-256 matches the built artifact:
`f0583776ca83d3f0496f203c2bd8f193e92633045c794d2f88c562583da11ee4`.
The preceding installed APK was saved as `control-installed-arm64.apk` and matches the
expiry-removal hash recorded above; the new build is saved as `treatment-arm64.apk`. No new
physical GPU or achieved-refresh measurement was taken after this update.

Saved logs, trace, processor provenance, SQL, and derived CPU/frame counts are under the ignored
`build/static-gpu-review-2026-09-05/`; `perfetto-review.md` records trace health and attribution
limits. A worn-headset retest must verify the hidden panel stops submitting frames, the achieved
refresh rate, and idle GPU/thermal behavior with the same scene and settings. A sleeping or
removed headset is not a valid idle-stream control.

The 19:35:30.395–19:35:40.366 Normal 2D retest verified the specific spinner fix on the installed
APK: zero 42×42 vector repaints, ten ordinary UI submissions, and 27.134 ms of app RenderThread
CPU time in 9.971 seconds. The earlier trace had 877 repaints and 1791.824 ms of RenderThread CPU
time. These are different video modes and thermal conditions, so they establish removal of the
unwanted animation, not a controlled overall GPU improvement. Normal 4K/90 still received and
decoded approximately 50 frames/s while the user reported a paused video. The decoder queue
remained empty. Host mode 0 was active; no host or client depth inference ran in this 2D interval.
The trace still showed substantial XR system work at about 90 Hz but no GPU execution events.
Saved evidence is under `build/idle-2d-retest-2026-09-05-1935/`.

The subsequent Client 3D retest logged the window and Surface preferences at 19:44:23, and later
display state confirmed physical mode 2 at 72.00001 Hz. The initial display snapshot still showed
90 Hz, so the preference must not be treated as an immediate mode switch. This paused-video
interval was not pixel-static: sampled model input changed by a few texels, and telemetry still
reported roughly 6–7 real inferences/s with bounded approximate reuse between them. Device busy
readings remained substantial at changing GPU frequencies and thermal status SEVERE. This does
not invalidate the earlier authenticated 100% exact-input interval. Evidence is under
`build/idle-client3d-retest-2026-09-05-1945/`.

The active performance target is 10% device GPU busy for the paused 2D case, with improvements
that also preserve moving-video quality and latency. That target is not yet achieved. Further
measurement must separate repeated frame delivery from the cost of retaining the same XR scene,
and retain GPU frequency, refresh, resolution, environment, and thermal context rather than
treating a lower utilization percentage at a higher clock as a power saving.

### Historical publication and environment hold measurements

The temporary debug receiver, decoder-output hold, subtree-hide and black-environment flags used
for these experiments have been removed. The following evidence describes those historical APKs
only; there is no active broadcast procedure in the current app. The normal Cinema action retains
its public-SDK black background with ordinary video publication and exact preference restoration.
Production opaque video and solid panel backgrounds also remain. SDK readback describes a request,
not a compositor GPU acknowledgement.

The publication-hold build passed all 907 non-root debug JVM tests (including 16 new policy,
decoder-ownership, and receiver/lifecycle cases) and both APK builds on JDK 25. The first two
runs exposed incomplete FragmentActivity setup in the new receiver fixture; restoring saved
state and attaching its fragment host in the framework's normal order fixed the fixture. The
final full run has zero failures, errors, or skips. The arm64 APK was update-installed without
clearing data, and its device SHA-256 matches
`ad2db0307fa8d796756894f6fa1002d9db47f2da7a2cb8e7636276065f8cd8f3`.
Evidence is in `build/static-gpu-review-2026-09-05/publish-hold-*`. Physical hold/resume and GPU
benefit are not yet validated by this build gate.

The subsequent physical Normal 2D 3840×2160/90 Hz test accepted a 20-second hold at
20:41:43.877 PDT and resumed publication at 20:42:03.877. It discarded 997 outputs; all seven
interior telemetry windows reported zero render releases and surface presentations while decode
continued at approximately 49–50 fps. Physical refresh remained 90 Hz. With three-second
transition exclusions, the independent one-second GPU samples averaged 50.21% before, 46.14%
during, and 49.33% afterward, all at 421 MHz. The 38–41% dips also occurred before the hold;
they do not establish a sustained 10–12 percentage-point saving. The short post-trace window has
only three raw samples, and thermal status moved from LIGHT to MODERATE across the capture.

Most measured GPU load therefore persisted without new video publication. This does not assign
that remaining load to an individual process, the video quad, or passthrough. The trace has no
per-process GPU execution data. Its ring buffer overwrote about 49 MB of ftrace data, leaving only
0.927 seconds of baseline CPU coverage and 2.665 seconds post-hold, so CPU deltas are not robust.
SystemUI and SurfaceFlinger submissions continued throughout the retained interval. Future paired
captures must retain complete scheduling windows, and isolate the app subtree from the environment
before attributing the remaining load. The 10% target remains unmet.

The paired host counters recorded approximately 50 desktop presents and conversions per second,
with one valid dirty rectangle per present, changing present timestamps, no cursor events, and
zero heartbeat encodes. These are real desktop update notifications; they do not prove changed
pixel values. Capture metadata or resized model-input equality cannot authorize dropping the
complete transmitted image. Evidence and reproducible phase analysis are in
`build/idle-publish-hold-2026-09-05/publish-hold-review.md`.

The follow-up build adds the bounded whole-subtree variant and avoids calling `setText()` on the
glance load indicator when the displayed text is unchanged. All 921 non-root debug JVM tests and
both APK builds pass, including exact-entity restoration, worker-to-main completion, lifecycle
cancellation, and receiver acceptance-order coverage. Its update-installed arm64 APK matches
SHA-256 `c826a36286d6a685e5d1ed1a95fc2bdea712f14ff4c3ae826a1ad5129b40a2da`.
The improved Perfetto configuration uses periodic file writing plus a separate metadata buffer;
a one-second device smoke test passed from `/data/misc/perfetto-configs`. This is configuration
validation only, not a performance sample. Whole-subtree GPU qualification remains pending.

The follow-up physical test hid the video and every child panel from 21:02:38.786 to
21:03:08.787 PDT. The wearer confirmed disappearance and normal restoration. All eleven complete
interior decoder windows retained approximately 50 fps input/decode with zero publication;
1,499 outputs were discarded. Physical refresh stayed 90 Hz. Settled GPU samples averaged
46.63% before, 43.21% hidden, and 52.75% afterward, all at 421 MHz. The restored window has only
four samples. SystemUI CPU decreased while camera/perception and compositor submissions persisted;
these CPU figures cannot allocate device GPU busy to individual processes. Scheduling coverage is
complete and neither trace buffer overwrote data. Full evidence and caveats are in
`build/idle-scene-hide-2026-09-05/scene-hide-review.md`.

The wearer then closed Moonlight and other open apps and remained at XR Home. The host disconnected
at 21:07:25.017 PDT, and Moonlight had no running process before or after the baseline capture.
Thirty independent GPU samples averaged 47.33% (45–51%), all at 421 MHz; thermal status stayed
MODERATE. XR Home ran at approximately 72 Hz, so this is a separate ambient baseline with different
foreground UI and refresh, not a matched numerical subtraction from the 90 Hz streaming trials.
It establishes substantial device-wide GPU activity without Moonlight, network streaming, or
decoding. It does not prove that the baseline is unavoidable or identify an individual GPU shader.
Evidence is under `build/idle-xr-home-2026-09-05/`.

The subsequent black-environment diagnostic build passed all 941 non-root debug JVM tests and
both APK builds, with zero failures, errors, or skips. Focused coverage checks asynchronous
application, exact preference restoration, partial SDK failures, capability loss, stale callbacks,
combined scene controls, and activity/decoder lifecycle cancellation. Independent review of the
cached SceneCore beta02 implementation confirmed main-thread listener delivery and that the empty
black preference does not start an asynchronous environment-asset load. The arm64 APK was
update-installed with data preserved and its on-device SHA-256 matched
`67bdd141431ba8152e52978f3c655918ab648b98a6363336e01ae4bd711b56a2`.
Build, review, capture scripts, and validation records are under
`build/idle-publish-hold-2026-09-05/black-environment-*`.

The subsequent matched-build captures retained full scheduling windows, 70 independent GPU samples
each, physical 90 Hz throughout, and 421 MHz in all 140 samples. Both 30-second holds discarded
1,500 outputs while hardware decode continued near 50 fps. Black applied after 551 ms; the wearer
confirmed black behind the visible video/controls and normal environment restoration. With the
same three-second transition exclusions, settled device GPU means were:

| Capture | Before | Held | Restored |
|---|---:|---:|---:|
| Publication only | 35.07% | 32.29% | 36.79% |
| Publication plus black | 38.64% | 38.92% | 52.21% |

The black-to-restored transition agrees with the wearer's approximately 38% versus 50% observation.
The initial and separate control baselines varied, and publication resumed at the same time as the
environment was restored. The pair therefore does not isolate a precise background saving or
establish a null effect. Camera/perception CPU occupancy also fell during black; this does not
attribute GPU execution or imply that tracking stopped. Control thermal status remained 3, while
black changed from 3 to 2. The 38.92% held value remains far above the 10% target.

Both traces retain scheduling across every selected phase and report no per-buffer overwrite,
ftrace overrun, or error-severity statistics; service-global informational discard counts remain
documented in the report. No per-process GPU execution records are available. This firmware's
`perfetto --background-wait` returned no PID, so the first setup stopped before any hold; the actual
paired scripts accept that behavior and use unique output paths with a bounded final flush wait.
Reproducible clock alignment, full-phase sensitivity checks, raw artifacts, hashes, and limitations
are in `build/idle-black-environment-2026-09-05/paired-review.md` and its companion files.

The saved system log additionally exposes a coarse CPM `Compositor` GPU-duration field. Settled
means were 2.194 ms in the control hold (eight samples), 0.790 ms during black (eight), and
2.390 ms after restoration (five). This reversible change identifies compositor work affected by
the environment; it does not separate individual sampling, blending, or reprojection passes.
The separately reported SystemUI GPU field includes negative values, and its late/drop fields are
`nan`; do not add these fields into a GPU budget. A targeted `cpm`/`xrp` TrackEvent probe enabled
additional vendor instrumentation, but ran with the screen OFF and exposed CPU scopes only. It
cannot qualify the active-rendering instrumentation. Preserve that distinction from the earlier
finding of no per-process GPU execution records in the ordinary capture configuration.

System-wide auto-spatialization was inactive in both paired captures: the saved runtime policy
logs contain 30 control and 28 black records with `Auto spatialization active: false`, and no true
records. The XR Home measurement window also contains ten such inactive policy records.
A later read-only settings check returned `system auto_spatialization_settings=0`.
This rules out active system 2D-to-3D conversion as the cause of those recorded GPU readings;
Moonlight's explicitly selected Client SBS mode remains a separate pipeline.

The historical Cinema integration and opaque diagnostic build passed all 956 non-root debug JVM tests and
both APK builds, with zero failures, errors, or skips. Seven focused Cinema cases exercise the
existing size/pose toggle, exact environment restoration, lifecycle reentry, unsupported capabilities,
and separation from debug ownership. The opaque adapter's cached readback/restoration paths also
passed focused and independent review. The single initial fixture failure used a mocked preference
whose empty fields were equal to the black preference; a real geometry-bearing preference corrected
that fixture. Identity comparison would be wrong because beta02's getter constructs fresh wrappers.
The update-installed arm64 APK retained app data and matched SHA-256
`c8bd8e36d62cf0ad3c92cb68547320ea773e6ce6f6b2751af55dfb7f6a072278`.
Build and validation artifacts are `build/idle-publish-hold-2026-09-05/cinema-opaque-*`.
This gate does not qualify the opaque experiment's visual behavior or GPU benefit.

The subsequent production opaque-video/solid-panel build passed all 957 non-root debug JVM
tests and both APK builds, with zero failures, errors, or skips. The focused 133-case rerun also
passed. Its first run found a drawing-recorder fixture issue: Robolectric's legacy Paint shadow
does not synchronize its separate alpha field when setting a packed color. Checking the submitted
color retained the full-bounds draw assertion. SDK review also corrected the dock to use a single
pixel-size request because beta02's metre-size setter recomputes and overwrites raster dimensions.
Tests cover opacity request failure/readback, preserved transition visibility, solid panel content,
and collapse/expand/reveal raster restoration. The temporary opaque diagnostic was removed.
The arm64 APK was update-installed with app data preserved at 22:36 PDT and its installed SHA-256
matched `1a298a90e04f64f691091975189018098a5dfa5a2d8aabb3f4805f0e0e360ed6`.
Artifacts are `build/idle-publish-hold-2026-09-05/solid-opaque-*`. Physical Cinema, opaque video,
solid-panel layout, mode/HDR transitions, and GPU impact remain unqualified on this build.

The following live session retained Client SBS from 22:38:15 through 22:45:43. The host delivered
1080p30 without encoder queue drops, and the display service confirmed 72 Hz. Cinema reapplied
black after 555 ms and restored the prior system environment; the initial opaque startup log had
already rotated out. This does not qualify visual panel layout or all mode/HDR transitions.
Thermal status reached SEVERE during the session. Four audio backlog bursts about 122 seconds
apart aligned with Wi-Fi scan completion; this is a strong diagnostic correlation, not a proven
radio/driver root cause. The app already holds Android's low-latency Wi-Fi lock.

The user's paused-input Exact counter matched the renderer logs. In the final six retained
windows, Exact remained zero while total reuse averaged about 15.7 FPS out of 30.0 FPS;
individual sampled candidate/owner comparisons reported 61,673–77,628 changed model texels of
258,048, without difference magnitudes. Earlier windows did contain Exact hits. Decision bypass
counts remained zero as expected for valid monotonic owner tuples; these are not skipped-inference
counts. No stale Stats binding or duplicate counter drain was found.

An added physical GPU regression,
`ClientSbsGpuSceneCutDecisionReasonInstrumentedTest#exactRgb8EqualityCoversEveryCodeAndIgnoresOnlyAlpha`,
passed against the unchanged installed production APK above. It covers all 256 codes in each RGB
channel, alpha-only changes, single-code RGB changes in the last partial tile, and Exact owners
older than a day. This did not reproduce the suspected sampler/image normalized-float mismatch;
the production predicate and Near policy were left unchanged. Only the instrumentation package
was installed and then removed; main app data remained intact. Saved logs, test artifacts and
source-linked reviews are under `build/solid-opaque-live-2026-09-05-224605/`. Locating the source
and magnitude of the reported paused-input changes still requires additional live evidence.

## Production contract

The current model/runtime, rendering math, and surface-ownership authority is
[android-xr-sbs.md](android-xr-sbs.md). This guide owns reproducible test procedures and measured
qualification evidence; retired contracts below describe the artifacts used in those experiments.

Client SBS has one native LiteRT GPU backend and one production model family, original ZipDepth
Base. Because the Galaxy XR GPU delegate requires static graphs, ZipDepth uses three fixed aspect
buckets with Float32 public tensors and FP16-stored large weights. The renderer selects the graph
with the smallest multiplicative error, `abs(log(bucketAspect / sourceAspect))`, exactly once when
the stream is created. Users do not select among model families.

### Retired DA-V2 and MiDaS comparison contracts

The following contracts are preserved to make earlier whole-clip and device measurements
auditable. Their archives now live under `tools/model-sources/retired-client-sbs-archives/`, outside
all Android source sets.

| DA-V2 target aspect | Fixed input and output | Pixels / tokens | Logical model and SHA-256 |
| --- | --- | ---: | --- |
| 16:9 | `rgb_nhwc[1,182,322,3]` → `depth_bhwc[1,182,322,1]` | 58,604 / 300 | `depth-anything-v2-small-static-322x182-fp16weights.tflite.model` — `82f8594f4ee615ab82f968aa461a3960c4cd680293fd087cb65d8631b18e4271` |
| 21:9 | `rgb_nhwc[1,154,350,3]` → `depth_bhwc[1,154,350,1]` | 53,900 / 276 | `depth-anything-v2-small-static-350x154-fp16weights.tflite.model` — `2739f306ce71b19a913cdc32c779226a620f7f81685a1946ac213fdbeeba67b0` |
| 32:9 | `rgb_nhwc[1,126,434,3]` → `depth_bhwc[1,126,434,1]` | 54,684 / 280 | `depth-anything-v2-small-static-434x126-fp16weights.tflite.model` — `353eb80fd6b9c6f97552a20b7bd29f79466a9b05287dcd4bfd93baaa4c1730f5` |

Their patch layouts are `23 x 13 + CLS = 300`, `25 x 11 + CLS = 276`, and `31 x 9 + CLS = 280`.
Each token count is already C4-aligned, so none needs explicit attention-tail padding. Direct
full-frame resize into `350 x 154` and `434 x 126` changes the
nominal 21:9 and 32:9 aspect by -2.60% and -3.125%, respectively. That distortion was an explicit
trade-off in the retired family.

Both spatial dimensions in every bucket are divisible by the DA-V2 patch size of 14. The three
canonical buckets use roughly 54,000–59,000 pixels. Other source aspects mapped directly to the
nearest bucket in the then-selected family. A renderer never changed model or tensor dimensions in
the middle of a stream.

| MiDaS target aspect | Fixed input and output | Pixels | Asset and SHA-256 |
| --- | --- | ---: | --- |
| 16:9 | `image[1,192,352,3]` → `depth_estimates[1,192,352,1]` | 67,584 | `midas-v2-small-static-352x192-fp16weights.tflite.model` — `2a3ee0a1e818c4f785bcd0ceb10f5c81f08b3b91304f2f15d113c1089d3e524e` |
| 21:9 | `image[1,160,384,3]` → `depth_estimates[1,160,384,1]` | 61,440 | `midas-v2-small-static-384x160-fp16weights.tflite.model` — `5a66ab484a888c3c9e1642580ac3086c7d6d3175a860ca1e82f30d7a58c532bd` |
| 32:9 | `image[1,128,448,3]` → `depth_estimates[1,128,448,1]` | 57,344 | `midas-v2-small-static-448x128-fp16weights.tflite.model` — `060ec0e16fd4e20f2626d6ac51d80853a1bdf9b2f082c3d933099784cf9cabfb` |

MiDaS v2.1 Small's EfficientNet-Lite3 encoder and four-level decoder refinement pyramid require
both spatial dimensions to be divisible by 32. The three graphs specialize the verified Qualcomm
Float32 model's input, output, and decoder-resize constants, then round its large convolution
weights to FP16 storage. Small biases and control constants remain Float32. They use MiDaS-specific
dimensions rather than DA-V2's 14-aligned dimensions.

### Production original ZipDepth Base short-384 family

> **2026-11-14:** the client scene-cut pipeline was removed; scene-cut statements in this
> section are historical. See [Depth health](android-xr-sbs.md#depth-health).
>
> **2026-12-02:** the table below pins the pre-projection graphs used in these measurements.
> See the [current model identities](android-xr-sbs.md#client-sbs-native-gpu-path).

ZipDepth uses the original `base` checkpoint and learned convex upsampler, not the lower-edge-detail
`base_npu` variant. All three static graphs keep the short side at 384; `896 x 384` exactly serves
21:9, while `928 x 384` is the bounded-compute ultrawide bucket rather than a true 32:9 raster.

| ZipDepth target | Fixed input and output | Pixels | Asset and SHA-256 |
| --- | --- | ---: | --- |
| 16:9-nearest | `image[1,384,672,3]` → `depth[1,384,672,1]` | 258,048 | `zipdepth-base-static-672x384-fp16weights.tflite.model` — `6296d5c2e4f857fd551d854ebf4dd2ab2462c0d7372d526bf0a7463718b8b6d1` |
| 21:9-nearest | `image[1,384,896,3]` → `depth[1,384,896,1]` | 344,064 | `zipdepth-base-static-896x384-fp16weights.tflite.model` — `31467ab0cd187b74c65b3b20f4850973309d120519b587610e3dd3e27b72df4a` |
| ultrawide-nearest | `image[1,384,928,3]` → `depth[1,384,928,1]` | 356,352 | `zipdepth-base-static-928x384-fp16weights.tflite.model` — `169d5e8802bea9aac839df6acb4a8dd8e92a53728ea6f4e39a4baca453fd34cc` |

The shared packer supplies raw Float32 RGB in `[0, 1]`; ImageNet normalization remains inside each
graph. ZipDepth emits nonnegative relative inverse depth with larger values nearer. Its absolute
numbers are much smaller than MiDaS and DA-V2, so geometry uses an explicit graph-specific offline
calibration rather than per-frame normalization:

| Graph | Raw V2 coordinate scale |
|---|---:|
| `672 x 384` | `0.04864449` |
| `896 x 384` | `0.04707071` |
| `928 x 384` | `0.05421491` |

The first accepted raw field of each shot contributes its arithmetic mean, which then stays fixed
until the next accepted cut. Geometry evaluates `(zipRaw - shotMean) / graphScale`; raw P2/P98 and
normalized temporal depth remain private cut-analysis/health fields and never feed disparity.
Whole-clip polarity passed 192/192 frames. A positive scale, complete finite nonnegative raw field,
and finite shot mean are mandatory.

The exact convex tail is expressed with standard convolution, four nine-way softmax groups,
weighted sums, and transpose convolution. One delegate-incompatible grouped convolution is
densified, and an algebraically equivalent 1024x/1024x global-context reduction keeps small FP16
products out of Adreno's flush-to-zero range. Each final graph has 163 operations, fully delegates
as one OpenCL partition, and preserves Float32 public I/O with FP16-stored weights.

### Retired DepthART S448 short-384 comparison

> **2026-11-14:** the client scene-cut pipeline was removed; scene-cut statements in this
> section are historical. See [Depth health](android-xr-sbs.md#depth-health).

The retired DepthART evaluation used one S448 checkpoint exported into two immutable, fixed-shape
aspect graphs; these were not two independently trained models. There was no dedicated 32:9 graph,
so an extreme ultrawide source routed to `928 x 384` and incurred substantial direct-resize aspect
compression.

| DepthART target | Fixed input and output | Pixels | Asset and SHA-256 |
| --- | --- | ---: | --- |
| 16:9-nearest | `image[1,384,672,3]` → `depth[1,384,672,1]` | 258,048 | `depthart-s448-static-672x384-fp16weights.tflite.model` — `3de0ded3a2329a6cc4c89da535f4c1f3035dfc30c7e85359d48580003aad780b` |
| 21:9-nearest | `image[1,384,928,3]` → `depth[1,384,928,1]` | 356,352 | `depthart-s448-static-928x384-fp16weights.tflite.model` — `d166bb5dcbe16ea386640a344a80134da8e225837f4609eae64f57916ec757f2` |

The shared packer still supplies raw Float32 RGB in `[0, 1]`. Each graph bakes the checkpoint's
ImageNet input normalization into the model, so adding external input normalization would apply it
twice. The model emits disparity-like relative depth with larger values nearer. This retired study
used the then-current normalized P2/P98/profile evaluator and therefore did not fit a fixed raw
scale. A future attempt to reintroduce DepthART would require a new graph-specific raw-V2
calibration; it cannot reuse ZipDepth's constants.

Large weights use FP16 storage, while public input/output tensors remain packed Float32 for the
existing GL-buffer contract. The evaluation requested the same OpenCL `AUTOMATIC_FP16` execution
policy used in production. Both corrected graphs demonstrated complete one-partition GPU
delegation, finite structured output, and bounded isolated latency on Galaxy XR. Model provenance,
license metadata, and the retired archive remain under `tools/model-sources/` and are not bundled
in the APK.

DepthART's first selective-scan LayerNorm needs one delegate-specific numerical stabilization. The
unmodified graph adds epsilon `1e-5`, a binary16 subnormal, to low block-0 variance. Galaxy's Adreno
FP16 path flushed both operands to zero for 59 of 252 test tokens; reciprocal standard deviation
then became `+Inf`, the first encoder stage contained 261,120 NaNs, and the final graph returned only
its FP16-rounded bias (`0.8330078`). The packaged graph uses the algebraically equivalent block-0
form `z = 4 * (x - mean)` and `z / sqrt(mean(z*z) + 16e-5)`. This adds one scalar `MUL`, keeps the
variance and epsilon normal in FP16, and leaves the other four LayerNorms unchanged. Structural
audits permit only those block-0 rewires; CPU output is bit-identical to the source graph on the
deterministic probe and all eight sampled real clips. Uniformly scaling all five LayerNorms is
rejected because deep real-frame activations can overflow FP16 when squared.
`tools/stabilize-depthart-fp16-layernorm.py` hash-pins both immediate inputs, performs this one
rewrite, verifies exact output hashes and zero-error CPU parity, and atomically publishes the
result; `tools/model-sources/README.md` records the commands and pinned environment.

The guarded `tools/convert-tflite-fp16-weights.py` promotion step inserts delegated `DEQUANTIZE`
nodes ahead of the original Float32 graph tensors. It converts only finite live rank-2-or-higher
constants of at least 1 KiB, reparses the result, verifies public I/O, and requires finite non-flat
CPU output plus correlation >= 0.995 and normalized RMSE <= 0.03 against its exact source. DA-V2's
three canonical graphs each contain 765 serialized operations (683 core plus 82 constant
dequantizations); MiDaS contains 234 (138 plus 96). MiDaS CPU correlations were 0.999908, 0.999868,
and 0.999609 for 16:9, 21:9, and 32:9 respectively. Historical complete-acceleration validation
applied to the full formerly packaged graphs, not only to their pre-storage cores.

The supported XR distribution stores only the ZipDepth family in a solid TAR/Zstandard asset.

- `app/src/nonRoot_game/assets/client-sbs-zipdepth-models.tar.zst` contains the three complete
  original-Base ZipDepth graphs.

Every `.tflite.model` is a complete standard TAR entry using the exact logical filename in the
contract table. A single Zstandard frame compresses the complete TAR, allowing solid
compression to exploit the graphs' cross-file similarity. There are no base entries, deltas, XOR
transforms, custom model representations, or reconstructed model bytes. The Java manifest records
each graph's TAR entry and expected SHA-256.

The current deterministic ZipDepth archive is 11,419,429 bytes (10.89 MiB) and is stored directly in the APK.
The three retired archives total 85,369,400 bytes (81.41 MiB) and remain under
`tools/model-sources/retired-client-sbs-archives/`, outside Gradle's Android source sets.
Measure total APK size from the current build output.

On first Client SBS use in a stream session, the inference worker sequentially scans the ZipDepth
TAR/Zstandard stream, writes the selected complete graph into `code_cache/client-sbs-model-assets`,
verifies its SHA-256, fsyncs the temporary file, and atomically renames it to a hash-named final
file before passing its read-only descriptor to LiteRT. The cache retains current aspect buckets
and prunes obsolete and partial files. A later stream reuses a verified file or stages its newly
selected aspect graph. Cold staging for a later TAR entry decodes the preceding entries and writes
only the selected graph.

Only one ZipDepth graph may compile or remain GPU-resident process-wide. The engine stays idle and
resident when presentation switches from Client SBS to Normal, Raw, or Host SBS, then is reused
without a compile stall if Client SBS is selected again. It is closed at full stream teardown;
inactive modes do not submit inference work.

ZipDepth receives the complete decoded landscape frame in the selected rectangle. Downsampling
integrates every covered source texel cell with its exact overlap weight; when either axis is a
genuine upscale, pixel-center bilinear sampling is used instead. There is no crop or square
padding. Portrait input is aspect-fitted with reflected side padding resolved per source cell and
cropped back in depth processing. HDR conversion happens per source cell before integration. Only
the model-input branch is resized. The matched-color and per-eye targets use the client-requested
`W x H` output contract. If a legacy host negotiates a lower decoded resolution, that input is
upscaled to `W x H`; the stats resolution remains the request/output target rather than a claim
about the decoded input.

Client SBS evaluation requires a mono host-application frame. `SBS_MODE_OFF` disables Apollo's
Host SBS AI packing, but cannot un-pack an SBS image already rendered by the application for Host
SBS Raw; Client SBS would process that packed image as one mono input.

The renderer writes packed Float32 model input into a shared OpenGL buffer. The normal preprocess
combines that pack with the color-cut luma reduction in one 16x16 compute pass. LiteRT converts that
public layout to its internal GPU layout, runs the model's validated OpenCL precision, and returns
Float32 depth in a shared OpenGL buffer. All three production aspect graphs report
`LITERT_OPENCL_FP16_GL_IO`. Initialization is accepted only when the complete graph is delegated to
OpenCL; partial delegation or CPU execution makes the backend unavailable. GLES then performs
the raw-mean reduction, private P2/P98 cut analysis, and profile publication. For each newly adopted
real depth, the source-aligned `R32F` ZipDepth output feeds the conditioner directly. The only live
compose path subtracts the shot-latched arithmetic raw mean, divides by the selected graph's
calibrated scale, applies the host V2 far-exp/linear/near-log curve, fixed pop
`1.75`, parallax-per-pop `0.00375`, and the exact `+/-0.04` fourth-root container. Four compute
passes build the contractive signed-parallax field. The host-exact at-most-11-update inverse is
stored as a linearly sampled 1x-depth `RG16F` seed; one paired-eye fixed-point correction then
produces a 2x-horizontal x 1x-depth `RG16F` refined cache before matched full-resolution color is
sampled. No seed-only or Bestv2/frontmost-probe geometry path is compiled for live use.
The GPU color-cut detector consumes the exact rectangular SDR model-input frame and publishes its
cut flag directly to the depth processor through an SSBO.
It is optional to depth-pipeline readiness: creation or runtime failure disables color-cut evidence
and near-identical reuse, while inference and reprojection continue with bounded two-observation
depth-only confirmation.

ZipDepth requests LiteRT's device-specific automatic OpenCL storage policy and `AUTOMATIC_FP16`
execution policy. The retired non-C4 DA-V2 Quality graphs were not
FP16-safe on this Galaxy XR firmware: an edge-rich input exposed the packed-softmax-tail defect and
collapsed to the final output-convolution bias (`0.088684082`). Tail-padding plus exact-GELU variants proved the
workaround, but the retired DA-V2 family ultimately used three naturally C4-aligned graphs. They
needed no tail padding, used delegated builtin exact GELU, and passed the edge-rich FP16-vs-FP32
parity gate.
Execution policy is part of the compiler-cache namespace. Public GL tensors stay packed Float32.
The temporary half4 direct-external probe failed output completeness on Galaxy XR and has been
removed along with the async runtime probe and ADB priority override. Debug and release builds use
the same fixed Low GPU-priority hint (`priority = 1`), allowing inference to yield to XR composition
and UI work. LiteRT exposes a hint, not an effective Adreno scheduler-priority measurement. Earlier
Low/Normal and external-storage measurements are historical evidence, not active runtime choices.
The existing offline production-model benchmark and profiler are retained for controlled evaluation.

LiteRT exposes a CPU/runtime resize API through `LiteRtCompiledModelResizeInputTensor()`, but the
current Android OpenCL and OpenGL GPU delegates are static-only. The exact dynamic DA-V2 experiment
is therefore not a production option: the normal compiled-model path rejects its dynamic-sized
tensors, while forcing the full-delegation hint exposes an `INT64` `CAST`, `FILL`, and rank-5
attention `GATHER`; only 64 of 1,366 nodes delegate before creation fails. Resizing through the
classic interpreter before applying the delegate does not specialize the graph into a static one.

Each DA-V2 static export folds the shape graph and rewrites the 12 transformer attention blocks from
rank-5 `GATHER` indexing to constant Q/K/V slices plus rank-4 reshape/transpose operations. The
production transform replaces each private 24-operation expanded GELU DAG with one builtin exact
GELU. The canonical token counts are already C4-aligned, so no explicit attention-tail operators are
needed. Before FP16 weight-storage nodes, each core contains 683 builtin-v1 operations; the storage
transform adds 82 constant `DEQUANTIZE` operators without changing the maximum tensor rank or adding
dynamic, custom, or Flex tensors. Complete OpenCL delegation and CL/GL interoperability are
required for the full packaged graph.

Idle-device, thermal-status-0 validation after two warmups measured the following
`LiteRtRunCompiledModel()` wall times and full-output parity. These values include runtime/driver
blocking and are not end-to-end stream latency:

| DA-V2 bucket | FP16 mean | FP32 mean | FP16 vs transformed FP32 | Transformed FP32 vs original FP32 |
| --- | ---: | ---: | --- | --- |
| `350 x 196` retired Quality | 18.724 ms | 34.093 ms | NRMSE 0.008552, max abs 0.070056, cosine 0.999967727 | NRMSE 0.000788, max abs 0.003037, cosine 0.999999812 |
| `392 x 168` retired Quality | 18.439 ms | 32.867 ms | NRMSE 0.006959, max abs 0.057709, cosine 0.999975790 | NRMSE 0.001047, max abs 0.003876, cosine 0.999999799 |
| `490 x 140` retired Quality | 18.558 ms | 34.001 ms | NRMSE 0.006971, max abs 0.051251, cosine 0.999981069 | NRMSE 0.000520, max abs 0.002780, cosine 0.999999874 |
| `322 x 182` canonical | 16.416 ms | 28.177 ms | NRMSE 0.008812, max abs 0.045978, cosine 0.999968471 | NRMSE 0.001675, max abs 0.005831, cosine 0.999999754 |
| `350 x 154` canonical | 15.664 ms | 26.782 ms | NRMSE 0.003951, max abs 0.052774, cosine 0.999994676 | NRMSE 0.001440, max abs 0.003832, cosine 0.999999915 |
| `434 x 126` canonical | 15.830 ms | 26.920 ms | NRMSE 0.007030, max abs 0.057833, cosine 0.999994172 | NRMSE 0.000633, max abs 0.002037, cosine 0.999999946 |

Historically, the exact-GELU rewrite reduced the retired `350 x 196` corrected-FP16 mean from 22.20 ms to 18.72 ms
(about 15.7%). Its intrusive profile recorded 462 model kernels / 16.528 ms, plus 1.083 ms
upload/bind and 0.619 ms download, for 18.230 ms of delegate work. The original 959-op graph's
wrong-FP16 and safe-FP32 results remain historical bisect data; see
`docs/client-sbs-dav2-fp16-bisect.md`. The loose historical assets are not retained in the working
tree or APK; their hashes and pinned reproduction inputs remain documented. If they are regenerated,
stage them only under the ignored client `build/` tree or system temporary storage.

The naturally aligned canonical graphs reduce isolated FP16 call wall by 12.33%, 15.05%, and
14.70% against their retired `350 x 196`, `392 x 168`, and `490 x 140` Quality counterparts. The
`322 x 182` profile recorded 438 model kernels / 14.715 ms and 16.395 ms total delegate work.
`350 x 154` recorded 438 kernels / 14.073 ms, 0.946 ms upload/bind, 0.606 ms download, and 15.625
ms total delegate work; `434 x 126` recorded 438 kernels / 14.118 ms, 1.018 ms upload/bind, 0.345
ms download, and 15.481 ms total. These results, together with live testing, supported the
then-production canonical DA-V2 set before the ZipDepth-only decision.

The separate half-resolution-head experiment retained the `350 x 196` input but moved the exact
output to `175 x 98`. Its generated graph, SHA-256
`1a0df67bd9d2b6524ae51649f7c332420f64fa4f9a8ebdb812c51eec9b553b26`, still delegated 707/707
operations in one partition. It measured 18.050 ms FP16 and 33.194 ms FP32; FP16 versus FP32 was
NRMSE 0.008534, maximum absolute error 0.056952, and cosine 0.999967916. The profile recorded 462
model kernels / 16.154 ms and 17.516 ms total delegate work. That saves only about 0.67 ms over the
full-resolution retired Quality graph, and edge-aware GLES reconstruction would likely consume the saving,
so the half-resolution model and renderer path are not promoted. More aggressive decoder pruning
damaged depth quality and is also rejected. Generated experiment models remain under this client's
`build` or temporary storage and never in Apollo-3D.

Galaxy XR validation of the Float32-stored source also covered all three rectangular MiDaS cores at
138/138 `LITERT_CL` operations in one partition. Each FP16-weight packaged graph has 96 additional
constant `DEQUANTIZE` operators and must report complete acceleration and CL/GL interoperability as
a 234-operation graph. It must also return finite, non-flat, repeatable depth from both shared
buffer slots. The earlier Float32-stored source's LiteRT call-wall
samples with automatic internal storage were 16.84–21.06 ms at `352 x 192`, 15.68–16.44 ms at
`384 x 160`, and 15.31–16.27 ms at `448 x 128`. Invoke-to-output-ready samples were
17.17–21.55 ms, 15.94–16.81 ms, and 15.59–16.74 ms, respectively. These isolated smoke timings do
not include decode, OES preprocessing, GLES depth/profile processing, stereo composition, or the XR
compositor.

`tools/generate-midas-static-buckets.py` reproduces the three graphs from a verified square source
downloaded to temporary storage. The pinned URL, revision, digest, and commands are recorded under
`tools/model-sources/`, and generating package versions are pinned in
`tools/midas-static-buckets-requirements.txt`. The source graph is not stored in the repository and
is not packaged in either APK. The previously observed 10.79–18.37 ms result belongs only to the retired
`256 x 256` square graph and remains historical.

Every legacy Client SBS model preference, including old DA-V2, MiDaS, and DepthART IDs, migrates to
ZipDepth. If ZipDepth cannot initialize or execute, it becomes `Unavailable` and Client SBS
duplicates mono; there is no alternate-model, inference-backend, or geometry fallback. The
conditioner, exact 1x `RG16F` seed, 2x-horizontal one-correction `RG16F` refinement, and packed
compose are required parts of one strict V2 route. Initialization or runtime failure in any of them
presents current color flat; the seed is never presented as a lower-quality fallback.

Production does not package or select a managed Java LiteRT interpreter, QNN/HTP delegate, CPU
model path, PBO tensor-readback path, or Java result worker. Normal and Host SBS modes do not depend
on the Client SBS runtime. Generated ONNX files, conversion reports, and intermediate models stay
under `C:\tmp\dav2-dynamic-export`; retired family archives belong only in the documented
non-packaged repository directory, and no client artifacts belong in the Apollo checkout.

The native engine has exactly two packed input/output tensor slots, matched one-to-one with two
full-resolution color slots. Renderer input-ready and previous output-consumed fences transfer to
native ownership on each arbitration. The returned ready fence transfers to the renderer. A real
inference publishes a new post-read/history-commit consumer fence before slot reuse; a reuse or
discard keeps the returned no-read fence as that dependency. This preserves bounded ownership
without blocking the renderer or growing a result queue.
Native teardown retains transferred close fences and reports bounded-drain failures instead of
discarding the opaque engine handle. A failed close is quarantined and retried only from the next
dedicated inference worker; a new model is not initialized while an older context remains unsafe to
destroy.

The live order uses one bounded arbitration transaction at a time. The renderer captures current
color plus its exact packed Float32 model input, and a fused GPU pass compares that input with the
last valid real inference. A real result is ordered, postprocessed, and committed before the claim
is released. An authenticated near-identical result instead presents the current color using the
last real inference's cached depth/profile/warp and freezes both model-input and scene-cut history.
Landscape input uses exact source-cell overlap without padding. Portrait input retains the
per-source-cell reflected aspect-fit mapping described above.

Reuse follows Apollo's literal decoded-pixel thresholds: `16 x 16` tiles; per-channel absolute
medium delta `>= 1/64` and strong delta `>= 0.20`; global medium and strong counts no greater than
10% and 2.5%; and local strong count no greater than 75% for every tile with at least 64 pixels.
All expected pixels must be finite. The owner must be valid in the same generation, with a positive
source sequence preceding the candidate and a capture timestamp no later than the candidate's.
Elapsed time and callback count do not expire it; reuse never advances its owner. Cumulative content
change is compared against the retained real-inference input. The client cannot duplicate Apollo's DDup
present-ID/dirty-rectangle/route gates without new host metadata, so decoded-pixel arbitration is
the documented client boundary.

Host-assisted exact/damage reuse, foreground-window ROI, subtitle detection/local-plane
conditioning, direct/full-resolution `R32F`, and a blind 2x-by-2x 11-step warp map are not part of
this acceptance run. They remain separate deferred experiments. A future host metadata path must be
versioned and advertised; its absence or malformed data must retain compatibility with original Sunshine and
Apollo by using local arbitration or full inference.

Raw P2/P98 range and normalized temporal depth exist only to classify geometry changes. An ordinary
geometry-only candidate requires two consecutive qualifying valid updates: the first holds the raw
camera mean, geometry baseline, reliable normalized depth, model-input owner, and scene-cut owner as
one coherent comparison tuple while live range and immediate temporal depth continue to update. Its
finite noncollapsed current raw field still publishes through the existing shot camera; the second
update either confirms the cut and coherently advances all owners or clears the pending state. The
normalized reliable-depth texture is physically promoted at the beginning of the next actual
inference, after the scalar decision and before the new comparison; reuse does not dispatch and
cannot alter it. An invalid next result may finish that already-authorized copy but cannot authorize
its own history advance. If no valid camera exists after a collapsed cut, the first later usable field may
reacquire it even while the comparison-history tuple remains held. A qualified appearance proposal
with depth corroboration cuts immediately. Only the first supported-to-structureless update and first geometry-confirmation
observation hold reliable history; ordinary preserved exposure, persistent-low structure, and a
same-scene return advance it. Invalid raw fields advance neither live nor reliable state. Geometry
and appearance rearm independently after two qualifying valid updates. The source-aligned raw
`R32F` sample is not spatially prefiltered or rounded through a half-float target. For raw sample
`d`, shot mean `m`, and graph scale `s`, the strict path computes `c = (d - m) / s`, then:

```text
curve(c) = 0.75 * expm1(c / 0.75)                    when c < 0
           c                                         when 0 <= c <= 1
           1 + 0.5 * log1p((c - 1) / 0.5)           when c > 1
requested = 1.75 * 0.00375 * curve(c)
parallax = requested / fourth_root(1 + (requested / 0.04)^4)
```

Vertical `2/W` upper/lower envelopes with a `0.75/0.25` share and a horizontal `0.5/W` least
majorant make the field contractive. The host-exact at-most-11-update shader solves the unique
inverse on the 1x depth lattice and stores signed offsets in an `RG16F` seed. At each texel of a
2x-horizontal x 1x-depth `RG16F` target, a refinement shader bilinearly samples that seed,
reconstructs both source positions, and applies one more paired-eye fixed-point correction against
the conditioned `R32F` field. Full-width packed SBS remains one draw with one refined-map lookup and
one color lookup per output pixel. Near-identical reuse retains both caches and reruns none of these
stages. A failed raw transaction, conditioner, seed, refinement, target, or compose draws current
color flat and preserves the last reliable history owner; it never exposes the seed alone or old
geometry on the failed frame. Direct/full-resolution `R32F` and blind 2x-by-2x 11-step inverse maps
remain deferred experiments.

Inference is uncapped: there is no target FPS, thermal cadence reduction, or fixed idle interval
after LiteRT completes. Low GPU priority controls queue priority, not inference cadence. The atomic
single-flight claim spans capture, native infer/reuse arbitration, result-mailbox ownership,
renderer adoption, and real-inference history commit, so at most one depth transaction exists and
decoded callbacks coalesce to the newest frame while it is occupied. Thermal status is telemetry,
not a scheduling input.

Presentation does not continuously redraw retained output. The GL thread coalesces and drains
pending `SurfaceTexture` callbacks while arbitration is busy, but a drain that adopts no newer
result performs no SBS draw and no EGL swap. Each newly adopted real pair or accepted reuse is
rendered directly into the default framebuffer and swapped once; SceneCore retains that submitted
buffer until the next adoption. There is no packed SBS offscreen cache or repeated cache blit. The
active full-resolution color-slot lease remains owned until the next adoption supersedes it.
If a newer decoded buffer exists and the retained pair becomes strictly older than 250 ms, a single
lifecycle/generation-guarded deadline requests a draw of current OES color duplicated flat. Further
callbacks keep that safe flat output current until fresh depth arrives; the fallback does not reset,
advance, or release the in-flight depth transaction or any temporal history. With no newer latch,
the retained pair does not expire.

### Offline raw-coordinate calibration and whole-clip evaluation

> **2026-11-14:** the client scene-cut pipeline was removed; scene-cut statements in this
> section are historical. See [Depth health](android-xr-sbs.md#depth-health).

The September 2026 calibration uses all 192 saved original-ZipDepth and host-hybrid predictions
from eight clips. It does not normalize either producer per frame. For each clip it exact-area
resizes host depth to the ZipDepth graph, computes each producer's arithmetic mean on frame zero,
then fits one through-origin graph scale over every centered pixel in every paired frame:

```text
(zipRaw - zipFirstFrameMean) / fittedScale
    ~= (areaResize(hostRaw) - hostFirstFrameMean) / 2.25
```

Run the reproducible fit from the repository root:

```powershell
python .\tools\calibrate-zipdepth-v2-scale.py
python -m unittest .\tools\tests\test_calibrate_zipdepth_v2_scale.py
```

The checked production values and pooled diagnostics are:

| ZipDepth graph | Frames | Fitted scale | Polarity cosine | Relative coordinate RMSE |
|---|---:|---:|---:|---:|
| `672 x 384` | 96 | `0.0486444901` | `0.950544` | `0.310590` |
| `896 x 384` | 48 | `0.0470707120` | `0.882988` | `0.469396` |
| `928 x 384` | 48 | `0.0542149100` | `0.940619` | `0.339465` |

All pooled and per-clip coordinate dot products are positive, confirming high-is-near polarity.
The materially different scales prove that a single ZipDepth output multiplier would not compare
the three aspect graphs fairly. The residuals also matter: affine scale alignment does not turn the
original ZipDepth head into the host hybrid model, so quality must still be evaluated on complete
clips rather than inferred from calibration alone.

The earlier `all192_raw_prefiltered.json` replay measured the retired normalized-depth/Bestv2
candidate. It explains why the separable prefilter was retained for the first A/B build, but its
fold, shear, and reconstruction numbers are not acceptance results for the new raw V2 coordinate.
The production raw V2 path now follows the host contract directly without that client-only filter;
the historical replay remains useful only as provenance for the retired choice.

The production baseline is the exact 1x `RG16F` seed plus 2x-horizontal one-correction `RG16F`
refined cache. Future reruns must compare its output with an exact direct inverse reference and,
separately, deferred direct/full-resolution `R32F` and blind 2x-by-2x experiments. Record pointwise
container and slope violations, seed/refinement inverse residual or
nonconvergence, boundary clamps, source-coordinate MAE/p95/p99/max, RGB-edge-weighted and silhouette
stair-step error, non-cut contour jitter, changed-edge lag split by infer/reuse, two-update cut
recovery, compose GPU time, cadence, and 15-minute Galaxy XR clocks/thermals. Spearman, ordinal
accuracy, and edge-aware depth agreement remain model metrics; they cannot by themselves prove
reprojection quality.

Pixel count alone does not predict latency. For the `672x384` graph, the exact seed costs 258,048
fragments, 0.98 MiB, and at most 5,677,056 `R32F` parallax samples per real depth update. The
`1344x384` refined target adds 516,096 fragments / 1.97 MiB and, per update, 516,096 `RG16F` seed
samples plus 1,032,192 `R32F` parallax samples: 1,548,288 added logical texture lookups. The two
maps occupy 2.95 MiB; total strict-build parallax sampling is at most 6,709,248, versus 22,708,224
for a blind 2x-by-2x 11-step solve. The full-resolution compose remains one refined-map and one color
sample per output, and reuse rebuilds neither map. At the previously observed 17-24 real
inferences/s, status-4 thermal state, and 69-98% GPU-busy peaks, this analytical saving still needs
sustained device measurement. The refined map spans about `2.86 x 5.63` source pixels per texel at
4K, so the A/B should target moving diagonal and silhouette reconstruction specifically. Changing
to `RG32F` is lower priority: half-float
displacement rounding contributes less than 0.06 source pixel at the `+/-0.04` limit and 3840-pixel
eye width.

## 1. Focused JVM tests

The repository wrapper runs the established focused Client SBS contract suite without touching an
emulator or headset:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
    -File .\tools\client-sbs-eval.ps1
```

For this raw-V2 migration, run the expanded direct command below as well; it includes the new
coordinate-calibration and strict-failure guardrails in addition to the family-archive contract:

```powershell
.\gradlew.bat :app:testNonRoot_gameDebugUnitTest `
    --tests "com.limelight.sbs.ClientSbsFrameSlotsTest" `
    --tests "com.limelight.sbs.ClientSbsGpuDepthShadersTest" `
    --tests "com.limelight.sbs.ClientSbsGpuDisparityShadersTest" `
    --tests "com.limelight.sbs.ClientSbsV2CoordinateContractTest" `
    --tests "com.limelight.sbs.ClientSbsGpuNearReuseClassifierTest" `
    --tests "com.limelight.sbs.ClientSbsGpuNearReuseShadersTest" `
    --tests "com.limelight.sbs.ClientSbsComputeProgramConsistencyTest" `
    --tests "com.limelight.sbs.ClientSbsNearIdenticalPolicyTest" `
    --tests "com.limelight.sbs.ClientSbsGpuTimerTest" `
    --tests "com.limelight.binding.video.DecoderModeTransitionGateTest" `
    --tests "com.limelight.utils.ClientSbsGpuInferenceEngineTest" `
    --tests "com.limelight.utils.ClientSbsOutputSurfaceValidationTest" `
    --tests "com.limelight.utils.ClientSbsModelManifestTest" `
    --tests "com.limelight.utils.ClientSbsZipDepthV2CalibrationTest" `
    --tests "com.limelight.utils.ClientSbsModelArchiveTest" `
    --tests "com.limelight.utils.ClientSbsPackagedModelArchiveTest" `
    --tests "com.limelight.utils.Stereo3DRendererSchedulingTest" `
    --tests "com.limelight.utils.Stereo3DRendererStrictFailureContractTest" `
    --tests "com.limelight.utils.ClientSbsInferenceOwnerLifecycleTest" `
    --tests "com.limelight.utils.ClientSbsDecoderFrameSourceLifecycleTest" `
    --tests "com.limelight.ui.ClientSbsEglAttachmentLifecycleTest" `
    --tests "com.limelight.ui.ClientSbsResizeCoordinatorLifecycleTest" `
    --tests "com.limelight.utils.ShaderUtilsTest" `
    --tests "com.limelight.ui.XrStreamPresenterLayoutTest" `
    --tests "com.limelight.ui.XrStreamPresenterTransitionTest" `
    --tests "com.limelight.ui.XrViewStateStoreTest" `
    --console=plain
```

The tests cover:

- `ClientSbsFrameSlotsTest`: matched color-frame ownership and legal slot transitions.
- `ClientSbsGpuDepthShadersTest`: packed Float32 depth reads, complete-field validity, exact raw
  arithmetic-mean reduction, the P05/P95 geometry histogram, the adaptive-camera controller text,
  the one-texel profile, and the std430 state layout against its Java byte offsets.
- `ClientSbsGpuDisparityShadersTest` and `ClientSbsV2CoordinateContractTest`: the graph-scaled raw
  camera coordinate, host far-exp/linear/near-log curve, fixed `1.75 * 0.00375` gain, odd `+/-0.04`
  fourth-root container and four serial-line compute passes; the contract test also pins the
  microsecond source-timestamp conversion.
- `ClientSbsGpuNearReuseClassifierTest`: real-inference commit/reuse-discard transaction state,
  tile-grid dispatch math, and two-slot decision record offsets.
- `ClientSbsGpuNearReuseShadersTest`: fused packing and near-identical tile evidence, the
  authenticated decision record, and the history rule that only a V2-valid real inference commits
  its input and becomes the reuse owner.
- `ClientSbsComputeProgramConsistencyTest`: for every compute program, the uniforms Java looks up
  are declared and used, binding indices match, each dispatch covers its extent with the shader's
  local size, and the barrier after each dispatch covers what the pass wrote.
- `ClientSbsNearIdenticalPolicyTest`: stable decision-record wire values and reason categories.
- `ClientSbsGpuTimerTest`: nonblocking per-stage query rings, unsigned results, and disjoint-sample
  rejection.
- `DecoderModeTransitionGateTest`: IDR/serial and presentation-timestamp gating around decoder
  output-surface transitions.
- `ClientSbsDepthInputShapeTest` and its `ClientSbsDepthInputShape` helper were removed with the
  retired DA-V2 static-bucket models. `ClientSbsModelManifestTest` covers nearest-aspect selection
  across the three ZipDepth buckets.
- `ClientSbsGpuInferenceEngineTest`: compiler-cache identity, fixed Low GPU priority, infer/reuse
  disposition validation, and the process-wide single-model ownership slot.
- `ClientSbsOutputSurfaceValidationTest`: exact `2W x H` EGL realization and per-eye GL limit
  validation, including packed widths larger than the per-viewport limit.
- `ClientSbsModelManifestTest`: exact ZipDepth graph identities, hashes, fixed tensor contracts,
  dimensions, buffer sizes, nearest-aspect routing, and legacy-ID migration.
- `ClientSbsZipDepthV2CalibrationTest`: every production graph carries its independently fitted raw
  scale and an uncalibrated non-ZipDepth graph cannot enter V2 geometry.
- `ClientSbsModelArchiveTest`: flavor-neutral solid TAR/Zstandard entry extraction and missing-entry
  rejection.
- `ClientSbsPackagedModelArchiveTest`: every packaged ZipDepth entry matches its manifest SHA-256,
  and retired family archives are absent from `nonRoot_game` assets.
- `Stereo3DRendererSchedulingTest`: stale-result overlap ownership, post-swap capture ordering,
  explicit urgent-display `SurfaceTexture` callback routing/token invalidation, nonblocking callback
  Looper teardown, packed-viewport limits, and Stats epoch boundaries.
- `Stereo3DRendererStrictFailureContractTest`: production contains only the strict V2 programs;
  retired Bestv2/probe shader state is absent, raw `R32F` depth feeds the conditioner directly
  while both inverse targets remain `RG16F`, the exact seed cannot become a fallback, and any
  strict V2 stage failure reaches flat composition only.
- `ClientSbsInferenceOwnerLifecycleTest`: with a mock native engine, the inference owner creates,
  runs and closes the engine on its worker; a run receives both slot fences and publishes its
  result before the draw request; a GPU failure closes only after the renderer finish (a live
  `glFinish` or a destroyed context); and a failed owner close is retried on the cleanup thread
  before terminal completion.
- `ClientSbsDecoderFrameSourceLifecycleTest`: decoder callback tokens and the coalesced drain
  event, the latch holding the frame lock through `updateTexImage()`, the live-resize and HDR
  boundary discards before their generation advance, the ordered `SurfaceTexture` replacement for
  a new handoff generation, and terminal callback shutdown.
- `ClientSbsEglAttachmentLifecycleTest`: through the real `StreamContainer` wiring with a separate
  EGL thread, the attach and detach flows for mode entry, exit and live resize; the window-surface
  factory accepting only the exact requested surface; only a successful destroy acknowledging a
  detach; every renderer-callback classification; the operation counter shared by the mode switch
  and the resize; and zeroing on abandon and teardown.
- `ClientSbsResizeCoordinatorLifecycleTest`: live-resize admission and its exclusion with the mode
  switch, a request replacing the geometry during the detach, the two-second detach and attach
  watchdogs, the eight-second swap fallback, the fresh two-second post-ACK proof window, deferral
  to a decoder bind that owns its completion, the cold-backend window bounded at 30 seconds, each
  failure path, a late proof after settling, and teardown.
- `ShaderUtilsTest`: exact source-cell area downsampling, bilinear-upscale selection, reflected
  per-cell portrait mapping, per-cell HDR conversion, per-stream fixed-shape packing, the 11-step
  unique seed inverse, and the one-correction refinement contract.
- `XrStreamPresenterLayoutTest` and `XrStreamPresenterTransitionTest`: readable right-side panel
  placement and whether a presentation-mode change requires a decoder surface transition.
- `XrViewStateStoreTest`: per-machine/app isolation, fresh-session Normal defaults, and
  host-confirmed resume restoration.

The HTML report is under
`app\build\reports\tests\testNonRoot_gameDebugUnitTest\index.html`. These tests inspect source and
pure-Java contracts; they do not compile GLSL or prove device GL/OpenCL interoperability.

Run the complete supported-variant JVM suite before release or deployment:

```powershell
.\gradlew.bat :app:testNonRoot_gameDebugUnitTest --console=plain
```

PC tests cannot execute the Android Adreno OpenCL/OpenGL interop path. An x86_64 emulator is useful
for disposable lifecycle testing, but it is not evidence for Galaxy XR inference latency, fences,
HDR precision, or driver behavior. The physical-device smoke and live-stream steps remain required.

## 2. Assemble

Run the focused tests and assemble the arm64 Galaxy XR and x86_64 emulator splits:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
    -File .\tools\client-sbs-eval.ps1 -Assemble
```

Or assemble directly:

```powershell
.\gradlew.bat :app:assembleNonRoot_gameDebug --console=plain
Get-ChildItem .\app\build\outputs\apk\nonRoot_game\debug\*.apk
```

Assembly does not install, uninstall, launch, or clear any device package.

Use `assembleNonRoot_gameDebug` when only a build artifact is wanted. Use
`installNonRoot_gameDebug` for a data-preserving update deployment; plain `assembleNonRoot` is not
an install task and omits the required build type.

## 3. Galaxy XR native GPU and disparity shader gates

The physical-device smoke class creates real shared EGL contexts, uploads a deterministic packed
Float32 gradient, invokes each fixed-shape ZipDepth graph through native LiteRT, waits for the
returned GL fence, and rejects missing, non-finite, zero, or flat output. Its three graph/bucket
tests cover `672 x 384`, `896 x 384`, and `928 x 384` through the production packed-GL native path.
The disparity class compiles and dispatches the two-pass conditioner at all three shapes in a
real GLES 3.1 context. It compares the vertical and final fields with the serial shaders and
also exercises small fields and the four-pass path above the cooperative scan's line limit.

### Protect the installed Artemis data

> **Never run `connectedNonRoot_gameDebugAndroidTest` against the user's Galaxy XR.** Android
> Gradle Plugin uninstalls the target package when that task finishes. That erases Artemis
> global defaults, current-session settings, certificates, and host pairings.

On the physical headset:

- Use only update-install (`:app:installNonRoot_gameDebug` or `adb install -r`) for
  `com.limelight.moonlight3ddebug`.
- Never run `adb uninstall com.limelight.moonlight3ddebug`,
  `pm clear com.limelight.moonlight3ddebug`,
  `uninstallAll`, or a Gradle uninstall task.
- If update-install reports a signature or downgrade conflict, stop. Do not solve it by
  uninstalling the target app.
- After instrumentation, uninstall only `com.limelight.moonlight3ddebug.test`.

The connected-test task is acceptable only on a disposable emulator whose data may be erased.

### Model-input and near-reuse ownership regression

`com.limelight.utils.ClientSbsModelInputReuseInstrumentedTest` exercises a real 3840 x 2160
SurfaceTexture/OES image through production model preprocessing, fused RGB packing and near-reuse
classification, the real depth processor, and the GPU history commit. It checks that the
model-input render is repeatable opaque RGB for both shader variants and partial tiles, that the
eagerly packed tensor equals the rendered RGB top-first, and that decoded frames reuse only
against a V2-valid real inference: a collapsed raw field invalidates the owner until the next
usable field restores it.

Run it with the manual procedure below by selecting that class in `$Classes`. It needs GLES 3.1
and external-OES support, but does not initialize LiteRT. The companion
`ClientSbsGpuNearReuseDecisionInstrumentedTest` class in `com.limelight.sbs` checks the decision
record, long-lived ownership and the committed input/owner state directly. An emulator pass
establishes shader correctness only;
it does not establish Galaxy XR OpenCL interoperability, PQ decoder behavior, or live performance.
The scene-cut decision, reliable-history parity and source-ordinal device tests were removed with
the scene-cut pipeline on 2026-11-14.

### Data-preserving manual procedure

```powershell
if (-not $env:ANDROID_SDK_ROOT) { throw "Set ANDROID_SDK_ROOT first" }
if (-not $env:ANDROID_SERIAL) { throw "Set ANDROID_SERIAL to the Galaxy XR adb serial" }

$Adb = Join-Path $env:ANDROID_SDK_ROOT "platform-tools\adb.exe"
$MainApk = "app\build\outputs\apk\nonRoot_game\debug\app-nonRoot_game-arm64-v8a-debug.apk"
$TestApk = "app\build\outputs\apk\androidTest\nonRoot_game\debug\app-nonRoot_game-debug-androidTest.apk"
$Classes = @(
    "com.limelight.utils.ClientSbsGpuInferenceEngineInstrumentedTest#zipDepthBase672x384RunsWithPackedGlBuffers",
    "com.limelight.utils.ClientSbsGpuInferenceEngineInstrumentedTest#zipDepthBase896x384RunsWithPackedGlBuffers",
    "com.limelight.utils.ClientSbsGpuInferenceEngineInstrumentedTest#zipDepthBase928x384RunsWithPackedGlBuffers",
    "com.limelight.utils.ClientSbsGpuInferenceEngineInstrumentedTest#nearReusePreservesSlotsAndLazyPackingHandlesEveryInferenceFallback",
    "com.limelight.sbs.ClientSbsGpuDepthProcessorInstrumentedTest",
    "com.limelight.sbs.ClientSbsGpuDisparityProcessorInstrumentedTest",
    "com.limelight.utils.ClientSbsContractiveRenderInstrumentedTest",
    "com.limelight.sbs.ClientSbsGpuNearReuseDecisionInstrumentedTest",
    "com.limelight.utils.ClientSbsModelInputReuseInstrumentedTest"
)

& $Adb -s $env:ANDROID_SERIAL get-state
.\gradlew.bat `
    :app:assembleNonRoot_gameDebug `
    :app:assembleNonRoot_gameDebugAndroidTest `
    --console=plain

& $Adb -s $env:ANDROID_SERIAL install -r $MainApk
if ($LASTEXITCODE -ne 0) { throw "Main APK update-install failed; do not uninstall the app" }
& $Adb -s $env:ANDROID_SERIAL install -r $TestApk
if ($LASTEXITCODE -ne 0) { throw "Test APK update-install failed" }

$TestsPassed = $true
foreach ($Class in $Classes) {
    $TestOutput = @(& $Adb -s $env:ANDROID_SERIAL shell am instrument -w -e class $Class `
        com.limelight.moonlight3ddebug.test/androidx.test.runner.AndroidJUnitRunner 2>&1)
    $TestExit = $LASTEXITCODE
    $TestOutput | ForEach-Object { Write-Host $_ }
    $TestsPassed = $TestsPassed -and ($TestExit -eq 0) -and [bool]($TestOutput -match '^OK \([1-9][0-9]* tests?\)')
}

& $Adb -s $env:ANDROID_SERIAL uninstall com.limelight.moonlight3ddebug.test
if (-not $TestsPassed) { throw "Client SBS GPU smoke or disparity gate failed" }
```

A pass requires all of the following:

- Native LiteRT initializes with OpenCL/OpenGL interoperability.
- Archive validation checks the one ZipDepth TAR/Zstandard asset, all three complete TAR entries, each
  extracted byte count, and all three final SHA-256 values. It also checks that retired family
  archives are absent from the APK. Only manifest-qualified current graphs may remain staged in
  `code_cache/client-sbs-model-assets`; already verified aspect buckets are retained.
- Each original-Base ZipDepth graph reports `165/165` operations in exactly one OpenCL partition;
  partial delegation or more than one partition is a failure.
- `LiteRtCompiledModelIsFullyAccelerated()` succeeds, and the log confirms CL/GL buffer
  interoperability for all three buckets.
- Each bucket reports its expected logical name, extracted SHA-256, and fixed input/output
  layouts. No runtime tensor resize occurs.
- Exactly two native input/output tensor slots are present.
- Public tensor strides are 12-byte RGB input and 4-byte depth output.
- The deterministic output for every bucket is finite, positive, and non-flat.
- Extraction/verification, initialization, and warm invocation latency are recorded separately
  for all three buckets.
- Both slots exchange mandatory input-ready, output-ready, and final output-consumed fences without
  aliasing, reuse-before-consume, or teardown errors.
- The dedicated disparity gate compiles and dispatches the conditioner at all three
  production shapes without a GL error. Its repeated-dispatch timing is a hardware gate for the
  conditioner only, not full SBS composition or LiteRT inference.
- The raw V2 state gate verifies the arithmetic raw mean, first-shot latch, ordinary within-shot
  updates, and strict invalid-field ownership in a real GLES 3.1 context. One injected NaN must
  report `1023 / 1024` valid samples while clearing current geometry readiness and preserving the
  reliable shot owner.
- The offscreen render gate compiles and executes the production exact 1x seed, 2x-horizontal
  one-correction refinement, and packed compose fragments through both `RG16F` maps and an `RGBA8`
  target, then validates both eye directions by readback. This covers the GLES route that the
  compute-only disparity gate cannot exercise.

The disparity gate passed on SM-I610. Initialization / first dispatch / mean repeated dispatch over
20 dispatches with a final `glFinish()` measured `470.183 / 9.041 / 1.336 ms` at `672 x 384`,
`35.339 / 8.880 / 1.579 ms` at `896 x 384`, and `29.746 / 8.318 / 1.620 ms` at `928 x 384`. The
first initialization includes one-time shader compilation. These figures do not include the
inverse-map render, packed draw, model inference, decoder, or XR composition.

The raw V2 state gate passed on SM-I610 on 2026-09-04. A deterministic `32 x 32` field produced the
expected arithmetic shot/current means, an ordinary offset changed only the current mean, and one
injected NaN published current-depth invalid, history-not-advanced, geometry-not-ready, and exactly
`1023 / 1024` valid samples with no GL error.

The offscreen render gate also passed on SM-I610 at `672 x 384 -> 1344 x 384`; a constant positive
parallax field produced the expected distinct center-gradient samples (`119 / 135`) for the left and
right eyes with no GL error. This is a shader/format/orientation gate, not a live-stream timing result.

The complete gate passed again on SM-I610 on 2026-10-22 after the LiteRT 2.2.0 to 2.3.0 runtime
update: all four classes (10 tests) reported `OK`. Every bucket replaced 163 of 163 nodes with one
`LITERT_CL` partition, confirmed complete delegation and CL/GL interop, and returned the all-zero
packed-stride sentinel (`strides=[0,0]`) with 12-byte input and 4-byte output pixel strides. Each
slot's output repeated exactly across passes. The disparity gate measured
`28.775 / 8.421 / 1.378 ms` at `672 x 384`, `18.710 / 7.715 / 1.619 ms` at `896 x 384`, and
`3.791 / 8.354 / 1.659 ms` at `928 x 384`.

### Historical retired-family measurements

Every canonical DA-V2 bucket delegated its 683-operation core in one `LITERT_CL` partition and used
`AUTOMATIC_FP16`. The edge-rich gate returns finite, non-flat depth and the full-tensor parity values
in the historical contract table above. With FP16-stored weights, 20 discarded warm-ups, 100
measured invocations, normal priority, and thermal status 0, isolated mean LiteRT wall time is
16.552 ms at `322 x 182`, 15.725 ms at `350 x 154`, and 15.864 ms at `434 x 126`. Every change from
the prior Float32-stored/FP16-compute means is below 1%, so weight storage is a size optimization
rather than a compute optimization. The corresponding transformed-FP32 means are 28.177 ms,
26.782 ms, and 26.920 ms.

The retired corrected Quality graphs measured 18.628 ms at `350 x 196`, 18.367 ms at `392 x 168`,
and 18.581 ms at `490 x 140`; the original non-C4 959-operation graph's smooth-input FP16 pass,
flat edge-rich result, 46–50 ms safe-FP32 runs, and scheduling/fence tails remain historical bisect
evidence. None is a current production acceptance baseline. The family archive now exists only in
`tools/model-sources/retired-client-sbs-archives/`.

Every FP16-stored MiDaS bucket reported complete delegation as a 234-operation graph, CL/GL
interoperability, and finite, non-flat, repeatable output. The same controlled 20-warm-up,
100-sample run measured:

| Shape | LiteRT median / p95 | Output-ready median / p95 | Isolated inference rate |
| --- | ---: | ---: | ---: |
| `352 x 192` | 10.293 / 10.473 ms | 10.909 / 11.164 ms | 91.20/s |
| `384 x 160` | 9.703 / 9.872 ms | 10.332 / 10.557 ms | 96.23/s |
| `448 x 128` | 9.430 / 9.593 ms | 10.051 / 10.279 ms | 99.05/s |

The corrected DepthART graphs were measured separately with the production low-priority hint,
20 discarded warm-ups, 100 measured invocations, and thermal status 0:

| Shape | LiteRT median / p95 | Output-ready median / p95 | Mean LiteRT wall |
| --- | ---: | ---: | ---: |
| `672 x 384` | 27.760 / 28.028 ms | 28.385 / 28.740 ms | 27.758 ms |
| `928 x 384` | 38.258 / 38.486 ms | 38.904 / 39.149 ms | 38.249 ms |

The deterministic gradient and four representative `672 x 384` real inputs all produced complete,
finite, non-flat FP16 output. Against Galaxy FP32 execution of the same corrected graph, the real
frames measured Pearson correlation `0.99639`–`0.99972` and affine range-normalized RMSE
`0.83%`–`2.28%`. A real `928 x 384` probe measured `0.99711` and `2.10%`, respectively. These are
precision diagnostics, not substitutes for the ground-truth quality suite or sustained thermal
testing.

### Current ZipDepth isolated measurements

The original-Base ZipDepth graphs were measured with the production low-priority hint, 20 discarded
warm-ups, 100 measured invocations, thermal status 0, and complete one-partition OpenCL delegation.
The LiteRT 2.3.0 run on 2026-10-22 used `ClientSbsProductionGpuBenchmarkInstrumentedTest` with a
partial wake lock and thermal status 0 before and after each bucket:

| Shape | LiteRT 2.3.0 median / p95 | Output-ready median / p95 | LiteRT 2.2.0 median / p95 |
| --- | ---: | ---: | ---: |
| `672 x 384` | 8.772 / 9.147 ms | 9.444 / 9.947 ms | 10.089 / 10.310 ms |
| `896 x 384` | 11.241 / 11.672 ms | 11.930 / 12.600 ms | 12.991 / 13.189 ms |
| `928 x 384` | 11.604 / 12.000 ms | 12.306 / 12.831 ms | 13.308 / 13.488 ms |

Representative real-frame FP16 output retained Pearson `0.9976`–`0.9992` and affine
range-normalized RMSE `1.16%`–`1.43%` against FP32 across the three shapes; that precision comparison
predates LiteRT 2.3.0 and was not repeated with it. These numbers exclude
decoder, input pack, depth processing, reprojection, and XR composition; they do not establish
sustained stream thermals.

For historical 16:9 model-selection context, use controlled LiteRT call-wall medians rather than
sequential live-stream windows:

| Model | Shape | Controlled LiteRT wall median |
| --- | ---: | ---: |
| DA-V2 | `322 x 182` | 16.532 ms |
| MiDaS | `352 x 192` | 10.293 ms |
| ZipDepth Base | `672 x 384` | 10.089 ms |

All used complete OpenCL delegation, automatic FP16, thermal status 0, 20 discarded warm-ups, and
100 measured invocations, but the retained DA-V2/MiDaS figures used normal priority while the
ZipDepth figure used production low priority. `LiteRtRunCompiledModel()` wall is still a
CPU-observed runtime/driver call, not pure GPU kernel time. Live streaming adds contention from
decode, GLES, XR composition, clocks, and thermal state, so sequential live windows cannot rank the
models unless those conditions are controlled. The retired `350 x 196` Quality graph measured
18.615 ms under the same conditions and remains historical comparison data only.

The old `256 x 256` MiDaS measurement of 10.79–18.37 ms is retained only as historical data; do
not mix it into the rectangular-bucket range.

### Galaxy XR ZipDepth optimization tests, 2026-12-01

The isolated model tests used the shipped dense convolution and FP16 global-context scaling on
LiteRT 2.3.0 with the Low priority hint. Each leg discarded 20 warm-ups and timed 100 invocations.
The tests used one real frame and one synthetic edge pattern for each shape. Every model variant
fully delegated to one OpenCL partition. The headset reported thermal status 0 at the start and
end of each leg.

Moving the final linear `96→32` projection before bilinear upsampling saved 0.75–1.06 ms. Moving
all four linear decoder projections saved 0.98–1.39 ms (11.4–12.5%). The complete FP16 depth fields
for the four-projection candidate differed from stock by at most 0.23% RMSE normalized to the
stock output range across the six input pairs. The real-frame LiteRT call-wall medians follow.

| Shape | Stock | All four projections before upsampling |
| --- | ---: | ---: |
| `672 x 384` | 8.65 ms | 7.66 ms |
| `896 x 384` | 11.11 ms | 9.77 ms |
| `928 x 384` | 11.47 ms | 10.08 ms |

Use [the guarded projection generator](../tools/rewrite-zipdepth-perf.py) with one pre-projection
model and its matching source SHA-256 from `PROJECTION_INPUTS`. It validates the CPU output
and writes a loose candidate under `build/` or `temp/`. Pass `--final-only` to move just the
last projection and `--input-rgb` once per additional Float32 NHWC input.

```powershell
& $ModelPython tools/rewrite-zipdepth-perf.py --source $Source `
    --expected-source-sha256 $SourceSha --output build/zipdepth-perf/candidate.tflite
```

The fully fused convex upsampling tail was 0.33–0.56 ms slower across the three shapes. The
`36→9→36` channel-layout changes around grouped softmax ran as two materialized OpenCL
reshapes. They took 0.75 ms at `672 x 384` and 1.08 ms at `928 x 384` in repeated diagnostic
profiles. The number of GPU kernels fell from 108 to 92. The fused unfold and weighted sum
were faster in the profiles, and the reshape and softmax costs outweighed those savings.

Unprofiled `672 x 384` real-frame medians were 8.66 ms for stock, 9.51 ms for the wide softmax
rewrite alone, 8.73 ms for the fused unfold and weighted sum with the original four softmax
branches, and 9.01 ms for full fusion. Padding each softmax group to 12 channels reduced the
reshape time by about 0.12 ms and increased work in the wider convolutions. That variant took
9.09 ms overall. Normal execution produced bit-identical depth for these variants on the real
frame and the built-in gradient. Diagnostic profiling produced different gradient outputs and
was used only for kernel attribution. The stock convex tail remains in production.

A separate offscreen test skipped the two classifier dispatches when lazy packing was active
and the renderer passed `nearIdenticalCandidate = false`. CPU submission saved 0.09–0.11 ms per
eligible frame. Five device tests passed, including pending history commit, discard and
invalidation. The classifier now skips those dispatches on lazy non-candidate frames. The
implementation passed the 19-test Galaxy XR gate for the classifier, input reuse, native GPU
inference, depth processing, disparity conditioning and stereo rendering. The projection
candidates still need live qualification for visible depth, pacing and thermals.

Local evidence and experiment scripts are under `app/build/litert-ab-20261201/optimization/`.
`projection/` holds the paired calls and depth snapshots, `convex-tail-profile/` holds the kernel
profiles and ablations, and `classifier/` holds the dispatch test. The original headset APK was
restored and verified by SHA-256.

### ZipDepth follow-up experiments, 2026-12-01

The follow-up compared the remaining renderer proposals on Galaxy XR using offscreen EGL.
The compute probes used the current production shader sources as their controls. The timings
include submission and GPU completion for the tested shader stages. Some off-head runs had
large timing tails, so the comparisons use repeated medians. Visible stereo, renderer slot
lifetime under streaming, and sustained thermals require a separate live run.

| Experiment | Result |
| --- | --- |
| Persistent coherent decision buffer | Both modes read all 1,680 token-checked records correctly. Under synthetic post-fence rendering load, the persistent map and client wait took 158–168 µs median versus 43–49 µs for the existing map path. The client wait hit its 5 ms timeout 44 times in the loaded legs. Keep the existing read path. |
| Packed RGBA8 history SSBO | Reduced history storage from 12 to 4 bytes per pixel. With `packUnorm4x8` and `unpackUnorm4x8`, the shader changed two of nine decision records per shape around the strong-delta boundary. Preserve the existing comparison semantics. |
| Two RGBA8 history textures | The copy-free commit and retained texture sampling matched every decision and tile-evidence word over nine scenarios per shape. History commit medians fell from 0.15–0.21 ms to 0.04–0.07 ms. The probe supplied a separate, immutable reference texture. |
| Matched-color preprocessing | With a cropped and mirrored OES fixture, the 2D path took 7.73–7.77 ms versus 3.83–3.84 ms on 4K SDR. At 1080p it accelerated the HDR-to-SDR filtering stage, while some HDR inputs differed by up to six 8-bit color codes. The fixture used 8-bit Canvas inputs and tested both RGBA8 and RGB10_A2 presentation targets. |
| Explicit `exp2(log2(x) * c)` for PQ and sRGB | Matched all sampled model-input RGBA8 values in all nine preprocessing scenarios. Timing gains varied between repeats. Keep `pow`. |
| Parallel raw-field resolve | Kept bit-identical raw depth and matching readiness and fault counters over eight source-timed observations per shape. The largest profile component difference was `1.49e-8`. The parallel version reduced depth-pipeline median time in both `672 x 384` and `896 x 384` repeats. Results were inconclusive at `928 x 384`. |
| Fuse raw resolve and profile publication | Storing raw validity separately preserved the writer's behavior through camera rejection and recovery. Serial fusion produced identical profile values. Parallel fusion kept the same tolerance as parallel resolve alone, with mixed timing gains relative to that version. |
| Write raw depth during min/max | Early writes exposed nonzero raw depth on invalid and collapsed fields. An indirect clear restored the zero-field contract and parity, but was slower than the matched fused version with the gated writer at all three shapes. |
| Two-pass shared-memory disparity | Output was bit-identical for twelve cases across the three shapes, including nonfinite samples and an unready profile. The two-pass version took 3.09–5.07 ms median versus 0.90–1.65 ms for the stock four passes. |
| Symmetric mirror padding in the convex tail | CPU output matched the existing replicate-border sequence exactly. At `672 x 384`, LiteRT reported that its OpenCL delegate supports reflective mode only, split the graph into three partitions, and failed compilation under the full-delegation requirement. |
| Four decoder projections plus the fused convex tail | Adding the tail slowed the projection-only graph by 0.34–0.52 ms on LiteRT 2.3.0 Low. Both graphs fully delegated and produced bit-identical depth across all six pairs. |

The native probes, generated shaders, OES instrumentation results and raw logs are in
`app/build/litert-ab-20261201/optimization/remaining/`. The model follow-up logs are under
`optimization/projection/mirror/` and `optimization/projection/combo/` in the same build tree.
The projection rewrite is available in the guarded generator for further qualification.

#### Renderer integration

The renderer branch now uses parallel raw-field resolve and reserves one of two RGBA8 targets
as model-input history. The compiled production shaders were rerun against the serial resolve
and Float32 history controls, with two measurements per variant in ABBA order.

| Model shape | Depth pipeline serial → parallel median, ms | History commit SSBO → texture median, ms |
| --- | --- | --- |
| 672 × 384 | 1.276–1.570 → 0.987–0.995 | 0.143–0.168 → 0.042–0.051 |
| 896 × 384 | 1.514–1.978 → 1.041–1.420 | 0.199–0.246 → 0.042–0.043 |
| 928 × 384 | 1.658–1.965 → 1.263–1.360 | 0.189–0.251 → 0.042–0.043 |

The raw field remained bit-identical across 24 cases, including NaN, constant-depth fields and
fields on either side of the collapse threshold. Readiness and fault counters matched. The
largest absolute profile component difference was `1.49e-8`. The classifier matched all eight
decision words and every tile-evidence word in 27 threshold and validity cases. The texture
commit changes the reservation and owner metadata without copying RGB into a Float32 SSBO.

All 19 physical-device tests passed, including the decoded OES reuse path, native lazy packing,
the three production model shapes, depth processing, disparity and offscreen stereo. The
original app APK was restored and hash-verified, and all 11 persistent app-data hashes matched
after excluding the update-time AndroidX profile cache.

These medians measure offscreen shader submission through GPU completion. Some depth runs
still showed long completion tails. Visible stereo, presentation pacing and sustained thermal effects
remain unmeasured. The packaged model and LiteRT version were kept fixed for this comparison.
The shader exports and runs are under `optimization/branch-resolve/` and
`optimization/branch-texture-history/` in the same build tree.

### Hardware-decoded OES tap pairing, 2026-12-02

The paired tap reduced the offscreen SDR model-input draw from 0.96 to 0.59 ms at 1440p and
from 3.86 to 2.00 ms at 4K. Both paths sampled the same Galaxy XR hardware-decoded HEVC frame.
The model target was 672 × 384. The original RGB and reuse comparison covered 16 frames per
resolution and matched all 30 reuse decisions.

The follow-up isolated the large RGB differences. On a regular RGB texture, grouping the same
footprint into weighted taps differed by at most one code. Hardware-decoded grayscale also
stayed within one code. On a 4:2:0 clip with constant luma and alternating chroma, point and
midpoint samples stayed inside the RGB range at 63–192. A horizontal midpoint differed from
the average of two converted point samples by up to 34 codes on even starting pixels and
matched on odd starting pixels. This directly demonstrates the chroma sampling phase effect
without gamut clipping on that fixture. The separate contribution of clipping to the largest
errors on saturated edges remains unmeasured.
[Khronos leaves external-texture filtering order relative to RGB conversion implementation-dependent](https://registry.khronos.org/OpenGL/extensions/OES/OES_EGL_image_external.txt).

Each input variant ran the same packaged ZipDepth graph on LiteRT 2.3.0 Low with independent
adaptive-camera state. The experiment inferred depth on every frame and passed it through the
production depth and disparity processors. Errors use the reference field's per-frame range.

| Decoded fixture | Depth RMSE, mean / max | Parallax RMSE, mean / max |
| --- | ---: | ---: |
| 1440p SDR, 16 frames | 1.220% / 2.191% | 1.205% / 2.217% |
| 4K SDR, 16 frames | 1.135% / 1.624% | 1.127% / 1.628% |
| 4K HDR PQ Main10, 16 frames | 1.119% / 2.641% | 1.207% / 2.512% |

All 48 pairs matched raw-field and geometry readiness and produced zero invalid or collapsed
fields. All 45 consecutive-frame reuse decisions matched. The HDR candidate applied tone mapping
after each paired external tap. Both SDR sizes and HDR exceeded the proposed 0.5% geometry
gate, so the production sampler stays on the per-cell path. The fixture shaders, generated
clips and per-frame results are under `optimization/oes-rgb-cause/` in the build tree.

#### Chroma-aligned SDR pairing

On the same `c2.qti.hevc.decoder` SDR fixtures, pairing from odd source-cell indices on both
axes reduced the maximum RGB error to one 8-bit code. At 1440p, 99.43% of RGB values matched
exactly. At 4K, 99.60% matched. Keeping the horizontal alignment and pairing from even vertical
indices raised the maximum RGB error to 41 and 22 codes respectively, confirming that both axes
matter on this decoder and texture transform.

Each row compares 16 frames at either resolution on the 672 × 384 model grid. Timing reports the
median offscreen model-input draw from submission to GPU completion, with 30 measurements per
variant and resolution. Geometry columns report the largest per-frame range-normalized RMSE in
depth and parallax, respectively.

| Variant | 1440p stock → variant | 1440p depth / parallax | 4K stock → variant | 4K depth / parallax |
| --- | ---: | ---: | ---: | ---: |
| Both axes aligned | 0.979 → 0.614 ms | 1.041% / 1.033% | 3.499 → 1.985 ms | 0.982% / 0.902% |
| Horizontal only | 0.973 → 0.738 ms | 1.420% / 1.482% | 3.680 → 2.542 ms | 0.935% / 0.937% |
| Vertical only | 1.004 → 0.756 ms | 1.209% / 1.244% | 3.616 → 2.872 ms | 0.971% / 0.967% |
| Aligned, pair fully covered cells only | 1.013 → 1.383 ms | 1.371% / 1.401% | 3.595 → 2.308 ms | 1.182% / 1.195% |
| Direct vertical flip with stock taps | 0.973 → 0.976 ms | 0% / 0% | 3.733 → 3.779 ms | 0% / 0% |

Running stock against itself gave identical RGB, depth and parallax in all 32 comparisons.
All variants matched the stock readiness and reuse decisions, with zero invalid or collapsed
fields. Even the one-code differences in the aligned variants were enough to exceed the 0.5%
geometry gate on these fixtures. Separating fractional edge taps lowered the number of changed
RGB values and still exceeded the gate. Production therefore keeps the stock per-cell filter.
The original headset APK and all 11 persistent data hashes were verified after both test runs.
The generated shaders and device logs are in `optimization/oes-phase/` and
`optimization/oes-phase-precision/` in the build tree.

#### Tap accumulation and alternative downsample paths

An offscreen control kept the stock source-cell taps and weights and summed them in 2 × 2
groups. It changed only ten of 12.39 million RGB codes at 1440p and nine at 4K. In the last 4K
frame, one of 774,144 RGB values changed by one code. Depth and parallax errors for that frame
were 0.925% and 0.907% of their reference ranges. The stock-against-stock control above returned
identical fields. The grouped sum therefore exceeds the geometry gate even with individual taps.

The `RGBA32F` diagnostic readback showed that hardware pairing affected far more values than
regrouping alone. On six sampled color frames, the largest unquantized color difference was
0.75 code units. Selecting the stock path for pixels within a quarter-code of an 8-bit rounding
boundary would reprocess 66–68% of the pixels and still miss some changed codes. The largest
distance from a boundary among changed channels was 0.495 code units on the 1440p sample.

Specializing the SDR tap, tightening the loop bounds for the fixture dimensions, and unrolling
the stock horizontal loop all produced identical RGB, depth, and parallax. Their median timing
differences were within 2.4% of stock.

Direct compute with the same taps reduced the 4K SDR draw from 3.78 to 3.21 ms. A shared source
tile took 19.20–19.77 ms at 4K, so the candidate uses direct sampling. The plain compute store
changed 33,792 RGB codes across the 16-frame 4K clip. On six sampled frames, rounding the float
readback reproduced every fragment code and all but three compute codes. The diagnostic
fragment outputs were all representable as FP16, and all six frames had different float
values at every changed code. This identifies an earlier precision difference than the final
integer store. [GLSL ES 1.00 fragment output precision](https://registry.khronos.org/OpenGL/specs/es/2.0/GLSL_ES_Specification_1.00.pdf#page=67)

Combining the FP16 conversion with explicit round-to-nearest-even before the compute image
write gave exact RGB, depth, parallax and reuse parity. Either change on its own exceeded the
geometry gate. The candidate matched the two original SDR clips and 144 additional frames of
hardware-decoded AVC, limited- and full-range 8-bit HEVC, 10-bit SDR HEVC, and an affine crop.
The new path uses the native Galaxy XR GLES driver for 1440p and 4K SDR full-frame capture into
the 672 × 384 model grid. The packaged implementation repeated the 144-frame comparison with
zero RGB, depth or parallax differences, matching all 138 reuse decisions and producing no
invalid or collapsed fields. The median offscreen model-input times include command submission
through GPU completion.

| Hardware-decoded SDR fixture | Fragment → compute |
| --- | ---: |
| 1440p HEVC 8-bit limited range | 0.990 → 0.855 ms |
| 1440p AVC 8-bit limited range | 0.975 → 0.856 ms |
| 4K HEVC 8-bit limited range | 3.802 → 3.214 ms |
| 4K HEVC 8-bit full range | 3.713 → 3.146 ms |
| 4K HEVC 10-bit limited range | 9.476 → 9.063 ms |
| 4K HEVC 8-bit with affine crop | 3.935 → 3.443 ms |

All six packaged Galaxy XR tests passed. The original APK and all 11 persistent data hashes
were verified after testing. The comparison measures the offscreen model-input stage.
Probe sources and logs are under `optimization/oes-rounding/`, `optimization/oes-shared-samples/`,
`optimization/oes-store-precision/`, `optimization/oes-compute-validation/` and
`optimization/oes-compute-production/` in the build tree.

#### Compute downsampling for HDR

The HDR candidate applies the stock PQ tone mapper at each source-cell sample, before weighting
and accumulation. It uses the same FP16 conversion and explicit `RGBA8` rounding as the SDR
path. Three compute workgroup layouts matched the fragment shader's RGB, depth, parallax and
reuse outputs across 88 hardware-decoded Main10 frames per layout.

| Compute workgroup | 1440p PQ clip | 4K PQ clip |
| --- | ---: | ---: |
| 8 × 8 | 3.333 ms | 9.122 ms |
| 8 × 4 | 3.368 ms | 9.119 ms |
| 16 × 4 | 3.325 ms | 8.983 ms |

The corresponding fragment medians were 3.700–3.762 ms at 1440p and 9.464–9.481 ms at 4K.
The 16 × 4 layout also led on the other two 4K HDR fixtures. Timings cover command submission
through GPU completion in the offscreen path.

A single 16 × 4 program with a uniform HDR branch matched the reference outputs. On the
same 1440p SDR fixture it took 0.983 ms versus 0.887 ms for the existing SDR compute shader.
The renderer therefore uses separate SDR and HDR programs. The generated 8 × 8 SDR shader
and both fragment variants match the preceding build's shader text byte for byte.

| Packaged HDR input | Fragment → compute |
| --- | ---: |
| 1440p PQ, natural scene | 3.809 → 3.332 ms |
| 4K PQ, synthetic scene | 9.492 → 8.990 ms |
| 4K PQ, natural scene | 9.481 → 8.978 ms |
| 4K PQ, brighter scene | 9.463 → 8.951 ms |
| 4K PQ, affine crop | 10.851 → 10.337 ms |

The packaged shader matched RGB, depth and parallax on 112 Main10 HDR frames and 48 SDR
frames. All 153 reuse decisions matched, with zero invalid or collapsed fields. The paired SDR
recheck measured 0.873 → 0.859 ms at 1440p and 3.240 → 3.176 ms at 4K. All seven packaged
Galaxy XR tests passed. The original APK and 11 persistent data hashes were verified afterward.
Probes and logs are in `optimization/oes-hdr-compute/`, `optimization/oes-hdr-production/` and
`optimization/oes-hdr-specialized/` in the build tree.

### Cold model staging, 2026-12-02

On Galaxy XR, three samples per bucket and path used fresh staging destinations. XZ ran
the previous production asset-cache path. The solid Zstandard level-15 archive used long-distance
matching and the same tar traversal, SHA-256 verification, file sync and publication steps.
The raw tar test measured APK file-descriptor slicing and SHA-256 without creating a model file.
The measured intervals exclude LiteRT compilation. OS file caches were left in their normal
state.

| ZipDepth shape | XZ verified staging | Zstandard verified staging | Raw APK slice verification |
| --- | ---: | ---: | ---: |
| 672 × 384 | 3,485 ms | 83 ms | 10.2 ms |
| 896 × 384 | 3,579 ms | 127 ms | 10.6 ms |
| 928 × 384 | 3,613 ms | 140 ms | 10.5 ms |

The XZ asset is 11,149,420 bytes. The Zstandard archive is 11,420,221 bytes, an increase
of about 271 KB before adding its decoder. The test AAR's extracted ARM64 library is
about 490 KB. The uncompressed tar is 37,048,320 bytes. All three strategies verified
the same graph hashes. Zstandard is the faster staging candidate with the smaller package
cost. Raw-slice verification does not establish direct LiteRT compilation from the APK offset.
Production now uses the solid Zstandard archive and the same verified-file staging path.
The production APK repeated the cold-destination measurements at 85, 121, and 159 ms median
for the three buckets in order. The decompressed TAR bytes match the previous production
archive byte for byte. The test artifacts are under `optimization/cold-start/` and
`optimization/zstd-production/` in the build tree.

### Cooperative disparity scan, 2026-12-02

Increasing the serial shaders from 32 to 64 lanes kept their output bit-identical and raised
median time at all three sizes. Galaxy XR did not expose `GL_NV_image_formats`, and core GLES 3.1
does not list `RG32F` as an image-store format. Two portable 8-byte alternatives stored the
envelopes in `RGBA16UI` as Float32 bits or in a `vec2` SSBO. Their reverse pass recomputed the raw
candidate. Both matched bit-for-bit with 32 and 64 lanes, with no consistent speedup.
[Supported GLES 3.1 image formats](https://registry.khronos.org/OpenGL/specs/es/3.1/es_spec_3.1.pdf#page=219)

A 64-lane scan that replayed overlapping segments exactly took longer than the four serial
passes. A prefix scan over offset-adjusted values was fast and changed Float32 rounding. Its worst
final-field error was `1.44e-7` absolute. The production scan instead merges chunk endpoints by
repeating the original Float32 decay before comparing extrema. The display bound lets it omit
chunks whose decayed extrema can no longer contribute.

The app's generated shaders matched both the intermediate and final stock textures bit-for-bit
across 30 cases, including nonfinite input, signed zero, saturated cliffs, ramps and an unready
profile. Timing includes submission through GPU completion in an offscreen EGL context. Each
cell summarizes four block medians from two fields, with the variants run in ABBA order.

| Model shape | Four serial passes | Two cooperative passes | Median reduction |
| --- | ---: | ---: | ---: |
| 672 × 384 | 1.158 ms | 0.882 ms | 24% |
| 896 × 384 | 1.636 ms | 1.121 ms | 31% |
| 928 × 384 | 1.663 ms | 1.435 ms | 14% |

The two-pass path removes the full-field `RGBA32F` envelope allocation, saving 3.94–5.44 MiB
across the three sizes. The packaged app matched the serial textures over four updates on each
of eight sizes, including singleton dimensions, partial chunks and the large-field fallback.
The production processor averaged 0.861, 1.032 and 1.308 ms over 20 dispatches per size. Its
initialization took 511, 462 and 41 ms in that run. The table above compares steady-state runs.
Live frame pacing and thermals require a separate streaming run.
The probes, generated shaders and raw logs are under `optimization/disparity-followup/` in the
build tree.

### Sustained production-model benchmark

The smoke timings above use only four invocations per fixed-shape graph and predate the controlled
wake-lock benchmark. Do not use them for current throughput decisions. The dedicated benchmark
class is separate from the three-graph/one-family smoke suite, holds a bounded partial wake lock
to prevent off-head
system suspend, discards 20 warm-ups, and records 100 fence-complete invocations per result.

Run one production bucket at a time so the logged model, shape, delegation, thermals, and latency
remain attributable:

```powershell
$Benchmark = "com.limelight.utils.ClientSbsProductionGpuBenchmarkInstrumentedTest"
& $Adb -s $env:ANDROID_SERIAL shell am instrument -w `
    -e class "$Benchmark#productionZipDepthBase672x384" `
    com.limelight.moonlight3ddebug.test/androidx.test.runner.AndroidJUnitRunner

& $Adb -s $env:ANDROID_SERIAL logcat -d -s ClientSbsGpuBench:I ClientSbsGpu:I tflite:I '*:S'
```

Historical square A/B binaries are no longer stored in the repository or instrumentation APK.
Their pinned URLs, hashes, and preparation commands remain in `tools/model-sources/README.md` for
reproduction from temporary storage. Production benchmark models come from the target APK;
instrumentation uses dedicated `client-sbs-benchmark-*` code-cache namespaces and never prunes the
production model or compiler caches.

Galaxy XR controlled results at `256 x 256`, with 138/138 Qualcomm nodes and 234/234 Community
nodes each delegated as one `LITERT_CL` partition, were effectively identical:

- Qualcomm Float32-weight artifact: 9.898 ms median / 10.092 ms p95 LiteRT call wall; 10.546 ms
  median / 10.771 ms p95 invoke-to-output-ready; 94.28 isolated inferences/s.
- LiteRT Community FP16-weight artifact: 9.930 ms median / 10.083 ms p95 LiteRT call wall; 10.584
  ms median / 10.838 ms p95 invoke-to-output-ready; 93.95 isolated inferences/s.

The FP16 file is 33,507,904 bytes versus 66,306,460 bytes for Qualcomm, but it is not faster.
Moonlight 3D already asked LiteRT for OpenCL FP16 computation; that model's Float32 stored weights
do not imply Float32 GPU arithmetic. The Community graph also requires external ImageNet
normalization, which this isolated graph benchmark performs before the timed window. That was a
MiDaS-specific historical decision and is not the current ZipDepth production contract.

The retired Float32-stored production `352 x 192` MiDaS graph measured 10.247 ms median / 10.476 ms
p95 LiteRT call wall and 10.875 ms median / 11.110 ms p95 output-ready, or 91.76 isolated
inferences/s. FP16-stored weights now measure 10.293 / 10.473 ms and 10.909 / 11.164 ms,
respectively, or 91.20/s. The sub-0.5% differences are noise; the benefit is the 49.8% model-byte
reduction, not faster FP16 compute.

The temporary async and direct-external PHWC4 LiteRT I/O probes have been removed. Their historical
results follow; the failed external path is not a supported runtime option. The OpenCL async
probe reported `backend_async=no`, with the entire invocation spent in submit and no event-backed
wait; it cannot overlap two model invocations. The corrected direct-external probe forced BUFFER
storage, received complete FP16 half4 requirements (`540672` bytes, types `[11,6]`, strides
`[16,0]`), and fully delegated the graph. Its provisional median was 9.426 ms versus 10.235 ms for
packed input/output, but two fresh-refill repetitions left 80 and 59 of 67,584 output pixels at the
sentinel value. Because completeness, parity, and repeatability did not pass, the apparent 0.8 ms
gain is invalid and production remains automatic-storage packed NHWC.

`isolatedInferenceFps` is not final stream FPS. It excludes decoder load, model-input packing,
external normalization cost, full-resolution postprocess/reprojection, XR composition, and
presentation. Off-head runs without the wake lock showed 430–466 ms suspend tails and must not be
treated as model latency. The large gap between roughly 92–94 isolated MiDaS inferences/s and the
57–79 ms live call wall points to shared-GPU queue contention as the next diagnostic target.

Device thermal status was 0 during the run. The isolated 478.21 ms `350 x 196` tail is therefore
recorded as an early lazy-initialization, scheduling, or preemption candidate that still requires
sustained live-stream observation; it is not a delegation failure. A future bucket failure is not
permission to use CPU execution or silently select another model family.

Use the instrumentation log for diagnostics:

```powershell
& $Adb -s $env:ANDROID_SERIAL logcat -d -s `
    ClientSbsGpu:I ClientSbsGpuSmoke:I ClientSbsDisparity:I LiteRT:I tflite:I '*:S'
```

The x86_64 APK keeps emulator development possible, but an emulator is not proof of the Galaxy XR
Adreno driver, CL/GL interop, latency, thermals, or sustained frame cadence.

## 4. Live-stream validation

Update-install the normal debug APK without clearing data:

```powershell
.\gradlew.bat :app:installNonRoot_gameDebug --console=plain
```

Wake the headset, connect to the existing host, start a moving repeatable scene, and select
**Client SBS AI**. A static scene intentionally produces little visual evidence and can make depth
reuse look like a stalled pipeline.

Open the in-headset Stats panel and verify:

- `Depth backend` is `LITERT_OPENCL_FP16_GL_IO` for ZipDepth, never a managed, CPU, or QNN backend.
  Confirm it under the live decode/reprojection workload.
- `Depth inference policy` reports `Uncapped | single flight | newest frame when free`; there is no
  FPS ceiling or inference-gap row. `Android thermal status` is informational only.
- The ZipDepth logical graph and fixed input dimensions match the source aspect: `672 x 384`,
  `896 x 384`, and `928 x 384` for 16:9, 21:9, and ultrawide-nearest sources. Other aspects use the
  documented stream-fixed nearest-bucket routing.
- `Latch / infer / reuse / output FPS` shows decoder-consumer, real-inference adoption,
  near-identical adoption, and final SBS submission cadence. Output should approximately track
  infer plus reuse; latch may be higher while the single-flight transaction is occupied.
- `Near-identical reuse` reports accepted reuse as a percentage of owner-eligible decisions. Static
  or nearly static material should exercise it; sustained motion or edits should force inference.
- `Reuse rejects` attributes rejected candidates to content or invalid ownership/evidence.
  Retired age/frame-gap and Exact fields must not appear.
- `Decision read avg / max` measures the existing CPU wall around validation and the authenticated
  32-byte map/copy/unmap. After the first candidate, immutable buffer/range checks are cached; use
  this row to detect an Adreno cross-context synchronization stall rather than inferring cost from
  the record's small byte count.
- `LiteRT wall avg / max` remains bounded for the selected ZipDepth graph and excludes reuse. `Depth
  result age avg / max` is the real inference pair's capture-to-adoption age. Near reuse has no
  age or callback-count expiry; it remains relative to the retained real-inference input.
- The four true GL GPU averages populate without stalling: model-input pack, matched-color copy,
  depth state, and SBS compose.
- The `Faults` row keeps `color_busy`, `flat`, invalid raw transactions (`raw invalid`), and complete
  raw fields rejected as collapsed (`raw collapsed`) visible; they remain zero during ordinary content. Expected reuse, latest-frame replacement, callback coalescing, and
  ordinary single-flight busy events are not fault counters.
- The sampled-geometry row distinguishes renderer readiness and complete current-field validity:
  a usable field reports `ready yes | current valid yes`.
- The camera rows report the adaptive zero and mean target, amplitude and its target inverse, raw
  P05/P95 with the graph floor, and fixed pop `1.75` with the source clock. There are no cut
  evidence, decision or count rows. Retired normalized stretch/recenter/subject/Bestv2
  anchor and adaptive-pop values must not appear as current production state.
- For HDR input, `Client SBS HDR path` reports either preserved `RGB10_A2`/`RGBA16F` output or the
  explicit BT.709/sRGB tonemap. SDR reports BT.709/SDR. Switching back to a direct mode clears
  Client SBS metadata.
- `Stereo compose path` reports
  `RG16F 1x 11-iteration seed + 2x-horizontal x1 refinement, packed single draw`.
  Startup must log `Client SBS contractive disparity: R32F WxH`, initialize
  `seed=WxH refined=2WxH`, distinguish exact-seed and seeded-refinement validation, and report
  `warp-map compose validated`. A conditioner, seed fixed-point, refinement, `RG16F`-target, or
  compose failure must report a flat path and duplicate current mono color. Any live seed-only,
  legacy cached-probe, or direct-probe path is a regression.
- App CPU core-equivalent load, device GPU busy/clock, and Android thermal status remain plausible.
  The pane intentionally has no NPU row or custom CPU/GPU temperature probes; Android 14 exposes no
  trustworthy public per-app NPU-utilization API. The production backend is GPU.

There is deliberately no image/tensor PBO readback, free CPU tensor-buffer wait, managed result
queue, or Java postprocess worker in this path. Near-identical arbitration maps only its
authenticated 32-byte decision record after the input fence; it never maps model input or output.
A stats row for one of the removed stages is stale and should be removed, not interpreted as a
zero-latency operation.

### Read the latency domains correctly

The lean panel intentionally omits CPU command-submission, worker/JNI invoke, and native dependency
submission timings. The retained latency fields are:

- `LiteRT wall avg / max`, which brackets `LiteRtRunCompiledModel()`. It includes runtime overhead
  and any blocking visible to that API; LiteRT does not expose its OpenCL event, so this is not a
  pure accelerator duration.
- `Decision read avg / max`, which brackets only the candidate's authenticated 32-byte
  map/copy/unmap plus one-time validation. It exposes synchronization wall time, not transfer
  bandwidth, and is zero/unavailable when no eligible candidate was sampled.
- `Depth result age avg / max`, which measures the real inference pair's capture-to-adoption freshness
  rather than one isolated GPU stage. It does not average the retained-depth age of reuses.
- Four GL GPU averages from nonblocking `GL_EXT_disjoint_timer_query`: model render + near-reuse
  classification + pack, matched-color copy, raw-depth state processing, and stereo raw-depth V2
  conditioner/inverse-map/packed draw. These measure actual GLES completion but cannot include
  LiteRT's OpenCL execution.

Query availability is polled without waiting and clock-disjoint samples are discarded. The panel
does not expose GPU maxima or sample counts. Record the active warp path with each capture; a future
direct/full-resolution `R32F` experiment is not directly comparable to the exact-seed/refined-cache
production route. SceneCore exposes no final compositor-present timestamp.

Capture a clean log window around one stream:

```powershell
$Package = "com.limelight.moonlight3ddebug"
& $Adb -s $env:ANDROID_SERIAL logcat -c
& $Adb -s $env:ANDROID_SERIAL shell am force-stop $Package
& $Adb -s $env:ANDROID_SERIAL shell am start -n "$Package/com.limelight.PcView"
# Connect and exercise Client SBS, then:
& $Adb -s $env:ANDROID_SERIAL logcat -d -v threadtime > `
    (Join-Path $env:TEMP "artemis-client-sbs-logcat.txt")
```

Review for `ClientSbsGpu`, `Stereo3DRenderer`, delegate coverage, GL errors, fence failures,
mailbox/slot failures, and uncaught exceptions. Initialization is expected once per new renderer;
repeated initialization during a stable stream indicates a surface or lifecycle problem.
The performance-logging switch and periodic background performance lines are retired. Use the
visible Stats panel for rates, reuse decisions, wall timings, GPU stage samples, faults and health;
use operational logs for startup, transitions, errors and bounded playback recovery. Closing Stats
disables its timer queries, health copies/polling, detailed counters and formatting. Reopening starts
fresh CPU, Client-SBS, health and GL timer windows; hidden time is not part of the first sample.

### LiteRT 2.3.0 live check, 2026-10-22

A short Client AI 3D stream on SM-I610 (Apollo-Dev desktop with an embedded playing video;
host-applied `CLIENT_SBS_AI` at `1920 x 1080 @ 30`, HEVC Main 10 HDR) selected
`zipdepth-base-static-672x384`. Startup logged 163 of 163 nodes in one `LITERT_CL` partition,
complete delegation, CL/GL interop, 2818 ms compile/init, and the production
`RG16F 1x 11-iteration seed + 2x-horizontal x1 refinement, packed single draw` path. No GL, fence,
slot, or LiteRT error appeared.

Seven two-second Stats windows with real inference, read over about one minute, reported:

- Latch and output at 30 FPS except one 21.5 FPS window; infer 1.0–15.7/s with near-identical
  reuse supplying the rest.
- LiteRT wall avg 12.29–14.34 ms, max 14.34–16.13 ms. The first window after opening Stats held
  one inference at 21.71 ms.
- Depth result age avg 16.78–20.64 ms, max 19.79–23.02 ms.
- Decision read avg 1.43–1.73 ms. Model input GPU 0.78–0.85 ms, matched color 0.16 ms, SBS compose
  0.39–0.42 ms. Depth / cut reported `0.00 ms` with completed samples, a sub-resolution timer
  result.
- All fault counters 0; V2 `ready yes | current valid yes`, valid 100%.
- App CPU about 0.5 core; device GPU 41–70% at 421–788 MHz.

Android thermal status moved from Moderate (2) to Severe (3) for about one minute and returned to
Moderate, with AP and skin near 68 °C and the fan at step 5. The headset had been in continuous use
since the GPU gate and a 3840 x 2160 @ 90 Host AI 3D stream, so this reading is not attributable to
the runtime change. No live LiteRT figures were recorded for 2.2.0, so this check is not an A/B
comparison and does not replace the sustained comparison below.

## Sustained comparison

For optimization decisions, use the same moving host clip, resolution, frame rate, codec, HDR mode,
and headset power state for Normal and ZipDepth Client SBS runs. Keep one concrete ZipDepth shape
stable for the entire capture. Collect at least 15 minutes after warm-up and record:

- Stats-panel screenshots at the start, middle, and end.
- Latch/infer/reuse/output FPS, eligible-decision reuse percentage, decision-read wall
  average/maximum, LiteRT call-wall average/maximum, and depth-age average/maximum.
- Each of the four GL GPU completion averages, kept separate from LiteRT call-wall latency.
- Exceptional `color_busy` and `flat` counts; do not collect expected reuse/skip/coalescing behavior
  as counter noise.
- Renderer readiness, complete current-depth validity, fixed pop, adaptive zero and current raw
  mean, amplitude, and raw P05/P95.
- App CPU core-equivalent load, GPU busy/clock, and Android thermal status.
- HDR path and selected presentation target format for the run.
- Visible depth quality, judder, black/flat frames, thermal warnings, and discomfort.
- `adb shell dumpsys meminfo com.limelight.moonlight3ddebug` and
  `adb shell dumpsys thermalservice` at
  consistent points.

Optimize the stage with sustained latency or an exceptional fault, not an isolated maximum. Current
GL input/output boundaries are GPU-resident. A high LiteRT call-wall number points at model/runtime
work but is not itself pure GPU timing; rising depth age with healthy LiteRT timing indicates
synchronization or renderer scheduling. Use the dedicated GLES completion averages when optimizing
model-input rendering, color copy, depth/profile, or conditioned SBS composition. Retained output eliminates
draws with no adoption, while accepted near-identical reuse additionally removes LiteRT and depth
postprocess work for the bounded current-color/cached-depth update. Judge thermal benefit together
with reuse rate and visual stability; reuse raises output cadence without raising real-inference
cadence.

## Failure classification

- **Backend `Unavailable` at startup:** inspect native library loading, model contract, full GPU
  delegation, and CL/GL interop logs.
- **Wrong static bucket selected:** verify the decoded source aspect supplied when the renderer was
  created and the nearest-multiplicative-aspect selector. The graph must not
  change midstream.
- **A ZipDepth bucket delegates fewer than 165/165 operations, is not completely accelerated, or
  creates more than one partition:** reject it and verify
  the archive manifest mapping, extracted SHA-256, and rank-4 static graph. CPU fallback is not a
  valid result.
- **An isolated early inference tail appears despite complete delegation:** retain the sample,
  correlate it with initialization, scheduling, and thermal state, then judge sustained live-stream
  cadence. Do not misclassify a one-off tail as partial delegation when the model's complete
  delegation and one-partition contract are confirmed.
- **Finite but flat model output:** reproduce with the deterministic native smoke test before
  changing the fixed raw V2 coordinate.
- **Any raw texel is NaN/Inf/negative:** the complete current geometry transaction must be rejected,
  current color must be flat, the adaptive zero/scale must be held, and the near-reuse owner must
  be invalidated. Do not weaken this to partial-pixel validity.
- **Finite non-flat depth but flat stereo:** inspect current-depth/V2 validity, adaptive-camera
  and source-clock readiness, selected graph scale, conditioner, inverse-map target, and packed
  compose logs.
- **Depth lags or pumps across hard edits:** there is no scene-cut detector; the adaptive camera
  follows the new scene at its bounded per-second rates. Compare the adaptive zero and amplitude
  rows with their targets before changing any controller constant.
- **Near-identical reuse stays at zero on a static scene:** confirm one valid real inference has
  established the owner, the generation is stable, and no native decision-buffer/range/map or
  authentication warning forced inference. Check the candidate count before changing thresholds.
- **Reuse persists through visible motion or a hard edit:** treat it as a correctness failure. Verify
  the exact packed-input comparison, finite/complete evidence gates, literal global/local bounds,
  fixed retained reference, monotonic source identity/capture time, and decision token/cookies.
- **Good depth with lag:** compare LiteRT wall, depth age, and latch/infer/reuse/output FPS; check
  the exceptional `color_busy` counter before changing model resolution.
- **GPU remains high while output FPS is low:** compare the four GLES completion averages with
  LiteRT wall and GPU busy/clock. A packed output blit or a swap on every latched decoder frame means
  the removed cache-repeat path has returned.
- **One GLES region is slow:** optimize its corresponding GL GPU average. Do not treat LiteRT call
  wall as a pure GPU timer.
- **Stereo compose reports a seed-only or legacy cached/direct probe path:** this is a regression.
  The live renderer must compile only strict raw V2 geometry and present flat after a conditioner,
  R32F-linear-sampling, either RG16F target, seed/refinement inverse, or packed-compose failure.
- **Edges still show serration on the contractive path:** inspect whole-clip slope/inverse residual
  and refined-cache reconstruction metrics before increasing model or map resolution. Record moving
  silhouette and diagonal evidence rather than judging one still frame.
- **HDR is washed out or clipped:** verify the actual window bits, selected color target, and stats
  HDR path. BT.2020/ST2084 must be advertised only for verified end-to-end high precision.
- **Normal/Host modes regress:** treat it as a surface-routing or lifecycle bug. Those paths must
  not depend on Client SBS runtime availability.

### Galaxy XR 4-Rooks live 4K HDR qualification, 2026-12-02

On the native driver, the four-tap model-input compute path uses 8×8 workgroups for SDR and
16×4 for HDR. It writes the same model-input format and uses the same full-resolution display
color. The 15 natural/crop cases passed offscreen geometry screening. Dense synthetic stripe
contrast still differs and produces larger depth errors. Section 15 records the accepted
trade-off and the full thin-line results.

A 122-second 3840×2160 ST2084 Client AI 3D switchback covered 60 Stats windows with the same
four-projection ZipDepth graph. At thermal status 3 and roughly 30 latched FPS, the median
window mean for `Decision read` was 6.88 ms for exact Compute and 1.20 ms for 4-Rooks. `Depth
result age` was 24.29 and 16.41 ms respectively. Renderer output remained about 30 FPS and
the wearer reported stable edges. No steady-window fault counter increased. The GPU timer
underreported both model passes, so use standalone completion timing for shader cost.
See [the ZipDepth handoff](zipdepth-client-perf-handoff.md#live-4k-hdr-result) for the full
switchback, offscreen results and test limits.

## 5. ZipDepth optimization follow-up, 2026-12-02

The reference is the four-projection model and 4-Rooks pipeline in `e9c26107`.
The completed on-head 4K HDR comparison for that commit measured decision read
at 6.88 → 1.20 ms and depth result age at 24.29 → 16.41 ms in matched thermal
and latch-rate windows. The wearer reported stable stereo edges.
See [the live qualification](#galaxy-xr-4-rooks-live-4k-hdr-qualification-2026-12-02).

The experiments below used Galaxy XR in isolated or offscreen runs unless
otherwise noted. Timing domains and raw log locations are in the linked sections.

| Experiment | Measured result | Disposition |
| --- | --- | --- |
| [GPU timing](#gpu-timing-in-the-real-client-sbs-renderer-2026-12-02) | At 4K HDR, sampled model-input time changed from 0.00092 to 0.627 ms and depth-profile time from 0.00151 to 0.263 ms. The matched-color measurement remained about 0.45 ms. | The fix uses flushed timestamps for compute and mixed stages and elapsed timing for raster. |
| [4-Rooks source ratios](#ratio-gated-4-rooks-on-additional-galaxy-xr-sizes-2026-12-02) and [upper-bound tests](#4-rooks-near-the-upper-ratio-boundary-2026-12-02) | Five additional PQ resolutions matched all 225 reuse decisions. At a ratio of 7.5, all 36 isolated lines responded and 44 reuse decisions matched. The 5040×2700 model-input draw fell from 15.01 to 1.61 ms. Peak local parallax error on that synthetic clip was 6.06 source pixels. | Eligibility uses ratios from 2 through 7.5 on both axes. Higher ratios use exact area sampling. |
| [LiteRT version and priority](#litert-version-and-priority-on-the-four-projection-models-2026-12-02) | At 672×384, LiteRT wall was 7.669 ms on 2.3.0 Low, 7.692 ms on 2.4.1 Normal and 10.623 ms on 2.4.1 Low. The 2.4.1 Normal profile had the same model kernel sum and longer transfers. | Keep 2.3.0 Low. |
| [Float16 interop](#packed-float16-gl-buffers-with-litert-241-2026-12-02) | Float16 input and output halved buffer size and matched depth on the natural fixture. Output-ready time moved from 8.282 to 8.252 ms. | Keep Float32 public I/O. |
| [Post-average HDR tone mapping](#moving-hdr-tone-mapping-after-the-four-tap-average-2026-12-02) and [PQ lookup](#r16f-pq-lookup-table-in-the-four-tap-shader-2026-12-02) | Post-average conversion changed paired GPU time by at most 0.013 ms and altered thin-line geometry. The LUT slowed the paired tests and changed six thin-clip inference decisions. | Keep analytic tone mapping per tap. |
| [RGB normalization before the stem](#move-rgb-normalization-out-of-the-zipdepth-stem-2026-12-02) | Prepacking saved 0.095 ms to output readiness before accounting for GPU packing cost. Tested device output differed from stock. | Keep normalization in the graph. |
| [Raw-depth write fusion](#fuse-the-raw-depth-texture-write-2026-12-02) | The best fusion saved 0.020–0.025 ms on valid fields and added 0.045–0.059 ms on invalid fields. | Keep the separate write pass. |
| [Warp-map fusion](#fuse-the-warp-map-seed-and-refinement-2026-12-02) | At 672×384, the 0.462 ms fragment pair beat the fastest 0.628 ms fused compute pass. | Keep the two fragment passes. |
| [576×320 ZipDepth](#optional-576320-zipdepth-grid-2026-12-02) | Output readiness improved from 8.246 to 6.917 ms. Depth edge F1 fell from 48.46% to 41.35% on the evaluated ground-truth edges. | Keep the current model grids. |
| [Pre-swap capture](#real-renderer-capture-order-with-a-headless-egl-consumer-2026-12-02) | At 90 FPS source cadence, decoded latch to adoption increased from 17.24 to 19.35 ms. Packed submissions fell from 75.99 to 74.08 FPS. The 60 FPS run rarely exercised the ordering change. | Keep post-swap capture. The worn-headset SceneCore A/B is pending. |
| [Alternate-frame capture](#alternate-frame-capture-with-the-real-renderer-2026-12-02) | At 60 FPS source cadence, GPU busy fell from about 62% to 31% and the peak-GPU sensor median fell from about 63–64 °C to 53 °C. Packed updates fell from 60 to 30 FPS. | Keep unrestricted capture. The worn-headset pacing and thermal A/B is pending. |

The headset was restored to `e9c26107` after the offscreen runs. The follow-up
passed all 1,498 JVM tests and assembled the Debug, minified Release and
instrumentation APKs. The build log is `optimization/final-zipdepth-check.log`.
The
[on-head switchback collector](#capture-timing-across-the-egl-swap-2026-12-02)
and both APKs are ready for a moving 4K HDR stream on the worn headset.

### Galaxy XR Compute timer audit, 2026-12-02

Adreno 740 driver `V@0821.0.6` exposes 53-bit elapsed and timestamp counters. A pbuffer
probe ran empty, pure compute and raster workloads. Medians exclude warmups and clock-disjoint
results. The pure-compute query results were the same through the 32-bit and 64-bit elapsed
entry points. Timestamp pairs alone also failed to account for the compute workload.

| Native pbuffer workload | `TIME_ELAPSED_EXT` | Timestamp pair | Submit through `glFinish` |
| --- | ---: | ---: | ---: |
| Empty | 0.00026 ms | 0.00143 ms | 0.277 ms |
| One compute dispatch | 0.00047 ms | 0.00146 ms | 0.458 ms |
| Four compute dispatches | 0.00109 ms | 0.00146 ms | 0.949 ms |
| Raster | 0.132 ms | 0.144 ms | 0.484 ms |

Submitting pending work before the end marker makes the timestamp include compute. An
unsubmitted four-dispatch prelude inflated a one-dispatch measurement from 0.177 to 0.821 ms.
Submitting at the start boundary too restored the timed dispatch to 0.176 ms. The four-dispatch
measurement with boundary submits was 0.660 ms. The empty submitted interval was 0.037 ms.
These are sampled stage intervals, including submission effects. The driver probe is specific
to this headset. [Khronos extension specification](https://registry.khronos.org/OpenGL/extensions/EXT/EXT_disjoint_timer_query.txt)

The Java timer and native bridge measured 0.173 ms for one dispatch and 0.652 ms for four on
the same device. The offscreen run also passed the exact and 4-Rooks GLES checks and three
bundled-model OpenCL checks. The previously installed APK and 11 persistent data file hashes
were verified after restoration. Sources, raw CSVs, and device logs are under
`optimization/gpu-query-audit/` in the build tree.

### GPU timing in the real Client SBS renderer, 2026-12-02

Run the same moving 4K Main10 HDR fixture at 60 FPS through the packaged
renderer stages and a real offscreen EGL window. Compare the installed
`e9c26107` timer with the candidate in control, candidate, candidate,
control order. Each leg keeps eight one-second windows after startup.

The first timestamp-only candidate recorded the matched-color copy at
0.010 ms while the elapsed-query control recorded 0.459 ms. That
pure raster draw can submit its fragment work after the timestamp
markers. Keep the elapsed query for matched color and the flushed
timestamp pairs for the compute and mixed stages. Repeat the switchback
with that routing. These results are medians of the retained window means
per arm, with 243 GPU samples per stage.

| Stage | Installed elapsed timing | Stage-specific timing |
| --- | ---: | ---: |
| Model input | 0.000920 ms | 0.627 ms |
| Matched color | 0.458 ms | 0.454 ms |
| Depth profile | 0.001507 ms | 0.263 ms |
| SBS compose | 1.168 ms | 1.621 ms |

Both arms submitted about 60 packed frames/s at thermal status 0.
These are renderer stage intervals into the offscreen sink. The APK
checks and raw logs for both switchbacks are under
`optimization/renderer-timer-qualification/` in the build tree. Teardown
restored the installed APK and verified 11 persistent data hashes.

### Moving HDR tone mapping after the four-tap average, 2026-12-02

The A/B changed only the 4-Rooks shader's conversion order. Control applies the existing HDR
conversion to each tap. The candidate applies the conversion once after averaging encoded PQ
values. A diagnostic variant omits HDR conversion entirely while keeping Main10 decode and
sampling. All cases ran on Galaxy XR offscreen, with 22 timed samples per clip.

| PQ fixture | Paired per-tap → post-average | Standalone per-tap / post-average / bypass |
| --- | ---: | ---: |
| 3840×2160 natural | 1.156 → 1.151 ms | 1.463 / 1.481 / 1.531 ms |
| 5120×2160 natural | 1.489 → 1.494 ms | 1.801 / 1.843 / 1.771 ms |
| 3840×2160 thin | 1.178 → 1.171 ms | — |
| 5120×2160 thin | 1.506 → 1.493 ms | — |

The timing change is within 0.013 ms in paired cases. The bypass fails to show a material
standalone advantage while sampling the same Main10 surface. Keep the per-tap conversion. On
the thin PQ clips, moving color conversion changed output codes by up to 74 and reached 1.52 px
worst temporal parallax RMS at 5K relative to shipped 4-Rooks. Reuse accept/reject and raw health
matched on all 96 paired frames. The original installed APK and 11 data hashes were verified
at teardown. Sources and logs are under `optimization/oes-rooks-pq/20261202-153546/` in the
build tree.

### R16F PQ lookup table in the four-tap shader, 2026-12-02

Replace only the four per-tap PQ EOTFs with a shared 1024×1 R16F texture.
Use bilinear interpolation between the PQ code centers and retain per-tap
tone mapping and the normal RGBA8 export. Compare with the shipped four-tap
shader on Galaxy XR with the same Main10 hardware decode.

| PQ fixture | Paired analytic → table median | Standalone analytic → table median |
| --- | ---: | ---: |
| 3840×2160 natural | 1.166 → 1.254 ms | 1.456 → 1.448 ms |
| 5120×2160 natural | 1.488 → 1.624 ms | 1.742 → 1.848 ms |
| 3840×2160 thin | 1.182 → 1.221 ms | — |
| 5120×2160 thin | 1.494 → 1.552 ms | — |

Natural clips differ by at most one RGB code, and all 46 reuse decisions
agree. The thin clips have three additional inferences each and a maximum
107-code difference. The table clamps lookup coordinates to the nominal
PQ interval. The reference EOTF continues above one, and the fixture's
bright saturated patch can produce out-of-range RGB during YCbCr conversion.
This is a likely contributor to the thin-clip discrepancy. The experiment
did not isolate its share from FP16 lookup and driver sampling. The slower
paired timing also occurs on both natural clips. Keep the analytic
per-tap path. Raw data and the test overlay are under `optimization/oes-pq-lut/`.
The probe verified the original APK and 11 persistent data hashes.

### Ratio-gated 4-Rooks on additional Galaxy XR sizes, 2026-12-02

This test used the initial ratio rule, which allowed direct full-frame compute when both
source-to-model ratios were in `[2, 8)`. The rule covers the space between allowed resolutions and does
not change texture ownership or the output format. The comparison below ran the new production
factory against exact Compute on the same hardware-decoded Main10 PQ frames. The natural and
lossless moving-line clips each used 24 frames with 22 timed samples.

| Source mode | Exact → 4-Rooks natural median | Worst natural depth / parallax RMSE | Natural pooled p99 local parallax | Worst thin-line temporal RMS |
| --- | ---: | ---: | ---: | ---: |
| 1920×1080 | 1.599 → 0.515 ms | 0.39% / 0.39% | 0.24 px | 0.50 px |
| 2560×1080 | 2.072 → 0.636 ms | 0.89% / 0.92% | 0.28 px | 0.63 px |
| 3840×1600 | 5.726 → 1.183 ms | 0.37% / 0.38% | 0.39 px | 0.74 px |
| 5120×1440 | 6.595 → 1.342 ms | 0.35% / 0.35% | 0.56 px | 0.92 px |
| 4480×2520 | 12.531 → 1.576 ms | 0.45% / 0.47% | 0.50 px | 1.04 px |

One 2560×1080 natural frame reached 1.75 source px at its within-frame p99, with 4,225 model
pixels above 1.5 source px. The frame's full-field RMS was 0.33 source px. In the 5120×1440
moving-line clip, one 3-source-pixel move registered above four model RGB codes for exact
only. Comparing against the preceding frame at all code differences shows 193 changed Rooks
pixels, with a maximum change of three codes. Compared with the line-free frame, 192 pixels
changed by over four codes, with a peak of 44. Axis coverage gives the line a contribution and
its movement can still yield a small quantized change. The other reported results use the
same four-code motion threshold.

All 225 replay accept/reject decisions matched across the ten cases and no field was invalid
or collapsed. The natural clips meet the pooled p99, mean and worst RMSE gates. The reported
motion and natural local peaks remain useful details for a future live wide-format comparison.
Sources and raw results are in `optimization/oes-rooks-ratio/20261202-153203/` and
`optimization/oes-rooks-line-response/20261202-153829/` in the build tree. Both runners
restored the prior APK and verified 11 persistent data file hashes.

### 4-Rooks near the upper ratio boundary, 2026-12-02

Qualcomm's hardware HEVC decoder exposes a cropped texture for 5374×3070.
Placing lines for nominal identity coordinates leaves them detectable, so
the second fixture places isolated one-pixel lines at the weakest positions
after applying the measured decoder crop. Both axes are just below 8
source texels per model texel. The exact area input responds by 13–15 RGB
codes on eight weak-phase lines. 4-Rooks responds by at most one code on
the same lines. Both arms accept the same 22 reuse decisions, and the
single-line measurement identifies the contrast loss. Two of the
successive frame changes exceed four codes on the exact path alone.

At 4K the phase-targeted clip responds to every tested one-pixel line.
The 5040×2880 fixture failed during MediaCodec decode in two attempts,
before the shader comparison. That fixture does not qualify the exact
7.5 endpoint on the device. Lower the compute eligibility ceiling to
7.5 on either axis. The pitch is then at most 1.875 texels, giving a
stronger contribution between adjacent bilinear taps. Ratios above the
ceiling use the exact area fragment filter. The new bound covers the
previously qualified sizes. On the same phase-targeted 5374×3070 clip,
the guarded fragment path matched the exact Compute reference on all 24
frames in RGB, depth, disparity and reuse. The 4K fixture still took
4-Rooks and reproduced its prior result. The high-ratio fragment draw
took 23.78 ms through GPU completion in isolation. Probe sources and logs
are under `optimization/oes-rooks-boundary/`.

Qualify the inclusive 7.5 endpoint on each axis separately with two
lossless Main10 PQ clips decoded by `c2.qti.hevc.decoder`. Both select
the 672×384 model. The 4992×2880 clip hits 7.5 vertically and the
5040×2700 clip hits it horizontally. The first run measured the
SurfaceTexture transforms. A second run placed eight vertical and eight
horizontal lines at weak bilinear phases using those transforms and
included one strong-phase control per axis. On both clips the horizontal
coordinates were unchanged. The vertical transform flipped the first
clip and flipped and cropped the second.

| Source | Exact Compute → 4-Rooks, median GPU completion | Mean depth / parallax RMSE, range normalized | Parallax RMSE, median / worst frame | Pooled p99 / peak parallax error | Minimum 4-Rooks line peak |
| --- | ---: | ---: | ---: | ---: | ---: |
| 4992×2880 | 14.38 → 1.59 ms | 2.36% / 2.34% | 0.61 / 1.59 source px | 2.31 / 4.62 source px | 5 RGB codes |
| 5040×2700 | 15.01 → 1.61 ms | 2.46% / 2.10% | 0.50 / 1.59 source px | 2.25 / 6.06 source px | 5 RGB codes |

All 18 isolated bright lines per clip exceeded four RGB codes against
the clear frame on both paths. The four-rook response at the limiting
7.5 ratio peaked at 5–6 codes on the weak-phase lines. Both paths
returned reuse for all 22 eligible comparisons per clip with matching
reasons. Across the 48 inferred geometry pairs neither path produced
an invalid or collapsed field. These fixtures qualify the line response
at the endpoint for the tested decoder transforms and contrast. They
also show that the local parallax error on these synthetic patterns can
reach several source pixels. Keep the 7.5 ceiling and exact area
fallback above it. Logs, phase positions, fixtures and build sources
are in `optimization/oes-rooks-cutoff-measured/20261202-165809/` and
its parent directory. The run restored the installed APK and verified
11 persistent app data hashes.

### Review constraints on further model and pipeline experiments

All three packaged four-projection graphs have `SUB → MUL → PAD → VALID CONV_2D` at the
stem. The zero padding is in normalized space. Folding both normalization terms into
weights and a single bias while leaving raw RGB padded with zero includes a mean offset
for the padded pixels. With the packaged stem weights, the largest absolute preactivation
offsets from that rewrite are 0.26945 on the left, 0.26992 on the top and 0.21394 at the
corner. A stem-fold experiment must preserve normalized zero padding and qualify any
changed accumulation order. The speed estimate still needs a profile of the current graph.

The current depth processor publishes an all-zero raw-depth texture when the field-level
validity check fails. Writing raw samples during min/max can remove the successful-frame
read, if a later GPU step still zeros the entire invalid texture before publication. Test
both usable and unusable fields when comparing a fused version.

The 4K live 4-Rooks comparison used a nominal 30 FPS source. The inferred-depth adoption
rate was below 30 FPS, so that capture does not establish a gain from a 30 Hz inference
cap. Thermal behavior of an explicit cap needs a sustained higher-cadence moving scene
and a matching uncapped control.

### Fuse the raw-depth texture write, 2026-12-02

Move the R32F write into either raw min/max or the raw histogram pass. After the field
resolver, keep the full texture zeroing contract for incomplete and collapsed fields.
Compare a direct clear that returns immediately for valid fields with an indirect clear
whose X group count is zero for valid fields. The indirect command comes from the GPU
field resolver and is published with the command barrier. [OpenGL ES 3.2 specification](https://registry.khronos.org/OpenGL/specs/es/3.2/es_spec_3.2.pdf#page=142)

All four candidates matched the existing depth texture over every pixel, the four profile
channels, and all defined state words in 240 paired field comparisons. The test covered the
three production grids, a reflected portrait grid, and a non-workgroup-aligned reflected grid.
Inputs included moving gradients, a signed zero, invalid and collapsed fields, an outlier in
cropped padding, and recovery. The raw input starts at a nonzero byte offset. Both paths output
all zero for the four invalid or collapsed cases in each sequence. All device runs finished at
thermal status 0 and restored the installed APK with 11 persistent hashes verified.

| Valid source grid | Stock wall median | Best candidate wall median | Stock GPU median | Best candidate GPU median |
| --- | ---: | ---: | ---: | ---: |
| 672×384 | 1.141 ms | 1.131 ms | 0.498 ms | 0.478 ms |
| 896×384 | 1.311 ms | 1.302 ms | 0.630 ms | 0.607 ms |
| 928×384 | 1.304 ms | 1.273 ms | 0.650 ms | 0.626 ms |
| 672×384, reflected portrait | 1.038 ms | 1.013 ms | 0.386 ms | 0.362 ms |

The best case combines the write with the histogram and uses an indirect invalid-field clear.
It saves 0.020–0.025 ms in measured GPU time on valid production-sized fields. On invalid fields
it adds 0.045–0.059 ms. The min/max fusion is slower on all three production grids. The measured
benefit does not justify adding the indirect command buffer to the renderer. Keep the existing
write pass. Wall timings and timestamp-ring timings were measured in separate, rotated batches
of 40 warmed samples each. Reproducible overlay, scripts and logs are under
`optimization/raw-depth-write-fusion/20261202-154607/` in the build tree.

### LiteRT version and priority on the four-projection models, 2026-12-02

Test the same three packaged models on Galaxy XR with LiteRT 2.3.0 and 2.4.1, each at
Low and Normal OpenCL priority. The APKs differ in the runtime libraries and priority
constant. All arms ran the same two gradient input slots, 20 warmups and 100 timed
invocations per shape. Run each arm twice, with the four arms in reverse order on the
second pass. Every run delegated the whole graph to OpenCL and finished at thermal
status 0. The table gives the median of the two run medians.

| Runtime and priority | 672×384 wall / output ready | 896×384 wall / output ready | 928×384 wall / output ready |
| --- | ---: | ---: | ---: |
| 2.3.0 Low | 7.669 / 8.267 ms | 9.775 / 10.401 ms | 10.172 / 10.805 ms |
| 2.3.0 Normal | 7.704 / 8.316 ms | 9.770 / 10.395 ms | 10.174 / 10.813 ms |
| 2.4.1 Low | 10.623 / 11.263 ms | 13.548 / 14.196 ms | 13.958 / 14.592 ms |
| 2.4.1 Normal | 7.692 / 8.302 ms | 9.793 / 10.424 ms | 10.222 / 10.849 ms |

Normal recovers the 37–39% wall-time regression of 2.4.1 Low and reaches roughly the
same latency as 2.3.0 Low. At 2.4.1 Low, GPU clock residency over each complete arm
was dominated by 421 MHz. Both 2.4.1 Normal arms stayed at 788 MHz. These are device-wide
counters that also include model initialization and gaps. Both 2.4.1 priorities produced
finite, nonnegative output with worst range-normalized RMSE against 2.3.0 Low across the
two gradient slots of 0.189%, 0.231% and 0.160% by shape. The 2.3.0 priorities matched
bit-for-bit. This run does not measure live contention, headset thermals or visible geometry.

The intrusive OpenCL profiler records one separate 672×384 invocation per arm after
a warmup. Its diagnostic hook dispatches twice. Compare the recorded event sums
independently of the unprofiled wall times above.

| Runtime and priority | Model kernel events / sum | Upload or bind | Download |
| --- | ---: | ---: | ---: |
| 2.3.0 Low | 108 / 6.066 ms | 0.697 ms | 0.393 ms |
| 2.4.1 Normal | 108 / 6.066 ms | 0.895 ms | 0.612 ms |
| 2.4.1 Low | 108 / 9.857 ms | 1.179 ms | 0.774 ms |

Both 2.3.0 Low and 2.4.1 Normal run six Winograd convolutions with the same
`conv_wave_memory` kernel family on this production graph. There is no 2 ms model
kernel advantage on this graph. The measured 2.4.1 Normal overhead is in the tensor
transfer events. Keep 2.3.0 Low for the measured workload. Using half precision for
public I/O would require a compatible tensor layout and complete output writes, as
well as a separate parity and latency qualification. The 672×384 public input slot is
about 3.10 MB and the output is about 1.03 MB. The download measurement covers the
output only. The runs restored the installed APK and verified 11 persistent file
hashes. Raw results are under `optimization/litert-current-stack/20261202-155102/`
and `optimization/litert-current-stack/20261202-155857-profile/` in the build tree.

### Fuse the warp-map seed and refinement, 2026-12-02

Compare both existing fragment programs with a compute tile that reconstructs the
same 1× seeds, including a halo and a half-precision round trip, in shared memory.
The candidate dispatch writes both refined eyes directly to the 2× warp map. Test
8×8, 16×4 and 32×2 groups. Core GLES 3.1 does not support the stock RG16F destination
for image stores. The RGBA16F fused destination is 3.94 MiB at 672×384 compared
with 2.95 MiB for the stock seed and refined textures combined.
[OpenGL ES 3.1 specification](https://registry.khronos.org/OpenGL/specs/es/3.1/es_spec_3.1.pdf#page=219)

| Model grid | Stock GPU median | Fastest fused GPU median | Peak difference over all test fields at 4K |
| --- | ---: | ---: | ---: |
| 672×384 | 0.462 ms | 0.628 ms | 0.276 source px |
| 896×384 | 0.510 ms | 0.826 ms | 0.257 source px |
| 928×384 | 0.539 ms | 0.868 ms | 0.248 source px |

The timings above are for the steeper sinusoidal test field, with 30 warmed
samples per variant on Galaxy XR. GPU cost increased on all five test fields at
all three sizes, including flat and other contractive inputs. Displacement
differences include the change from fragment sampling to explicit compute
interpolation. The two-pass fragment implementation remains the production path.
Probe source, generated shaders and raw timings are under `optimization/warp-map-fusion/`
in the build tree.

### Optional 576×320 ZipDepth grid, 2026-12-02

Export the original Base checkpoint at 576×320 with the same standard-op convex
tail, dense 24→32 projection, FP16 weight storage, 1024× global-context scaling
and four commuted decoder projections as the packaged 672×384 graph. The
candidate preserves the fixed Float32 I/O and uses 28.6% fewer depth pixels.
On the export fixture, the 320p Float32-weight TFLite graph matches the original
eager model at the same resolution to 0.000053% depth range-normalized RMSE. The
final FP16-weight graph has 0.083% CPU range-normalized RMSE against the eager
reference.

The Galaxy XR test used the installed 2.3.0 Low runtime and the same natural
source frame prepared at each input size. Each leg ran 20 warmups and 100
invocations. Both candidates delegated all graph operators, produced finite
nonnegative output and repeated their own depth output bit-for-bit. The
following values are medians of two leg medians at thermal status 0.

| Grid | LiteRT wall | Invoke to output ready |
| --- | ---: | ---: |
| 672×384 | 7.653 ms | 8.246 ms |
| 576×320 | 6.302 ms | 6.917 ms |

The smaller grid saves 1.33 ms (16.1%) to output readiness. These timings do
not include model-input sampling, conditioning, compose, swap or the display.
They cannot establish 90 or 120 Hz depth cadence.

Score the first six frames of each of eight ground-truth clips using the
repository's CPU footprint approximation and common source-aspect evaluation
raster. Average the clip-level scores. Ground-truth NRMSE rises from 14.85% to
15.16%, and edge F1 falls from 48.46% to 41.35% across the same five clips with
qualified edges. All five edge scores decline, including moving foreground
and driving scenes. This measures model depth and edges, with no matched
headset display or 320p V2 calibration. Keep the existing model selection.
The candidate, export and checks are in `optimization/zipdepth-320p/` in the
build tree. The installed APK and 11 persistent hashes were verified after
the offscreen run.

### Move RGB normalization out of the ZipDepth stem, 2026-12-02

Remove the graph's input subtraction and multiplication and feed the normalized
RGB tensor into its existing PAD. Retaining that PAD preserves zero in the
normalized space, including at the top and left borders. CPU output is
bit-identical for the natural frame and deterministic gradient.

On Galaxy XR with LiteRT 2.3.0 Low and the natural input, prepacking normalized
data saves 0.110 ms in LiteRT wall time and 0.095 ms to output readiness.
These are medians of two 100-invocation leg medians per input contract. The
measurement excludes the proposed per-frame normalization in the GL packer.
With the FP32-computed normalized tensor, the device's depth range-normalized
RMSE is 0.563% against stock even though both A/B arms repeat their own result
bit-for-bit. Five input rounding variants reduce the error to as little as
0.280% for the same frame, with none bit-identical. The changed boundary moves
normalization relative to the delegate's FP16 conversion and may change
operator fusion. Keep the model's existing normalization for this measured
gain. Probes and outputs are under `optimization/zipdepth-320p/` in the build
tree.

### Packed Float16 GL buffers with LiteRT 2.4.1, 2026-12-02

Add an output CAST to the packaged 672×384 graph. A second candidate also
adds an input CAST and takes packed Float16 RGB. Both use LiteRT 2.4.1 Normal,
automatic OpenCL storage, and real LiteRT-owned GL buffer requirements. The
Float16 input allocates 1,548,288 bytes at a six-byte pixel stride. The
Float16 output allocates 516,096 bytes at a two-byte pixel stride. Each is
half its corresponding Float32 size.

Both variants delegated the entire graph. Each benchmark used the same
natural image, 20 warmups, and 100 timed invocations per leg in ABBA order.
After prefill with NaN, both candidate runs returned finite, nonnegative
depth identical to the Float32 control for this input.

| GL buffer contract | Control → candidate wall | Control → candidate output ready |
| --- | ---: | ---: |
| Float16 output only | 7.680 → 7.692 ms | 8.264 → 8.297 ms |
| Float16 input and output | 7.687 → 7.635 ms | 8.282 → 8.252 ms |

An intrusive profile of the output-only variant shows download at 0.421 ms
versus 0.656 ms for the control. The output CAST fuses into the final
transpose-convolution and ReLU, leaving 108 model kernel events. The
isolated download improvement does not carry over to a material output-ready
improvement, even when both buffers are halved. The measurements exclude
renderer-side packing and depth consumption. Keep the packed Float32
renderer contract. The source overlays, reports, and raw outputs are under
`optimization/litert-half-output/` in the build tree. Restoring the installed
APK preserved the 11 checked data hashes.

### Capture timing across the EGL swap, 2026-12-02

The current renderer queues an adopted frame's next capture after the window
swap. Its `Depth result age` starts when the capture slot is acquired, so this
metric omits the wait for that slot to be acquired after the draw. Compare
decoded latch through depth adoption and retain the output-swap timing for
the preceding frame when evaluating a pre-swap capture.

A debug switchback APK is built under `optimization/capture-swap-timing/`.
On a 4K HDR stream it alternates 15 Stats windows per leg in post, pre, pre,
post order. The pre arm tries capture after composing the matched stereo pair.
It keeps the existing post-swap continuation during presentation proofs and
as a fallback when early capture cannot proceed. Both arms record actual
admission, queue delay, capture wall time, EGL swap duration and failures,
decoded-latch-to-adoption delay, and the existing depth and output counters.
Ignore the first window in each leg and require successful early captures
in both pre legs before comparing them. Steady GL submissions measure
producer pacing. They do not observe SceneCore display times.

The APK has only been built. Running it requires the same moving headset
stream across all four legs. Thermal cadence is a separate comparison. Use
a moving source above 30 FPS, measure uncapped adoption above the proposed
cap, and compare the rate, depth age and thermals after each arm reaches
sustained operation. The existing 30 FPS capture cannot establish a cap
benefit.

The on-head collector is under `optimization/live-review/collect-switchback.py` in the
build tree. It supports both the swap and cadence probes, records renderer windows
and timestamped HAL temperatures, and checks that all four legs were captured.
The parser was checked with complete and truncated fixture logs. A read-only smoke
check confirmed access to HAL temperature and KGSL counters on Galaxy XR.

### Real renderer capture order with a headless EGL consumer, 2026-12-02

Run the normal Client SBS renderer, hardware Main10 PQ decode, four-rook
preprocessing, Near-Reuse arbitration, LiteRT, matched-color capture,
depth conditioning, warp-map solve, and packed HDR compose. A 7680×2160
ImageReader consumes the real EGL window buffers offscreen. The standard
two-draw presentation proof completed on that window. The sink drains
buffers as they arrive. Timing ends at the offscreen window handoff.

Feed the same moving 4K clip at 60 and 90 source frames/s. For each rate,
compare post, pre, pre, post with eight one-second Stats samples per leg.
Discard the first two samples in each leg. At 60 FPS the renderer adopted
and submitted about 60 frames/s in both arms. There was one eligible early
capture and zero deferred captures in the retained windows, so the arms
exercised essentially the same scheduling at that rate.

At 90 FPS there were 804 actual deferred captures in the control and
894 actual early captures in the candidate, with no change in the roughly
90 FPS latch rate. The table gives medians of the retained window means.

| 90 FPS source | Post-swap capture | Pre-swap capture |
| --- | ---: | ---: |
| Decoded latch to depth adoption | 17.24 ms | 19.35 ms |
| Captured slot to depth adoption | 11.67 ms | 12.78 ms |
| Near-Reuse decision read | 0.673 ms | 1.785 ms |
| LiteRT wall | 8.399 ms | 8.389 ms |
| Compose return through EGL swap return | 0.640 ms | 1.680 ms |
| EGL swap call | 0.574 ms | 0.611 ms |
| Packed output submissions | 75.99 FPS | 74.08 FPS |

The post-swap queue interval was 0.722 ms, including the swap itself.
Early capture moved work onto the previous frame's submit path and the
decision read waited longer. Both pre legs had higher latch-to-adoption
latency and lower output rates than both post legs. Thermal status stayed
at 0 and the retained windows had zero failed swaps, flat frames, busy
color slots, invalid depth, and collapsed depth. Keep the post-swap
continuation for this measured workload. A paced SceneCore consumer and
an on-head thermal state may change the timing and still need live
qualification. The probe, decoded fixture provenance, APKs and raw
reports are under `optimization/capture-swap-offscreen/`. Teardown restored
the installed APK and verified 11 persistent app data hashes.

### 60 versus 30 Hz offscreen inference cadence, 2026-12-02

Loop the same hardware-decoded 3840×2160 Main10 PQ clip without restarting
the decoder and release it at 60 source frames/s in both arms. Run the
shipped 4-Rooks preprocessing on every decoded frame. The 60 Hz arm runs
ZipDepth, raw-depth conditioning and disparity on each frame. The 30 Hz arm
runs those same stages on every second frame. Both use the installed
672×384 four-projection graph and LiteRT 2.3.0 Low. The probe runs off-head
with a bounded partial wake lock, without Near-Reuse arbitration, matched-color
copy, warp/compose, a window swap, or SceneCore presentation.

Use four 60-second legs in 60, 30, 30, 60 order. GPU busy is the median
of the device-wide KGSL readings collected after the first 15 seconds of
each leg. GPU temperature is the maximum of the GPU sensors at each
sample. Temperatures in the table are the median of the last five HAL
samples per leg. LiteRT wall is the per-inference mean over the whole leg.

| Leg | Decode / infer rate | GPU busy median | LiteRT wall | AP / GPU tail temperature |
| --- | ---: | ---: | ---: | ---: |
| 1, 60 Hz | 60.05 / 60.05 Hz | 49.25% | 8.194 ms | 46.2 / 54.8 °C |
| 2, 30 Hz | 60.05 / 30.03 Hz | 26.20% | 7.909 ms | 43.2 / 48.7 °C |
| 3, 30 Hz | 60.05 / 30.03 Hz | 26.20% | 7.915 ms | 42.8 / 48.7 °C |
| 4, 60 Hz | 60.05 / 60.05 Hz | 49.23% | 8.161 ms | 48.5 / 56.8 °C |

All 14,448 measured frames latched within one source interval of their
scheduled release. The depth checks found zero invalid or collapsed
fields. Android thermal status was 0 in every sampled window and the
measured GPU clock residency remained at 788 MHz during the steady
portions. The lower cadence reduced device-wide GPU load without lowering
the offscreen decode rate, and the AP cooled through the two middle legs.
The sustained on-head thermal and stereo cadence trade-off remains open.

A separate live test APK was built with four 90-second legs and a
capture-admission switchback for moving 4K HDR above 48 latched FPS. In
the alternate-frame arms the decoder still drains each source frame.
Current geometry, presentation proofs and stale-flat recovery retain
their normal checks. The APK was built for future live measurement.
Sources, raw reports and both APKs are under `optimization/thermal-cadence/`
in the build tree. The offscreen runner verified the installed APK and
11 persistent app data hashes.

### Alternate-frame capture with the real renderer, 2026-12-02

Repeat the cadence comparison using the real 4K HDR Client SBS renderer
and the same 7680×2160 offscreen window. Feed a moving 60 FPS hardware-decoded
Main10 source and run unrestricted, alternate, alternate, unrestricted
for four 60-second legs. The alternate arm defers capture of the first
source frame after a successful capture when the current stereo geometry
is ready. This leaves decoder draining active while reducing the rate of
model input, color capture, depth, warp and packed output together.

The table summarizes the steady windows starting 15 seconds into each arm.
The last five HAL samples supply the temperature medians.

| Leg | Decoded latch / packed submission | KGSL busy median | Tail AP / peak-GPU sensor |
| --- | ---: | ---: | ---: |
| Unrestricted 1 | 60.00 / 60.00 FPS | 61.72% | 53.4 / 63.2 °C |
| Alternate 1 | 60.00 / 30.00 FPS | 30.92% | 48.0 / 53.1 °C |
| Alternate 2 | 60.00 / 30.00 FPS | 30.94% | 46.9 / 53.1 °C |
| Unrestricted 2 | 60.00 / 60.00 FPS | 61.70% | 54.0 / 63.6 °C |

The alternate arm halves the packed update rate along with inference
and GPU busy. Captured-slot-to-adoption latency remained about 11 ms
in both arms. Measured thermal status stayed at 0 and the steady
GPU residency was at 788 MHz. The renderer reported no flat or invalid
output during the steady windows. The sink acquired 10,997 buffers across
the full run, including startup. These results quantify the
moving-content cadence cost of a cap. Keep unrestricted production
admission pending the on-head comparison of pacing and thermals.
The harness, sensor samples and logs are under
`optimization/thermal-cadence-renderer/`. The run restored the installed APK
and verified 11 persistent app data hashes.

### Split the convex mask and cache OpenCL programs, 2026-12-02

Use the four-projection graphs as controls. Compare four independent nine-output
mask projections, channel `SUM` in place of the all-ones convolution, the five folded
batch-normalization pairs, and all three changes together. Run two 50-invocation
legs per graph and bucket after 12 warmups, with reversed arm order in the second
leg. The Galaxy XR measured thermal status 0. These are medians of the two
natural-input leg medians.

| Grid | Stock LiteRT wall | Split-mask LiteRT wall | Stock output ready | Split-mask output ready |
| --- | ---: | ---: | ---: | ---: |
| 672×384 | 7.642 ms | 7.337 ms | 8.268 ms | 7.928 ms |
| 896×384 | 9.724 ms | 9.272 ms | 10.332 ms | 9.904 ms |
| 928×384 | 10.155 ms | 9.623 ms | 10.803 ms | 10.226 ms |

All variants fully delegated. After refilling the GL depth buffer with NaNs, the
split-mask graph reproduced every stock depth pixel in all six natural and
edge-fixture pairs. The other two individual rewrites produced little timing
change. The combined rewrite changed device depth by 0.70–0.90% range-normalized
RMSE across those pairs, despite its CPU error staying below `5.6e-7` on the
deterministic validation inputs. The packaged graphs use the split-mask rewrite.

ML Drift wrote a separate program cache for each bucket. The final APK delegated
all 165 nodes per graph to one OpenCL partition. Native initialization took
2.01–2.08 s on fresh caches and 109–148 ms with warm caches in a new process.
Replacing the 672×384 program cache with invalid bytes forced a 1.98 s rebuild
for that bucket. Its next initialization took 110 ms. Both output slots at every
shape matched their cold-run depth buffers byte for byte in each run. These
timings measure native initialization and exclude model staging.

### Direct FP16 input and output probe, 2026-12-02

Use the 672×384 four-projection graph and match the direct-bound arms against both
production automatic storage and packed I/O with forced buffer storage. Test the
input by tensor-name prefix, then both input and output. The buffer layout checks
confirmed eight bytes per direct-bound pixel, and a fresh NaN refill verified
that both arms wrote every depth pixel on the natural fixture.

| Storage and GL I/O | Median LiteRT wall | Median output ready |
| --- | ---: | ---: |
| Automatic, packed Float32 | 7.661 ms | 8.268 ms |
| Forced buffer, packed Float32 | 9.952 ms | 10.555 ms |
| Forced buffer, direct FP16 input | 9.863 ms | 10.490 ms |
| Forced buffer, direct FP16 input and output | 9.837 ms | 10.481 ms |

The forced-buffer arms produced the same depth as each other, with 0.668%
range-normalized RMSE against the automatic-storage control. A second comparison
forced buffer storage only for the selected boundary tensors. Against its
8.281 ms packed control, direct input reached output readiness in 8.168 ms and
direct input plus output reached it in 8.180 ms. Both matched the control's
depth byte for byte. Production uses packed Float32 GL I/O with automatic
internal storage.

### Thermal cadence and GL validation review

Reuse already presents the current matched color through the cached warp for
every frame the content classifier accepts, at every thermal status. Limiting
the same decision to alternating frames during severe thermal conditions would
remove eligible reuse from the current policy. Additional inference savings on
moving content require newly qualifying which currently rejected frames can use
the old warp. The existing GL checks detect dispatch errors and cross-context
fence failures before inference consumes the input or stereo consumes the output.

The probe inputs, scripts, snapshots and logs are under
`optimization/zipdepth-pass2/` in the build tree.

## ZipDepth-XR student qualification

The frozen split-mask ZipDepth Base graphs are the control for the student
experiments. Keep the three static Float32 NHWC/BHWC tensor contracts and use
the installed LiteRT 2.3.0 Low runtime. Export the two student tiers with
`tools/export-zipdepth-xr.py`. Its source and converter environments are pinned
by `tools/zipdepth-xr-export-requirements.txt` and
`tools/zipdepth-xr-converter-requirements.txt`. The exporter checks the upstream
architecture source against its pinned digest, simplifies the static ONNX
shapes, checks Float32 and FP16-weight LiteRT parity, and emits an export report
for each graph. Its output stays under `build/zipdepth-xr`.

### Galaxy XR latency before distillation

Run `tools/benchmark-zipdepth-xr.py` with the installed debug client and the
matching debug instrumentation APK. The ABCCBA sequence uses 12 warmups and 50
samples per leg. It captures a separate diagnostic profile per tier and width.
The results below are medians of the two unprofiled leg medians at thermal
status 0. The runner verified the installed APK and 11 persistent file hashes.

| Grid | ZipDepth Base wall / output ready | `xr_fast` wall / output ready | `xr_balanced` wall / output ready |
| --- | ---: | ---: | ---: |
| 672×384 | 7.323 / 7.965 ms | 4.426 / 5.036 ms | 5.323 / 5.964 ms |
| 896×384 | 9.333 / 9.976 ms | 5.164 / 5.791 ms | 6.438 / 7.071 ms |
| 928×384 | 9.593 / 10.231 ms | 5.362 / 5.992 ms | 6.626 / 7.268 ms |

Each tier passed the delegation and latency gates at all three widths. Both
tiers ran four Stage-3 Winograd convolutions in every profile. The
`xr_fast` convex tail's two scalar layout changes totaled 28–33 µs. The six
exports' largest CPU FP16 range-normalized RMSE was `1.20e-4` against eager
Float32 on the natural, random and thin-line fixtures. Select `xr_fast` for
distillation. These timings used deterministic untrained weights and qualify
the architecture's isolated latency.

The untrained `xr_fast` graphs also passed the Galaxy XR FP16 snapshot check
on the natural and thin-line fixtures. All six GL outputs were finite,
nonnegative, and usable by V2 after the NaN refill. Mean range-normalized
RMSE against CPU LiteRT was 0.154%. The worst snapshot was 0.188%.

### Research distillation and holdout

`tools/index-zipdepth-xr-data.py` verifies all 192 reference frames and
hashes their decoded RGB, including the original content rectangle when the
benchmark added lossless padding. It checks the training archive paths,
encoded file hashes, and decoded pixels against those fingerprints. The
trainer requires this audit before using the index.

The initial file-hash index admitted the original RGB of 48 benchmark
frames from TartanAir ArchVizTinyHouseDay. The two prepared clips used
black padding, so their encoded file hashes differed from the archive
members. Decoding and removing the recorded padding gave identical RGB
for all 24 frames in each of `tartanair_house_easy` and
`tartanair_house_motion`. The first run was stopped after saving step
18,500. Its checkpoints and scores are retained as diagnostics. The
corrected run starts from the original teacher weights and substitutes the
separate TartanAir Office environment for ArchVizTinyHouseDay.

The corrected index, SHA-256
`59a67b0da5b8eddb4fdee06afa68c4a183348804086b74df3707b8059b23d0d0`,
contains 118,273 COCO photographs, 6,335 TartanAir Office frames,
and 4,096 desktop-overlay variants. The audit found zero matches
across 336 distinct RGB fingerprints of the 192 holdout frames.
The fresh `xr_fast` run uses 32,176 batches of four, with 32 initial
feature-alignment steps before its ordinary training schedule.

Use `tools/train-zipdepth-xr.py` with the pinned original ZipDepth Base and Depth
Anything V2 Large checkpoints in the research workflow. The dependency
versions are in `tools/zipdepth-xr-training-requirements.txt`. On Windows with
Triton installed into a separate target directory, set `CC` to the bundled
TinyCC binary in `triton/runtime/tcc/tcc.exe` and set
`TORCHINDUCTOR_COMPILE_THREADS=1` to avoid the Linux-only subprocess
pipe arguments in the Inductor worker pool. The trainer records its run
configuration and writes atomic resumable checkpoints plus portable unfused
student weights. Resuming after an interruption between the two writes
recovers the missing portable weights from the verified checkpoint.

`tools/evaluate-zipdepth-xr.py` scores the exported weights through CPU
LiteRT. The input and scoring helpers live in `tools/zipdepth_xr_inputs.py`
and `tools/zipdepth_xr_scoring.py`. For the shared metrics, keep Apollo-3D
beside the Android checkout or set `APOLLO_SBSBENCH_DIR` to its
`tools/sbsbench` directory. Generate a passing stock `quality.json` for
each input filter, then pass it to the candidate as `--reference-score`
and choose a separate output directory. Regenerate the stock report when
the scoring sources or runtime change. The evaluator checks the holdout,
the filter and the stock graph hashes against the production manifest.
Each graph hash identifies the bytes passed to CPU LiteRT.

For V2 calibration, supply `--host-predictions` and omit `--routed-only`.
The evaluator verifies all 192 host filenames, sizes and SHA-256 hashes
against the stock calibration and repeats the check for each fixed width.
Every client and host depth frame must be usable at both the shipped and
fitted floors.

For the final checkpoint, run `tools/benchmark-zipdepth-xr.py`
with `--case natural` for the stock/candidate switchback and OpenCL profile.
Run it again with `--case thin_lines --smoke` for the synthetic stress input.
Use the instrumentation APK as `--test-apk`. The tool finds the SDK's
`aapt` beside platform-tools or accepts `--aapt` to check the package and
runner before installation. Qualification requires two natural measurements
per graph and one thin-line measurement per candidate at each width.
Each measurement needs at least 12 warmups and 50 timed runs, with thermal
status zero at both ends. Keep the original natural inputs for `--fixtures`.
Pass both run directories to `tools/verify-zipdepth-xr-device.py --qualify`.
The verifier binds each fresh NaN-prefilled GL write to its benchmark leg and
compares it with CPU LiteRT on the exact archived input. The qualification
also checks raw V2 validity, one OpenCL partition, four Winograd convolutions,
and the tier's wall-time ceiling at every width. The candidate APK builder
requires this report for the same three graph hashes on the installed baseline APK.

The shipped control passed the aspect-routed holdout with 192/192 polarity,
16.265% affine NRMSE, 43.495% qualified Edge F1, 82.449% Spearman, and
86.082% ordinal accuracy. All 192 raw observations at each fixed bucket
were usable in the adaptive V2 audit. A fresh static fit against
`host_hybrid_fused` returned 0.04917747, 0.05132283, and 0.05058124 at
672, 896, and 928 pixels. Those scores and fits use the historical 3×3
filter for comparability with the documented benchmarks.

The aspect-routed holdout source-to-model ratios are 1.13–1.70 per axis.
They use the fragment sampler during live SDR playback. The scorer's
`--input-filter fragment-sdr` simulates the fragment area weights and
RGBA8 quantization. With the shipped control, it produced 192/192 polarity,
16.158% affine NRMSE, 43.669% qualified Edge F1, 82.702% Spearman, and
86.215% ordinal accuracy. The historical 3×3 comparison and the
fragment-filter check use the same 192 frames and graph identities.

Two exports of the step-1,000 alignment checkpoint yielded identical
SHA-256 hashes across all three static ONNX, FP32 TFLite, and FP16-weight
TFLite outputs. The same checkpoint passed isolated Galaxy XR latency
and full delegation. Its six NaN-refilled FP16 output snapshots were
complete and V2-usable, with 3.549% mean range NRMSE against CPU LiteRT.
These snapshots exceed the 0.50% fidelity gate. At 896×384 on the natural
fixture, OpenCL FP32 matched CPU LiteRT within 0.000194% range NRMSE. The
intermediate-output diagnostic showed divergence before the Stage-3
global-context reduction. This checkpoint was saved during initial
alignment.

At step 7,000, the unscaled export reached 0.661% mean device FP16 range
NRMSE. Exporting the same weights with `--fp16-activation-gain 8` brought
the mean to 0.352% and all six snapshots below 0.40%. The gain raises
feature magnitudes before FP16 computation, preserves the attention
logits, and restores the original depth units at the output. Both
exports used complete single-partition delegation. With the gain, the
natural-fixture wall times were 4.406, 5.173, and 5.354 ms at the three
widths. Use the final checkpoint for ground-truth scoring and device
qualification.

The step-12,000 export with the same gain reached 0.219% mean device FP16
range NRMSE. All six verified natural and thin-line snapshots passed raw
V2 completeness and collapse checks. On the natural fixture, LiteRT wall
was 4.399, 5.206, and 5.358 ms at 672, 896, and 928 pixels. All 159 nodes
delegated in one OpenCL partition in every leg. The runner archived the
exact Float32 RGB input hashes and checked the original APK and all
11 persistent file hashes after each run.

On the corrected training run, the step-11,000 export with gain 8 passed
CPU FP32 and FP16 parity at all widths. On Galaxy XR it measured 4.389,
5.214, and 5.377 ms LiteRT wall, with all 159 nodes delegated in one
OpenCL partition and four Winograd convolutions per width. All nine
NaN-prefilled output snapshots were finite, nonnegative, and V2-usable.
Mean device range NRMSE against CPU LiteRT was 0.182%. The three graphs
formed a 4,073,183-byte diagnostic archive, 64.3% smaller than the
11,419,417-byte shipped archive. The headset checks verified the installed
APK and 11 persistent files. The 192-frame quality evaluation uses the
final checkpoint.

The corrected `xr_fast` run finished at step 32,176. Its three final
FP16-weight exports passed CPU parity, with mean range NRMSE of 0.0138%,
0.0205%, and 0.0226% at 672, 896, and 928 pixels. On the pinned 192-frame
holdout, the routed model passed polarity on 176 frames and had 23.984%
affine NRMSE, 5.414% qualified Edge F1, 56.704% Spearman, and 73.060%
ordinal accuracy. This missed all five quality gates. The Edge F1 miss
exceeded the one-point threshold for training `xr_balanced`. The final
fast exports and score are in `build/zipdepth-xr/qualified-train-fast-disjoint-20261203/`.

A CPU replay of the first three balanced training batches found a raw
depth MAE of 4.125–4.817 when the warm-started BatchNorm layers used batch
statistics. The same weights gave 0.033–0.038 with running statistics.
Keeping only the decoder BatchNorm layers on running statistics gave
0.034–0.043 while the encoder still used batch statistics. This isolates
the initial raw-scale jump to the decoder normalization. The live balanced
run uses its original schedule. See
`build/zipdepth-xr/quality-diagnostic/warm-start-normalization.json`.

The step-12,000 diagnostic from the first run missed the quality gates
with 161/192 polarity, 26.584% affine NRMSE, 0.050% qualified Edge F1,
43.973% Spearman, and 67.231% ordinal accuracy. The saved depth maps show
strong top-to-bottom variation and weak foreground boundaries. A four-image
CPU probe reproduced the behavior in the unfused PyTorch checkpoint in
both evaluation and training mode. The first run's overlap invalidates
these scores for qualification or tier selection.

On four COCO probes, the Base feature path reproduced its ordinary depth
output exactly. The Depth Anything V2 Large training path matched upstream
`infer_image` within `1.21e-6` range NRMSE. At step 16,500, the student's
99th-percentile depth gradient, normalized by its depth standard deviation,
was 0.043–0.062 across those probes. The Large teacher measured 0.144–0.758
on the same inputs. The stronger variation was present in the teacher
supervision.

In a separate 24-step CPU pilot, training on upright images and paired
180-degree rotations improved rotation agreement on 16 COCO probes.
Teacher edge-gradient correlation fell from 0.264 in the upright-only
arm to 0.222 in the rotation arm. The primary run kept its original
distillation recipe. The tier decision uses the final holdout report.

The balanced warm start matched the selected Base features through Stage
2. Its Stage-3 attention and context output correlated at about −0.11
with the teacher in a four-image probe. Stage 4's two-block output RMS
was about 59× the selected teacher features. Substituting only the
teacher's Stage-4 cross-scale features raised the warm decoder's depth
correlation from −0.09 to 0.67. The probe used COCO images outside the
ground-truth holdout.

A 32-step CPU alignment pass trained the late encoder against projected
Base features with batch statistics fixed. On the same four probes, the
Stage-4 SPP output correlation rose from 0.10 to 0.82, and its RMS came
within 1% of the teacher. Depth correlation improved modestly and still
requires full distillation. The trainer exposes the initialization as
`--feature-alignment-steps`. A smoke run used the actual indexed input
pipeline at all three widths and completed with its hooks removed and
gradient flags restored. This initialization is prepared for the balanced
fallback if the final fast-tier Edge F1 is below 41.0%.

The same optional initialization fits the existing 1×1 feature adapters
from three aspect-bucket calibration inputs with ridge regression. On four
separate COCO probes, the fitted adapters' mean spatial cosine ranged from
0.436 at Stage 3 to 0.995 at Stage 2. The adapters are used for training and
do not enter the export.

### Frozen-Base upsampling and matched-view ablations

For the frozen-Base control, keep the original encoder, decoder, and half-resolution
depth head fixed. Initialize the four convex mask projections from the corresponding
Base mask lanes and fit only the new tail for 500 batches of four on the corrected
training index. Both tails share the same coarse field. On the same 192-frame
holdout, the eager Base control scored 43.471% Edge F1 and the fitted four-neighbor
tail scored 38.422%. Equal-count F1 fell from 48.527% to 41.995%. Affine NRMSE was
16.266% and 16.298%, with 192/192 polarity for each. This is a 5.049-point empirical
drop. The optimistic recall ceilings on stock coarse depth were 55.890% for four
neighbors and 67.930% for nine. Those ceilings are per-pixel reach bounds at fixed
positive alignment and do not represent a fitted mask or an F1 score.

The untrained nine-neighbor graphs retained four Winograd convolutions and full
single-partition OpenCL delegation. Paired Galaxy XR LiteRT wall medians were:

| Width | Shipped Base | `xr_fast` K=9 | `xr_balanced` K=9 |
| --- | ---: | ---: | ---: |
| 672 | 7.271 ms | 5.067 ms | 6.036 ms |
| 896 | 9.292 ms | 6.121 ms | 7.400 ms |
| 928 | 9.580 ms | 6.380 ms | 7.740 ms |

Both K=9 tiers were faster than stock and exceeded their original XR latency
ceilings at all widths. This is an architecture timing result. The benchmark
verified the installed APK and all 11 persistent app-data files. See
`build/zipdepth-xr/zdxr-20261203-220312/`.

The A1–A5 experiments each use 4,000 batches of 16 with the same seed and
aspect sequence. The Large teacher uses microbatches of four while the student
keeps the full batch for normalization. The original balanced run has a separate
checkpoint and remains paused. The score-based arm selection checks the number of
quality gates met, then Edge F1 and NRMSE. Its benchmark scores compare research
arms. Independent confirmation is still needed for a selected winner.

### Offscreen renderer control

A six-second control run at each decode rate verified the 7680×2160 HDR
output, full 672×384 OpenCL delegation, and headset telemetry sampling on
the shipped APK at thermal status 0. LiteRT wall and captured-slot-to-adoption
medians were 8.040 and 11.301 ms at 60 FPS, and 8.051 and 11.601 ms at
90 FPS. The tests verified 11 persistent file hashes. See
`build/zipdepth-xr/renderer/20261203-150944/` for the raw logs and samples.

The shipped APK then completed one 60-second leg at each decode rate.
The 90 FPS leg started after the 60 FPS leg. Medians use one-second
windows after the first 15 seconds of each leg.

| HDR source rate | LiteRT wall | Captured slot to depth adoption | Packed output | KGSL busy | Peak AP / GPU |
| --- | ---: | ---: | ---: | ---: | ---: |
| 60 FPS | 7.970 ms | 10.860 ms | 60.00 FPS | 59.55% | 47.7 / 58.2 °C |
| 90 FPS | 8.027 ms | 11.301 ms | 79.00 FPS | 79.06% | 56.9 / 69.7 °C |

Both legs reported thermal status 0 and zero busy color slots, flat
outputs, invalid raw depth, collapsed fields, or invalid Near-Reuse
decisions in the measured windows. The installed APK and 11 persistent
file hashes matched after teardown. See `build/zipdepth-xr/renderer/20261203-153126/`.
The final ABBA measurement will use a matched stock/candidate APK pair
from the same isolated checkout to hold the native build fixed. Its
`switchback.json` records the four legs at each source rate, both paired
depth-age deltas, full-leg peak temperatures and fault counts, and the
verified APK and app-data restoration. The clock-residency and cadence
comparisons use the steady-state windows after the first 15 seconds.

The live comparison uses a separate pair from that checkout with telemetry
logged at the stream performance callback. It records depth readiness,
captured-slot age, Near-Reuse and host repeats, geometry faults, measured
stream format, and the selected graph without requiring changes to the
Stats preference. The stock telemetry APK built successfully. The
collector's offline check retained a geometry fault and detected a gap
in coverage. Worn headset testing will use matching scenes in all four
legs and record the wearer's observations separately from telemetry.
The local test loop is
`build/zipdepth-xr/renderer/worn-fixture-pq/client-sbs-4k60-pq.mp4`.
It contains moving foreground silhouettes, fine text and line contrasts,
and a repeated still section for Near-Reuse. `fixture.json` records the
4K60 Main10 PQ stream properties and decoded frame hashes. The sampled
motion frames differ and the sampled still frames match exactly.
Use `build/zipdepth-xr/renderer/capture-live.py --switchback` with the
matched live APK pair. The runner records the four legs in stock, candidate,
candidate, stock order and waits for the stream to end before changing the
client. It saves the installed APK before the first leg and verifies the
restored APK and app-data hashes after the last leg or a capture failure.

Device profile logs, per-frame fixtures, export reports and training
checkpoints are under `build/zipdepth-xr`. Promotion still requires the
ground-truth, device FP16 completeness, V2 calibration, and sustained live
Galaxy XR gates in the [architecture handoff](zipdepth-xr-model-handoff.md).
