package com.limelight.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.limelight.Game;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.sbs.ClientSbsFrameSlots;
import com.limelight.sbs.ClientSbsV2CoordinateContract;
import com.limelight.ui.ClientSbsRenderSurface;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** The live Client AI 3D strength: what a change invalidates, and when it wakes the GL thread. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = {
        com.limelight.shadows.ShadowMoonBridge.class,
        com.limelight.shadows.ShadowGameManager.class,
})
@LooperMode(LooperMode.Mode.PAUSED)
public final class Stereo3DRendererPopStrengthTest {
    public static final class TestGame extends Game {
    }

    private ClientSbsRenderSurface surface;
    private Stereo3DRenderer renderer;

    @Before
    public void setUp() {
        TestGame game = Robolectric.buildActivity(TestGame.class).get();
        PreferenceConfiguration prefs = PreferenceConfiguration.readPreferences(game);
        prefs.width = 1920;
        prefs.height = 1080;
        surface = mock(ClientSbsRenderSurface.class);
        try (MockedStatic<ClientSbsModelAssetCache> cache =
                     mockStatic(ClientSbsModelAssetCache.class)) {
            renderer = new Stereo3DRenderer(surface,
                    mock(Stereo3DRenderer.OnSurfaceReadyListener.class), game, prefs, false);
        }
    }

    @After
    public void tearDown() {
        ReflectionHelpers.callInstanceMethod(
                ReflectionHelpers.getField(renderer, "frameSource"),
                "shutdownFrameCallbackThread");
    }

    private float requested() {
        Object position = ReflectionHelpers.getField(renderer, "requestedPosition");
        return ReflectionHelpers.getField(position, "depth");
    }

    private float applied() {
        return ReflectionHelpers.getField(renderer, "appliedPopStrength");
    }

    private boolean adopt() {
        return ReflectionHelpers.callInstanceMethod(renderer, "adoptRequestedPopStrength");
    }

    @Test
    public void aNewRendererUsesTheLiveDefault() {
        assertEquals(2.0f, requested(), 0.0f);
        assertEquals(2.0f, applied(), 0.0f);
        // Nothing changed, so the first draw neither rebuilds geometry nor forces a present.
        ReflectionHelpers.setField(renderer, "contractiveDisparityValid", true);
        ReflectionHelpers.setField(renderer, "warpMapValid", true);
        assertFalse(adopt());
        assertTrue(ReflectionHelpers.<Boolean>getField(renderer, "contractiveDisparityValid"));
        assertTrue(ReflectionHelpers.<Boolean>getField(renderer, "warpMapValid"));
    }

    @Test
    public void aStrengthSetOutsideClientSbsIsKeptForTheNextEntryWithoutWakingTheGlThread() {
        renderer.setClientSbsPopStrength(2.3f);

        assertEquals(2.3f, requested(), 0.0f);
        verify(surface, never()).requestRender();
    }

    @Test
    public void aStrengthSetWhileClientSbsPresentsWakesTheGlThreadOncePerChange() {
        ReflectionHelpers.setField(renderer, "clientSbs", true);
        ReflectionHelpers.setField(renderer, "outputSurfaceValidated", true);

        renderer.setClientSbsPopStrength(2.3f);
        renderer.setClientSbsPopStrength(2.3f);

        verify(surface, times(1)).requestRender();
        renderer.setClientSbsPopStrength(2.05f);
        verify(surface, times(2)).requestRender();
    }

    @Test
    public void valuesOutsideTheContractAreIgnored() {
        for (float bad : new float[] {Float.NaN, Float.POSITIVE_INFINITY, 0.0f, 1.49f, 3.51f,
                -1.75f}) {
            renderer.setClientSbsPopStrength(bad);
            assertEquals(2.0f, requested(), 0.0f);
        }
        renderer.setClientSbsPopStrength(ClientSbsV2CoordinateContract.MIN_POP_STRENGTH);
        assertEquals(1.5f, requested(), 0.0f);
        renderer.setClientSbsPopStrength(ClientSbsV2CoordinateContract.MAX_POP_STRENGTH);
        assertEquals(3.5f, requested(), 0.0f);
    }

