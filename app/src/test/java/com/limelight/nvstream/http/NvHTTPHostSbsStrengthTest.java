package com.limelight.nvstream.http;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = {com.limelight.shadows.ShadowMoonBridge.class})
public class NvHTTPHostSbsStrengthTest {
    private static String serverInfo(String value) {
        return "<root status_code=\"200\">"
                + (value == null ? ""
                        : "<HostSbsStrengthV1Supported>" + value + "</HostSbsStrengthV1Supported>")
                + "</root>";
    }

    @Test
    public void advertisementRequiresAnAuthenticatedExactOne() throws Exception {
        assertTrue(NvHTTP.isHostSbsStrengthV1Supported(serverInfo("1"), true));
        assertFalse(NvHTTP.isHostSbsStrengthV1Supported(serverInfo("1"), false));
        assertFalse(NvHTTP.isHostSbsStrengthV1Supported(serverInfo("0"), true));
        assertFalse(NvHTTP.isHostSbsStrengthV1Supported(serverInfo("2"), true));
        assertFalse(NvHTTP.isHostSbsStrengthV1Supported(serverInfo("true"), true));
        assertFalse(NvHTTP.isHostSbsStrengthV1Supported(serverInfo(null), true));
    }

    @Test
    public void theGammaAdvertisementDoesNotStandInForIt() throws Exception {
        String gammaOnly = "<root status_code=\"200\">"
                + "<StreamGammaV1Supported>1</StreamGammaV1Supported></root>";
        assertFalse(NvHTTP.isHostSbsStrengthV1Supported(gammaOnly, true));
    }
}
