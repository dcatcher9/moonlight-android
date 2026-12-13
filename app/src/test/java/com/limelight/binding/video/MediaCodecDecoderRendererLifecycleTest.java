package com.limelight.binding.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.app.Activity;
import android.media.MediaCodec;
import android.view.Surface;

import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.PreferenceConfiguration;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

import java.time.Duration;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Decoder lifecycle edges that need a renderer but no real MediaCodec. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, shadows = {
        com.limelight.shadows.ShadowMoonBridge.class,
        com.limelight.shadows.ShadowGameManager.class,
})
@LooperMode(LooperMode.Mode.PAUSED)
public final class MediaCodecDecoderRendererLifecycleTest {
    private final MediaCodec codec = mock(MediaCodec.class);
    private MediaCodecDecoderRenderer renderer;

    @Before
    public void setUp() {
        Activity activity = Robolectric.buildActivity(Activity.class).get();
        MediaCodecHelper.initialize(activity, "Test renderer");
        PreferenceConfiguration prefs = new PreferenceConfiguration();
        prefs.videoFormat = PreferenceConfiguration.FormatOption.FORCE_H264;
        renderer = new MediaCodecDecoderRenderer(
                activity, prefs, null, 0, false, false, false, "Test renderer", null);
    }

    @After
    public void tearDown() {
        renderer.cleanup();
    }

    private static Surface validSurface() {
        Surface surface = mock(Surface.class);
        when(surface.isValid()).thenReturn(true);
        return surface;
    }

    @Test
    public void zeroRedrawRateFallsBackToAPositiveDecoderRate() {
        renderer.setRenderTarget(validSurface());

        // No decoder is registered, so setup() stops after recording the stream parameters.
        renderer.setup(MoonBridge.VIDEO_FORMAT_H264, 1920, 1080, 0);

        int refreshRate = ReflectionHelpers.getField(renderer, "refreshRate");
        assertEquals(60, refreshRate);
    }

    @Test
    public void evenOutputThreadUsesAcknowledgedFpsAndPreservesPhaseForUnchangedFps()
            throws InterruptedException {
        PreferenceConfiguration prefs = ReflectionHelpers.getField(renderer, "prefs");
        prefs.framePacing = PreferenceConfiguration.FRAME_PACING_EVEN;
        ReflectionHelpers.setField(renderer, "videoDecoder", codec);
        LinkedBlockingQueue<long[]> observed = new LinkedBlockingQueue<>();
        Semaphore resume = new Semaphore(0);
        doAnswer(call -> {
            // Probe the renderer thread's active pacer, then hold this dequeue across the ACK.
            HostTimestampFramePacer pacer = ReflectionHelpers.getField(renderer, "frameTimingPacer");
            observed.add(new long[] {pacer.spacedReleaseNs(0, 0), pacer.spacedReleaseNs(0, 0)});
            try {
                resume.acquire();
            } catch (InterruptedException stopping) {
                Thread.currentThread().interrupt();
            }
            return MediaCodec.INFO_TRY_AGAIN_LATER;
        }).when(codec).dequeueOutputBuffer(any(MediaCodec.BufferInfo.class), anyLong());

        renderer.updateStreamGeometry(1920, 1080, 30);
        renderer.start();
        try {
            int previousFps = 0;
            for (int fps : new int[] {30, 60, 60, 90, 30}) {
                if (previousFps != 0) {
                    renderer.updateStreamGeometry(1920, 1080, fps);
                    resume.release();
                }
                long[] releases = observed.poll(5, TimeUnit.SECONDS);
                assertNotNull("Renderer did not reach output dequeue", releases);
                long spacing = 1_000_000_000L / fps * 4 / 5;
                assertEquals(previousFps == fps ? 2 * spacing : 0, releases[0]);
                assertEquals(spacing, releases[1] - releases[0]);
                previousFps = fps;
            }
        } finally {
            renderer.stop();
        }
    }