    @Test
    public void adoptionRebuildsOnlyTheStrengthDependentGeometry() {
        ReflectionHelpers.setField(renderer, "contractiveDisparityValid", true);
        ReflectionHelpers.setField(renderer, "warpMapValid", true);
        ReflectionHelpers.setField(renderer, "matchedOutputPresented", true);
        ReflectionHelpers.setField(renderer, "gpuDepthActive", true);
        ReflectionHelpers.setField(renderer, "gpuDepthTextureId", 11);
        ReflectionHelpers.setField(renderer, "gpuProfileTextureId", 12);
        ReflectionHelpers.setField(renderer, "activeColorFrameLease",
                mock(ClientSbsFrameSlots.Lease.class));
        renderer.setClientSbsPopStrength(2.25f);

        // A pair is on screen, so the change must redraw it.
        assertTrue(adopt());

        assertEquals(2.25f, applied(), 0.0f);
        assertFalse(ReflectionHelpers.<Boolean>getField(renderer, "contractiveDisparityValid"));
        assertFalse(ReflectionHelpers.<Boolean>getField(renderer, "warpMapValid"));
        // The retained depth, its color pair and the reuse bookkeeping stay as they were.
        assertTrue(ReflectionHelpers.<Boolean>getField(renderer, "matchedOutputPresented"));
        assertTrue(ReflectionHelpers.<Boolean>getField(renderer, "gpuDepthActive"));
        assertEquals(11, (int) ReflectionHelpers.<Integer>getField(renderer, "gpuDepthTextureId"));
        assertEquals(12,
                (int) ReflectionHelpers.<Integer>getField(renderer, "gpuProfileTextureId"));
        // One redraw for one change.
        assertFalse(adopt());
    }

    @Test
    public void zeroOnlyChangeInvalidatesBothMapsAndKeepsDepth() {
        ReflectionHelpers.setField(renderer, "contractiveDisparityValid", true);
        ReflectionHelpers.setField(renderer, "warpMapValid", true);
        renderer.setClientSbsPopStrength(2f, 0.40f);
        renderer.setClientSbsPopStrength(2f, 0.41f);
        renderer.setClientSbsPopStrength(2f, -0.21f);
        adopt();
        assertEquals(2f, applied(), 0f);
        assertEquals(0.40f, (float) ReflectionHelpers.getField(renderer, "appliedZero"), 0f);
        assertFalse(ReflectionHelpers.<Boolean>getField(renderer, "contractiveDisparityValid"));
        assertFalse(ReflectionHelpers.<Boolean>getField(renderer, "warpMapValid"));
    }

    @Test
    public void adoptionWithoutDepthOnScreenForcesNoPresent() {
        renderer.setClientSbsPopStrength(2.25f);

        assertFalse(adopt());

        // The value is still adopted, so the first real pair is built with it.
        assertEquals(2.25f, applied(), 0.0f);
    }

    @Test
    public void theDrawLoopAdoptsTheStrengthBeforeDecidingToSubmitAndPassesItToTheConditioner()
            throws IOException {
        String source = rendererSource();
        String draw = source.substring(source.indexOf("private void onDrawFrameLocked"),
                source.indexOf("private boolean adoptRequestedPopStrength()"));
        int adoptResult = draw.indexOf("adoptLatestGpuInferenceResult()");
        int adoptStrength = draw.indexOf("adoptRequestedPopStrength()");
        int submit = draw.indexOf("shouldSubmitClientSbsFrame(");
        assertTrue(adoptResult >= 0 && adoptStrength > adoptResult && submit > adoptStrength);
        assertTrue(draw.contains("&& !strengthChanged)"));

        String prepare = source.substring(source.indexOf("private boolean prepareMatchedDepth()"),
                source.indexOf("private void disableContractiveDisparity("));
        assertTrue(prepare.contains(
                "gpuDepthTextureId, gpuProfileTextureId, appliedPopStrength, appliedZero)"));

        // Telemetry reports the viewer's value in place of the constant.
        String telemetry = source.substring(
                source.indexOf("private SbsDepthTelemetrySnapshot toDepthTelemetry("),
                source.indexOf("private SbsDepthTelemetrySnapshot toDepthTelemetry(") + 1600);
        assertTrue(telemetry.contains("float popStrength = requestedPosition.depth;"));
        assertFalse(source.contains("FIXED_POP_STRENGTH"));
    }

    private static String rendererSource() throws IOException {
        File file = new File("src/main/java/com/limelight/utils/Stereo3DRenderer.java");
        if (!file.isFile()) {
            file = new File("app/src/main/java/com/limelight/utils/Stereo3DRenderer.java");
        }
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
