package com.limelight.binding.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BalancedFramePacerTest {
    private static final long SECOND = 1_000_000_000L;

    @Test
    public void nonIntegralDisplayRatiosKeepEverySteadyFrame() {
        for (int hz : new int[] {60, 72, 90, 120}) {
            for (int fps : new int[] {30, 60, 72, 90}) {
                if (fps > hz) continue;
                BalancedFramePacer pacer = new BalancedFramePacer();
                int shown = 0;
                int last = -1;
                // Ten seconds of steady arrivals. A frame becomes available at its own
                // timestamp, independent of the display or the pacer's release decisions.
                for (int tick = 0; tick < hz * 10; tick++) {
                    long now = tick * SECOND / hz;
                    if (!pacer.isDue(now, fps) || shown * SECOND / fps > now) continue;
                    if (last >= 0) {
                        int gap = tick - last;
                        assertTrue(gap == hz / fps || gap == (hz + fps - 1) / fps);
                    }
                    last = tick;
                    pacer.onReleased(now);
                    shown++;
                }
                assertEquals(fps + " FPS on " + hz + " Hz", fps * 10, shown);
            }
        }
    }

    @Test
    public void noCreditAccumulatesAcrossAnEmptyQueueOrAnFpsChange() {
        BalancedFramePacer pacer = new BalancedFramePacer();
        assertTrue(pacer.isDue(0, 30));
        pacer.onReleased(0);
        assertTrue(pacer.isDue(SECOND, 30));
        // The first candidate was stale. No slot was consumed by dropping it.
        assertTrue(pacer.isDue(SECOND, 30));
        pacer.onReleased(SECOND);
        assertFalse(pacer.isDue(SECOND + SECOND / 90, 30));
        assertTrue(pacer.isDue(SECOND + SECOND / 90, 90));
        pacer.onReleased(SECOND + SECOND / 90);
        assertTrue(pacer.isDue(SECOND + 2 * SECOND / 90, 90));
    }
}
