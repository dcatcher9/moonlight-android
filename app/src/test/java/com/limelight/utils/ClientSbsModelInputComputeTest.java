package com.limelight.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ClientSbsModelInputComputeTest {
    @Test
    public void allQualifiedSourceSizesUseTheirCurrentModelGrid() {
        int[][] sources = {
                {2560, 1440}, {2880, 1620}, {3840, 2160},
                {5120, 2160}, {3440, 1440}, {3840, 1080}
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
    public void adjacentSizesAndUnqualifiedModelGridsUseTheFragmentPath() {
        assertFalse(ClientSbsModelInputCompute.supportsSource(1920, 1080, 672, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(3440, 1442, 928, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(5120, 2160, 928, 384));
        assertFalse(ClientSbsModelInputCompute.supportsSource(3840, 2160, 672, 386));
    }
}
