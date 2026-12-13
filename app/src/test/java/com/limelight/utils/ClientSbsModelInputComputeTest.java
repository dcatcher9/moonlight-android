package com.limelight.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ClientSbsModelInputComputeTest {
    @Test
    public void portraitFoldingRequiresExactContentAndWholePaddingColumns() {
        assertTrue(ClientSbsModelInputCompute.supportsPortrait(1080, 1920, 672, 384, 216));
        assertTrue(ClientSbsModelInputCompute.supportsPortrait(2160, 3840, 672, 384, 216));
        assertTrue(ClientSbsModelInputCompute.supportsPortrait(2160, 5120, 672, 384, 162));
        assertFalse(ClientSbsModelInputCompute.supportsPortrait(1440, 3440, 672, 384, 161));
        assertFalse(ClientSbsModelInputCompute.supportsPortrait(1081, 1920, 672, 384, 216));
        assertFalse(ClientSbsModelInputCompute.supportsPortrait(810, 1920, 672, 384, 162 + 1));
        assertFalse(ClientSbsModelInputCompute.supportsPortrait(815, 1920, 672, 384, 163));
        assertFalse(ClientSbsModelInputCompute.supportsPortrait(180, 320, 672, 384, 216));
        assertFalse(ClientSbsModelInputCompute.supportsPortrait(3456, 6144, 672, 384, 216));
        assertFalse(ClientSbsModelInputCompute.supportsPortrait(3840, 2160, 672, 384, 672));
    }

    @Test
    public void everyPortraitColumnHasExactlyOneWriterIncludingRepeatedFolds() {
        int width = 672;
        for (int content = 2; content < 384; content += 2) {
            int period = 2 * content;
            int pad = (width - content) / 2;
            String shader = ClientSbsShaders.createPortraitModelInputCompute(
                    width, 384, content, 8, 8, false);
            assertTrue(shader.contains("ivec2(" + content + ", 384)"));
            assertTrue(shader.contains("const int pad = " + pad + ";"));
            assertTrue(shader.contains("const int period = " + period + ";"));
            assertTrue(shader.contains("sampleModelFootprint(sourceLo, sourceHi)"));
            assertFalse(shader.contains("sampleRooks"));
            int[] owners = new int[width];
            java.util.Arrays.fill(owners, -1);
            for (int i = 0; i < content; i++) {
                for (int start : new int[]{(pad + i) % period, (pad + period - 1 - i) % period}) {
                    for (int x = start; x < width; x += period) {
                        assertTrue(owners[x] < 0);
                        owners[x] = i;
                    }
                }
            }
            for (int x = 0; x < width; x++) {
                int phase = Math.floorMod(x - pad, period);
                assertTrue(owners[x] == Math.min(phase, period - 1 - phase));
            }
        }
    }

    @Test
    public void directDownsampleSizesUseTheirCurrentModelGrid() {
        int[][] sources = {
                {2560, 1440}, {2880, 1620}, {3840, 2160},
                {5120, 2160}, {3440, 1440}, {3840, 1080},
                {1920, 1080}, {2560, 1080}, {3840, 1600}, {5120, 1440}, {4480, 2520}
        };
        for (int[] source : sources) {
            ClientSbsModelManifest model = ClientSbsModelManifest.forStream(
                    ClientSbsModelManifest.ZIPDEPTH_BASE_FP16_ID,
                    source[0] / (float) source[1]);
            assertTrue(source[0] + "x" + source[1], ClientSbsModelInputCompute.supportsSource(
                    source[0], source[1], model.getInputWidth(), model.getInputHeight()));
        }
    }

    @Test
    public void bothAxisRatiosMustBeBetweenTwoAndSevenPointFiveInclusive() {
        assertTrue(ClientSbsModelInputCompute.supportsSource(1344, 768, 672, 384));
        assertTrue(ClientSbsModelInputCompute.supportsSource(5040, 2880, 672, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(1343, 768, 672, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(1344, 767, 672, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(5041, 2880, 672, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(5040, 2881, 672, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(5374, 3070, 672, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(3840, 2160, 704, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(3840, 2160, 672, 386));
    }
}
