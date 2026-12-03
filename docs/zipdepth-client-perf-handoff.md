# ZipDepth Client Performance Optimization — Implementation Handoff

This is a historical work log for the experiments through the 4-Rooks live qualification.
The live contracts are in [Android XR SBS](android-xr-sbs.md). Later measurements on the
shipped four-projection stack are in [Client SBS evaluation](client-sbs-evaluation.md#galaxy-xr-4-rooks-live-4k-hdr-qualification-2026-12-02).

### Post-qualification review

- [GPU stage timing on Galaxy XR](client-sbs-evaluation.md#gpu-timing-in-the-real-client-sbs-renderer-2026-12-02) and [4-Rooks ratio qualification](client-sbs-evaluation.md#ratio-gated-4-rooks-on-additional-galaxy-xr-sizes-2026-12-02), including the [upper-bound tests](client-sbs-evaluation.md#4-rooks-near-the-upper-ratio-boundary-2026-12-02).
- [LiteRT version and priority](client-sbs-evaluation.md#litert-version-and-priority-on-the-four-projection-models-2026-12-02), [Float16 interop](client-sbs-evaluation.md#packed-float16-gl-buffers-with-litert-241-2026-12-02), [post-average tone mapping](client-sbs-evaluation.md#moving-hdr-tone-mapping-after-the-four-tap-average-2026-12-02), and [PQ lookup](client-sbs-evaluation.md#r16f-pq-lookup-table-in-the-four-tap-shader-2026-12-02).
- [Stem normalization](client-sbs-evaluation.md#move-rgb-normalization-out-of-the-zipdepth-stem-2026-12-02), [raw-depth write fusion](client-sbs-evaluation.md#fuse-the-raw-depth-texture-write-2026-12-02), [warp-map fusion](client-sbs-evaluation.md#fuse-the-warp-map-seed-and-refinement-2026-12-02), and the [smaller model grid](client-sbs-evaluation.md#optional-576320-zipdepth-grid-2026-12-02).
- [Pre-swap capture](client-sbs-evaluation.md#real-renderer-capture-order-with-a-headless-egl-consumer-2026-12-02) and [alternate-frame capture](client-sbs-evaluation.md#alternate-frame-capture-with-the-real-renderer-2026-12-02) have offscreen results. A paced SceneCore stream on the worn headset is still pending for both.

## 1. Contract Ownership & Safety Guardrails

Before modifying any model tooling, shader, JNI bridge, or renderer class, read and preserve the single-source owners:

- **Architecture, surface routing, fence ownership, and geometry contracts:** [docs/android-xr-sbs.md](android-xr-sbs.md)
- **Model identities, SHA-256 pins, and per-graph calibration priors:** `app/src/main/java/com/limelight/utils/ClientSbsModelManifest.java` and [tools/model-sources/README.md](../tools/model-sources/README.md)
- **Coordinate/near-reuse policy owners:** `ClientSbsV2CoordinateContract.java` and `ClientSbsNearIdenticalPolicy.java`
- **Build, ADB, and physical-headset qualification / data safety:** [docs/build-and-connect-galaxy-xr.md](build-and-connect-galaxy-xr.md) and [docs/client-sbs-evaluation.md](client-sbs-evaluation.md)

Do **not** duplicate geometry constants, thresholds, or model hashes into new code or docs; reference the owning classes above.

### Physical-Headset Data Safety (Mandatory)
- **Never** run `connectedNonRoot_gameDebugAndroidTest`, any `uninstall*` task, `adb uninstall com.limelight.moonlight3ddebug`, or `pm clear com.limelight.moonlight3ddebug` on the Galaxy XR (`SM-I610`).
- Use `:app:installNonRoot_gameDebug` (with `JAVA_HOME` on JDK 25 and `ANDROID_SERIAL` pinned to the live wireless-ADB endpoint, never the offline emulator) and follow the manual instrumentation procedure in [docs/client-sbs-evaluation.md](client-sbs-evaluation.md), uninstalling **only** `com.limelight.moonlight3ddebug.test` afterward.
- Loose candidate `.tflite` graphs must stay under ignored `build/` or `temp/` directories (enforced by `tools/client_sbs_model_paths.py`). Never drop loose models into `app/src/*/assets`.

---

## 2. Do Not Repeat (Already Disproven on Galaxy XR)

Do not spend implementation cycles on these previously measured candidates:

1. **Terminal `TRANSPOSE_CONV` → `DEPTH_TO_SPACE` output scatter** ([tools/zipdepth-output-scatter.md](../tools/zipdepth-output-scatter.md)): bit-exact, **0 ms gain** (original `2×2` scatter + ReLU already executes in ~`20 µs`).
2. **Restoring native 4-group `24→32` 1×1 convolution** vs. the densified block-diagonal `24→32` conv in `tools/rewrite-zipdepth-gpu-compat.py`: bit-exact, **0.42–0.56 ms slower** across all three shapes because `24 / 4 = 6` channels/group is unaligned to Adreno `PHWC4` (the other grouped 1×1 convs have `12, 24, 36, 48, 72, 96` channels/group—all multiples of 4—and should remain grouped).
3. **Removing GCB power-of-two scaling** (`stabilize-gcb` in `tools/rewrite-zipdepth-gpu-compat.py`): the entire global-context block costs ~`94 µs`, and removing the `2^10` scale causes severe Adreno FP16 subnormal flush-to-zero (`RangeNRMSE` degrades ~10×).
4. **LiteRT `external_tensors_mode = true` (`PHWC4` external GL buffers):** reproducibly left output pixels unwritten after fresh refills.
5. **Blindly upgrading LiteRT to `2.4.x` while keeping `CLIENT_SBS_GPU_PRIORITY_LOW`:** in `2.4.x`, `priority = LOW` pins Galaxy XR's Adreno clock to `421 MHz` instead of `788 MHz` (~34% wall-time regression) and doubles `DownloadGpuMemoryToTensorBufferGpuMemory` (`~304 µs → ~636 µs`), negating `2.4.x`'s Stage-3 Winograd `3×3` compute win unless clock/priority and CL→GL download regressions are solved and thermally qualified under live 72 Hz SceneCore composition.

---

## 3. Staged Implementation Plan

Implement and qualify each workstream independently so benchmark deltas and regressions remain attributable.

### Workstream 1: Guarded ZipDepth TFLite Graph Rewrites (Highest Model Win)

**Goal:** Cut ~`1.3–2.0 ms` (~15–20%) from isolated ZipDepth OpenCL execution across all three production aspect buckets without retraining or changing public tensor contracts.

**Files to add / update:**
- Add `tools/rewrite-zipdepth-perf.py` (modeled on `tools/rewrite-zipdepth-gpu-compat.py` and `tools/rewrite-zipdepth-output-scatter.py`, using `tools/client_sbs_model_paths.py`).
- Add focused unit tests in `tools/tests/test_rewrite_zipdepth_perf.py` using synthetic mini-TFLite FlatBuffers (no private model binaries required for unit tests).
- Support `--rewrite commute-decoder-proj-low | fuse-convex-tail | all` so each pass and their combination can be A/B benchmarked on Galaxy XR via `ClientSbsGpuInferenceEngineInstrumentedTest` (`externallyPushedCheckpointFp16VsFp32` and `externallyPushedModelOpenClProfile`) **before** touching packaged assets.

#### Pass 1A — `commute-decoder-proj-low` (Decoder `UltraLightFusion` Pyramid)
- **Problem:** In all four `UltraLightFusion` stages (`fuse3`, `fuse2`, `fuse1`, `fuse_half`, serialized ops 111–128), `RESIZE_BILINEAR` (`2×` spatial upsample, `align_corners=False`, `half_pixel_centers=True`) executes **before** the bias-free linear `1×1` grouped `CONV_2D` (`proj_low`). `fuse_half` + `fuse1` alone take ~`1.50 ms` at `672×384` (`537 + 508 µs` and `187 + 263 µs`).
- **Exact transform:** Because spatial bilinear interpolation weights sum to `1` everywhere (including clamped half-pixel borders) and `proj_low` has an exact all-zero bias and `ActivationFunctionType.NONE`, `CONV_2D(1×1)` commutes strictly with `RESIZE_BILINEAR`.
  1. Structural guards: verify each matched `RESIZE_BILINEAR` has `alignCorners == False`, `halfPixelCenters == True`, exact `2×` `(H, W)` output, and a single consumer `CONV_2D` with `1×1` kernel, stride `(1,1)`, dilation `(1,1)`, `ActivationFunctionType.NONE`, and an all-zero constant bias tensor; verify `DEQUANTIZE` FP16 weight producers have no unexpected consumers.
  2. Rewire `proj_low` to consume the pre-resize `[1, H, W, C_in]` tensor and emit `[1, H, W, C_out]` (`4×` fewer pixels), then apply `RESIZE_BILINEAR` on `[1, H, W, C_out] → [1, 2H, 2W, C_out]` (`3×` fewer channels on `fuse_half`, `1.5×` fewer on `fuse1`/`fuse3`, `1.33×` fewer on `fuse2`), feeding the unchanged `+ proj_high` `ADD` → BN `MUL` → BN `ADD` → `RELU` chain.
- **Validation note:** Changing summation order (`sum_c(W * interp_xy(X))` vs. `interp_xy(sum_c(W * X))`) introduces ~`1e-7` FP32 / ~`1e-4` FP16 rounding differences; validate CPU FP32 and GPU FP16 outputs with strict finiteness, nonnegativity, `RangeNRMSE`, `maxAbs`, Pearson, and V2 raw quantile/mean parity rather than raw `uint32` bit-equality.

#### Pass 1B — `fuse-convex-tail` (`FastConvexUpsample` Standard Unfold Head)
- **Problem:** Serialized ops 141–160 split the `[1, H, W, 36]` mask tensor (`[0:9]`, `[9:18]`, `[18:27]`, `[27:36]`) with 4 unaligned `C=9` `SLICE` ops (`269 µs` due to `PHWC4` repacking and `9→12` channel padding), run 4 separate 2-kernel `SOFTMAX`es (`384 µs`, 8 kernels), 4 `MUL`s (`333 µs`), 4 `[1, 1, 1, 9]` all-ones `CONV_2D`s (`156 µs`), and 1 `CONCATENATION` (`14 µs`) = **22 kernels / ~`1.18 ms`**.
- **Exact transform (CPU FP32 bit-exact):**
  1. Structural guards: verify the 4 `SLICE`s partition `[1, H, W, 36]` at channel offsets `0, 9, 18, 27` of width `9` into 4 `SOFTMAX(beta=1.0)` ops; verify the `3×3` `VALID` unfold `CONV_2D` has the exact `[9, 3, 3, 1]` identity neighbor kernel and zero bias; verify the 4 `MUL`s, 4 `[1, 1, 1, 9]` all-ones zero-bias `CONV_2D`s, and 4-way channel `CONCATENATION` into `[1, H, W, 4]` feeding the terminal `2×2` scatter + `RELU`.
  2. Replace the 4 `SLICE`s + 4 `SOFTMAX`es with:
     `RESHAPE([1, H, W, 36] → [1, H, W * 4, 9])` → single `SOFTMAX(beta=1.0)` → `RESHAPE([1, H, W * 4, 9] → [1, H, W, 36])`.
     *(Critical Adreno guard: keep height `H` and widen width to `W * 4` (`≤ 1,856`); do **not** flatten `H * W` (`64,512+`), which exceeds Adreno's 2D image dimension limit.)*
  3. Tile the constant `3×3` identity unfold filter 4× from `[9, 3, 3, 1]` to `[36, 3, 3, 1]` (zero bias) so its output `[1, H, W, 36]` is `PHWC4`-aligned (`36 % 4 == 0`), execute **one** `MUL` on `[1, H, W, 36]`, and reduce to `[1, H, W, 4]` with **one** block-diagonal ones `CONV_2D` (`[4, 1, 1, 36]`, where output channel `s` has `1.0` on input channels `9s..9s+8` and `0.0` elsewhere, zero bias).
  4. Leave the 1-pixel replicate border-pad ops (ops 133, 135–137, 139–140, 145, 150; ~`58 µs` total) untouched unless `MIRROR_PAD(SYMMETRIC)` is separately verified to keep 100% single-partition OpenCL delegation.

**Promotion step (only after Galaxy XR A/B timing + parity pass on all 3 shapes):**
- Stage the three qualified `.tflite.model` files, bundle `client-sbs-zipdepth-models.tar.xz` via `tools/bundle-client-sbs-models.py`, and update `ClientSbsModelManifest.java`, [tools/model-sources/README.md](../tools/model-sources/README.md), [docs/android-xr-sbs.md](android-xr-sbs.md), and [docs/client-sbs-evaluation.md](client-sbs-evaluation.md) together in one atomic change.

---

### Workstream 2: Eliminate Cross-Context `glMapBufferRange` Stall & Dead Non-Candidate Dispatches

**Goal:** Eliminate the **1.67 ms avg / 4.71 ms max** CPU worker stall on the 32-byte near-reuse decision read (`Decision read` in live Stats) and skip dead GPU classification dispatches on non-candidate frames.

**Owning files:**
- `app/src/main/jni/client_sbs_gpu/client_sbs_gpu.c` (`near_identical_record_requests_reuse`, `nativeRun`)
- `app/src/main/java/com/limelight/sbs/ClientSbsGpuNearReuseClassifier.java`
- `app/src/main/java/com/limelight/utils/Stereo3DRenderer.java` (`submitGpuInferenceCaptureLocked`)

**Changes:**
1. **Persistent coherent decision buffer + exact CPU fence wait:**
   - Today `near_identical_record_requests_reuse()` calls `glWaitSync(input_ready_fence)` (GPU-server wait only) and immediately calls `glMapBufferRange(GL_SHADER_STORAGE_BUFFER, offset, 32, GL_MAP_READ_BIT)` on a shared `GL_DYNAMIC_DRAW` SSBO while the renderer context is already executing `capturePendingMatchedColorFrame()`. On Adreno, synchronous `glMapBufferRange(GL_MAP_READ_BIT)` across shared contexts forces a heavy driver synchronization/drain stall before `LiteRtRunCompiledModel` can even enqueue OpenCL kernels.
   - Check for `GL_EXT_buffer_storage` (standard on Adreno GLES 3.2) when allocating `nearIdenticalDecisionBuffer`. When available, allocate the 64-byte two-slot decision buffer with immutable `glBufferStorageEXT` (`GL_MAP_READ_BIT | GL_MAP_PERSISTENT_BIT | GL_MAP_COHERENT_BIT`), wait on `input_ready_fence` on the worker with `glClientWaitSync` (bounded timeout) before reading the persistently mapped 32-byte slot, and still issue `glWaitSync` (or order after the signaled fence) so downstream GPU work obeys the exact slot-fence contract in [docs/android-xr-sbs.md](android-xr-sbs.md). Retain the existing `glMapBufferRange` path as automatic fallback for test/ANGLE environments lacking `GL_EXT_buffer_storage`, and preserve all cookie/token/magic fail-open authentication checks.
2. **Skip dead classifier dispatches when `!nearIdenticalCandidate && lazyInputPacking`:**
   - In `ClientSbsGpuNearReuseClassifier.processRendererOwnedAndPack()`, when `lazyInputPacking` is true and `effectiveNearIdenticalCandidate` is false, `packAndClassifyProgram` neither writes `tensorValues` nor computes non-zero tile evidence, and `nativeRun` ignores the decision buffer and runs `pack_current_model_texture()`. Short-circuit both compute dispatches (while still recording the pending transaction so `commitAcceptedFrame()` commits the V2-valid real inference's `modelInputTexture` into history afterward).

---

### Workstream 3: Cut Near-Reuse History Bandwidth by 3× & Remove Commit Copy

**Goal:** Cut per-frame near-reuse comparison read bandwidth by `3×` (`3.10–4.28 MB → 1.03–1.43 MB`) and eliminate redundant full-grid `modelInputTexture` reads on `INFER` frames.

**Owning files:**
- `app/src/main/java/com/limelight/sbs/ClientSbsGpuNearReuseClassifier.java`
- `app/src/main/java/com/limelight/sbs/ClientSbsGpuNearReuseShaders.java`
- `app/src/main/java/com/limelight/utils/Stereo3DRenderer.java`

**Changes:**
- `fboTextureId` is already deterministic `GL_RGBA8` (dithering disabled), so every channel value is an exact 8-bit `unorm`, yet `previousInputBuffer` stores `3 × Float32` (`12 B/px`) and `commitProgram` re-fetches `pendingModelInputTexture` a third time after `packAndClassifyProgram` and native `pack_current_model_texture`.
- Store retained comparison history as packed `RGBA8` (`uint` per pixel via `packUnorm4x8` / `unpackUnorm4x8` in `std430` SSBO, or two ping-ponged `GL_RGBA8` model-input textures indexed by `NearReuseOwner`).
  - Packed `uint` SSBO immediately cuts `previousInputBuffer` size and read/write traffic by **3×** (`4 B/px` vs `12 B/px`) with minimal surface-area change to `Stereo3DRenderer`.
  - Ping-ponging two `GL_RGBA8` model-input FBO attachments goes further by making `commitAcceptedFrame` a 1-thread owner-index update in `NearReuseOwner` (**0-byte copy**), provided the active owner texture is never overwritten while an in-flight capture renders into the alternate texture.
- Preserve exact `ClientSbsNearIdenticalPolicy` medium/strong/tile-veto math, owner sequence/timestamp ordering, and V2-validity gating (`FRAME_STATE_CURRENT_DEPTH_VALID | FRAME_STATE_CURRENT_V2_VALID`).

---

### Workstream 4: Model-Input Preprocessing & Fused Postprocess Compute Passes

**Goal:** Reduce GPU busy-% and thermal load during `1080p`/`1440p`/`4K` HDR streams.

#### 4A — Sample 2D Matched Color & Fast PQ/sRGB in Model-Input Downsample
- **Owning files:** `app/src/main/java/com/limelight/utils/ClientSbsShaders.java`, `app/src/main/java/com/limelight/utils/Stereo3DRenderer.java`
- **Problem:** `createModelInputFragment` integrates up to `16×16` source cells per model texel (`~3.3M` taps at `1080p`, `~10.8M` taps at `4K`) directly from `samplerExternalOES`, performing hardware YUV→RGB conversion, `u_TextureTransform` matrix multiplication, and **three `vec3 pow()` calls** (`pqToLinear` ×2 + `linearToSrgb` ×1) on *every tap*, while `capturePendingMatchedColorFrame()` separately converts the same OES frame into a 2D texture (`colorTargets`).
- **Changes:**
  1. When safe within fence-submission ordering (measure against overlapping worker wakeup from Workstream 2), capture `MATCHED_COLOR` first or upgrade `createModelInputFragment` to GLSL ES `3.00`/`3.10` using `texelFetch` on the 2D `colorTargets` texture:
     - For SDR output targets (or SDR streams), `colorTargets` is already tonemapped/cropped 2D `RGBA8`, avoiding per-tap OES YUV decode, UV transform, and HDR tonemapping completely.
     - For HDR `RGB10_A2` `colorTargets`, 2D `texelFetch` still eliminates `10.8M` hardware OES YUV→RGB conversions and `mat4` transforms.
  2. Replace generic `pow(x, c)` in `tonemapHdr` (`ClientSbsShaders.java`) with `exp2(log2(max(x, ...)) * c)` (and verify max `RGBA8` quantization delta `≤ 1` LSB across `[0, 1]` PQ ramps).

#### 4B — Reduce Raw-Depth Validation Passes (6 Dispatches → 4) & Parallelize `RESOLVE_RAW_FIELD`
- **Owning files:** `app/src/main/java/com/limelight/sbs/ClientSbsGpuDepthProcessor.java`, `app/src/main/java/com/limelight/sbs/ClientSbsGpuDepthShaders.java`
- **Changes:**
  1. Parallelize `RESOLVE_RAW_FIELD` from `local_size_x = 1` (which currently loops serially on a single lane over `1,008–1,472` `rawGroupMoments` plus two `256`-bin scans) to `local_size_x = 256` using shared-memory parallel Welford moment merge and parallel prefix/bin reduction.
  2. Fuse the 1-thread `PUBLISH_PROFILE` camera update directly into the end of `RESOLVE_RAW_FIELD` (saving 1 dispatch + 1 barrier).
  3. Write `uCurrentRawDepth` (`R32F`) directly during `rawMinMax` (Pass 1) and remove the separate `writeRawDepth` full-field pass (saving 1 dispatch, 1 barrier, and 1 full-field SSBO read). **Safety check:** verify every consumer of `uCurrentRawDepth` (including `ClientSbsGpuDisparityShaders.verticalForward`, health telemetry, and all instrumentation tests) strictly gates on `uProfileTexture` readiness / `frameState` so an invalid/collapsed field still produces exact `0.0` disparity; if any test asserts `uCurrentRawDepth` itself contains `0.0` texels on invalid input, keep `writeRawDepth` or clear on the rare invalid path only.

#### 4C — Shared-Memory Two-Pass Contractive Disparity Conditioner (4 Dispatches → 2)
- **Owning files:** `app/src/main/java/com/limelight/sbs/ClientSbsGpuDisparityProcessor.java`, `app/src/main/java/com/limelight/sbs/ClientSbsGpuDisparityShaders.java`
- **Changes:**
  - Today `verticalForward` writes a `width × height` `RGBA32F` `envelopeTexture` (`4.1–5.7 MB`) and `verticalFinish` reads it back; `horizontalForward` writes `finalTexture` (`R32F`) and `horizontalFinish` `imageLoad`s + overwrites it.
  - Because `height == 384` and `width <= 928`, a small multi-line workgroup (e.g., `4` columns per workgroup vertically: `4 × 384 × 3 floats = 18.4 KB`; `4` rows per workgroup horizontally: `4 × 928 × 2 floats = 29.7 KB`, both `< 32 KB` GLES 3.1 minimum `GL_MAX_COMPUTE_SHARED_MEMORY_SIZE`) can hold the forward scan in `shared` memory and immediately run the backward scan in the **same** dispatch:
    - **Pass 1 (Vertical forward + reverse):** reads `uDepthTexture` + `uProfileTexture`, writes `uVerticalConditioned` (`R32F`), deletes `envelopeTexture` (`RGBA32F`) allocation entirely.
    - **Pass 2 (Horizontal forward + reverse):** reads `uVerticalConditioned`, writes `uFinalParallax` (`R32F`) once.
  - Must remain **bit-identical** to the existing serial float recurrences on all three production shapes.

---

## 4. Verification & Qualification Checklist

Run gates in this exact order for each workstream:

1. **Python model/rewrite unit tests** (using the configured model-eval Python venv):
   ```powershell
   .\build\zipdepth-rewrite-clean-venv\Scripts\python.exe -m unittest discover -s tools/tests -v
   ```
2. **JVM unit tests + shader consistency + debug APK & AndroidTest APK build (JDK 25):**
   ```powershell
   $env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot'
   .\gradlew.bat :app:testNonRoot_gameDebugUnitTest :app:assembleNonRoot_gameDebug :app:assembleNonRoot_gameDebugAndroidTest --console=plain
   ```
   *(Also run `.\tools\client-sbs-eval.ps1` and, when touching GLES compute shaders, verify compilation/execution on ANGLE OpenGL + Vulkan if the local harness is used.)*
3. **Data-preserving Galaxy XR GPU & benchmark gates** (following [docs/client-sbs-evaluation.md](client-sbs-evaluation.md) and [docs/build-and-connect-galaxy-xr.md](build-and-connect-galaxy-xr.md)):
   - Snapshot persistent app-data hashes before and after testing.
   - Update-install `:app:installNonRoot_gameDebug` + test APK (`adb install -r`), pinned via `ANDROID_SERIAL` to the current `adb mdns services` TLS endpoint.
   - For **Workstream 1**, run interleaved ABBA `externallyPushedCheckpointFp16VsFp32` (`warmups=20`, `runs=100`, `precision=fp16`, real + edge inputs) across all three aspect shapes at controlled `Thermal Status: 0` and `788 MHz` clock residency, plus `externallyPushedModelOpenClProfile` separately to confirm 100% single-partition delegation and kernel-count reduction.
   - For **Workstreams 2–4**, run the targeted physical-GLES instrumentation suites (`ClientSbsGpuNearReuseDecisionInstrumentedTest`, `ClientSbsGpuDepthProcessorInstrumentedTest`, `ClientSbsGpuDisparityProcessorInstrumentedTest`, `ClientSbsGpuInferenceEngineInstrumentedTest`), then uninstall **only** `com.limelight.moonlight3ddebug.test`.
4. **Live Client AI 3D stream check:**
   - Verify visible Stats during a live stream (`Decision read avg/max`, `LiteRT wall avg/max`, `Model input GPU`, `SBS compose GPU`, `Depth result age`, zero `raw invalid` / `flat` / `color_busy` faults, smooth stereo motion) and confirm persistent app-data fingerprints are unchanged.
   - Update [docs/android-xr-sbs.md](android-xr-sbs.md) and [docs/client-sbs-evaluation.md](client-sbs-evaluation.md) to match any promoted architectural/dispatch changes.

## 5. Galaxy XR findings — 2026-12-01

Every proposal in Section 3 was tested on Galaxy XR. The changes below are on the
`codex/zipdepth-perf` branch. Model tests used LiteRT 2.3.0 at Low priority with the dense
convolution and FP16 global-context scaling. The renderer tests used offscreen EGL.

| Workstream | Finding and disposition |
| --- | --- |
| **1A. Decoder projections** | Moving the final projection ahead of bilinear upsampling saved 0.75–1.06 ms. Moving all four saved 0.98–1.39 ms (11.4–12.5%). The four-projection candidate fully delegated to one OpenCL partition, with at most 0.23% range-normalized depth RMSE across six input pairs. `c1be1a24` adds the guarded generator. Packaging awaits live qualification. |
| **1B. Convex upsampling tail** | Full fusion cut the GPU kernel count from 108 to 92 and slowed inference by 0.33–0.56 ms. The two materialized OpenCL reshapes around grouped softmax cost 0.75–1.08 ms in diagnostic profiles. Adding fusion to the four-projection graph also slowed it by 0.34–0.52 ms, with bit-identical output across the six paired inputs. Symmetric mirror padding matched the CPU border behavior and failed the full OpenCL delegation gate. Keep the stock tail. |
| **2. Persistent decision read** | Both paths read all 1,680 authenticated records correctly. With synthetic rendering load, persistent mapping plus a client fence wait took 158–168 µs median versus 43–49 µs for the existing map and hit the 5 ms timeout 44 times. Keep the existing map. |
| **2. Lazy non-candidate dispatches** | Skipping pack/classify and decision resolve saved 0.09–0.11 ms of CPU submission per eligible frame. Native still packs the fenced input for inference, and the history transaction still follows commit or discard. Implemented in `c1be1a24`. |
| **3. Model-input history** | Packing history into a `uint` SSBO changed two of nine reuse decisions per shape around the strong-delta threshold. Two RGBA8 input targets matched all eight decision words and every tile-evidence word in 27 cases. `b32f5074` retains the captured texture and publishes the owner in a single GPU invocation. Reuse and discard preserve the retained target. The depth-validity gate still controls eligibility. |
| **4A. Preprocessing** | Sampling the matched 2D target took 7.73–7.77 ms versus 3.83–3.84 ms from OES at 4K SDR. The HDR fixture differed by up to six 8-bit codes in some cases. Explicit `exp2(log2(x) * c)` matched all sampled model-input values in nine cases and had inconsistent timing gains. Keep the OES path and `pow`. |
| **4B. Raw depth** | `1289f211` parallelizes the Welford merge and histogram prefix scan. All 24 raw depth fields matched bit-for-bit, including nonfinite input, constant fields and cases on either side of the collapse threshold. Readiness and fault counters matched, and the maximum absolute profile difference was `1.49e-8`. Fusing profile publication had mixed timing gains. Early writes exposed nonzero depth on invalid or collapsed fields, and clearing them indirectly cost more than the gated writer. Keep the six dispatches with the parallel resolve. |
| **4C. Disparity** | The two-pass shared-memory conditioner matched the four-pass output bit-for-bit across 12 cases. It took 3.09–5.07 ms median versus 0.90–1.65 ms with four passes. Keep the four-pass conditioner. |

### Measured timing by shape

| Model shape | LiteRT call wall, stock → four projections (ms) | Depth stage, serial → parallel (ms) | History commit, Float32 SSBO → RGBA8 textures (ms) |
| --- | --- | --- | --- |
| 672 × 384 | 8.65 → 7.66 | 1.276–1.570 → 0.987–0.995 | 0.143–0.168 → 0.042–0.051 |
| 896 × 384 | 11.11 → 9.77 | 1.514–1.978 → 1.041–1.420 | 0.199–0.246 → 0.042–0.043 |
| 928 × 384 | 11.47 → 10.08 | 1.658–1.965 → 1.263–1.360 | 0.189–0.251 → 0.042–0.043 |

The LiteRT column reports isolated real-frame medians. The renderer columns show the range
of two medians per variant in ABBA order, including command submission and GPU completion.
Some depth runs had long completion tails. Stage medians do not establish live frame pacing.

### Qualification status

- Passed 87 Python tests, 1,490 JVM tests, the focused Client SBS evaluation, both debug APK
  builds and 19 Galaxy XR tests covering decoded-frame reuse, native lazy packing, all three
  production model shapes, depth, disparity and offscreen stereo.
- Restored and hash-verified the original headset APK. All 11 persistent app-data hashes
  matched after excluding the package-update AndroidX profile cache.
- At the close of the December 1 tests, visible stereo, frame pacing, depth age and sustained
  thermals still required live qualification. Section 7 records the subsequent authorization
  and offscreen qualification used to ship the guarded decoder projections.

Detailed results are in [Client SBS evaluation](client-sbs-evaluation.md#galaxy-xr-zipdepth-optimization-tests-2026-12-01)
on `codex/zipdepth-perf`. Local raw logs and probes are under
`app/build/litert-ab-20261201/optimization/`.


## 6. Follow-up after the merged HDR path — 2026-12-02

Use `moonlight-noir` at `5f6ca64a` as the reference. Measure model packaging, shader execution
and scheduling changes independently. Use the offscreen headset procedure in Section 4 for
this round and leave the stream checks pending.

### Review follow-up

1. **Prepare the four-projection model package.** All three entries in the current `.tar.zst`
   match the stock manifest. Commit `61f10f8f` pins the candidates in the qualification branch's
   old XZ archive. Isolated inference improved 11.4–12.5%, with at most 0.23%
   range-normalized depth RMSE across six pairs. The 672 × 384 candidate fully delegated
   during live playback and the wearer confirmed stereo. The stock and candidate windows
   had different inference rates. The later switchback held the models fixed and tested
   capture ordering. Build a candidate from current main with the existing Zstandard
   bundler, verify all three entries against the qualification commit, update manifest and
   test pins, and check cold staging and full OpenCL delegation. Compare all three shapes
   with the same inputs, priority and comparable thermal conditions. Keep the candidate
   ready for a matched live check before promotion. See `d88a1b7f` and the raw windows under
   `optimization/live-qualification/`.

   The candidate was rebundled on resize-fix commit `1ee5afe2`. All three decompressed entries
   match the SHA-256 pins from `61f10f8f`. The stock and candidate APKs have identical native
   libraries and use LiteRT 2.3.0, automatic FP16 and Low priority. Galaxy XR ran stock →
   candidate → candidate → stock with the same two synthetic input tensors for each shape.
   Each shape used 20 warm-ups and 100 measured calls per leg. All 12 shape runs fully
   delegated to OpenCL, with thermal status 0 at both ends of every run.

   | Model grid | LiteRT call median, stock → candidate | Cold staging median, stock → candidate |
   | --- | ---: | ---: |
   | `672×384` | 8.679 → 7.649 ms (−11.9%) | 82.8 → 83.8 ms |
   | `896×384` | 11.093 → 9.744 ms (−12.2%) | 120.6 → 118.5 ms |
   | `928×384` | 11.460 → 10.066 ms (−12.2%) | 151.1 → 154.6 ms |

   The timing table averages the two inference medians per variant. Cold staging uses three
   fresh test directories per shape and variant. The candidate also passed the cache retention
   and corruption repair test. The archive changed from 11,419,431 to 11,419,429 bytes. The
   candidate passed all 1,491 JVM tests at that point, and Debug and minified Release built.
   See Section 7 for promotion and the post-merge device check. Evidence is in
   `optimization/projection-zstd-qualification/20261202-083306/`.

2. **Fix compute eligibility after a same-graph resize.** After a 1080p start, a resize to 1440p
   or 4K leaves the fragment path active because the programs and immutable targets were
   selected from the initial size. Establish image-store-compatible targets from device
   and pipeline capability, or replace the pair after in-flight users and retained history
   retire. Prepare programs on the owning context and select by current source and color mode.
   Clear both program references when abandoning a context. EGL teardown reclaims those
   names. Exercise 1080p → 1440p → 4K → 1080p, HDR switching, resize rollback, first image
   binding, program failure and context recreation. Check history ownership and fallback.
   [Renderer lifecycle](../app/src/main/java/com/limelight/utils/Stereo3DRenderer.java)
   [GLES image binding](https://registry.khronos.org/OpenGL/specs/es/3.1/es_spec_3.1.pdf#page=217)

   Commit `1ee5afe2` on `moonlight-noir` reserves two immutable RGBA8 targets at context
   creation and prepares both programs at the first eligible resolution. A JVM regression
   exercises 1080p → 1440p → 4K → 1080p on the same targets and verifies that teardown drops
   both program references. All 1,491 JVM tests passed and Debug and minified Release built.
   Four Galaxy XR offscreen tests passed, including exact model input RGB parity with
   synthetic SDR and PQ fixtures at 1440p and 4K. The headset's original APK and all 11
   recorded persistent data hashes were verified after the run. Live resize timing and
   first-frame behavior remain to be measured in a host stream.

3. **Qualify broader compute coverage.** The allowlist tracks tested modes. Cover
   `3440×1440`, `5120×2160`, a supported 32:9 size and custom landscape resolutions on their
   selected model grids. Use the native driver guard and verify that each full-frame
   downsample footprint fits the shader's tap limit. Include fractional ratios, cropped or
   flipped input, SDR and Main10 PQ. Check exact input bytes, geometry, reuse and timing
   against the fragment path before widening eligibility.
   [Compute eligibility](../app/src/main/java/com/limelight/utils/ClientSbsModelInputCompute.java)

   The stock-graph APK and an offscreen probe tested 12 `c2.qti.hevc.decoder` frames for each
   SDR and cropped, horizontally flipped Main10 PQ fixture. The probe calls the production
   compute draw with the same source, model grid and transform as the fragment control.
   All 96 frames matched exactly in RGB, depth and parallax. All 88 classifier reasons
   matched. The moving clips produced zero accepted reuses. Tile
   footprint maxima were below the 16-cell shader limit on both axes in every case.

   | Source | Selected grid | Max footprint | SDR fragment → compute | PQ fragment → compute |
   | --- | --- | --- | ---: | ---: |
   | `2880×1620` | `672×384` | `6×6` | 1.393 → 1.192 ms | 5.226 → 4.840 ms |
   | `3440×1440` | `928×384` | `5×5` | 1.233 → 1.095 ms | 4.895 → 4.418 ms |
   | `3840×1080` | `928×384` | `6×4` | 1.023 → 0.992 ms | 4.002 → 3.585 ms |
   | `5120×2160` | `896×384` | `7×7` | 4.903 → 4.285 ms | 14.335 → 13.567 ms |

   The timing is submit-to-completion wall time with 22 paired samples per case. The 3440-wide
   source selects the 928-wide grid under the current nearest-aspect policy. Commit `fb8fe888`
   enables the four exact source/model pairs on the native Galaxy XR driver. All eight decoded
   cases passed again through the production eligibility and program factory, with exact RGB,
   geometry, and classifier parity. All 1,493 JVM tests passed and Debug and minified Release
   built. The runtime retains the fragment fallback outside the table.
   Logs and fixtures are in `optimization/oes-allowlist-production/20261202-085035/`.

4. **Isolate disparity initialization.** The 511 and 462 ms samples cover processor
   initialization. Time compile, link, allocation and first dispatch separately with cold
   and warm controls. Compare the existing shader with a Java-generated constant stride
   bound that preserves the reach predicate, rounding margin, Float32 decay and barriers.
   The generated dimensions and step already permit constant folding. Measure the compile
   delta and check bitwise equality of both disparity textures across production sizes,
   partial chunks and invalid profiles.
   [Cooperative scan results](client-sbs-evaluation.md#cooperative-disparity-scan-2026-12-02)

   The Java-generated bound emits maximum stride 4 vertically and 8 horizontally on all three
   production grids and a partial `853×379` grid. A Galaxy XR native EGL probe reversed compile
   order in fresh processes. Across those runs, two-program first compile plus link took
   37.8–44.0 ms with stock reach and 37.7–41.7 ms with the literal bound. Warm in-process relink
   medians were 2.1–2.2 ms stock and 2.1–2.4 ms with the bound. Fixture texture allocation and
   completion took 0.028–0.047 ms. First vertical dispatch took about 7 ms for whichever variant
   ran first, and about 1 ms for the other. All 160 intermediate/final texture comparisons
   matched bitwise, including invalid profiles and partial chunks. Steady-state dispatch changes
   were mixed and small. Keep the existing shader. These isolated runs did not reproduce the
   earlier app mode-entry delay. Raw logs are in `optimization/disparity-compile-isolation/`.

### Measure the Main10 cost

The offscreen 4K draws took 3.214 ms for 8-bit SDR, 9.063 ms for Main10 SDR with the same
shader, and 8.978 ms for Main10 PQ with the HDR shader. The similarity points to the
10-bit external-texture sampling path. These runs used different clips and HDR launch
geometry. Run a common scene encoded in 8-bit and Main10 through the same SDR shader.
Then toggle tone mapping on the identical latched Main10 frame with the same launch
geometry to isolate its cost. Balance run order and report GPU time, CPU submission and
thermal state. Treat TP10, P010 and UBWC as format hypotheses until buffer metadata or a
driver trace identifies the layout. Live `Model input GPU` also covers classification or
packing. The input draw precedes the reuse decision on each admitted capture.
[Existing OES results](client-sbs-evaluation.md#tap-accumulation-and-alternative-downsample-paths)

The matched 4K control encoded one scene as 8-bit HEVC Main and 10-bit HEVC Main10, both with
SDR metadata. `c2.qti.hevc.decoder` decoded both. The probe used the same `8×8` compute launch
for both shader variants and alternated the PQ conversion on the same latched frame. There were
44 draws per variant per leg, in 8-bit → 10-bit → 10-bit → 8-bit order, at thermal status 0.

| Decoded fixture | SDR shader submit-to-completion median | Same shader geometry with PQ conversion |
| --- | ---: | ---: |
| HEVC Main 8-bit | 3.42–3.44 ms | 4.81–4.82 ms |
| HEVC Main10 | 9.12–9.15 ms | 9.12–9.15 ms |

CPU submission medians were 0.090–0.099 ms. GLES elapsed-time queries returned implausibly
small values of 0.0008–0.0010 ms for these dispatches. The table uses `glFinish` wall time.
The common SDR shader shows a roughly 2.7× Main10 cost. Forcing PQ on the identical Main10
OES image added no measurable completion time here. This isolates the 10-bit decoder/OES path
as the main cost in these tests. The probe does not identify the underlying buffer layout.
Logs and matched sources are in `optimization/oes-main10-isolation/20261202-084121/`.

### Compare the pyramid and aligned taps

Test the `1344×768` intermediate with one linear OES sample per texel, followed by a
centered linear tap per texel at `672×384`. Include 4K 8-bit SDR, Main10 SDR and Main10 PQ.
Measure both passes and the intermediate allocation. Test thin moving features, text,
saturated highlights, cuts and crop. The first pass can miss thin features between its
samples, and PQ conversion after bilinear sampling changes the weighting. The 1.0–1.3 ms
figure is an experimental target.
[Khronos external-texture sampling rules](https://registry.khronos.org/OpenGL/extensions/OES/OES_EGL_image_external.txt)

Include the chroma-aligned taps. The 4K SDR aligned run took 3.499 → 1.985 ms with one-code
maximum RGB difference and 0.982% / 0.902% maximum depth / parallax RMSE. The separate
HDR pairing trial reached 2.641% maximum depth RMSE. Stock against stock was exact, and
regrouping taps showed single-code sensitivity on one frame. A broader assessment should
record absolute parallax and edge displacement, percentile and worst-frame errors,
temporal stability, reuse disagreements and validity. Treat the suggested 2% mean RMSE
as a screening threshold and agree on promotion criteria before a live stereo check.
[Geometry controls](client-sbs-evaluation.md#hardware-decoded-oes-tap-pairing-2026-12-02)

#### Offscreen odd-phase 2×2 taps against exact Compute

Both paths used the same latched `3840×2160` OES frame from `c2.qti.hevc.decoder`, the same
production Compute workgroup shape, and the same FP16 rounding and RGBA8 export. The candidate
groups adjacent rows and columns from odd source-cell indices, retains the area overlap weights,
and uses GL_LINEAR before the per-tap SDR or PQ conversion. The five fixture files match the
pyramid test by SHA-256. The PQ natural clip ran with the previous cropped/flipped transform and
again with the native `SurfaceTexture` transform. The cropped run kept odd phase in the logical
source grid. Fractional scaling can move it off the decoder's chroma phase.

Each row covers 24 frames. Timing is warmed submit-to-GL-completion with 22 paired samples and
alternating order, at thermal status 0. Depth and parallax are range-normalized to the respective
exact output. The classifier keeps a separate input history for each variant at the same accepted
baseline depth owner. Offscreen inference ran for both textures on every frame to expose geometry
error even when the shadow reuse decision agreed.

| 4K fixture | Exact → paired median | Depth mean / worst RMSE | Parallax mean / worst RMSE | Max local parallax error | Reuses exact / paired |
| --- | ---: | ---: | ---: | ---: | ---: |
| HEVC Main 8-bit SDR | 3.05 → 1.55 ms | 0.19% / 0.33% | 0.20% / 0.33% | 1.27 px | 0 / 0 |
| HEVC Main10 SDR | 8.93 → 4.37 ms | 0.19% / 0.30% | 0.19% / 0.29% | 2.92 px | 0 / 0 |
| HEVC Main10 PQ, fractional crop and flip | 10.15 → 3.84 ms | 0.21% / 0.33% | 0.22% / 0.33% | 1.35 px | 0 / 0 |
| HEVC Main10 PQ, native transform | 8.96 → 4.31 ms | 0.23% / 0.39% | 0.25% / 0.42% | 3.08 px | 0 / 0 |
| SDR thin lines, text and cut | 3.04 → 1.56 ms | 1.74% / 2.95% | 1.74% / 2.89% | 3.73 px | 18 / 18 |
| PQ thin lines, text and cut | 8.83 → 4.31 ms | 2.04% / 5.61% | 2.00% / 5.86% | 2.28 px | 19 / 19 |

Across the 144 candidate frame pairs, all 136 reuse reason codes matched, both source-identity
resets forced inference, and invalid/collapsed counts stayed zero. Both 24-frame exact-against-exact
thin-line controls matched RGB, geometry and all 44 candidate reason codes. The maximum RGB
difference was one 8-bit code on every SDR fixture, including thin lines. Thin PQ reached 47 codes
and a worst frame-to-frame parallax error of 1.02 source pixels RMS. The measured timing reduction
was 49–62%. The thin-line errors keep this candidate in offscreen testing. The original headset
APK and 11 persistent data hashes were verified after all eight runs. Per-frame flags, RGB counts
and timing percentiles are under `optimization/oes-aligned-compute/20261202-092416/`.

#### Offscreen OES pyramid result

`c2.qti.hevc.decoder` supplied the same latched 4K frames to production Compute and a
`1344×768` RGBA8 pyramid. The first pass used one GL_LINEAR OES tap per pixel with PQ tone
mapping when required. The second pass sampled the center of each 2×2 block. Both outputs ran
through the stock ZipDepth graph, depth processing and contractive disparity. Each fixture used
24 frames with alternating draw order and a repeated warm pair. The table reports 22 warmed
submit-to-completion samples per fixture. Separate pass measurements include their own GL wait.

| 4K fixture | Exact → pyramid | Pyramid first / second pass | Worst depth / parallax range-normalized RMSE | Worst local parallax error |
| --- | ---: | ---: | ---: | ---: |
| HEVC Main 8-bit SDR | 3.03 → 0.86 ms | 0.50 / 0.37 ms | 0.39% / 0.44% | 2.01 px |
| HEVC Main10 SDR | 8.85 → 1.16 ms | 0.99 / 0.68 ms | 0.35% / 0.35% | 2.59 px |
| Cropped and flipped HEVC Main10 PQ | 10.11 → 1.15 ms | 0.98 / 0.69 ms | 0.34% / 0.39% | 1.45 px |
| SDR thin lines, text and cut | 3.04 → 0.85 ms | 0.48 / 0.35 ms | 16.29% / 16.50% | 6.81 px |
| PQ thin lines, text and cut | 8.77 → 1.17 ms | 0.97 / 0.68 ms | 18.67% / 18.67% | 9.08 px |

The intermediate uses 3.94 MiB. The 120 frames produced no additional invalid or collapsed
fields. The thin PQ case reached 3.17 source pixels RMS in frame-to-frame parallax error. The
thin SDR case peaked when stripe detail appeared. The pyramid leaves gaps between its bilinear
footprints and can miss source detail that contributes to the exact area filter. Keep the exact
preprocessor for production. The warmed timing, fixture generator and per-frame metrics are
under `optimization/oes-pyramid-reuse/20261202-085852/`.

### Try a cheap reuse probe and worker-side input

Run the one-tap probe alongside the existing classifier and log its decisions without
applying them. Focus on frames the probe would newly reuse, including thin motion, hard cuts
and source identity changes. Time the probe, classification and decision read together.
Allow it to skip full input only after qualifying the changed decisions. Pair its history
with the accepted depth owner and infer when the owner or probe is untrustworthy.

#### Offscreen one-tap Near-Reuse result

The shadow path drew one GL_LINEAR OES tap per `672×384` pixel and used its own texture history.
Both classifiers retained the same accepted production depth owner and only advanced that
owner on a real baseline inference. The probe's decisions were logged without applying them.
The 120 decoded frames covered 113 candidate decisions, including stationary holds, thin lines,
and hard cuts. Two simulated source-identity resets and both hard cuts forced inference in both
paths. The moving natural clips produced no accepted reuses.

| 4K fixture | Exact input + classifier + read | One-tap input + classifier + read | Stock → probe reuses |
| --- | ---: | ---: | ---: |
| HEVC Main 8-bit SDR | 2.45 ms | 1.22 ms | 0 → 0 |
| HEVC Main10 SDR | 5.50 ms | 1.31 ms | 0 → 0 |
| Cropped/flipped HEVC Main10 PQ | 6.12 ms | 1.25 ms | 0 → 0 |
| SDR thin lines | 2.47 ms | 1.17 ms | 18 → 20 |
| PQ thin lines | 5.42 ms | 1.27 ms | 19 → 21 |

The four new reuses missed local detail changes rejected by the production classifier. Reusing
the held depth on those frames would have caused 8.84–15.08% range-normalized depth RMSE
against fresh inference, with up to 2.26 source pixels RMS parallax error. The cheap path's
draw submission alone took 0.19–0.22 ms. Its classifier and blocking decision read brought
the full path to 1.17–1.31 ms. The read includes unfinished GPU work. Keep the production
decision input. Offscreen logs are in `optimization/oes-pyramid-reuse/20261202-085852/reuse-*-logcat.txt`.

Separately benchmark the two-pass worker downsample from leased `MATCHED_COLOR`. The
existing input fence precedes the matched-color draw. Use a producer barrier and a
color-ready fence after that draw, with the lease and source identity held through the
worker read. Test completion, cancellation and retry. Cover the actual SDR and HDR targets
and their color conversion. Measure renderer and worker GPU time, queue and fence waits,
depth age and frame pacing. The estimated 0.25 ms reuse and sub-0.5 ms worker costs require
measurement. Both GL contexts share the GPU.
[Capture and lease ordering](../app/src/main/java/com/limelight/utils/Stereo3DRenderer.java)

#### Offscreen shared-context worker result

The producer used real `MATCHED_COLOR` slots (`RGBA8` for both SDR clips and `RGB10_A2` for PQ).
It captured the decoded OES frame, issued a framebuffer/texture barrier and flushed a color-ready
fence. A separate shared EGL context waited for that fence, tone-mapped PQ during the first 2D
bilinear pass, then ran the second pass and published its own completion fence. The lease remained
in `INFERENCE` through completion. Each case passed a cancellation followed by a same-slot retry
and rejected release with the retired lease. The fixture uses a CPU-observed producer wait to
measure the dependency and serializes completion for readback.

| 4K decoder fixture | CPU capture submission and flush | Worker queue / color wait | Two worker passes after color ready | Capture to worker output |
| --- | ---: | ---: | ---: | ---: |
| HEVC Main 8-bit SDR | 5.34 ms | 0.13 / 0.73 ms | 1.32 ms | 7.50 ms |
| HEVC Main10 SDR | 5.37 ms | 0.18 / 0.81 ms | 1.41 ms | 7.59 ms |
| HEVC Main10 PQ | 5.39 ms | 0.14 / 0.85 ms | 1.49 ms | 7.61 ms |

These are separate stage medians over 22 samples per fixture. The table includes a new
full-resolution capture, which production already does for matched color. Across 72 decoded
frames, maximum depth and parallax range-normalized RMSE were 0.38% and 0.48%, with no new
invalid or collapsed fields. Compared with exact OES preprocessing, the largest local parallax
change was 2.43 source pixels. The 48 thin-line SDR and PQ frames reached 14.93% and 20.24%
maximum depth range-normalized RMSE respectively, with up to 9.84 source pixels of local
parallax error. They added no invalid or collapsed fields and passed the same cancellation and
retry checks. The two worker passes took 1.36–1.44 ms on those inputs. Keep exact OES geometry.
Live contention and frame pacing remain unmeasured. Natural and stress logs are in
`optimization/oes-pyramid-reuse/20261202-085623/worker-*-logcat.txt` and
`optimization/oes-pyramid-reuse/20261202-090111/worker-*-logcat.txt`.

## 7. Half-source pyramid and promotion criteria — 2026-12-02

Use the five existing 4K clips, including the two thin-line clips, with matched decoded frames
and exact Compute as the reference. Run offscreen at 4K and `5120×2160`. Treat speed estimates
as targets. The matched Main10 experiment identifies
the 10-bit OES path as the main measured cost. It does not identify a decoder buffer layout.

| Scope | Proposed promotion criteria |
| --- | --- |
| Natural SDR and Main10 PQ, including the cropped/flipped clip | Mean depth and parallax range-normalized RMSE at most 1.5%, worst-frame RMSE at most 3.0%, and worst local parallax error at most 3.0 source pixels. |
| Thin-line SDR and PQ | Worst-frame depth and parallax range-normalized RMSE at most 3.5%, and worst frame-to-frame parallax RMS error at most 1.0 source pixel. |
| Depth and reuse | Zero invalid or collapsed fields and zero false accepts on scene cuts or thin-line appearances. Matched live 4K HDR stereo and Stats verification follow offscreen qualification. |

### A. Weighted odd-phase OES pairs

Section 6 already measures this candidate in a single Compute pass. It saved 49–62% of model
input wall time. All 136 classifier reason codes matched. The three original natural-clip cases
pass the proposed gates. In the additional native-transform PQ control, worst local parallax
error reached 3.08 source pixels. Thin-line SDR passes its shape-specific gates. Thin-line PQ
reaches 5.61% depth RMSE, 5.86% parallax RMSE and 1.02 source pixels temporal RMS, so A does
not qualify for promotion. The single-LSB sensitivity observation is frame-specific. Exact
Compute against itself gave identical output on both thin-line clips.

### B. Half-source pyramid

Pass 1 samples the center of each 2×2 source block with one GL_LINEAR OES tap into `RGBA8`,
applying PQ tone mapping when required. The intermediate is `1920×1080` for 4K and `2560×1080`
for `5120×2160`. Pass 2 uses the exact area weights over the intermediate RGB grid. The half-size
sampling removes the deliberate gaps of the earlier model-relative pyramid. It still combines
pixels before PQ conversion and before resolving fractional model-grid edges. Check geometry
and reuse directly on the same frames rather than assuming equivalence from full coverage.

The first 4K run used the original graph to match Section 6. The first pass wrote a
`1920×1080` RGBA8 target, and the second used integer texel fetches with exact area weights.
Medians cover 22 warmed submit-to-completion samples on each 24-frame fixture.

| 4K fixture | Exact → half-source median | Worst depth / parallax RMSE | Worst local parallax |
| --- | ---: | ---: | ---: |
| 8-bit SDR | 3.03 → 0.95 ms | 0.38% / 0.38% | 2.13 px |
| Main10 SDR | 9.02 → 1.46 ms | 0.48% / 0.50% | 2.26 px |
| Main10 PQ, cropped/flipped | 10.32 → 1.81 ms | 0.35% / 0.32% | 1.30 px |
| Main10 PQ, native transform | 8.93 → 1.78 ms | 0.37% / 0.38% | 2.49 px |
| Thin SDR | 3.03 → 0.93 ms | 15.09% / 14.52% | 10.24 px |
| Thin PQ | 9.00 → 1.82 ms | 11.87% / 10.23% | 4.80 px |

All 136 candidate reason codes matched and neither path produced an invalid or collapsed
field. The thin SDR and PQ worst temporal parallax errors were 2.43 and 1.69 source pixels
RMS. Replacing the RGBA8 intermediate with RGBA16F still gave worst depth errors of 13.70%
(SDR) and 12.37% (PQ). Increasing intermediate precision does not restore the position of a
line inside a 2×2 block. The 4K RGBA8 intermediate uses 7.91 MiB and took 0.39–0.50 ms to
allocate and synchronize in the fixture. B fails the thin-line gates. Logs, exact fixture
hashes, stage splits and the 16-bit controls are in `optimization/oes-half-source/20261202-093022/`.

### 4K and 5K retest with the promoted model

After merging the four-projection graphs, both preprocessing candidates ran against exact
Compute on the new packaged model. The 4K files match the earlier fixtures. The 5K natural PQ
clip re-encodes the same scene at `5120×2160`. The 5K thin-line fixtures retain one-pixel
features and use the selected `896×384` grid to place the sampling stress patterns. Each cell
reports a median against its paired exact baseline and the worst depth / parallax RMSE.

| Fixture | Odd-phase pairs | Half-source pyramid |
| --- | ---: | ---: |
| 4K natural PQ, crop/flip | 10.37 → 3.84 ms, 0.33% / 0.34% | 10.39 → 1.84 ms, 0.36% / 0.33% |
| 4K thin SDR | 3.04 → 1.57 ms, 2.99% / 2.93% | 3.04 → 0.96 ms, 15.10% / 14.52% |
| 4K thin PQ | 9.05 → 4.38 ms, 5.58% / 5.83% | 8.96 → 1.80 ms, 11.87% / 10.22% |
| 5K natural PQ | 10.81 → 5.45 ms, 0.30% / 0.33% | 10.56 → 2.17 ms, 0.41% / 0.42% |
| 5K thin SDR | 3.98 → 1.96 ms, 2.22% / 2.43% | 3.94 → 1.13 ms, 11.61% / 9.63% |
| 5K thin PQ | 10.87 → 5.45 ms, 5.78% / 5.89% | 10.61 → 2.20 ms, 15.33% / 12.68% |

All 268 candidate reason codes matched across the 288 frame pairs. No field became invalid or
collapsed. The 5K half-source natural PQ clip also exceeded the local-parallax gate at 6.05
source pixels. Both HDR candidates exceed the relaxed thin-line gates. The measured speedups do
not qualify the tested variants for live promotion. Raw timings and frames are in
`optimization/oes-5k-projection/20261202-093725/`.

#### Pairing with separate taps at fractional edges

A follow-up retained odd-phase bilinear pairs on fully covered axes and split a pair on an axis
when both cells contributed but clipped coverage made the weights fractional. It preserved the
current Compute export and model. All 90 candidate reason codes matched across the four 24-frame
fixtures, with zero invalid or collapsed fields.

| PQ fixture | Exact → split-edge median | Worst depth / parallax RMSE |
| --- | ---: | ---: |
| 4K natural, crop/flip | 10.32 → 7.47 ms | 0.41% / 0.44% |
| 4K thin | 8.99 → 7.61 ms | 11.23% / 11.23% |
| 5K natural | 10.80 → 9.82 ms | 0.24% / 0.24% |
| 5K thin | 10.84 → 9.82 ms | 10.65% / 10.65% |

Splitting clipped pairs was slower and increased the worst thin-line error relative to the
weighted odd-phase candidate. Keep the exact production path. All runs were offscreen and the
original headset APK was restored and verified. Logs are in
`optimization/oes-pair-exact-edges/20261202-094107/`.

### Four-projection package status

Commit `1b163b73` on `moonlight-noir` promotes the four-projection `.tar.zst` with the tested
manifest pins. The rewrite script now pins its pre-projection inputs independently of the runtime
manifest and regenerates all three promoted models byte-for-byte. The committed APK passed archive
cache repair and fully delegated all three model grids to OpenCL on Galaxy XR, with isolated
median inference times of 7.68, 9.78 and 10.11 ms in increasing width order. The stock-versus-projection APK
pair, built on `fb8fe888` with identical native libraries, remains available in
`optimization/projection-zstd-qualification/allowlist-live/`. Promotion was authorized using
the recorded offscreen evidence. The merged revision passed 1,493 JVM tests, 12 projection and
bundler tests, and Debug and minified Release builds. Live viewing remains a separate check.

The resize and allowlist fixes are landed. Keep the existing disparity shader and close the
one-tap reuse and worker pyramid experiments for the tested variants.

## 8. Main10 sampling without averaging source cells — 2026-12-02

The Galaxy XR’s native Adreno 740 driver exposes both `GL_EXT_YUV_target` and
`GL_QCOM_YUV_texture_gather`. On the four-projection APK, compare exact RGB OES sampling with
direct YUV lookup and component-wise 2×2 gather. Each variant preserves source-cell coverage,
applies limited-range BT.2020 conversion and PQ tone mapping per source cell, and uses the
same RGBA8 export. Gather is tested with the native transform, where decoder and logical source
centers align. The direct YUV variant also runs with the fractional 4K crop. The extension leaves
subsampled chroma reconstruction implementation-dependent.
[EXT_YUV_target](https://registry.khronos.org/OpenGL/extensions/EXT/EXT_YUV_target.txt)
[QCOM_YUV_texture_gather](https://registry.khronos.org/OpenGL/extensions/QCOM/QCOM_YUV_texture_gather.txt)

### Direct YUV and extended RGB values

The initial probes explicitly limited matrix-converted RGB to `[0,1]` before PQ. Direct YUV
took essentially the same time as exact Compute. Gather reduced 4K native PQ completion time
from 9.00 to 5.74 ms, and 5K from 10.82 to 7.30 ms. The clipped variants lost three baseline
reuses on each thin PQ clip and reached up to 6.93% worst depth RMSE. Some natural-clip
parallax outliers also exceeded the gate.

At 4,096 luma positions per thin-line fixture, hardware RGB lookup returned values between
`-0.229` and `1.357`. The unclipped limited-range BT.2020 matrix reproduced the hardware point
samples within `1e-6` per channel. Explicitly limiting that RGB produced errors up to `0.357`
before PQ. On the full area filter, removing pre-PQ clipping reduced direct YUV’s maximum
model-RGB difference from 108 codes to one on both thin clips and restored all baseline reuses.

| Thin PQ fixture | Unclipped variant | Exact → variant median | Worst depth / parallax RMSE | Reuses |
| --- | --- | ---: | ---: | ---: |
| 4K | Direct YUV | 9.05 → 8.98 ms | 2.25% / 2.28% | 19 / 19 |
| 4K | YUV gather | 9.04 → 5.79 ms | 2.43% / 2.58% | 19 / 19 |
| 5K | Direct YUV | 10.78 → 10.80 ms | 2.15% / 2.15% | 19 / 19 |
| 5K | YUV gather | 10.85 → 7.46 ms | 3.06% / 3.11% | 19 / 19 |

No fields became invalid or collapsed. Unclipped gather met the relaxed thin-line RMSE and
temporal gates in these two trials. The gain was 3.25–3.39 ms, below the requested 6–10 ms.
The direct-YUV trial shows how closely the BT.2020 matrix can match OES while preserving
extended RGB, and the range evidence applies to the decoder and tested format. It does not
identify the physical buffer layout. Logs are under
`optimization/oes-yuv-path/20261202-094559/` and `optimization/oes-yuv-range/20261202-094909/`.

### Chroma reconstruction and PQ cost

For the native transform, start each 2×2 group on odd luma coordinates and reconstruct U and V
at each of the four luma centers using quarter-phase weights. Apply the matrix and PQ separately
at those centers. Compare against production exact Compute with the same decoded frames,
four-projection models, postprocessing and shadow reuse history.

| PQ fixture | Exact → reconstructed gather median | Worst depth / parallax RMSE | Max local / temporal RMS parallax error | Reuses |
| --- | ---: | ---: | ---: | ---: |
| 4K thin | 8.98 → 6.27 ms | 1.71% / 1.82% | 1.32 / 0.36 px | 19 / 19 |
| 5K thin | 10.86 → 8.11 ms | 2.34% / 2.30% | 2.78 / 0.62 px | 19 / 19 |
| 4K natural | 8.97 → 6.25 ms | 0.59% / 0.64% | 4.86 / 0.41 px | 0 / 0 |
| 5K natural | 10.81 → 8.05 ms | 0.33% / 0.37% | 2.56 / 0.28 px | 0 / 0 |

Maximum model RGB error was one code on both thin clips and the 4K natural clip, and two
on the 5K natural clip. The 4K natural clip had one reason-code change where both paths
inferred, and exceeded the 3 px local parallax gate on frame 21. All frame flags matched, with
zero invalid or collapsed fields and zero new reuse accepts. Keep exact Compute for production.
The speed gain was 2.70–2.75 ms. Per-frame evidence is in
`optimization/oes-yuv-chroma/20261202-095026/`.

On 32,768 UV component samples per natural clip, quarter-phase interpolation differed from
native direct YUV by 0.046 Main10 code on average (0.625 maximum) at 4K and 0.021 (0.5 maximum)
at 5K. Rounding to an integer after either or both axes increased the error. Timing the same
reconstructed gather with PQ bypassed reduced medians from 6.11 to 5.69 ms at 4K and from 8.13
to 7.59 ms at 5K. The bypass deliberately changes the color and was used only to isolate cost.
It did not run depth or reuse comparison. The original APK and all 11 persistent hashes were
verified after each batch. Logs are in `optimization/oes-yuv-chroma-diagnostics/20261202-095513/`.

## 9. Separable Main10 area filter — 2026-12-02

Horizontal Compute loads native OES and tone maps each source cell. Write unnormalized
horizontal area sums into a `modelWidth × sourceHeight` RGBA32F intermediate. The vertical
pass weights those sums by the original Y coverage and uses the production RGBA8 export.
This processes each source row for a given X footprint once, including rows that straddle
two adjacent model footprints. Grouping additions by row changes floating-point rounding.
The intermediate uses 22.15 MiB at 4K and 29.53 MiB at 5K.

| PQ fixture | Exact → separable median | Worst depth / parallax RMSE | Max local / temporal RMS parallax error | Reuses |
| --- | ---: | ---: | ---: | ---: |
| 4K natural | 9.01 → 4.50 ms | 0.44% / 0.47% | 3.20 / 0.31 px | 0 / 0 |
| 5K natural | 10.81 → 5.78 ms | 0.29% / 0.30% | 2.89 / 0.26 px | 0 / 0 |
| 4K thin | 9.02 → 4.19 ms | 1.31% / 1.30% | 1.08 / 0.33 px | 19 / 19 |
| 5K thin | 10.85 → 5.41 ms | 1.29% / 1.36% | 1.71 / 0.31 px | 19 / 19 |
| 4K natural, crop/flip | 10.38 → 4.54 ms | 0.31% / 0.34% | 0.69 / 0.26 px | 0 / 0 |

The RGB readback differed by one code on 36–400 channels per fixture, out of 18.6–24.8
million. All 113 reuse reason codes and every validity flag matched. The 4K natural fixture
exceeded the 3 px local gate on frame 21. Logs are in
`optimization/oes-separable-main10/20261202-095853/`.

An inline guard tests whether the same FP16-to-RGBA8 export of `color ± 1e-5` changes a
channel. It recomputes that pixel with the original 2D integration when the export differs.
The five horizontal-first tests, and two native natural tests with vertical first, matched
all RGB, depth, parallax and reuse outputs in the tested frames. Natural medians with the
inline horizontal-first guard rose to 5.92 ms at 4K and 7.44 ms at 5K. Vertical first took
6.09 and 7.66 ms on those clips. Thin medians with the horizontal-first guard were 4.27 and
5.48 ms. The guarded 4K crop took 5.96 ms. These results establish equivalence on the measured
fixtures and timing, including the higher guard cost on natural scenes.
Logs are in `optimization/oes-separable-guard/20261202-100103/`.

The sparse guard writes uncertain model coordinates to a GPU queue and dispatches the exact
2D integration over that queue. Timings include clearing the queue header, both separable
passes, indirect dispatch and final output visibility.

| PQ fixture | Exact → sparse guard median | Savings |
| --- | ---: | ---: |
| 4K natural | 9.03 → 5.52 ms | 3.51 ms |
| 5K natural | 10.85 → 7.02 ms | 3.83 ms |
| 4K thin | 9.05 → 4.44 ms | 4.60 ms |
| 5K thin | 10.82 → 5.62 ms | 5.20 ms |
| 4K natural, crop/flip | 10.37 → 5.61 ms | 4.76 ms |

Across 120 decoded frames, the sparse guard matched all 105.3 million model RGB channels,
all depth and disparity outputs, all 113 reuse reason codes and both forced resets. No field
became invalid or collapsed. Splitting the guard recovered about 0.4 ms on the natural clips
and added 0.14–0.17 ms on the thin clips relative to the inline version. Logs are in
`optimization/oes-separable-sparse/20261202-100328/`.

The unguarded filter is faster and misses the local parallax gate on the 4K natural clip.
The horizontal-first guarded filters meet the tested geometry gates and save 3.1–5.4 ms,
below the 6–10 ms target.
Keep the production program. All trials ran offscreen with matched decoded frames at thermal
status 0. The headset APK and all 11 persistent data hashes were verified after each batch.

## 10. Direct access to decoded Main10 planes — 2026-12-02

`c2.qti.hevc.decoder` sent three frames per reader mode from the matched 4K and 5K PQ
clips. Inspect both the Android `Image` format and the underlying `AHardwareBuffer`; only
the latter identifies the allocation the GPU sees.

| MediaCodec output target | Hardware-buffer format at 4K and 5K | Vulkan import format |
| --- | --- | --- |
| GPU-sampled `PRIVATE` ImageReader | `0x7fa30c09` (Qualcomm TP10 UBWC) | External `0x28e`, `VK_FORMAT_UNDEFINED` |
| GPU-sampled P010 reader, no codec color request | `0x7fa30c09` despite the reader's P010 image format | Same external `0x28e` |
| P010 reader with codec `COLOR_FormatYUVP010` | Actual P010, `0x36`, 25.1 MB at 4K and 33.4 MB at 5K | External `0x68`, `VK_FORMAT_UNDEFINED` |
| P010 reader with GPU and CPU-read usage, no codec color request | `0x7fa30c09` | Same external `0x28e` |
| GPU-sampled RGBA 10:10:10:2 reader | Reader rejected the decoder's delivered image on acquire | — |

Both actual decoder formats are opaque to standard Vulkan plane views on this driver.
A synthetic P010 allocation also returned only external `0x68`, while an RGBA8 control
returned a normal Vulkan `VkFormat`. The native decoder-buffer measurements are in
`optimization/decoder-buffer-access/20261202-100935/`.
[Qualcomm TP10 UBWC format definition](https://android.googlesource.com/platform/hardware/qcom/sm7250/display/%2B/refs/heads/android11-d1-release/gralloc/gr_camera_info.h)
[Vulkan external-format rules](https://docs.vulkan.org/spec/latest/chapters/memory.html#memory-external-android-hardware-buffer)

The Adreno 740 OpenCL driver advertises `cl_qcom_ahardwarebuffer_direct_import` and
`cl_qcom_extract_image_plane`. Import the default TP10 UBWC buffer with
`CL_IMAGE_IMPORT_AHB_DIRECT_QCOM`. It resolves to `CL_QCOM_COMPRESSED_TP10` plus
`CL_QCOM_UNORM_INT10`. Both the compressed Y and UV child images were created for each of
three real decoder frames at each resolution. No CPU mapping or pixel copy was involved.
The EGL-to-OpenCL import probe returned `CL_INVALID_VALUE`, including on the RGBA control.
Use the SDK 2.3.2 capability tokens for format queries. The direct-import path only uses
formats listed by that SDK. Logs are in `optimization/decoder-cl-planes/20261202-101456/`.
[Qualcomm Adreno OpenCL SDK](https://softwarecenter.qualcomm.com/catalog/item/Adreno_OpenCL_SDK)

### OpenCL area filter on the imported planes

Give the same latched ImageReader buffer to GLES OES exact Compute and OpenCL. Wait for a
valid decoder acquire fence. Compute with both OpenCL planes and write an RGBA8 hardware buffer
that GLES reads directly. Use the four-projection ZipDepth graphs with the same depth,
parallax and shadow reuse checks. The median includes submission and completion for each leg.
OpenCL source and output import, child view creation and argument setup are measured separately.

On 4K natural PQ, OpenCL standard `pow` took 25.79 ms for the 2D area pass and 21.29 ms for
the separable filter. Changing the transfer functions to `native_powr` gave the following
medians. Each row covers 24 frames and 22 warmed timings. Same-clip timing depends on the
paired workload, so compare medians within rows. All tests stayed at thermal status 0.

| Fixture | OpenCL filter | GLES OES → OpenCL | Worst depth / parallax RMSE | Max local parallax error |
| --- | --- | ---: | ---: | ---: |
| 4K natural PQ | 2D | 5.00 → 4.41 ms | 2.17% / 1.61% | 8.25 px |
| 4K natural PQ | Separable | 4.79 → 2.95 ms | 1.87% / 1.38% | 4.88 px |
| 5K natural PQ | 2D | 6.03 → 5.97 ms | 1.74% / 0.67% | 6.50 px |
| 5K natural PQ | Separable | 6.01 → 3.82 ms | 1.82% / 0.62% | 6.12 px |

OpenCL RGBA8 differences reached 67–69 codes. The natural clips exceeded the local parallax
gate, with zero invalid or collapsed fields and matching reuse reason codes. Benchmark
outputs are in `optimization/decoder-cl-downsample/20261202-102032/` and
`optimization/decoder-cl-native-pq/20261202-102216/`.

### SurfaceTexture versus ImageReader control

With two GLES exact copies per frame and no OpenCL work, the 4K SurfaceTexture and
ImageReader legs took 8.98 and 8.94 ms. At 5K they took 10.78 and 10.74 ms. Full model RGBA8
hashes matched between the two paths on all 24 frames at both resolutions. The 4–5 ms lower OES baseline
in the mixed test was workload-dependent. Direct EGL import by itself did not deliver that gain.

### Chroma sampling and boundary coordinates

At 4K, the original OpenCL chroma sampler returned zero where the raw GLES sampler returned
neutral code 512 at some positions. Incorrect locations recurred in a grid pattern. The Y
plane matched much more closely. At 5K, interior point samples agreed within half a Main10
code while the full resize showed larger errors concentrated along output borders.
Logs are in `optimization/decoder-cl-point/20261202-102421/` and
`optimization/decoder-cl-point-location/20261202-102635/`.
The extra parent/child vector-read program did not compile on this driver and provided no
sampling evidence.

Explicitly clamp the luma index to the source extent and bound the chroma coordinate to the
first and last chroma texel centers. Sample the bounded UV position with `CLK_ADDRESS_NONE`
instead of `CLK_ADDRESS_CLAMP_TO_EDGE`. The maximum model RGB difference fell to one code on
all four fixtures. This test changed both the coordinate bounding and sampler addressing.

| PQ fixture | Paired GLES → OpenCL | Worst depth / parallax RMSE | Max local / temporal RMS parallax error |
| --- | ---: | ---: | ---: |
| 4K natural | 4.80 → 3.00 ms | 0.32% / 0.32% | 1.68 / 0.22 px |
| 5K natural | 5.81 → 3.87 ms | 0.30% / 0.34% | 2.46 / 0.34 px |
| 4K thin | 4.81 → 2.99 ms | 3.98% / 4.09% | 2.63 / 0.49 px |
| 5K thin | 5.95 → 3.83 ms | 3.07% / 2.76% | 8.12 / 0.68 px |

The two natural clips and 5K thin clip pass their respective numerical screening gates.
The 4K thin clip still exceeds the relaxed 3.5% RMSE limits. No fields became invalid or
collapsed, and all 90 reuse reason codes matched. This is an offscreen candidate. The
steady-state import and scheduling cost of a streaming implementation has not been qualified.
The production program remains in use. Logs are in
`optimization/decoder-cl-clamp-chroma/20261202-103001/`.

### Residual precision in the thin PQ fixtures

At 4,096 points on each of four sampled frames per fixture, clamped sampling matched raw
GLES UV in the two thin clips. At each sampled 4K frame, six luma values differed by over
one Main10 code with a maximum of three codes. The 5K luma samples matched. Comparing float
RGB before the FP16/RGBA8 export, the
worst tone-mapped errors were about 0.038 of one RGBA8 code at 4K and 0.007 at 5K.
Switching to standard OpenCL `pow` did not reduce these point errors. `native_powr` and
`native_exp2(native_log2(x) * y)` produced the same measured point results. The residual
geometry difference therefore does not justify switching back to the slower `pow`.
Point results are in `optimization/decoder-cl-pq-point/20261202-103230/`.

An OpenCL `write_imagef` ladder covering all 256 code values was read directly by GLES
from the same shared RGBA8 output. Both the exact code centers and code centers offset by a
quarter code gave the expected bytes in every channel. This rules out a general storage
conversion problem for those inputs. Results are in
`optimization/decoder-cl-output-storage/20261202-103414/`.

The clamped one-pass OpenCL area filter matched the separable filter's measured thin-clip
geometry and RGB mismatch counts at both sizes. For 4K thin it reproduced 3.98% / 4.09%
worst depth / parallax RMSE with the same 19 reuses. Regrouping the sum is therefore not the
cause of this reproducible failure. The one-pass filter took 4.43–4.54 ms at 4K and
5.98–5.99 ms at 5K. The faster separable candidate saves roughly 1.8–2.1 ms against the paired
GLES measurements before about 0.38–0.43 ms of uncached import and child-view setup.
Results are in `optimization/decoder-cl-clamp-chroma/20261202-103502/`. All device test
batches verified the original APK and 11 unchanged persistent data hashes after teardown.

## 11. Match production FP16 export — 2026-12-02

Record the float area result and post-pack value from an instrumented GLES shader, with an
independent draw from the unmodified production shader on the same frame. Adding the
readback changed compiler behavior: the instrumented post-pack float was unchanged from
the pre-pack float for every tested channel. It is therefore unsuitable as the reference
RGBA8 export. The float area mean absolute error versus the OpenCL filter was approximately
`5–7e-6` on 4K thin. The maximum reached `0.00181` before the RGBA8 conversion.

On four sampled frames of each thin PQ clip, all 7,225,344 production output channels
matched FP16 truncation toward zero followed by the original nearest-even RGBA8 rounding.
FP16 nearest-even failed to predict 11,166–46,832 channels per frame. This describes the
measured Adreno shader and driver combination. Logs are in
`optimization/decoder-cl-gles-export/20261202-103936/`.

Replace `convert_half3_rte` with `convert_half3_rtz` in the OpenCL prototype. Compare again
with the unmodified GLES reference, 24 frames per fixture with 22 warmed samples.

| PQ fixture | Paired GLES → OpenCL | Worst depth / parallax RMSE | Max local / temporal RMS parallax error |
| --- | ---: | ---: | ---: |
| 4K natural | 4.79 → 3.00 ms | 0.59% / 0.63% | 3.95 / 0.49 px |
| 5K natural | 5.85 → 3.94 ms | 0.34% / 0.36% | 3.39 / 0.29 px |
| 4K thin | 4.99 → 2.99 ms | 3.05% / 3.16% | 2.41 / 0.68 px |
| 5K thin | 5.83 → 3.89 ms | 2.12% / 2.05% | 3.27 / 0.60 px |

Both thin clips now pass, including both 19-frame reuse sequences. All 90 decisions matched,
and fields stayed valid and noncollapsed. In the 4K natural clip the one-code mismatch count
fell from 917,904 to 61,755 channels. Both natural clips still exceed the 3 px maximum
local-error gate. Logs are in `optimization/decoder-cl-fp16-rtz/20261202-104048/`.

### Recompute only outputs near a quantization boundary

Flag an output when the estimated color plus or minus the guard can cross an output-code
boundary. GLES consumes the provisional image and recomputes the flagged samples from the
original OES frame. An `8e-5` guard in an inline shader marked 7–12% of pixels. The 5K natural
clip still reached 4.07 px local error. Natural paired medians were `5.03 → 5.24 ms` at 4K
and `5.85 → 7.11 ms` at 5K. Logs are in `optimization/decoder-cl-selective-repair/20261202-104250/`.

Compact the marked coordinates on the GPU and recompute through an indirect dispatch with a
`2.8e-4` guard. This meets the tested gates at both resolutions and removes every model RGB
and geometry difference on the 5K thin fixture. The guard marks roughly 37% of the natural
images, and both natural workloads take longer than stock. Timings include both GLES passes
and the OpenCL filtering. Import is an additional 0.39–0.41 ms.

| PQ fixture | Paired GLES → hybrid | Marked median | Worst depth / parallax RMSE | Max local / temporal RMS parallax error |
| --- | ---: | ---: | ---: | ---: |
| 4K natural | 4.85 → 6.25 ms | 36.8% | 0.33% / 0.30% | 1.74 / 0.24 px |
| 5K natural | 6.02 → 8.02 ms | 36.9% | 0.22% / 0.34% | 1.91 / 0.25 px |
| 4K thin | 4.87 → 4.27 ms | 14.9% | 2.17% / 2.14% | 1.74 / 0.52 px |
| 5K thin | 5.78 → 5.38 ms | 15.5% | 0.00% / 0.00% | 0.00 / 0.00 px |

No invalid, collapsed or new reuse outcomes occurred. Keep the single-API path for
production. Logs are in `optimization/decoder-cl-sparse-repair/20261202-104513/`.

### Fuse the separable passes within each OpenCL workgroup

A 16×4 target tile can hold its horizontal sums in 6 KiB of workgroup memory, eliminating
the global intermediate. The fused kernel reproduced the two-pass RGB mismatch counts and
geometry on all four fixtures. Its 3.59–3.73 ms medians at 4K and 4.78–4.86 ms at 5K were
0.59–0.97 ms slower than the corresponding two-pass RTZ results. The 5K cases ran after the
ADB connection recovered. Teardown verified the original APK and 11 unchanged persistent
hashes. Logs are in `optimization/decoder-cl-fused-area/20261202-104642/` and
`optimization/decoder-cl-fused-area/20261202-105143/`.

### Match the native sampling coordinates

Use normalized coordinates and linear filtering for luma. This reproduces all point-sampled
luma values on the 4K natural and thin fixtures, including locations that were off by up to
three Main10 codes with nearest sampling. On 4K thin, the model RGB mismatch count falls
from 92,398 to 23,418. The natural clips still reach 3.67 and 3.87 px maximum local parallax
error. Logs are in `optimization/decoder-cl-filtered-luma/20261202-104808/`.

The imported UV child uses the parent dimensions for normalized coordinates. Feeding the
same normalized values to both planes produces the large color error expected from sampling
chroma at twice the intended position. Halve the bounded normalized UV coordinate to address
the subsampled plane. This reproduces the raw sampled YUV values on all four sampled 4K frames
of both fixtures and on the 5K natural point comparisons. Full resize results against
untouched GLES are below.

| PQ fixture | Paired GLES → OpenCL | Worst depth / parallax RMSE | Max local / temporal RMS parallax error |
| --- | ---: | ---: | ---: |
| 4K natural | 4.87 → 3.18 ms | 0.38% / 0.34% | 2.80 / 0.26 px |
| 5K natural | 5.84 → 4.10 ms | 0.29% / 0.28% | 5.75 / 0.25 px |
| 4K thin | 4.81 → 3.19 ms | 3.03% / 3.04% | 2.54 / 0.60 px |
| 5K thin | 5.94 → 4.11 ms | 2.60% / 2.35% | 3.27 / 0.61 px |

Both 4K fixtures and the 5K thin fixture pass. The 5K natural local error and the target
speedup remain open. No invalid or collapsed fields occurred and all 90 reuse decisions
match. Runs are in `optimization/decoder-cl-normalized-plane-coordinate/20261202-105039/`.

### Cache imported hardware-buffer views

Cache input plane views and RGBA8 output images by Android hardware-buffer ID within the
OpenCL context. Wait for the decoder acquire fence and finish the OpenCL queue before
releasing the current decoder image. Bound the test cache to 12 input IDs and two output IDs.
Over each 24-frame fixture, input views hit 16–17 times and output views hit 22 times.
Median import, view lookup and argument setup dropped from 0.39–0.43 ms to 0.023–0.028 ms.
RGB mismatch counts, depth and parallax metrics and reuse counts matched the uncached run
on all four fixtures. This measures reuse within a single offscreen stream configuration.
Logs are in `optimization/decoder-cl-buffer-cache/20261202-105347/`.

## 12. Findings for Gemini review — 2026-12-02

`moonlight-noir` already contains the four-projection Zstandard model bundle at `1b163b73`.
The open item is a faster 4K/5K HDR model-input path that preserves one-pixel features and
stable stereo geometry. Keep the three promoted models for comparisons. The evidence below
is offscreen on Galaxy XR with native Adreno 740 and hardware `c2.qti.hevc.decoder` playback.

### What the device confirmed

- The default Main10 allocation is Qualcomm TP10 UBWC (`0x7fa30c09`). The vendor OpenCL
  import can create zero-copy luma and UV child views. Vulkan reports an external-only format.
  Switching the decoder consumer from SurfaceTexture to ImageReader plus EGL import produced
  matching GLES outputs and nearly identical standalone timings at 4K and 5K.
- For OpenCL, filter luma at the same normalized coordinates as GLES OES. Bound the chroma
  coordinate at texel centers and halve it because this Qualcomm child image normalizes using
  its parent dimensions. Use `CLK_ADDRESS_NONE` after explicit coordinate clamping. The
  alternative addressing path produced patterned UV zeros. Raw point samples matched after
  coordinate correction on the 4K fixtures and the 5K natural clip.
- On this driver, untouched production GLES export agrees with FP16 truncation toward zero
  followed by nearest-even RGBA8 rounding. Writing diagnostic intermediate values in that GLES
  shader alters the compiler result. Use the untouched shader as the output reference.
- Caching OpenCL imports by hardware-buffer ID brings median import and setup from 0.39–0.43 ms
  to 0.023–0.028 ms. Cached and uncached runs match the quality and reuse metrics.

### Why the 5K peak persists with very small RGB differences

On frame 1 of `pq-natural-5k` (`5120×2160` into `896×384`), normalized two-pass OpenCL
differs from GLES on 2,011 of 1,032,192 RGB channels by at most one code. The disparity
peak is at model coordinate `(435,3)`, with 5.75 source pixels of error and 131 model
pixels exceeding the 3 px screening limit. The input RGB channels at the peak and throughout
its 7×7 neighborhood match. Five channels differ in a 31×31 neighborhood. Determine whether
an issue affects rendered stereo by examining the geometry field and its spatial support,
alongside input RGB and whole-frame RMSE.

| 5K natural variant | Paired GLES → candidate median | Worst depth / parallax RMSE | Peak local disparity error |
| --- | ---: | ---: | ---: |
| Normalized separable OpenCL | 5.99 → 4.15 ms | 0.29% / 0.28% | 5.75 px |
| Single-pass OpenCL, row-major accumulation | 6.02 → 6.07 ms | 0.30% / 0.37% | 2.71 px |
| Separable with FP contraction disabled | 5.99 → 4.17 ms | 0.29% / 0.28% | 5.75 px |
| Separable with `-cl-mad-enable` | 6.00 → 4.16 ms | 0.29% / 0.28% | 5.75 px |
| Separable with standard OpenCL `pow` | 6.02 → 28.00 ms | 0.25% / 0.29% | 3.66 px |

Row-major accumulation passes the 5K natural quality gate with approximately the GLES cost.
The frame-1 row-major result has zero model pixels above 2 source pixels of disparity error.
Across the clip, the row-major and two-pass filters differ by only four in their *counts* of
RGB mismatches against GLES. Their output locations and resulting geometry can differ.
Changing the tested OpenCL multiply-add options has no effect on the tabulated result.
See `optimization/decoder-cl-math-audit/20261202-105645/`.

Each case covers 24 repeatable decoded frames and 22 warmed timing samples, at thermal
status 0. Compare paired timings within each row. Standalone GLES medians of about 9 and
10.8 ms at 4K and 5K are from a different GPU workload. Subtracting a mixed-workload OpenCL
median from those numbers would overstate the measured speedup. Visible stereo, pacing,
depth age, thermal behavior, and the production decoder handoff still require a live stream.

### Selective row-major recomputation passes all four offscreen clips

Keep the two-pass area filter. In its vertical kernel, check whether adding or subtracting
`4e-6` from the normalized color could change any channel's final output code. Write only
the flagged coordinates to an OpenCL buffer. A third OpenCL kernel recomputes those pixels
in the single-pass row-major order using the same shader math and imported Y/UV planes.
The queue reset and third kernel are included in the timing. The hot cache setup adds about
0.03 ms. The guard's error bound is validated empirically on this corpus and driver.

| PQ fixture | Paired GLES → guarded OpenCL median | Mean pixels recomputed | Worst depth / parallax RMSE | Max local / temporal RMS disparity error |
| --- | ---: | ---: | ---: | ---: |
| 4K natural | 4.92 → 3.53 ms | 0.60% | 0.32% / 0.34% | 1.16 / 0.21 px |
| 5K natural | 5.97 → 4.56 ms | 0.59% | 0.30% / 0.37% | 2.71 / 0.31 px |
| 4K thin | 4.82 → 3.33 ms | 0.05% | 2.97% / 2.98% | 2.57 / 0.57 px |
| 5K thin | 5.95 → 4.31 ms | 0.05% | 2.60% / 2.35% | 3.27 / 0.61 px |

All 96 output frame hashes match single-pass OpenCL. Quality comparisons in the table are
against GLES and meet the fixture-specific gates. All 90 reuse decisions match, including
each 19-reuse thin sequence, with zero invalid or collapsed fields. All eight cases ran at
thermal status 0, and teardown verified the original headset APK and all 11 persistent hashes.
The measured saving is 1.39–1.64 ms per frame before cache setup. It falls short of 6–10 ms.
Sources are in `optimization/decoder-cl-association-guard/` (`area.cl`, `run-area.c`,
`make-trial.py`, and `device-ab.py`). The paired timing, per-frame SHA-256 hashes and
repair counts are in `optimization/decoder-cl-association-guard/20261202-105921/`.

For review, focus on the numerical bound across HDR content and driver revisions, and on
how much of the time goes to TP10 sampling versus tone mapping, intermediate traffic and
command submission. A production decision still needs a sustained live comparison with
scene edges, frame pacing, depth age and thermals. The production HDR path is still GLES.

## 13. OpenCL pass profiling and workgroup layout — 2026-12-02

### Horizontal filtering dominates the guarded path

On Galaxy XR, profile the guarded separable OpenCL implementation from Section 12 using
GPU event start and end timestamps. The natural PQ 4K and 5K clips each use 24 decoded frames.
The kernel timings below are medians across frames 19–23. Wall timing uses the normal batch
of 22 warmed rounds. Diagnostic kernels run after the timed comparison using the same latched
hardware-decoded frame.

| Median | 4K natural PQ | 5K natural PQ |
| --- | ---: | ---: |
| GLES exact wall time in the paired run | 4.878 ms | 5.984 ms |
| Guarded OpenCL wall time | 3.560 ms | 4.666 ms |
| Reset repair counter, GPU | 0.005 ms | 0.005 ms |
| Horizontal, GPU | 2.111 ms | 2.790 ms |
| Vertical, GPU | 0.530 ms | 0.702 ms |
| Sparse row-major repair, GPU | 0.228 ms | 0.289 ms |
| Horizontal diagnostic with YUV sampling and RGB matrix, omitting PQ and sRGB transforms | 1.405 ms | 1.756 ms |
| Horizontal diagnostic with synthetic color in place of texture reads | 0.547 ms | 0.736 ms |

The diagnostics retain the horizontal weights and FP32 intermediate write. They change the
instruction mix and dependencies, so the differences estimate the scope of each optimization.
Kernel event durations omit queue gaps and host work. Compare wall times within the same paired
run. The faster horizontal math alone leaves significant texture sampling and intermediate work.

An adjacent-output kernel computed two horizontal results in one thread and shared an overlapping
source sample, keeping each output's accumulation order. All 48 model-input SHA-256 hashes and
repair counts matched the original guarded path. Horizontal GPU time rose from 2.111 to 2.278 ms
at 4K and from 2.790 to 2.992 ms at 5K. Full OpenCL wall times rose from 3.560 to 3.757 ms and
from 4.666 to 4.858 ms. Keep separate output threads. The sweep did not measure register use or
occupancy counters, so the cause of the regression remains unverified.

The reproducible probes and logs are in `optimization/decoder-cl-pass-profile/`, with the
paired run in `20261202-110512/`. The device runner restored the installed APK and verified all
11 persistent hashes.

### Workgroup layout sweep

The same compiled horizontal kernel ran at nine local workgroup shapes on five decoded frames
per natural clip. The sweep rotated the first shape each frame. Vertical and sparse repair
retain their original workgroups.

| Horizontal workgroup | 4K median GPU time | 5K median GPU time |
| --- | ---: | ---: |
| 16×4 (original) | 2.072 ms | 2.758 ms |
| 8×8 | 2.035 ms | 2.716 ms |
| 32×2 | 3.037 ms | 3.385 ms |
| 64×1 | 3.906 ms | 4.755 ms |
| 8×4 | 3.630 ms | 4.846 ms |
| 16×2 | 3.704 ms | 4.926 ms |
| 32×1 | 4.107 ms | 5.254 ms |
| 16×8 | 1.779 ms | 2.365 ms |
| 32×4 | 2.607 ms | 2.690 ms |

The 128-thread `16×8` shape was fastest on both natural fixtures. Workgroup shape mattered
as well as size, with `32×4` slower at the same thread count. Probe and sweep logs are in
`optimization/decoder-cl-horizontal-layout/20261202-110730/`.

### Full offscreen comparison of 16×4 and 16×8

Each fixture used 24 hardware-decoded frames on the four-projection model. The two OpenCL
layouts ran in separate cases with a GLES exact control in each case. Times are GPU-completion
wall times in milliseconds, median / p95, before hot import and argument setup. The GLES column
is the control measured in the `16×8` case. The controls in the `16×4` cases were within 0.03 ms
of the listed medians.

| PQ fixture | GLES exact | OpenCL 16×4 | OpenCL 16×8 | Median saving from layout |
| --- | ---: | ---: | ---: | ---: |
| 4K natural | 5.045 / 5.181 | 3.654 / 3.757 | 3.342 / 3.484 | 0.313 ms |
| 5K natural | 5.970 / 6.115 | 4.659 / 5.058 | 4.282 / 4.480 | 0.377 ms |
| 4K single-pixel lines | 5.027 / 5.121 | 3.537 / 3.693 | 3.167 / 3.389 | 0.369 ms |
| 5K single-pixel lines | 5.972 / 6.103 | 4.420 / 4.676 | 4.124 / 4.370 | 0.297 ms |

Across the two layouts, all 96 model-input SHA-256 hashes and all per-frame repair counts match.
The depth and parallax metrics against GLES reproduce Section 12, including maximum temporal
parallax RMS of 0.57 px at 4K and 0.61 px at 5K for the thin-line clips. All 90 reuse reasons
match, including 19 reuses in each thin sequence. There are zero invalid or collapsed fields.
All eight cases finished at thermal status 0. The runner restored the original APK and checked
11 persistent file hashes. The install-managed `files/profileInstalled` marker is excluded from
that count and its change is visible in the raw manifests.

Use `16×8` for the horizontal stage in follow-up prototypes on this driver. It saves 0.30–0.38 ms
(6.7–10.4%) on top of the guarded path. The measured saving against the same-run GLES controls is
1.69–1.86 ms before hot import and setup. The 6–10 ms target remains open. The isolated shader
measurements in earlier sections are a separate workload and should remain separate in any
speedup claim. The production decision still needs live stereo edges, frame pacing, depth age,
and sustained thermals. No production code or packaged model changed in this experiment.

The source is in `optimization/decoder-cl-horizontal-layout/`. The paired device report, per-frame
model-input hashes and persistent-file manifests are in `20261202-110936/` under that directory.
For Gemini review, the main remaining cost is the horizontal pass over decoded TP10. A reduction
in full-resolution samples or work moved upstream should be measured against these paired controls
and preserve the thin-line behavior. Intermediate packing is a smaller candidate whose benefit
has yet to be measured. Use the decoder fixtures to screen each change before live qualification.

## 14. Sub-1 ms single-pass 4-Rooks (RGSS) OES downsampling — 2026-12-02

### Review disposition on Sections 10–13 and trade-off authorization

1. **Close the OpenCL `ImageReader` / `TP10` direct-plane track (`Sections 10–13`).** The hardware
   investigation conclusively proved two facts: (a) Main10 decoding produces Qualcomm `TP10 UBWC`
   (`0x7fa30c09`), and (b) reading all `8.3M–11.1M` full-resolution pixels still takes
   `3.17–4.28 ms` even with zero-copy OpenCL plane views, cached imports, and `16×8` layout (saving
   only `1.7–1.9 ms` against same-run GLES controls while requiring `ImageReader` handoffs,
   vendor-private OpenCL extensions, and an empirical `4e-6` repair pass). Do not move production
   off `SurfaceTexture` or add cross-API OpenCL preprocessing.
2. **Product trade-off decision (`< 1 ms` budget):** Paying `9.0 ms` (4K HDR) to `13.6 ms`
   (`5120×2160` HDR) on the renderer GL thread ahead of `Near-Reuse` on every captured frame is too
   expensive for live XR streaming. Because `MODEL_INPUT` (`672×384` / `896×384` / `928×384`
   `RGBA8`) only feeds `Near-Reuse` and ZipDepth—never the eye-visible `MATCHED_COLOR` views—we
   explicitly authorize trading strict 49-tap full-footprint equivalence (and minor amplitude shifts
   on synthetic 1-pixel PQ highlights) for a **sub-1 ms single-pass sparse `GL_LINEAR` OES compute
   downsample**, provided natural-scene stereo stays accurate and 1-pixel horizontal/vertical lines
   do not drop into blind sampling gaps or cause false `Near-Reuse` accepts.

### Why single-pass 4-Rooks (`RGSS`) fixes `1344×768`'s blind gaps at `< 1 ms`

In Section 6 (`Offscreen OES pyramid result`), Pass 1 of the `1344×768` pyramid issued `1,032,192`
`GL_LINEAR` OES taps (`4` taps per `672×384` pixel) and completed in **`0.48–0.50 ms` (4K SDR)** and
**`0.97–0.99 ms` (4K Main10 PQ)**, achieving **`0.34–0.39%` worst depth/parallax RMSE** on all
natural and cropped/flipped 4K clips. It failed `thin-sdr` / `thin-pq` (`16.3–18.7%` RMSE) only
because an axis-aligned `2×2` tap grid shares X and Y coordinates across pairs (`step = 5.71 / 2 =
2.86 > 2.0` source texels), leaving `0.86`-texel blind gaps (`hidden` columns/rows in
`make-fixtures.py` received `0.0` weight).

Fusing those **same 4 `GL_LINEAR` OES taps** directly into a **single-pass `ClientSbsModelInputCompute`
shader** (eliminating Pass 2's `0.37–0.69 ms` and `3.94 MiB` intermediate texture) and placing them
in the canonical **4-Rooks / Rotated Grid Supersampling (`RGSS`)** pattern inside `[sourceLo, sourceHi]`
eliminates every horizontal and vertical blind gap at zero extra tap cost:

- **Sub-cell rook offsets** (`1` per quadrant, `1` per `1/8` row and column):
  - `R0 = vec2(0.125, 0.375)`
  - `R1 = vec2(0.375, 0.875)`
  - `R2 = vec2(0.625, 0.125)`
  - `R3 = vec2(0.875, 0.625)`
- **Coverage guarantee for all qualified modes (`downsampleRatio < 8.0` on both axes):**
  At 4K (`3840×2160 → 672×384`, `ratio = 5.714 × 5.625`) and 5K (`5120×2160 → 896×384`,
  `ratio = 5.714 × 5.625`), adjacent rook centers are spaced by `5.714 / 4 = 1.429 < 2.0` source
  texels horizontally and `5.625 / 4 = 1.406 < 2.0` vertically. Because each `GL_LINEAR` OES tap
  covers `2` adjacent texels (`floor` and `ceil`), **no integer source column or row can fall
  between taps** (`hidden = 0` columns and `0` rows).
- **Sampling & export contract:**
  - For each rook offset `r`, compute continuous source position `pos = sourceLo + r * u_downsampleRatio`,
    clamp to first/last texel centers `clamp(pos, vec2(0.5), max(u_sourceSize - vec2(0.5), vec2(0.5)))`,
    normalize by `u_sourceSize`, apply `u_TextureTransform`, sample `texture(u_Texture, uv).rgb`
    with `GL_LINEAR`, and apply `toModelColor(...)` (`tonemapHdr` per tap on HDR, identity on SDR)
    before averaging the 4 samples (`* 0.25`) and writing via the existing FP16 + `roundEven` `RGBA8`
    export.
  - Keep `ratio < 2.0` modes (if ever enabled) on exact/bilinear fallback; for all 6 qualified
    Galaxy XR compute modes (`2560×1440`, `2880×1620`, `3840×2160`, `5120×2160`, `3440×1440`,
    `3840×1080`), `2.81 <= ratio <= 5.71`, so 4-Rooks has dense contiguous 1D coverage on both axes.
  - Sweep `8×8` vs `16×4` workgroup sizes for the 4-Rooks SDR and HDR compute programs (since the
    49-tap loop is gone, register pressure and optimal workgroup shape may shift).

### Required experiments and promotion gates

1. **Offscreen Galaxy XR benchmark & geometry/reuse audit** (on current `moonlight-noir` `1b163b73`
   with the promoted 4-projection `.tar.zst` models, `thermal=0` ABBA paired runs against current
   production exact Compute):
   - Test across 4K 8-bit SDR (`main-8`), 4K Main10 SDR (`main-10`), 4K Main10 PQ natural +
     cropped/flipped (`pq-natural2160`), 5K Main10 PQ natural, plus 4K & 5K `thin-sdr` and
     `thin-pq` (and verify the remaining allowlist modes `2560×1440`, `2880×1620`, `3440×1440`,
     `3840×1080`).
   - Also include a **6-Rooks (`6` taps) diagnostic control** only if 4-Rooks shows unexpected edge
     instability, to document the `4`-tap (`< 1 ms`) vs `6`-tap (`~1.3 ms`) knee.
   - **Screening gates for 4-Rooks promotion:**
     - **Timing target:** 4K 8-bit SDR `≤ 0.60 ms`, **4K Main10 PQ `≤ 1.05 ms`**, 5K Main10 PQ
       `≤ 1.40 ms` (standalone low-clock offscreen submit-to-completion median, comparable to the
       `8.98 ms` / `10.8–13.6 ms` standalone exact Compute baselines).
     - **Natural & cropped/flipped SDR/PQ clips:** Mean range-normalized depth & parallax RMSE
       `≤ 1.0%`, worst-frame RMSE `≤ 2.0%`, `p99` local parallax error `≤ 1.5` source px (and
       report max local error alongside its spatial support, rather than failing on an isolated
       1-LSB pixel butterfly).
     - **Thin-line SDR & PQ stress clips (`thin-sdr`, `thin-pq`):** Confirm the `16–19%` blind-gap
       dropout from `1344×768` is eliminated (expect `~2–7%` RMSE from single-pixel contrast/pre-PQ
       weighting differences, with **zero false `Near-Reuse` accepts** when thin lines appear or
       move, and temporal frame-to-frame parallax RMS `≤ 1.2` source px).
     - **Health invariants:** Zero invalid or collapsed raw fields across all frames.
2. **Matched live 4K HDR Client AI 3D stream comparison on Galaxy XR:**
   - Compare current production exact Compute (`1b163b73`) vs single-pass 4-Rooks Compute in a live
     4K HDR stream (within-session ABBA switchback or back-to-back matched scenes), recording
     `Model input GPU`, `Decision read avg/max`, `Depth result age avg/max`, `LiteRT wall avg/max`,
     `adopt_fps`, `reuse_fps`, `output_fps`, `thermal`, and zero fault counters.
   - If 4-Rooks passes the screening gates above and live stereo check, promote it to
     `moonlight-noir` (updating [ClientSbsShaders.java](../app/src/main/java/com/limelight/utils/ClientSbsShaders.java),
     [ClientSbsModelInputCompute.java](../app/src/main/java/com/limelight/utils/ClientSbsModelInputCompute.java),
     unit/instrumented tests, [docs/android-xr-sbs.md](android-xr-sbs.md), and
     [docs/client-sbs-evaluation.md](client-sbs-evaluation.md)) and restore/verify all persistent
     app-data hashes.

### Galaxy XR offscreen measurements

The probe uses `SurfaceTexture` with hardware HEVC decode, the exact Compute shader from
`1b163b73` as its control, and the promoted four-projection model selected for each source
aspect. The candidate substitutes the four specified linear OES taps before the existing
FP16 and RGBA8 export. All other model, classifier and disparity stages stay the same.
The 6-Rooks diagnostic uses six equal-weight tap centers, with Y-bin order
`[2, 4, 0, 5, 1, 3]` against X bins in ascending order, and a `16×4` group.

The paired test uses the same 24 latched frames and alternates ABBA and BAAB order by frame.
Wall timing ends at `glFinish()`, with 22 warmed samples per variant. The separate standalone
runs use latching and the measured pass only, without readback, classification or inference.
Geometry covers all 24 frames, including hypothetical fresh inference on reused frames.
Reuse histories use the exact path's last accepted frame as the common reference. The local
parallax p99 pools absolute errors in source pixels over every model pixel and frame, rounded
up to the nearest 0.01 px. Per-frame p99 and counts above 1.5 px are in the frame logs.

Ideal 1D bilinear weight enumeration gives zero unweighted rows and columns for 4-Rooks at
all six source/model pairs. At 4K and 5K the minimum aggregate coefficients of a source column
and row are 0.143 and 0.148 respectively, including the quarter weight per tap. The two-bin
lattice used by the 1344×768 pyramid leaves 1,152 source columns and 624 rows unweighted at
4K. Axis support guarantees a response to an isolated row or column in the linear sampling
model. Exact footprint weights and densely packed stripe contrast still differ.

#### Standalone speed and workgroup sweep

| Natural fixture | Exact Compute | 4-Rooks `8×8` | 4-Rooks `16×4` | Required median |
| --- | ---: | ---: | ---: | ---: |
| 4K 8-bit SDR | 3.428 ms | **0.573 ms** | 0.733 ms | ≤ 0.60 ms |
| 4K Main10 PQ | 9.043 ms | 1.448 ms | **1.333 ms** | ≤ 1.05 ms |
| 5K Main10 PQ | 10.850 ms | 1.842 ms | **1.703 ms** | ≤ 1.40 ms |

The fastest layouts save 2.85, 7.71 and 9.15 ms in these respective standalone runs.
The SDR median meets its budget. Both HDR medians exceed theirs. The paired 4K natural runs
also favor `16×4` for PQ at 1.505 ms versus 1.536 ms, with matching quality metrics between
layouts. Standalone and paired timings use separate workloads and should be compared within
their respective tables.

On the 4K thin SDR fixture, the dense vertical stripes appeared on frame 4. Exact changed
35,828 model pixels by over four 8-bit codes in at least one channel. 4-Rooks changed 35,775,
with 35,761 overlapping. Depth/parallax worst-frame RMSE reached 17.11% / 16.92%. Over 113,000
model pixels exceeded 1.5 source pixels of parallax error on that frame. The 4K thin PQ frame 4
changed 35,815 / 35,777 pixels on exact / 4-Rooks, with 35,760 overlapping. Its worst-frame
RMSE reached 11.59% / 11.66%. Worst temporal parallax RMS was 2.74 px in SDR and 2.11 px in PQ.
The stripe response is present in both cases, and the errors extend over large parts of the
stereo field. Correct axis support alone fails to preserve stripe contrast and geometry.

Some single-line moves were already classified as reusable by exact Compute. The comparison
reports both candidate-only accepts against exact and the actual line-transition reasons. The
4K SDR reason changes at frames 4 and 8 are local versus strong rejections. Neither changed the
reuse decision. On frame 19, the moving horizontal line changed only 164 SDR or 60 PQ pixels
with 4-Rooks, versus 328 for exact under the same four-code threshold.

For a full source cell inside a model footprint, the ideal linear line response with 4-Rooks
ranges from 0.816 to 1.327 times exact on X and 0.835 to 1.384 on Y at 4K and 5K. With six bins
these ranges narrow to 0.998–1.020 and 0.996–1.025. This calculation excludes partial edge cells,
chroma reconstruction, and nonlinear HDR conversion. The HDR shader tone maps a bilinear
mixture at each tap, while exact Compute tone maps the contributing source cells individually.
Those operations can produce different contrast around a bright PQ line even when its ideal
linear weight is close.

#### Thin-line audit

Paired median times, worst range-normalized depth / parallax RMSE, and worst temporal parallax
RMS are below. The selected 4-Rooks workgroup is `8×8` for SDR and `16×4` for PQ.

| Fixture | Exact → 4-Rooks | 4-Rooks worst RMSE | 4-Rooks temporal | Exact → 6-Rooks | 6-Rooks worst RMSE | 6-Rooks temporal |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 4K thin SDR | 3.029 → 0.430 ms | 17.11% / 16.92% | 2.74 px | 3.036 → 0.523 ms | 4.61% / 4.42% | 0.78 px |
| 4K thin PQ | 8.794 → 1.512 ms | 11.59% / 11.66% | 2.11 px | 8.767 → 2.028 ms | 8.37% / 8.55% | 1.46 px |
| 5K thin SDR | 3.955 → 0.501 ms | 9.83% / 9.81% | 2.58 px | 3.954 → 0.611 ms | 2.93% / 2.86% | 0.79 px |
| 5K thin PQ | 10.554 → 1.826 ms | 12.90% / 13.08% | 2.72 px | 10.555 → 2.464 ms | 7.25% / 7.25% | 1.43 px |

Both variants preserve all exact accept/reject outcomes on the four stress clips. 4-Rooks
changes four SDR rejection reasons, with no candidate-only reuse. The exact-path history is
shared for the decision comparison. Both variants respond on each transition where exact
changes at least one model pixel by over four RGB codes. Both produce zero invalid and collapsed
fields. 6-Rooks improves SDR temporal stability. Its PQ temporal error still exceeds 1.2 px,
and standalone PQ medians are 1.994 ms at 4K and 2.471 ms at 5K. The extra taps do not qualify
as a fallback under Section 14's HDR timing and geometry requirements.

#### Natural and cropped/flipped audit

The peak column gives the maximum local parallax error in source pixels and the number of
model pixels above 1.5 source pixels in that same frame.

| Fixture | Exact → 4-Rooks median | Mean depth / parallax RMSE | Worst-frame depth / parallax RMSE | Pooled / worst-frame local p99 | Peak px (support) |
| --- | ---: | ---: | ---: | ---: | ---: |
| 4K Main SDR | 3.020 → 0.403 ms | 0.22% / 0.22% | 0.35% / 0.36% | 0.42 / 0.56 px | 1.17 (0) |
| 4K Main SDR crop/flip | 3.330 → 0.394 ms | 0.23% / 0.25% | 0.41% / 0.42% | 0.47 / 1.04 px | 1.45 (0) |
| 4K Main10 SDR | 8.846 → 1.509 ms | 0.22% / 0.23% | 0.38% / 0.40% | 0.45 / 0.92 px | 1.43 (0) |
| 4K Main10 SDR crop/flip | 10.155 → 1.339 ms | 0.21% / 0.22% | 0.35% / 0.33% | 0.40 / 0.61 px | 1.55 (2) |
| 4K Main10 PQ | 8.700 → 1.505 ms | 0.25% / 0.29% | 0.46% / 0.49% | 0.50 / 1.25 px | 3.29 (2,071) |
| 4K Main10 PQ crop/flip | 10.174 → 1.246 ms | 0.21% / 0.21% | 0.36% / 0.37% | 0.37 / 0.54 px | 1.21 (0) |
| 5K Main10 PQ | 10.529 → 1.607 ms | 0.21% / 0.22% | 0.34% / 0.38% | 0.53 / 0.83 px | 2.01 (13) |
| 2560×1440 SDR | 0.834 → 0.343 ms | 0.27% / 0.27% | 0.44% / 0.42% | 0.33 / 0.64 px | 1.25 (0) |
| 2560×1440 PQ | 3.150 → 0.799 ms | 0.26% / 0.28% | 0.50% / 0.52% | 0.39 / 0.96 px | 1.42 (0) |
| 2880×1620 SDR | 1.165 → 0.356 ms | 0.24% / 0.24% | 0.40% / 0.34% | 0.39 / 0.58 px | 1.75 (5) |
| 2880×1620 PQ | 4.591 → 0.887 ms | 0.20% / 0.20% | 0.27% / 0.29% | 0.27 / 0.32 px | 1.82 (28) |
| 3440×1440 SDR | 1.064 → 0.409 ms | 0.28% / 0.29% | 0.44% / 0.39% | 0.48 / 0.64 px | 1.22 (0) |
| 3440×1440 PQ | 4.170 → 1.038 ms | 0.20% / 0.20% | 0.32% / 0.30% | 0.32 / 0.40 px | 2.11 (38) |
| 3840×1080 SDR | 0.988 → 0.404 ms | 0.24% / 0.28% | 0.32% / 0.38% | 0.49 / 0.83 px | 1.54 (3) |
| 3840×1080 PQ | 3.674 → 0.914 ms | 0.26% / 0.27% | 0.39% / 0.44% | 0.44 / 0.61 px | 2.22 (6) |

These natural and crop/flip cases pass the stated geometry gates. The three additional size-pair
fixtures have 12 decoded frames and 10 warm samples each. Their initial 24-frame assertions were
corrected and all six SDR/PQ cases reran with the complete original assets.

#### Disposition

Keep exact Compute for production. The 4-Rooks candidate fails thin-line geometry at every
4K/5K SDR/PQ stress case and misses both standalone HDR budgets. Six taps still miss the HDR
geometry and timing gates. Live streaming validation and promotion to `moonlight-noir` remain
conditional on passing the offscreen gates. The OpenCL `ImageReader` route stays closed under
the review disposition above.

The benchmark verified 39 cases at thermal status 0 before and after, including 28 paired cases
and 11 standalone timings. Across 600 paired frames, all 561 accept/reject outcomes match exact
Compute. Seven 4-Rooks rejection reasons differ. All raw field health checks pass. The original
APK was restored and verified after each batch, along with 11 persistent data hashes.

Reproduction files and fixture hashes are under `optimization/oes-rooks/`. The layout sweep and
standalone controls are in `20261202-111840/`, the 6-Rooks and extended geometry cases are in
`20261202-112309/`, and the three additional sizes are in `20261202-112647/`. `summary.txt` records
the validated cases and excludes the six superseded frame-count assertions.

## 15. Live qualification for 4-Rooks — 2026-12-02

### Scope of the live-test exception

Advance the Section 14 4-Rooks candidate to a matched live 4K HDR Client AI 3D A/B, with `8×8`
workgroups for SDR and `16×4` for HDR. Use the same four taps, model, `SurfaceTexture` path,
per-tap color conversion and FP16/RGBA8 export as the offscreen probe. Keep the exception scoped
to these measurements and this candidate.

- Accept the measured **1.333 ms at 4K Main10 PQ** and **1.703 ms at 5K Main10 PQ** for admission
  to live qualification. The corresponding exact medians were 9.043 and 10.850 ms. These are
  standalone submit-to-completion measurements. Live improvements still need to be measured.
- Report the synthetic dense-stripe block separately. The block occupies frames 4–7. Transitions
  into frame 4 and out at frame 8 belong to the dense-stripe result because the temporal error
  compares adjacent frames. These frames retain their recorded errors. Those errors alone can be
  waived for admission to the live comparison.
- Keep the natural/crop geometry, reuse parity and raw-field health evidence from Section 14.
  All 15 natural and crop/flip cases met their geometry gates. The 561 replay decisions match
  exact Compute under the common reference history. Actual streaming stability and user-visible
  stereo still determine production eligibility.

### What the frame logs support

| Thin fixture, excluding dense-stripe frames 4–7 | Range of per-frame depth RMSE | Range of per-frame full-field parallax RMS |
| --- | ---: | ---: |
| 4K SDR | 0.84–3.94% | 0.17–0.53 px |
| 4K Main10 PQ | 1.08–3.00% | 0.17–0.48 px |
| 5K SDR | 1.12–3.47% | 0.28–0.98 px |
| 5K Main10 PQ | 1.35–3.68% | 0.33–0.71 px |

All tested isolated-line transitions produced a detectable model-input response. The response
can be weaker than exact Compute. On the frame 19 horizontal move, 4K PQ changed 60 pixels by
more than four codes versus 328 for exact. Both histories accepted reuse on that move. The
replay establishes decision parity and detectable response. It does not establish per-pixel
line parity or rule out visible artifacts on repeating patterns. Include those patterns in the
live scene selection alongside ordinary game and desktop edges.

### Live comparison and promotion

1. Use the same paired host, 3840×2160 HDR source, HEVC Main10 decode, Client AI 3D settings and
   four-projection model as the control. Compare exact Compute against 4-Rooks in a single ABBA
   switchback if available, or in back-to-back matched scenes with comparable thermal state.
   Record resolution, HDR transfer, selected model and active shader path with each Stats window.
2. Include ordinary moving scene edges and a repeatable desktop or game view with thin text,
   single-pixel lines and repeating detail. Observe stereo edge placement, depth jumps and any
   shimmer as detail moves. Record user-visible results for both variants.
3. Compare `Model input GPU`, `Decision read` and `Depth result age` avg/max, `LiteRT wall`
   avg/max, `adopt_fps`, `reuse_fps`, `output_fps`, thermal status and fault counters. Attribute
   each result to the observed live windows. Keep the standalone GPU savings with Section 14.
4. Promote to `moonlight-noir` if the live 4K HDR comparison shows faster model-input work with
   stable visible stereo, cadence, thermals and zero additional faults. Record any accepted
   quality trade-off and the exact live revision in the handoff. Commit the qualified shader,
   routing, focused tests and architecture/evaluation docs together. Restore the original APK
   after the comparison and verify its hash and the persistent app data hashes.

### Live 4K HDR result

The switchback build used local `moonlight-noir` at `cf278b6e` and the verified 672×384
four-projection model. The headset first negotiated 1920×1080 for Client AI 3D, independently
of its 4K 2D quality. The operator applied 4K in Client AI 3D. Decoder and renderer logs then
confirmed 3840×2160, BT.2020/ST2084, HEVC Main10 and the expected OpenCL FP16 model backend.

The stream recorded 60 Stats windows over 122 seconds, in exact / 4-Rooks / 4-Rooks / exact
order. Each stable window contains only the assigned shader and no fragment fallback. The
first two windows per leg were excluded from performance summaries. The headset wearer
reported stable stereo edges. The synthetic dense grating was characterized offscreen.

| Live metric | Exact Compute | 4-Rooks |
| --- | ---: | ---: |
| Decision read, median window mean / worst observed | 9.39 / 19.08 ms | 1.21 / 8.09 ms |
| Depth result age, median window mean / worst observed | 25.45 / 40.07 ms | 17.10 / 24.71 ms |
| LiteRT wall, median window mean / worst observed | 13.98 / 19.54 ms | 11.86 / 20.44 ms |
| Latch / adopt / reuse / renderer output FPS, median | 24.06 / 0.98 / 22.94 / 24.00 | 29.95 / 18.44 / 11.35 / 29.94 |
| Android thermal status range | 1–3 | 1–3 |

Host frame delivery and content activity varied. The first exact leg had many reuse-only
windows, so its depth age and LiteRT summaries use the windows with samples. At thermal state 3
and at least 28 latched frames per second, exact and 4-Rooks both submitted about 30 FPS.
Across those six exact and eleven 4-Rooks windows, decision read fell from 6.88 to 1.20 ms
and depth result age fell from 24.29 to 16.41 ms. This run does not isolate a thermal improvement.
The live `Model input GPU` timer reported roughly 0.0012–0.0015 ms with both programs. It did
not resolve shader execution time. Use the offscreen completion timings for the shader cost
and the measured decision read and result age for the live pipeline impact.

Steady windows had zero color-slot skips, flat outputs, invalid or collapsed fields, invalid
reuse and health readback failures. Two flat outputs occurred during the initial exact warmup
just after the live resize. The test APK was replaced with the original package after the stream
closed. The package and 11 persistent data file hashes were verified across restoration.
Comparing pre-stream and post-stream hashes separately shows changes in `computers4.db` and
`xr_current_session_settings.xml`. The restoration step preserves those session changes.

The measurements and stable visual report support promoting 4-Rooks under the accepted
Section 15 trade-off. The processor continues to use the exact area path when the Rooks program
cannot compile. The debug-only ABBA and counters remain in the probe. Logs, model-source
provenance and build overlay are under `optimization/oes-rooks-live/` in the build tree, in the
`20261202-115033/` capture directory and adjoining probe files.

The production package passed the JVM suite, Debug and minified Release builds, and five
Galaxy XR checks. The two GLES checks exercised the exact reference and production 4-Rooks
paths across SDR and HDR. Three isolated ZipDepth cases confirmed complete OpenCL delegation
with the bundled models. Results and APK hashes are in `20261202-150254-promotion/`. That run
restored the original APK and independently matched all 11 persistent data hashes.
