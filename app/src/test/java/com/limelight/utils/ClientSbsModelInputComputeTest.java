package com.limelight.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ClientSbsModelInputComputeTest {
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
