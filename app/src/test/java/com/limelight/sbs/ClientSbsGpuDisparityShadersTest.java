package com.limelight.sbs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ClientSbsGpuDisparityShadersTest {
    @Test
    public void shaderPipelinePreservesTheHostStructuralConstants() {
        String verticalForward = ClientSbsGpuDisparityShaders.verticalForward(672, 384);
        String verticalFinish = ClientSbsGpuDisparityShaders.verticalFinish(672, 384);
        String horizontalForward = ClientSbsGpuDisparityShaders.horizontalForward(672, 384);
        String horizontalFinish = ClientSbsGpuDisparityShaders.horizontalFinish(672, 384);

        assertTrue(verticalForward.startsWith("#version 310 es"));
        assertTrue(verticalForward.contains("const int FIELD_WIDTH = 672;"));
        assertTrue(verticalForward.contains("const int FIELD_HEIGHT = 384;"));
        assertTrue(verticalForward.contains("2.00000000 / float(FIELD_WIDTH)"));
        assertTrue(verticalForward.contains("boundDisplayParallax"));
        assertTrue(verticalForward.contains("0.04000000"));
        assertTrue(verticalForward.contains("clamp(requested, -0.04000000, 0.04000000)"));
        assertTrue(verticalForward.contains("rawV2Parallax"));
        assertTrue(verticalForward.contains("camera.w > 0.5"));
        assertTrue(verticalForward.contains("!isnan(camera.z) && !isinf(camera.z)"));
        assertTrue(verticalForward.contains("camera.z > 0.0"));
        assertTrue(verticalForward.contains("disparityCandidate(x, 0, camera.x, camera.z)"));
        assertTrue(verticalForward.contains("(rawDepth - zero) * inverseAmplitude"));
        assertTrue(verticalForward.contains("uniform highp float uPopStrength;"));
        assertTrue(verticalForward.contains(
                "float requested = uPopStrength * 0.00375000 * coordinate;"));
        assertFalse(verticalForward.contains("1.75"));
        assertFalse(verticalForward.contains("uInverseRawCoordinateScale"));
        assertFalse(verticalForward.contains("hostV2Curve"));
        assertFalse(verticalForward.contains("pointwiseContainer"));
        assertFalse(verticalForward.contains("sqrt("));
        assertFalse(verticalForward.contains("exp("));
        assertFalse(verticalForward.contains("log("));
        assertFalse(verticalForward.contains("bestv2RawShift"));
        assertFalse(verticalForward.contains("uSourceSize"));
        assertFalse(verticalForward.contains("max(stereo.z"));
        assertTrue(verticalFinish.contains("0.75000000 * upper + 0.25000000 * lower"));
        assertTrue(horizontalForward.contains("0.50000000 / float(FIELD_WIDTH)"));
        assertTrue(horizontalFinish.contains("max(forward, backward)"));
        assertTrue(horizontalFinish.contains("layout(r32f, binding = 0)"));
    }

    @Test
    public void horizontalScratchReusesFinalR32fWithoutAliasingTheVerticalInput() {
        String forward = ClientSbsGpuDisparityShaders.horizontalForward(33, 17);
        String reverse = ClientSbsGpuDisparityShaders.horizontalFinish(33, 17);
        assertTrue(forward.contains("layout(r32f, binding = 0)"));
        assertTrue(forward.contains("imageStore(uFinalParallax"));
        assertFalse(forward.contains("rgba32f"));
        assertFalse(reverse.contains("uEnvelopeScratch"));
        assertTrue(reverse.contains("imageLoad(uFinalParallax, ivec2(x, y)).r"));
        assertTrue(reverse.contains("texelFetch(uVerticalConditioned"));
        assertTrue(reverse.contains("int y = int(gl_GlobalInvocationID.x)"));
        assertFalse(reverse.contains("writeonly"));
    }

    @Test
    public void cpuReferenceMakesASevereCliffContractiveInBothAxes() {
        float[][] candidate = new float[4][64];
        for (int y = 0; y < candidate.length; y++) {
            for (int x = 0; x < candidate[y].length; x++) {
                candidate[y][x] = ((x / 8 + y) & 1) == 0 ? -0.04f : 0.04f;
            }
        }
        float[][] conditioned = condition(candidate);
        float verticalStep = ClientSbsGpuDisparityShaders.MAX_VERTICAL_SHEAR
                / candidate[0].length;
        float horizontalStep = ClientSbsGpuDisparityShaders.MAX_HORIZONTAL_SLOPE
                / candidate[0].length;

        for (int y = 0; y < conditioned.length; y++) {
            for (int x = 1; x < conditioned[y].length; x++) {
                assertTrue(Math.abs(conditioned[y][x] - conditioned[y][x - 1])
                        <= horizontalStep + 1.0e-6f);
                assertTrue(conditioned[y][x]
                        <= ClientSbsGpuDisparityShaders.CONTAINER_LIMIT + 1.0e-6f);
                assertTrue(conditioned[y][x]
                        >= -ClientSbsGpuDisparityShaders.CONTAINER_LIMIT - 1.0e-6f);
            }
        }
        for (int y = 1; y < conditioned.length; y++) {
            for (int x = 0; x < conditioned[y].length; x++) {
                assertTrue(Math.abs(conditioned[y][x] - conditioned[y - 1][x])
                        <= verticalStep + 1.0e-6f);
            }
        }
    }

    @Test
    public void cpuReferenceLeavesAnAlreadyAdmissiblePlaneUnchanged() {
        float[][] candidate = new float[4][7];
        for (int y = 0; y < candidate.length; y++) {
            for (int x = 0; x < candidate[y].length; x++) {
                candidate[y][x] = -0.01f + x * 0.001f + y * 0.0005f;
            }
        }
        float[][] conditioned = condition(candidate);
        for (int y = 0; y < candidate.length; y++) {
            for (int x = 0; x < candidate[y].length; x++) {
                assertEquals(candidate[y][x], conditioned[y][x], 1.0e-6f);
            }
        }
    }

    @Test
    public void linearCameraShiftPreservesAdmissibleReliefThroughConditioning() {
        float[][] first = new float[3][8];
        float[][] shifted = new float[3][8];
        float gain = ClientSbsV2CoordinateContract.DEFAULT_POP_STRENGTH
                * ClientSbsV2CoordinateContract.PARALLAX_PER_POP;
        for (int y = 0; y < first.length; y++) {
            for (int x = 0; x < first[y].length; x++) {
                // Unit amplitude and every value inside the +/-0.04 container: the linear V2
                // mapping is gain * (raw - zero).
                float raw = 1.0f + x * 0.25f;
                first[y][x] = gain * (raw - 1.0f);
                shifted[y][x] = gain * (raw - 1.5f);
                assertTrue(Math.abs(first[y][x]) < ClientSbsV2CoordinateContract.CONTAINER_LIMIT);
            }
        }
        float[][] conditioned = condition(first);
        float[][] shiftedConditioned = condition(shifted);
        for (int y = 0; y < first.length; y++) {
            for (int x = 0; x < first[y].length; x++) {
                assertEquals(first[y][x], conditioned[y][x], 1.0e-7f);
                assertEquals(first[y][x] - 0.5f * gain,
                        shiftedConditioned[y][x], 1.0e-7f);
                if (x > 0) {
                    assertEquals(0.25f * gain,
                            shiftedConditioned[y][x] - shiftedConditioned[y][x - 1],
                            1.0e-7f);
                }
            }
        }
    }

    @Test
    public void strengthIsAUniformOfBothRawMappingProgramsAndOfNoOther() {
        String[] mapping = {
                ClientSbsGpuDisparityShaders.cooperativeVertical(672, 384),
                ClientSbsGpuDisparityShaders.verticalForward(672, 384),
        };
        for (String shader : mapping) {
            assertEquals(1, occurrences(shader, "uniform highp float uPopStrength;"));
            assertEquals(1, occurrences(shader,
                    "float requested = uPopStrength * 0.00375000 * coordinate;"));
            // The former literal is gone, so no program holds a second, stale strength.
            assertFalse(shader.contains("1.75"));
        }
        String[] others = {
                ClientSbsGpuDisparityShaders.cooperativeHorizontal(672, 384),
                ClientSbsGpuDisparityShaders.verticalFinish(672, 384),
                ClientSbsGpuDisparityShaders.horizontalForward(672, 384),
                ClientSbsGpuDisparityShaders.horizontalFinish(672, 384),
        };
        for (String shader : others) {
            assertFalse(shader.contains("uPopStrength"));
            assertFalse(shader.contains("1.75"));
        }
    }

    /**
     * The shader used to hold {@code 1.75000000 * 0.00375000 * coordinate}; it now multiplies
     * the uniform, in the same left-to-right order. A GLSL compiler was free to fold the two
     * literals in single or in double precision, or to leave the product to the GPU. All three
     * give the same Float32 gain, so the default strength multiplies each coordinate by the
     * value the former shader did.
     */
    @Test
    public void defaultStrengthGivesTheSameFloat32GainAsTheFormerLiteral() {
        float strength = ClientSbsV2CoordinateContract.DEFAULT_POP_STRENGTH;
        float perPop = ClientSbsV2CoordinateContract.PARALLAX_PER_POP;
        // Both literals as the shader text spelled them.
        assertEquals(Float.floatToIntBits(1.75f),
                Float.floatToIntBits(Float.parseFloat("1.75000000")));
        assertEquals(Float.floatToIntBits(perPop),
                Float.floatToIntBits(Float.parseFloat("0.00375000")));

        int runtime = Float.floatToIntBits(strength * perPop);
        int foldedInFloat = Float.floatToIntBits(1.75f * 0.00375f);
        int foldedInDouble = Float.floatToIntBits((float) (1.75 * 0.00375));
        assertEquals(foldedInFloat, runtime);
        assertEquals(foldedInDouble, runtime);
        // The decimal the product stands for is itself that same float.
        assertEquals(runtime, Float.floatToIntBits(0.0065625f));
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test(expected = IllegalArgumentException.class)
    public void shaderRejectsEmptyFields() {
        ClientSbsGpuDisparityShaders.verticalForward(0, 384);
    }

    private static float[][] condition(float[][] source) {
        int height = source.length;
        int width = source[0].length;
        float verticalStep = ClientSbsGpuDisparityShaders.MAX_VERTICAL_SHEAR / width;
        float horizontalStep = ClientSbsGpuDisparityShaders.MAX_HORIZONTAL_SLOPE / width;
        float[][] forwardUpper = new float[height][width];
        float[][] forwardLower = new float[height][width];
        float[][] vertical = new float[height][width];
        float[][] horizontalForward = new float[height][width];
        float[][] result = new float[height][width];

        for (int x = 0; x < width; x++) {
            float upper = source[0][x];
            float lower = source[0][x];
            forwardUpper[0][x] = upper;
            forwardLower[0][x] = lower;
            for (int y = 1; y < height; y++) {
                upper = Math.max(source[y][x], upper - verticalStep);
                lower = Math.min(source[y][x], lower + verticalStep);
                forwardUpper[y][x] = upper;
                forwardLower[y][x] = lower;
            }
            upper = source[height - 1][x];
            lower = source[height - 1][x];
            for (int y = height - 1; y >= 0; y--) {
                if (y != height - 1) {
                    upper = Math.max(source[y][x], upper - verticalStep);
                    lower = Math.min(source[y][x], lower + verticalStep);
                }
                float globalUpper = Math.max(forwardUpper[y][x], upper);
                float globalLower = Math.min(forwardLower[y][x], lower);
                vertical[y][x] = ClientSbsGpuDisparityShaders.VERTICAL_MAJORANT_SHARE
                        * globalUpper
                        + (1.0f - ClientSbsGpuDisparityShaders.VERTICAL_MAJORANT_SHARE)
                        * globalLower;
            }
        }

        for (int y = 0; y < height; y++) {
            float majorant = vertical[y][0];
            horizontalForward[y][0] = majorant;
            for (int x = 1; x < width; x++) {
                majorant = Math.max(vertical[y][x], majorant - horizontalStep);
                horizontalForward[y][x] = majorant;
            }
            majorant = vertical[y][width - 1];
            for (int x = width - 1; x >= 0; x--) {
                if (x != width - 1) {
                    majorant = Math.max(vertical[y][x], majorant - horizontalStep);
                }
                result[y][x] = Math.max(horizontalForward[y][x], majorant);
            }
        }
        return result;
    }
}
