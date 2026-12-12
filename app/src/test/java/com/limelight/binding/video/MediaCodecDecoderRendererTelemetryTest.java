package com.limelight.binding.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.media.MediaFormat;

import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.PreferenceConfiguration;

import org.junit.Test;

public class MediaCodecDecoderRendererTelemetryTest {
    @Test
    public void liveFpsChangesRetimeEvenBuffersAndResetTheSpacingAndDelayCap() {
        long now = 10_000_000_000L;
        MediaCodecDecoderRenderer.DecodedOutputBuffer first =
                new MediaCodecDecoderRenderer.DecodedOutputBuffer(3, 100, now + 40_000_000);
        MediaCodecDecoderRenderer.DecodedOutputBuffer second =
                new MediaCodecDecoderRenderer.DecodedOutputBuffer(4, 200, now + 66_000_000);
        for (int fps : new int[] {30, 60, 90, 30}) {
            long interval = 1_000_000_000L / fps;
            long spacing = interval * 4 / 5;
            HostTimestampFramePacer pacer = MediaCodecDecoderRenderer.resetFrameTiming(
                    fps, java.util.Arrays.asList(first, second), now);
            assertEquals(now, first.releaseTimeNs);
            assertEquals(now + spacing, second.releaseTimeNs);
            assertEquals(now + 2 * spacing, pacer.spacedReleaseNs(now, now));
            // The jitter on the first three late frames exceeds every offered delay cap.
            pacer.releaseTimeNs(0, now);
            for (int frame = 1; frame <= 3; frame++) {
                long hostMs = frame * 1000L / fps;
                pacer.releaseTimeNs(hostMs, now + (hostMs + 90) * 1_000_000L);
            }
            assertEquals(Math.min(2 * interval, 59_000_000L), pacer.delayNs());
            now += 1_000_000_000L;
        }
    }

    @Test
    public void temporaryStreamThrottleDoesNotLowerTheSurfaceCeiling() {
        MediaCodecDecoderRenderer.StreamFrameRateState rates =
                new MediaCodecDecoderRenderer.StreamFrameRateState();
        rates.initialize(90, 90);

        rates.updateEffectiveStreamFps(72);

        assertEquals(72, rates.getEffectiveStreamFps());
        assertEquals(90, rates.getSurfaceFrameRateHintFps());
    }

    @Test
    public void userCeilingAndSurfaceRecoveryReuseTheDurableHint() {
        MediaCodecDecoderRenderer.StreamFrameRateState rates =
                new MediaCodecDecoderRenderer.StreamFrameRateState();
        rates.initialize(90, 90);
        rates.updateEffectiveStreamFps(72);

        // A replacement output Surface reads this same retained hint.
        assertEquals(90, rates.getSurfaceFrameRateHintFps());

        // Only a successfully settled user ceiling changes the fixed-source preference.
        rates.updateSurfaceFrameRateCeilingFps(60);
        assertEquals(72, rates.getEffectiveStreamFps());
        assertEquals(60, rates.getSurfaceFrameRateHintFps());
    }

    @Test
    public void codecDescriptionReportsNegotiatedCodecAndProfile() {
        assertEquals("AV1 Main, 8-bit", MediaCodecDecoderRenderer.describeVideoCodec(
                MoonBridge.VIDEO_FORMAT_AV1_MAIN8));
        assertEquals("AV1 Main, 10-bit", MediaCodecDecoderRenderer.describeVideoCodec(
                MoonBridge.VIDEO_FORMAT_AV1_MAIN10));
        assertEquals("HEVC Main 10, 10-bit", MediaCodecDecoderRenderer.describeVideoCodec(
                MoonBridge.VIDEO_FORMAT_H265_MAIN10));
    }

    @Test
    public void outputPacingDescriptionDoesNotPretendToBeTheDecoderMode() {
        assertEquals("Lowest latency (latest frame)",
                MediaCodecDecoderRenderer.describeOutputPacing(
                        PreferenceConfiguration.FRAME_PACING_MIN_LATENCY));
        assertEquals("Balanced (vsync queue)",
                MediaCodecDecoderRenderer.describeOutputPacing(
                        PreferenceConfiguration.FRAME_PACING_BALANCED));
    }