    @Test
    public void burstReplacesOnlyTheWaitingPictureAndPreservesItsReleaseSlot() {
        HostTimestampFramePacer pacer = beginBurst();
        LinkedBlockingQueue<MediaCodecDecoderRenderer.DecodedOutputBuffer> pending =
                ReflectionHelpers.getField(renderer, "outputBufferQueue");
        assertEquals(1, pending.size());
        long slot = pending.element().releaseTimeNs;
        assertEquals(111_000_000L + (1_000_000_000L / 90 * 4 / 5), slot);
        for (int i = 3; i <= 5; i++) {
            long arrival = (109 + 2L * i) * 1_000_000L;
            renderer.queueEvenPacedOutput(i, i * 1000L,
                    pacer.releaseTimeNs(i * 11L, arrival), arrival);
            assertEquals(1, pending.size());
            assertEquals(i, pending.element().index);
            assertEquals(slot, pending.element().releaseTimeNs);
            verify(codec).releaseOutputBuffer(i - 1, false);
            verify(codec, never()).releaseOutputBuffer(i - 1, true);
        }
        // No more arrivals: the last usable picture must still be shown, not discarded.
        releaseDue();
        assertTrue(pending.isEmpty());
        verify(codec).releaseOutputBuffer(5, true);
        verify(codec, never()).releaseOutputBuffer(5, false);
        assertEquals(3, (int) ReflectionHelpers.getField(renderer, "evenPacingBurstReplaced"));
    }

    @Test
    public void transitionDuringBurstRechecksTheGateAndDoesNotReplaceWithRejectedOutput() {
        HostTimestampFramePacer pacer = beginBurst();
        DecoderModeTransitionGate gate = ReflectionHelpers.getField(renderer, "modeTransitionFrameGate");
        gate.begin(2);
        renderer.queueEvenPacedOutput(3, 3000, pacer.releaseTimeNs(33, 115_000_000L), 115_000_000L);
        verify(codec).releaseOutputBuffer(3, false);
        verify(codec, never()).releaseOutputBuffer(2, false);
        releaseDue();
        verify(codec).releaseOutputBuffer(2, false);
        verify(codec, never()).releaseOutputBuffer(2, true);
        assertEquals(0, (int) ReflectionHelpers.getField(renderer, "evenPacingBurstReplaced"));
    }

    @Test
    public void catchUpDoesNotReplaceTheFirstOutputOpeningATransition() {
        HostTimestampFramePacer pacer = beginBurst();
        releaseDue();
        DecoderModeTransitionGate gate = ReflectionHelpers.getField(renderer, "modeTransitionFrameGate");
        gate.begin(2);
        assertTrue(gate.markTargetSurfaceReady());
        assertEquals(DecoderModeTransitionGate.InputDecision.NEED_IDR, gate.evaluateInput(3, false));
        assertTrue(gate.prepareIdrOutput(4, true, 4000));
        assertTrue(gate.markIdrAccepted(4, true, 4000));
        renderer.queueEvenPacedOutput(4, 4000, pacer.releaseTimeNs(44, 116_000_000L), 116_000_000L);
        renderer.queueEvenPacedOutput(5, 5000, pacer.releaseTimeNs(55, 118_000_000L), 118_000_000L);
        assertTrue(pacer.catchingUp());
        LinkedBlockingQueue<MediaCodecDecoderRenderer.DecodedOutputBuffer> pending =
                ReflectionHelpers.getField(renderer, "outputBufferQueue");
        assertEquals(2, pending.size());
        assertEquals(4, pending.element().index);
        assertFalse(pending.element().catchUpFrame);
        verify(codec, never()).releaseOutputBuffer(4, false);
        assertEquals(DecoderModeTransitionGate.OutputDecision.ACCEPT_AND_OPEN,
                gate.evaluateOutput(4000));
    }

