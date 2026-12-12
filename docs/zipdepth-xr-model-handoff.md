# ZipDepth-XR Model Architecture Review & Execution Plan

This handoff defines the **model-side (`ZipDepth-XR`) optimization plan** to take Client SBS depth inference on Samsung Galaxy XR (`SM-I610`, Adreno 740, `LiteRT 2.3.0` OpenCL FP16) from the current `7.34–9.62 ms` lossless client ceiling into the **`4.4–5.2 ms` (`672×384`) / `5.8–6.8 ms` (`928×384`)** regime via hardware-co-designed architecture changes and knowledge distillation on the local **RTX 5080 (16 GB)**.

Runtime contracts, public tensor ownership, V2 camera rules, and evaluation procedures remain owned by [docs/android-xr-sbs.md](android-xr-sbs.md), [docs/client-sbs-evaluation.md](client-sbs-evaluation.md), [ClientSbsModelManifest.java](../app/src/main/java/com/limelight/utils/ClientSbsModelManifest.java), and [tools/model-sources/README.md](../tools/model-sources/README.md). Do not duplicate production V2 constants into scripts; read them from their owners.

---

## 1. Architectural Review of Shipped `ZipDepth-Base` on Adreno 740

Cross-referencing [architecture.py](../build/zipdepth-repo/zipdepth/model/architecture.py) (`dims=[48, 96, 192, 384]`, `depths=[2, 2, 6, 2]`, `dec_ch=96`, `half_dec_ch=32`, `6.14M` params) against the 110-event Galaxy XR OpenCL profile (`672×384`, adjusted for the `-0.31 ms` `split-mask` rewrite → **`7.34 ms` LiteRT wall / `~5,760 µs` model kernels + `1,090 µs` CL↔GL I/O**) shows five specific architectural mismatches with ML Drift OpenCL on Adreno 740:

