package com.limelight.sbs;

/** Compute shaders for the ZipDepth-calibrated, host-style contractive disparity field. */
final class ClientSbsGpuDisparityShaders {
    static final float CONTAINER_LIMIT = ClientSbsV2CoordinateContract.CONTAINER_LIMIT;
    static final float MAX_VERTICAL_SHEAR = 2.0f;
    static final float VERTICAL_MAJORANT_SHARE = 0.75f;
    static final float MAX_HORIZONTAL_SLOPE = 0.5f;
    /** Lines per workgroup; the processor's dispatch count and the GLSL layout share it. */
    static final int LOCAL_SIZE = 32;
    private static final int SCAN_LANES = 64;
    // One line uses at most 12 bytes per sample and 16 bytes per lane in shared memory.
    private static final int MAX_SCAN_LINE_LENGTH = 928;
    /**
     * The viewer's strength, read by the two programs that map raw depth to parallax. It takes
     * the place of a compiled-in literal in the same product, so choosing 1.75 gives the same
     * Float32 result: {@code 1.75 * 0.00375} rounds to one value whether a compiler folds it in
     * single or double precision or the GPU multiplies it per sample.
     */
    private static final String POP_STRENGTH_UNIFORM = "uniform highp float uPopStrength;\n"
            + "uniform highp float uZeroAdjustment;\n";

    private ClientSbsGpuDisparityShaders() {
    }

    static boolean supportsCooperativeScan(int width, int height) {
        return width <= MAX_SCAN_LINE_LENGTH && height <= MAX_SCAN_LINE_LENGTH;
    }

    static String cooperativeVertical(int width, int height) {
        validateSize(width, height);
        return header(width, height, SCAN_LANES)
                + "uniform highp sampler2D uDepthTexture;\n"
                + "uniform highp sampler2D uProfileTexture;\n"
                + POP_STRENGTH_UNIFORM
                + rawV2CandidateFunctions()
                + cooperativeScan(true);
    }

    static String cooperativeHorizontal(int width, int height) {
        validateSize(width, height);
        return header(width, height, SCAN_LANES)
                + "uniform highp sampler2D uVerticalConditioned;\n"
                + cooperativeScan(false);
    }

