package com.limelight.binding.video;

import org.junit.Test;

import static org.junit.Assert.*;

public class VideoDeliveryStatsTest {
    @Test public void localOverflowCannotBeReportedAsTransportLoss() {
        VideoDeliveryStats stats = new VideoDeliveryStats();
        assertNull(stats.record(100, 0, 0, 200));
        VideoDeliveryStats.Sample overflow = stats.record(160, 0, 6, 1200);
        assertEquals(60f, overflow.receivedFps, 0f);
        assertEquals(60f, overflow.sequenceFps, 0f);
        assertEquals(0f, overflow.transportGapPercent, 0f);
        assertEquals(6, overflow.decoderDrops);
        VideoDeliveryStats.Sample missing = stats.record(214, 6, 6, 3200);
        assertEquals(27f, missing.receivedFps, 0f);
        assertEquals(30f, missing.sequenceFps, 0f);
        assertEquals(10f, missing.transportGapPercent, 0f);
        assertEquals(0, missing.decoderDrops);
    }

    @Test public void hiddenIntervalsAndCounterWrapDoNotCreateSpuriousLoss() {
        VideoDeliveryStats stats = new VideoDeliveryStats();
        stats.record(1, 0, 0, 1000);
        stats.reset();
        assertNull(stats.record(0xfffffffeL, 0xffffffffL, 0xffffffffL, 5000));
        VideoDeliveryStats.Sample next = stats.record(7, 0, 1, 6000);
        assertEquals(9f, next.receivedFps, 0f);
        assertEquals(10f, next.transportGapPercent, 0f);
        assertEquals(2, next.decoderDrops);
        assertTrue(Float.isNaN(stats.record(7, 0, 1, 7000).transportGapPercent));
    }
}