| Module (`672×384` grid) | Current Config | GPU Time (`µs`) | Kernel Share | Root Architectural Bottleneck on Adreno 740 OpenCL |
| --- | --- | ---: | ---: | --- |
| **CL↔GL Boundary I/O** | `[1,384,672,3]` → `[1,384,672,1]` | `1,090` | Fixed floor | `697 µs` upload + `393 µs` download. Keep short-side `384`: dropping to `576×320` saved `1.33 ms` but dropped GT Edge F1 from `48.46% → 41.35%`. |
| **Stem + Stage 1** | `3→24→48`, `2× QARep(48)` (`96×168`) | `747` | `13.0%` | `48→48` `3×3` convs (`210 + 209 µs`) stay below ML Drift's Winograd channel threshold and are bandwidth-bound at stride 4. |
| **Stage 2** | `down2` + `2× QARep(96)` + `MultiScale` + `StripPool` (`48×84`) | `748` | `13.0%` | `96→96` `3×3` convs (`201 + 200 µs`) also miss Winograd; `StripPoolingAttention`'s `[48,84]→[48,1]` row pool alone costs `112 µs` (`183 µs` total block). |
| **Stage 3** | `down3` + `6× QARep(192)` + `SE` + `GCB` (`24×42`) | `1,369` | `23.8%` | Uses Winograd (`183 µs` per block), but runs `6` sequential blocks (`1,099 µs`) plus a 10-kernel `GlobalContextBlock` (`116 µs`). |
| **Stage 4 + Neck** | `down4` + `2× QARep(384)` + `SPPF` + `CrossScale` (`12×21`) | `895` | `15.5%` | **Winograd tile cliff:** `ceil(12/4)×ceil(21/4) = 18 < 32` tiles (`24 < 32` even at `928×384`), forcing direct `3×3` (`279 + 276 = 555 µs` — slowest 2 kernels in the model) and holding `~60%` of all parameters (`~3.7M`). |
| **FPN Decoder** | `dec_ch=96` (`288,192,144,96`), `half_dec_ch=32` | `871` | `15.1%` | `fuse1` (`96×168×96`, `275 µs`) + `fuse_half` (`192×336×32`, `429 µs`) = `81%` of decoder cost; post-sum `BatchNorm` cannot be folded into frozen FP16 weights without dynamic-range drift; `groups=4` `24→32` needed block-diagonal densification. |
| **Head + Convex Tail** | `head_half` + `FastConvexUpsample` (`K=9`, post-`split-mask`) | `~1,038` | `18.0%` | `K=9` (`3×3` neighborhood) spans `ceil(9/4) = 3` `PHWC4` (`RGBA16F`) slices per subpixel (`12` slices across `4` subpixels) with `25%` lane waste: `4× SOFTMAX(9)` = `316 µs` + `4× MUL(9) + 4× CONV(9→1)` = `414 µs`. (`base_npu`'s `nn/bilinear` blend avoided unfold but lost `-4.74` Edge F1: `43.48% → 38.74%`.) |

**Math check on `< 5.0 ms` target (`672×384`):** With `~1.09 ms` CL↔GL I/O and `~0.50 ms` dispatch/sync overhead fixed, achieving **`4.4–4.8 ms` LiteRT wall (`~5.0 ms` output-ready)** requires reducing the OpenCL model kernel sum from **`~5,760 µs` to `2,800–3,200 µs`** while keeping the `672×384`, `896×384`, and `928×384` public Float32 NHWC contracts unchanged.

---

## 2. Proposed `ZipDepth-XR` Architecture Changes

Keep the **exact public tensor contract** (`Float32 [1, 384, W, 3] → Float32 [1, 384, W, 1]` for `W ∈ {672, 896, 928}`, raw `[0,1]` RGB input with embedded ImageNet normalization, nonnegative relative inverse-depth output) so **zero Java/JNI renderer shaders or buffer contracts change** aside from manifest hashes, cache keys, and V2 scale priors.

### Five Hardware-Co-Designed Module Changes

1. **`QuadConvexUpsample` (`K=4` Staggered `2×2` Subpixel Convex Gather — replaces `K=9` `3×3` Gather, saves `~0.55–0.62 ms`):**
   - For `2×` upsampling (`half_pixel_centers`), each fine subpixel `(2y + dy, 2x + dx)` with `(dy, dx) ∈ {0,1}²` lies inside the exact `2×2` coarse quad `{(y, x), (y, x + sx), (y + sy, x), (y + sy, x + sx)}` where `sy = -1` if `dy == 0` else `+1`, and `sx = -1` if `dx == 0` else `+1`.
   - Predict 4 independent `1×1` `CONV_2D(hidden → 4)` logit heads from `mask_pred` (`3×3 ConvBNReLU(ch_half → 8)`), apply `SOFTMAX(dim=-1)` over `4` channels, gather each subpixel's `4` coarse depth neighbors via static `3×3` fixed-one-hot convs (or `2×2` asymmetric slice/conv on replicate-padded `depth_half`), compute `CONV_2D(4 → 1, ones)` (`1` RGBA dot product), concat the `4` subpixels, and scatter via `2×2 stride=2 TRANSPOSE_CONV` + `RELU`.
   - **Why it wins:** `4` channels = **1 exact `PHWC4` (`RGBA16F`) slice** (`100%` lane utilization, **`3×` fewer slices** than `K=9`), yet unlike `base_npu`'s `nn/bilinear` blend, every subpixel retains **learned sharp convex selection across foreground/background depth discontinuities**.

2. **Stage 4 Reparameterizable Inverted Bottleneck at `256` Channels (eliminates the `555 µs` Non-Winograd Cliff, saves `~0.55 ms` & `~2.7M` params):**
   - Narrow `dims[3]: 384 → 256` and replace Stage 4's two dense `3×3` `QARepBlock(384)` layers (`279 + 276 = 555 µs`) with two **Inverted Residual / ConvNeXt-Lite blocks**: `ConvBNReLU(256 → 384, 1×1) → RepDWConvBNReLU(384, k=5, groups=384) → ConvBN(384 → 256, 1×1) + residual` (where `RepDWConv` fuses `5×5 + 3×3 + identity` depthwise branches at `fuse_for_inference()`).
   - **Why it wins:** `1×1` pointwise and `5×5` depthwise kernels on `[12, 21]` do **not** depend on ML Drift's `≥ 32`-tile Winograd threshold (`~65 µs` per block vs `278 µs`), expand the effective receptive field (`5×5` vs `3×3`) feeding `LightweightSPPF(256, 256)`, and slash APK model weight size by more than half.

3. **Decoder Pre-Upsample Fused-Branch `UltraLightFusionXR` (`dec_ch=64`, `half_dec_ch=24`, `groups=1`, saves `~0.34 ms`):**
   - Narrow `dec_ch: 96 → 64` (`ch4=192, ch3=128, ch2=96, ch1=64`) and `half_dec_ch: 32 → 24`.
   - Define `UltraLightFusionXR` natively in PyTorch with:
     - `groups = 1` dense `1×1` projections (eliminates the Adreno `densify-group-conv` patch).
     - `proj_low` applied **before** `F.interpolate(..., mode='bilinear', align_corners=False)` natively (eliminates post-export projection commutation).
     - **Per-branch `BatchNorm2d`** (`proj_high = ConvBN(high_ch, out_ch, k=1, act=False)`, `proj_low = ConvBN(low_ch, out_ch, k=1, act=False)`, `out = ReLU(proj_high(x_high) + upsample(proj_low(x_low)))`) so `fuse_for_inference()` folds BN into both `1×1` convs **during training/export** with zero post-sum `MUL + ADD` ops and zero FP16 dynamic-range drift.

4. **Encoder Stages 1–3 Right-Sizing (Two Candidate Tiers to Benchmark on Silicon Before Training):**
   - **Candidate A — `xr_fast` (Primary `< 5 ms` target: projected `~4.4–4.8 ms` wall at `672×384`, `~5.8–6.3 ms` at `928×384`, `~2.4M` params):**
     - `dims = [32, 64, 160, 256]`, `depths = [1, 2, 4, 2]`, `dec_ch = 64`, `half_dec_ch = 24`.
     - Replace Stage-2 `StripPoolingAttention` (`183 µs`) with `ChannelAttention(64)` (`SE`, `~25 µs`), keeping `MinimalMultiScale(64)` (with per-branch `ConvBN` so BN fuses into the two depthwise `3×3` convs!).
     - Keep Stage-3 `ChannelAttention(160)` + `GlobalContextBlock(160)` with exact `1024.0` power-of-two FP16 subnormal protection baked directly into its export forward pass.
   - **Candidate B — `xr_balanced` (Warm-Start Insurance Tier: projected `~5.1–5.5 ms` wall at `672×384`, `~6.6–7.0 ms` at `928×384`, `~3.2M` params):**
     - `dims = [48, 96, 192, 256]`, `depths = [2, 2, 4, 2]`, `dec_ch = 64`, `half_dec_ch = 24`.
     - Replaces `StripPoolingAttention` with `SE(96)` and drops 2 of 6 blocks in Stage 3, allowing **exact weight transfer from `zipdepth_base.pth` for Stem, Stage 1, Stage 2, and 4 Stage-3 blocks** so distillation converges rapidly with minimal risk to fine edge features.

5. **End-to-End Tracked Export Chain (Zero Ad-Hoc FlatBuffer Surgery):**
   - Build all layout-safe static rewrites (`GlobalContextBlock` `1024×`-scaled weighted spatial sum, `QuadConvexUpsample` split `4×` conv heads + transpose scatter, NHWC input / BHWC output) directly into a **single tracked Python export module**, followed only by `onnx2tf` and [convert-tflite-fp16-weights.py](../tools/convert-tflite-fp16-weights.py).

---

## 3. Step-by-Step Execution Plan for Codex

### Phase 0: Commit Current Clean Baseline First
1. Add unit tests for `split_mask` (and rejected malformed mask/slice guards) in [test_rewrite_zipdepth_perf.py](../tools/tests/test_rewrite_zipdepth_perf.py).
2. Remove or fence off the disqualified `tail-sum`, `fold-decoder-bn`, and `pass2` CLI modes in [rewrite-zipdepth-perf.py](../tools/rewrite-zipdepth-perf.py).
3. Run the Python unit tests and Gradle JVM unit tests (`:app:testNonRoot_gameDebugUnitTest`), and commit the `split-mask` + OpenCL program-cache baseline to `moonlight-noir` so `ZipDepth-XR` work starts from a clean working tree.

### Phase 1: Zero-Training Silicon Latency & Delegation Gate on Galaxy XR (Do This *Before* Training)
OpenCL kernel latency on Adreno 740 depends on tensor shapes and operator topology, not trained weights. **Verify real device speed before spending GPU hours training:**
1. Under `build/zipdepth-xr/` (never loose in `app/src/`), implement `ZipDepthXR` (`xr_fast` and `xr_balanced`) with deterministic finite initialization (keep `head_half` bias `+0.5` so untrained outputs are strictly positive and finite) plus `fuse_for_inference()`.
2. Export static `672×384`, `896×384`, and `928×384` FP16-weight TFLite graphs (`Float32` NHWC I/O) and verify bit-clean CPU execution (`ai_edge_litert` builtin resolver, zero Flex/SELECT_TF_OPS) and `< 1e-3` PyTorch-to-FP16-TFLite parity on synthetic/natural inputs.
3. Push candidates via the debug external-checkpoint benchmark path (`ClientSbsGpuInferenceEngine.initializeExternalForBenchmark`, preserving the installed APK and verifying all 11 persistent app-data hashes on Galaxy XR per [docs/client-sbs-evaluation.md](client-sbs-evaluation.md)):
   - Require `LiteRtCompiledModelIsFullyAccelerated() == true` in **1 OpenCL partition** for all 3 shapes.
   - Capture both ABBA unprofiled latency (`LiteRT wall` and `invokeToOutputReady` at `thermal=0`, `LiteRT 2.3.0 Low`) and one diagnostic `PROFILE_EVENT` dump per candidate to confirm:
     - Zero unexpected `reshape`/`transpose`/`strided_slice` bottlenecks in `QuadConvexUpsample`.
     - Stage-3 `160→160` (`xr_fast`) still triggers `winograd_3x3` in ML Drift! *(Critical check: if `160` channels falls below ML Drift's Winograd channel heuristic while `192` uses Winograd, bump `dims[2]` from `160 → 192` immediately before training!)*
   - **Phase 1 Go/No-Go Latency Gate (`672×384` / `896×384` / `928×384` LiteRT wall at `thermal=0`):**
     - `xr_fast`: **`≤ 4.8 ms` / `≤ 6.0 ms` / `≤ 6.3 ms`** (vs `7.34 / 9.27 / 9.62 ms` current baseline).
     - `xr_balanced`: **`≤ 5.5 ms` / `≤ 6.8 ms` / `≤ 7.1 ms`**.
   - Select the fastest candidate whose Stage-3 Winograd and 1-partition delegation are confirmed on silicon.

### Phase 2: Warm-Started Knowledge Distillation on Local RTX 5080 (16 GB)
1. **Provenance & Teacher Licensing Check:**
   - Record exact teacher checkpoint SHA-256s, dataset manifest hashes, random seeds, and package versions from the start per [tools/model-sources/README.md](../tools/model-sources/README.md).
   - *Note on weight licensing:* Upstream `zipdepth_base.pth` was distilled from `Depth Anything V2 Large` (CC-BY-NC-4.0 weights upstream), whereas `Depth Anything V2 Small` and `DepthART-S448` are Apache-2.0. Confirm with the user whether personal/research dual-teacher distillation (`zipdepth_base.pth` + `DA-V2 Large`) is desired (fastest path to maximum quality) or whether strictly Apache-2.0 teachers + synthetic GT are required.
2. **Warm-Start Weight Projection from `zipdepth_base.pth` (`a55910bb...`):**
   - Do **not** train from scratch on 14M images. Initialize the student from **unfused** `zipdepth_base.pth` (`branch_3x3`, `branch_1x1`, BN stats intact!):
     - For `xr_balanced`: copy Stem, Stage 1, Stage 2 (`branch1`/`branch2`), and the top-4 Stage-3 `QARepBlock`s (ranked by block-drop output NRMSE sensitivity on a calibration batch) directly; project Stage-4/Decoder channels via L2/singular-value channel slicing.
     - For `xr_fast`: apply structured channel importance selection from `zipdepth_base.pth` across Stem and Stages 1–3 so RepVGG branches start from pretrained edge/texture filters.
3. **XR-Matched Training Corpus & Input Pipeline (`build/zipdepth-xr/data/`):**
   - Assemble a `100k–250k` multi-domain image/frame index (indoor, outdoor, driving, close-up objects, game/synthetic renders, desktop/UI thin lines) strictly disjoint from the 8 evaluation GT clips (`bonn_*`, `sintel_*`, `tartanair_*`, `vkitti_*` — **verify zero train/eval overlap by path and SHA-256!**).
   - **Train with multi-aspect buckets (`672×384`, `896×384`, `928×384`) and Client SBS input simulation:** include `4-Rooks` bilinear-tap downsampling from higher-res frames + `RGBA8` `/255` quantization in the training augmentation (`p = 0.5` exact area, `p = 0.5` `4-Rooks`) so the student is natively robust to `4-Rooks` phase/contrast characteristics!
4. **Distillation Objective (`bfloat16` + `torch.compile` on RTX 5080):**
   - **Stage A (Warmup / Adapter Alignment, ~15% of steps):** Higher LR (`1e-3`) on modified/new modules (`stage2 SE`, `stage4`, `decoder`, `convex_up`) + `1×1` feature-distillation adapters matching `ZipDepth-Base` features at `(s2, s3, s4, f1, f_half)`; `0.1×` LR (`1e-4`) on warm-started encoder stages.
   - **Stage B (End-to-End Joint Distillation, ~85% of steps, AdamW + Cosine OneCycleLR):**
     - `L_ssi + 2.0 * L_grad` ([depth_loss.py](../build/zipdepth-repo/zipdepth/loss/depth_loss.py), 4 scales) against teacher pseudo-depth.
     - **`L_edge` (Boundary-Weighted Gradient Loss):** `2.0×` weight on pixels where `|∇ teacher_depth|` is in the top 10% of the frame, directly optimizing silhouette sharpness (`Edge F1`) for `QuadConvexUpsample(K=4)`.
     - **`L_scale` (Raw Scale Anchor):** `0.25 * L1(pred, pred_zipdepth_base)` so the student inherits `ZipDepth-Base`'s positive raw inverse-depth scale and avoids near-zero FP16 subnormal drift.
   - Train `xr_fast` first; only train `xr_balanced` if `xr_fast` misses the Phase 3 `Edge F1` gate by `> 1.0` point.

### Phase 3: Offline Ground-Truth Quality, FP16 Parity & V2 Calibration Gates
Evaluate the **actual exported FP16-weight TFLite flatbuffers** (`672×384`, `896×384`, `928×384`) through [evaluate_models.py](../build/client-sbs-model-eval/evaluate_models.py) on the pinned 192-frame, 8-clip GT corpus (`b5ae05688c53...`):

1. **Mandatory Quality & Parity Gates (compared against shipped `ZipDepth-Base` at `384`: `NRMSE 16.268%`, `Qualified Edge F1 43.480%`, `Spearman 82.447%`, `Ordinal 86.081%`, `Polarity 192/192`):**
   - **Polarity:** `192 / 192` (`100%`, zero inverted clips/frames).
   - **Macro NRMSE:** `≤ 16.50%` (no global geometry degradation; aim to beat `16.27%` if using `DA-V2` teacher supervision).
   - **Qualified Edge F1:** `≥ 42.0%` overall (must stay substantially above retired `base_npu` `38.74%`, `DA-V2 XR` `36.40%`, and rejected `576×320`!).
   - **Spearman / Ordinal:** `≥ 82.0%` / `≥ 85.8%`.
   - **Conversion & Device FP16 Fidelity:**
     - Eager fused PyTorch vs FP32 TFLite mean range-NRMSE `≤ 1e-5`.
     - Eager fused PyTorch vs FP16-weight TFLite (CPU) mean range-NRMSE `≤ 0.20%`.
     - Galaxy XR OpenCL FP16 output vs CPU reference mean range-NRMSE `≤ 0.50%`, `100%` finite nonnegative pixels after `NaN` buffer prefill, and `0` invalid/collapsed V2 fields across all natural + thin-line stress clips.
2. **V2 Adaptive Camera Calibration Audit:**
   - Generate paired 192-frame predictions for `ZipDepth-XR` and run [calibrate-zipdepth-v2-scale.py](../tools/calibrate-zipdepth-v2-scale.py) (`--mode adaptive-audit` and scale fit against `host_hybrid_fused`) to verify collapse-floor margins and compute exact per-bucket `calibratedRawScale` priors if the raw scale shifted.

### Phase 4: Sustained Thermal, Live 4K HDR Switchback & Reproducible Packaging
1. **Sustained Offscreen 4K60 & 4K90 Main10 HDR Renderer Benchmark on Galaxy XR:**
   - Run the headless `7680×2160` real-renderer switchback (`ZipDepth-Base` → `ZipDepth-XR` → `ZipDepth-XR` → `ZipDepth-Base`, 60s legs) measuring `LiteRT wall`, `Captured slot to depth adoption`, `KGSL GPU busy %`, GPU clock residency, and peak-GPU/AP HAL temperatures.
   - Verify whether the `~40%` reduction in OpenCL kernel load keeps sustained 4K60 HDR below `thermal = 3` (or significantly lowers `Depth result age` under load).
2. **On-Head Live 4K HDR Qualification:**
   - Run a worn-headset ABBA live 4K HDR comparison checking moving foreground silhouettes, thin UI/text edges, stereo comfort, `Near-Reuse` stability, and zero fault counters, restoring the user's installed APK and verifying all 11 persistent app-data hashes afterward.
3. **Complete Provenance & Promotion (Only After Passing All Gates):**
   - Check in the tracked deterministic exporter, dependency lockfile, unit tests under `tools/tests/`, and complete checkpoint/exporter provenance in [tools/model-sources/README.md](../tools/model-sources/README.md).
   - Bundle the three static graphs with [bundle-client-sbs-models.py](../tools/bundle-client-sbs-models.py) (updating manifest IDs/SHA-256s/operator counts/program-cache keys in [ClientSbsModelManifest.java](../app/src/main/java/com/limelight/utils/ClientSbsModelManifest.java), [ClientSbsGpuInferenceEngine.java](../app/src/main/java/com/limelight/utils/ClientSbsGpuInferenceEngine.java), [docs/android-xr-sbs.md](android-xr-sbs.md), and [docs/client-sbs-evaluation.md](client-sbs-evaluation.md)).