    private static String cooperativeScan(boolean vertical) {
        String coordinates = vertical ? "ivec2(line, p)" : "ivec2(p, line)";
        return "layout(r32f, binding = 0) uniform writeonly highp image2D uOutput;\n"
                + "const int LINE_LENGTH = " + (vertical ? "FIELD_HEIGHT" : "FIELD_WIDTH") + ";\n"
                + "const int LANES = " + SCAN_LANES + ";\n"
                + "const int CHUNK_LENGTH = (LINE_LENGTH + LANES - 1) / LANES;\n"
                + "shared float samples[LINE_LENGTH];\n"
                + "shared vec2 forward[LINE_LENGTH];\n"
                + "shared vec4 endpoints[LANES];\n"
                + "const vec2 EMPTY = vec2(-1e10, 1e10);\n"
                + "void main() {\n"
                + "  int lane = int(gl_LocalInvocationID.x);\n"
                + "  int line = int(gl_WorkGroupID.x);\n"
                + (vertical ? cameraReadiness() : "")
                + "  float step = " + floatLiteral(vertical ? MAX_VERTICAL_SHEAR : MAX_HORIZONTAL_SLOPE)
                + " / float(FIELD_WIDTH);\n"
                + "  for (int p = lane; p < LINE_LENGTH; p += LANES) {\n"
                + "    samples[p] = " + (vertical
                    ? "ready ? disparityCandidate(line, p, camera.x, camera.z) : 0.0"
                    : "texelFetch(uVerticalConditioned, " + coordinates + ", 0).r") + ";\n"
                + "  }\n"
                + "  barrier();\n"
                + "  int begin = lane * CHUNK_LENGTH;\n"
                + "  int end = min(begin + CHUNK_LENGTH, LINE_LENGTH);\n"
                + "  vec4 edge = vec4(EMPTY, EMPTY);\n"
                + "  if (begin < LINE_LENGTH) {\n"
                + "    edge = vec4(vec2(samples[begin]), vec2(samples[end - 1]));\n"
                + "    for (int p = begin + 1; p < end; p++) {\n"
                + "      float left = samples[p];\n"
                + "      float right = samples[end - (p - begin) - 1];\n"
                + "      edge.x = max(left, edge.x - step);\n"
                + (vertical ? "      edge.y = min(left, edge.y + step);\n" : "")
                + "      edge.z = max(right, edge.z - step);\n"
                + (vertical ? "      edge.w = min(right, edge.w + step);\n" : "")
                + "    }\n"
                + "  }\n"
                + "  endpoints[lane] = edge;\n"
                + "  barrier();\n"
                // Both input fields are bounded by the display container. The extra 0.002
                // covers rounding in the vertical blend and the repeated decay, so an
                // endpoint this far away cannot win against the nearest local sample.
                + "  int reach = int(ceil(" + floatLiteral(2 * CONTAINER_LIMIT + 0.002f) + " / step));\n"
                + "  for (int stride = 1; stride < LANES && stride * CHUNK_LENGTH < reach; stride *= 2) {\n"
                + "    vec4 local = endpoints[lane];\n"
                + "    vec2 lo = lane >= stride ? endpoints[lane - stride].xy : EMPTY;\n"
                + "    vec2 hi = lane + stride < LANES ? endpoints[lane + stride].zw : EMPTY;\n"
                + "    vec4 incoming = vec4(lo, hi);\n"
                // Float subtraction is monotone, so every merge can compare its local
                // extremum with the decayed incoming one. Replaying each Float32 step
                // preserves the serial recurrence's rounding. Once dominated, it stays so.
                + "    for (int n = 0; n < stride * CHUNK_LENGTH; n++) {\n"
                + "      if (!(incoming.x > local.x || incoming.z > local.z"
                + (vertical ? " || incoming.y < local.y || incoming.w < local.w" : "") + ")) break;\n"
                + "      incoming += vec4(-step, step, -step, step);\n"
                + "    }\n"
                + "    if (begin < LINE_LENGTH) {\n"
                + "      local.xz = max(local.xz, incoming.xz);\n"
                + (vertical ? "      local.yw = min(local.yw, incoming.yw);\n" : "")
                + "    }\n"
                + "    barrier();\n"
                + "    endpoints[lane] = local;\n"
                + "    barrier();\n"
                + "  }\n"
                + "  if (begin >= LINE_LENGTH) return;\n"
                + "  vec2 f = lane == 0 ? EMPTY : endpoints[lane - 1].xy;\n"
                + "  for (int p = begin; p < end; p++) {\n"
                + "    f.x = max(f.x - step, samples[p]);\n"
                + (vertical ? "    f.y = min(f.y + step, samples[p]);\n" : "")
                + "    forward[p] = f;\n"
                + "  }\n"
                + "  vec2 b = lane == LANES - 1 ? EMPTY : endpoints[lane + 1].zw;\n"
                + "  for (int p = end - 1; p >= begin; p--) {\n"
                + "    b.x = max(b.x - step, samples[p]);\n"
                + (vertical ? "    b.y = min(b.y + step, samples[p]);\n" : "")
                + "    float upper = max(forward[p].x, b.x);\n"
                + (vertical ? "    float lower = min(forward[p].y, b.y);\n"
                    + "    float result = " + floatLiteral(VERTICAL_MAJORANT_SHARE) + " * upper + "
                    + floatLiteral(1.0f - VERTICAL_MAJORANT_SHARE) + " * lower;\n" : "    float result = upper;\n")
                + "    imageStore(uOutput, " + coordinates + ", vec4(result, 0.0, 0.0, 1.0));\n"
                + "  }\n"
                + "}\n";
    }