    @Test
    public void olderDecoderPtsAndLiveRateChangeCannotSupersedeTheCurrentSlot() {
        HostTimestampFramePacer pacer = beginBurst();
        LinkedBlockingQueue<MediaCodecDecoderRenderer.DecodedOutputBuffer> pending =
                ReflectionHelpers.getField(renderer, "outputBufferQueue");
        renderer.queueEvenPacedOutput(3, 1999, pacer.releaseTimeNs(33, 115_000_000L), 115_000_000L);
        assertEquals(2, pending.size());
        assertEquals(2, pending.element().index);
        MediaCodecDecoderRenderer.resetFrameTiming(30, pending, 140_000_000L);
        for (MediaCodecDecoderRenderer.DecodedOutputBuffer output : pending) {
            assertFalse(output.catchUpFrame);
        }
    }

    private HostTimestampFramePacer beginBurst() {
        ReflectionHelpers.setField(renderer, "videoDecoder", codec);
        HostTimestampFramePacer pacer = MediaCodecDecoderRenderer.resetFrameTiming(90, null, 0);
        ReflectionHelpers.setField(renderer, "frameTimingPacer", pacer);
        pacer.releaseTimeNs(0, 0);
        renderer.queueEvenPacedOutput(1, 1000, pacer.releaseTimeNs(11, 111_000_000L), 111_000_000L);
        releaseDue();
        verify(codec).releaseOutputBuffer(1, true);
        renderer.queueEvenPacedOutput(2, 2000, pacer.releaseTimeNs(22, 113_000_000L), 113_000_000L);
        assertTrue(pacer.catchingUp());
        return pacer;
    }

    private void releaseDue() {
        ReflectionHelpers.callInstanceMethod(renderer, "releaseDueEvenPacedOutputs",
                ReflectionHelpers.ClassParameter.from(long.class, 1000L));
    }

    @Test
    public void inputDequeueWaitEndsWhenARecoveryIsPending() {
        ReflectionHelpers.setField(renderer, "videoDecoder", codec);
        // A codec whose input buffers are all held behind quiesced output threads.
        doAnswer(call -> {
            ShadowSystemClock.advanceBy(Duration.ofMillis(10));
            return MediaCodec.INFO_TRY_AGAIN_LATER;
        }).when(codec).dequeueInputBuffer(anyLong());
        CodecRecoveryCoordinator recovery = ReflectionHelpers.getField(renderer, "codecRecovery");
        assertTrue(recovery.schedulePresentationModeFlush());
        // The renderer thread is parked in the barrier; this renderer has no Choreographer.
        ReflectionHelpers.setField(recovery, "codecRecoveryThreadQuiescedFlags",
                CodecRecoveryCoordinator.CR_FLAG_RENDER_THREAD);

        boolean fetched = ReflectionHelpers.callInstanceMethod(renderer, "fetchNextInputBuffer");

        assertFalse(fetched);
        verify(codec, never()).dequeueInputBuffer(anyLong());
        verify(codec).flush();
        // Spinning to the 5 s hang deadline would escalate the flush to a reset.
        verify(codec, never()).reset();
    }

    @Test
    public void failedRollbackRecordsTheSurfaceTheCodecStillHolds() {
        ReflectionHelpers.setField(renderer, "videoDecoder", codec);
        Surface previous = validSurface();
        Surface attempted = validSurface();
        ReflectionHelpers.setField(renderer, "renderTarget", previous);
        doAnswer(call -> {
            // A newer request supersedes this one while the vendor call is in flight.
            renderer.cancelPendingOutputSurfaceSwitches();
            return null;
        }).when(codec).setOutputSurface(attempted);
        doThrow(new IllegalStateException("codec rejected rollback"))
                .when(codec).setOutputSurface(previous);

        assertFalse(renderer.setOutputSurface(attempted));

        assertSame(attempted, ReflectionHelpers.getField(renderer, "renderTarget"));
    }
}