    @Test
    public void inputBufferHangDeadlineIsEnforcedInsideTheDequeueLoop() {
        assertFalse(MediaCodecDecoderRenderer.inputDequeueHangExpired(1_000, 5_999));
        assertTrue(MediaCodecDecoderRenderer.inputDequeueHangExpired(1_000, 6_000));
    }

    @Test
    public void absentDecoderColorRangeRemainsExplicitlyUnknown() {
        MediaCodecDecoderRenderer.ActualColorRange range =
                MediaCodecDecoderRenderer.resolveActualColorRange(null);

        assertEquals(MediaCodecDecoderRenderer.ActualColorRange.UNKNOWN, range);
        assertFalse(range.hasDecoderEvidence());
        assertFalse(range.isKnown());
    }

    @Test
    public void decoderColorRangeRequiresRecognizedOutputEvidence() {
        MediaCodecDecoderRenderer.ActualColorRange full =
                MediaCodecDecoderRenderer.resolveActualColorRange(MediaFormat.COLOR_RANGE_FULL);
        MediaCodecDecoderRenderer.ActualColorRange limited =
                MediaCodecDecoderRenderer.resolveActualColorRange(MediaFormat.COLOR_RANGE_LIMITED);
        MediaCodecDecoderRenderer.ActualColorRange unrecognized =
                MediaCodecDecoderRenderer.resolveActualColorRange(Integer.MAX_VALUE);

        assertEquals(MediaCodecDecoderRenderer.ActualColorRange.FULL, full);
        assertEquals(MediaCodecDecoderRenderer.ActualColorRange.LIMITED, limited);
        assertEquals(MediaCodecDecoderRenderer.ActualColorRange.UNRECOGNIZED, unrecognized);
        assertTrue(full.hasDecoderEvidence());
        assertTrue(limited.hasDecoderEvidence());
        assertTrue(unrecognized.hasDecoderEvidence());
        assertTrue(full.isKnown());
        assertTrue(limited.isKnown());
        assertFalse(unrecognized.isKnown());
    }

    @Test
    public void enablingTelemetryStartsACoherentWindowWithoutLosingAggregateStats() {
        VideoStats active = new VideoStats();
        active.measurementStartTimestamp = 100;
        active.totalFrames = 30;
        active.totalFramesReceived = 29;
        active.framesLost = 1;

        VideoStats global = new VideoStats();
        global.measurementStartTimestamp = 1;
        global.totalFrames = 100;
        global.totalFramesReceived = 98;
        global.framesLost = 2;

        MediaCodecDecoderRenderer.restartPerformanceTelemetryWindow(
                active, global, 500);

        assertEquals(130, global.totalFrames);
        assertEquals(127, global.totalFramesReceived);
        assertEquals(3, global.framesLost);
        assertEquals(0, active.totalFrames);
        assertEquals(0, active.totalFramesReceived);
        assertEquals(0, active.totalFramesDecoded);
        assertEquals(500, active.measurementStartTimestamp);
    }

    @Test
    public void enablingTelemetryDoesNotFoldAnUnstartedWindowIntoGlobalStats() {
        VideoStats active = new VideoStats();
        VideoStats global = new VideoStats();
        global.measurementStartTimestamp = 25;
        global.totalFrames = 7;

        MediaCodecDecoderRenderer.restartPerformanceTelemetryWindow(
                active, global, 500);

        assertEquals(7, global.totalFrames);
        assertEquals(25, global.measurementStartTimestamp);
        assertEquals(500, active.measurementStartTimestamp);
    }