    static String verticalForward(int width, int height) {
        validateSize(width, height);
        return header(width, height)
                + "uniform highp sampler2D uDepthTexture;\n"
                + "uniform highp sampler2D uProfileTexture;\n"
                + POP_STRENGTH_UNIFORM
                + "layout(rgba32f, binding = 0) uniform writeonly highp image2D "
                + "uEnvelopeScratch;\n"
                + rawV2CandidateFunctions()
                + "void storeEnvelope(int x, int y, float upper, float lower, "
                + "float candidate) {\n"
                + "  imageStore(uEnvelopeScratch, ivec2(x, y), "
                + "vec4(upper, lower, candidate, 0.0));\n"
                + "}\n"
                + "void main() {\n"
                + "  int x = int(gl_GlobalInvocationID.x);\n"
                + "  if (x >= FIELD_WIDTH) return;\n"
                + cameraReadiness()
                + "  float step = " + floatLiteral(MAX_VERTICAL_SHEAR)
                + " / float(FIELD_WIDTH);\n"
                + "  float candidate = ready ? disparityCandidate(x, 0, camera.x, "
                + "camera.z) : 0.0;\n"
                + "  float upper = candidate;\n"
                + "  float lower = candidate;\n"
                + "  storeEnvelope(x, 0, upper, lower, candidate);\n"
                + "  for (int y = 1; y < FIELD_HEIGHT; y++) {\n"
                + "    candidate = ready ? disparityCandidate(x, y, camera.x, "
                + "camera.z) : 0.0;\n"
                + "    upper = max(candidate, upper - step);\n"
                + "    lower = min(candidate, lower + step);\n"
                + "    storeEnvelope(x, y, upper, lower, candidate);\n"
                + "  }\n"
                + "}\n";
    }

    static String verticalFinish(int width, int height) {
        validateSize(width, height);
        return header(width, height)
                + "uniform highp sampler2D uEnvelopeScratch;\n"
                + "layout(r32f, binding = 0) uniform writeonly highp image2D "
                + "uVerticalConditioned;\n"
                + "void storeConditioned(int x, int y, float backwardUpper, "
                + "float backwardLower) {\n"
                + "  vec2 forward = texelFetch(uEnvelopeScratch, ivec2(x, y), 0).rg;\n"
                + "  float upper = max(forward.x, backwardUpper);\n"
                + "  float lower = min(forward.y, backwardLower);\n"
                + "  float conditioned = " + floatLiteral(VERTICAL_MAJORANT_SHARE)
                + " * upper + " + floatLiteral(1.0f - VERTICAL_MAJORANT_SHARE)
                + " * lower;\n"
                + "  imageStore(uVerticalConditioned, ivec2(x, y), "
                + "vec4(conditioned, 0.0, 0.0, 1.0));\n"
                + "}\n"
                + "void main() {\n"
                + "  int x = int(gl_GlobalInvocationID.x);\n"
                + "  if (x >= FIELD_WIDTH) return;\n"
                + "  float step = " + floatLiteral(MAX_VERTICAL_SHEAR)
                + " / float(FIELD_WIDTH);\n"
                + "  int y = FIELD_HEIGHT - 1;\n"
                + "  float candidate = texelFetch(uEnvelopeScratch, ivec2(x, y), 0).b;\n"
                + "  float backwardUpper = candidate;\n"
                + "  float backwardLower = candidate;\n"
                + "  storeConditioned(x, y, backwardUpper, backwardLower);\n"
                + "  for (int reverseY = FIELD_HEIGHT - 2; reverseY >= 0; reverseY--) {\n"
                + "    candidate = texelFetch(uEnvelopeScratch, "
                + "ivec2(x, reverseY), 0).b;\n"
                + "    backwardUpper = max(candidate, backwardUpper - step);\n"
                + "    backwardLower = min(candidate, backwardLower + step);\n"
                + "    storeConditioned(x, reverseY, backwardUpper, backwardLower);\n"
                + "  }\n"
                + "}\n";
    }

    static String horizontalForward(int width, int height) {
        validateSize(width, height);
        return header(width, height)
                + "uniform highp sampler2D uVerticalConditioned;\n"
                + "layout(r32f, binding = 0) uniform writeonly highp image2D "
                + "uFinalParallax;\n"
                + "void main() {\n"
                + "  int y = int(gl_GlobalInvocationID.x);\n"
                + "  if (y >= FIELD_HEIGHT) return;\n"
                + "  float step = " + floatLiteral(MAX_HORIZONTAL_SLOPE)
                + " / float(FIELD_WIDTH);\n"
                + "  float forward = texelFetch(uVerticalConditioned, ivec2(0, y), 0).r;\n"
                + "  imageStore(uFinalParallax, ivec2(0, y), "
                + "vec4(forward, 0.0, 0.0, 0.0));\n"
                + "  for (int x = 1; x < FIELD_WIDTH; x++) {\n"
                + "    float candidate = texelFetch(uVerticalConditioned, "
                + "ivec2(x, y), 0).r;\n"
                + "    forward = max(candidate, forward - step);\n"
                + "    imageStore(uFinalParallax, ivec2(x, y), "
                + "vec4(forward, 0.0, 0.0, 0.0));\n"
                + "  }\n"
                + "}\n";
    }