    @Test
    public void hiddenWindowsKeepCumulativeAccountingWithoutAllocatingSnapshots() {
        VideoStats active = new VideoStats();
        VideoStats global = new VideoStats();
        active.measurementStartTimestamp = 100;
        active.totalFrames = 90;
        active.totalFramesReceived = 88;
        active.framesLost = 2;
        active.frameLossEvents = 1;
        active.totalTimeMs = 176;
        active.recordDecoderQueueLatency(3, 1);

        assertNull(MediaCodecDecoderRenderer.completePerformanceTelemetryWindow(
                active, global, 1100, false));
        assertEquals(90, global.totalFrames);
        assertEquals(88, global.totalFramesReceived);
        assertEquals(2, global.framesLost);
        assertEquals(1, global.frameLossEvents);
        assertEquals(176, global.totalTimeMs);
        assertEquals(3.0f, global.getDecoderQueueP95Ms(), 0.0f);
        assertEquals(100, global.measurementStartTimestamp);
        assertEquals(0, active.totalFrames);
        assertEquals(1100, active.measurementStartTimestamp);

        active.totalFrames = 45;
        active.totalFramesReceived = 45;
        MediaCodecDecoderRenderer.restartPerformanceTelemetryWindow(active, global, 1600);
        assertEquals(135, global.totalFrames);
        assertEquals(133, global.totalFramesReceived);
        assertEquals(1600, active.measurementStartTimestamp);

        active.totalFrames = 90;
        active.totalFramesReceived = 90;
        active.totalFramesDecoded = 90;
        active.recordDecoderQueueLatency(1, 0);
        VideoStats visible = MediaCodecDecoderRenderer.completePerformanceTelemetryWindow(
                active, global, 2600, true);
        assertNotNull(visible);
        assertEquals(1600, visible.measurementStartTimestamp);
        assertEquals(90, visible.totalFrames);
        assertEquals(0, visible.framesLost);
        assertEquals(1.0f, visible.getDecoderQueueP95Ms(), 0.0f);
        assertEquals(225, global.totalFrames);
        assertEquals(223, global.totalFramesReceived);
        assertEquals(2, global.framesLost);
    }

    @Test
    public void visibleWindowSnapshotSurvivesTheNextActiveWindow() {
        VideoStats active = new VideoStats();
        VideoStats global = new VideoStats();
        active.measurementStartTimestamp = 100;
        active.totalFrames = 90;
        active.recordDecoderQueueLatency(7, 2);
        VideoStats completed = MediaCodecDecoderRenderer.completePerformanceTelemetryWindow(
                active, global, 1100, true);

        active.totalFrames = 1;
        active.recordDecoderQueueLatency(1, 0);
        assertEquals(90, completed.totalFrames);
        assertEquals(100, completed.measurementStartTimestamp);
        assertEquals(7.0f, completed.getDecoderQueueP95Ms(), 0.0f);
        assertEquals(1, active.totalFrames);
        assertEquals(1100, active.measurementStartTimestamp);
        assertEquals(1.0f, active.getDecoderQueueP95Ms(), 0.0f);
    }

    @Test
    public void intentionalTransitionGapIsNotReportedAsNetworkLoss() {
        assertEquals(4, MediaCodecDecoderRenderer.countMissingFrames(100, 105, false));
        assertEquals(0, MediaCodecDecoderRenderer.countMissingFrames(100, 105, true));
        assertEquals(2, MediaCodecDecoderRenderer.countMissingFrames(105, 108, false));
    }

    @Test
    public void frameNumberWrapDoesNotCreateNegativeOrSyntheticLoss() {
        assertEquals(0, MediaCodecDecoderRenderer.countMissingFrames(
                Integer.MAX_VALUE, Integer.MIN_VALUE, false));
    }

    @Test
    public void sameFrameNaluDoesNotConsumePendingTransitionSuppression() {
        assertFalse(MediaCodecDecoderRenderer.consumesIntentionalDiscontinuity(100, 100));
        assertTrue(MediaCodecDecoderRenderer.consumesIntentionalDiscontinuity(100, 105));
        assertEquals(0, MediaCodecDecoderRenderer.countMissingFrames(100, 105, true));
    }

    @Test
    public void decoderQueueHistogramReportsTailLatencyWithoutPerFrameAllocation() {
        VideoStats stats = new VideoStats();
        for (int i = 0; i < 94; i++) {
            stats.recordDecoderQueueLatency(1, 0);
        }
        for (int i = 0; i < 6; i++) {
            stats.recordDecoderQueueLatency(20, 2);
        }

        assertEquals(20.0f, stats.getDecoderQueueP95Ms(), 0.0f);
        assertEquals(20, stats.maxDecoderQueueTimeMs);
        assertEquals(2, stats.maxPendingDecoderFrames);

        VideoStats copy = new VideoStats();
        copy.copy(stats);
        assertEquals(20.0f, copy.getDecoderQueueP95Ms(), 0.0f);
        copy.clear();
        assertTrue(Float.isNaN(copy.getDecoderQueueP95Ms()));
    }
}