    static String horizontalFinish(int width, int height) {
        validateSize(width, height);
        return header(width, height)
                + "uniform highp sampler2D uVerticalConditioned;\n"
                // The preceding dispatch publishes the forward R32F field. This invocation
                // owns one complete row and reads each forward pixel before replacing it;
                // no other invocation reads or writes that pixel during this reverse pass.
                + "layout(r32f, binding = 0) uniform highp image2D uFinalParallax;\n"
                + "void storeFinal(int x, int y, float backward) {\n"
                + "  float forward = imageLoad(uFinalParallax, ivec2(x, y)).r;\n"
                + "  imageStore(uFinalParallax, ivec2(x, y), "
                + "vec4(max(forward, backward), 0.0, 0.0, 1.0));\n"
                + "}\n"
                + "void main() {\n"
                + "  int y = int(gl_GlobalInvocationID.x);\n"
                + "  if (y >= FIELD_HEIGHT) return;\n"
                + "  float step = " + floatLiteral(MAX_HORIZONTAL_SLOPE)
                + " / float(FIELD_WIDTH);\n"
                + "  int x = FIELD_WIDTH - 1;\n"
                + "  float backward = texelFetch(uVerticalConditioned, "
                + "ivec2(x, y), 0).r;\n"
                + "  storeFinal(x, y, backward);\n"
                + "  for (int reverseX = FIELD_WIDTH - 2; reverseX >= 0; reverseX--) {\n"
                + "    float candidate = texelFetch(uVerticalConditioned, "
                + "ivec2(reverseX, y), 0).r;\n"
                + "    backward = max(candidate, backward - step);\n"
                + "    storeFinal(reverseX, y, backward);\n"
                + "  }\n"
                + "}\n";
    }

    private static String header(int width, int height) {
        return header(width, height, LOCAL_SIZE);
    }

    private static String header(int width, int height, int localSize) {
        return "#version 310 es\n"
                + "precision highp float;\n"
                + "precision highp int;\n"
                + "layout(local_size_x = " + localSize
                + ", local_size_y = 1, local_size_z = 1) in;\n"
                + "const int FIELD_WIDTH = " + width + ";\n"
                + "const int FIELD_HEIGHT = " + height + ";\n";
    }

    private static String cameraReadiness() {
        return "  vec4 camera = texelFetch(uProfileTexture, ivec2(0, 0), 0);\n"
                + "  bool ready = camera.w > 0.5\n"
                + "      && !isnan(camera.w) && !isinf(camera.w)\n"
                + "      && !isnan(camera.x) && !isinf(camera.x)\n"
                + "      && !isnan(camera.z) && !isinf(camera.z)\n"
                + "      && camera.z > 0.0;\n";
    }

    private static String rawV2CandidateFunctions() {
        return "float boundDisplayParallax(float requested) {\n"
                + "  if (isnan(requested) || isinf(requested)) return 0.0;\n"
                + "  return clamp(requested, -" + floatLiteral(CONTAINER_LIMIT) + ", "
                + floatLiteral(CONTAINER_LIMIT) + ");\n"
                + "}\n"
                + "float rawV2Parallax(float rawDepth, float zero,\n"
                + "    float inverseAmplitude) {\n"
                + "  if (isnan(rawDepth) || isinf(rawDepth)) return 0.0;\n"
                + "  float coordinate = (rawDepth - zero) * inverseAmplitude;\n"
                + "  if (isnan(coordinate) || isinf(coordinate)) return 0.0;\n"
                + "  float requested = uPopStrength"
                + " * " + floatLiteral(ClientSbsV2CoordinateContract.PARALLAX_PER_POP)
                + " * (coordinate + uZeroAdjustment);\n"
                + "  return boundDisplayParallax(requested);\n"
                + "}\n"
                + "float disparityCandidate(int x, int y, float zero,\n"
                + "    float inverseAmplitude) {\n"
                + "  float rawDepth = texelFetch(uDepthTexture, ivec2(x, y), 0).r;\n"
                + "  return rawV2Parallax(rawDepth, zero, inverseAmplitude);\n"
                + "}\n";
    }

    private static String floatLiteral(float value) {
        return String.format(java.util.Locale.US, "%.8f", value);
    }

    private static void validateSize(int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Disparity field dimensions must be positive");
        }
    }
}
