package com.limelight.ui.xrcontrols;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class StereoDepthSenderTest {
    /** A manual clock with one timer slot, which is all the sender ever uses. */
    private static final class FakeScheduler implements StereoDepthSender.Scheduler {
        long now = 1_000L;
        Runnable posted;
        long postedAt;

        @Override public long uptimeMillis() { return now; }

        @Override public void postDelayed(Runnable action, long delayMillis) {
            assertTrue("only one delayed send may be pending", posted == null);
            posted = action;
            postedAt = now + delayMillis;
        }

        @Override public void removeCallbacks(Runnable action) {
            if (posted == action) {
                posted = null;
            }
        }

        void advance(long millis) {
            now += millis;
            if (posted != null && postedAt <= now) {
                Runnable action = posted;
                posted = null;
                action.run();
            }
        }
    }

    private static final StereoDepth DEFAULT = StereoDepth.initialFor(0);

    private final List<String> sent = new ArrayList<>();
    private boolean transportAccepts = true;
    private int attempts;
    private FakeScheduler scheduler;
    private StereoDepthSender sender;

    @Before
    public void setUp() {
        scheduler = new FakeScheduler();
        sender = new StereoDepthSender((front, behind) -> {
            attempts++;
            if (transportAccepts) {
                sent.add(front + "/" + behind);
            }
            return transportAccepts;
        }, scheduler);
    }

    private static StereoDepth depth(int front, int behind) {
        return new StereoDepth(front, behind);
    }

    @Test
    public void nothingIsSentBeforeAConnection() {
        sender.onDepthChanged(depth(40, 0));
        sender.onModeEntered();
        assertEquals(0, attempts);
    }

    @Test
    public void anUnsupportedHostNeverReceivesTheMessage() {
        sender.onConnectionStarted(false, DEFAULT);
        sender.onDepthChanged(depth(40, 0));
        sender.onModeEntered();
        scheduler.advance(10_000L);
        assertEquals(0, attempts);
    }

    @Test
    public void connectionStartSendsTheSavedValueOnceEvenWhenItIsTheDefault() {
        sender.onConnectionStarted(true, DEFAULT);
        assertEquals(Collections.singletonList("50/0"), sent);

        // The host holds it now; entering the mode adds nothing.
        sender.onModeEntered();
        scheduler.advance(10_000L);
        assertEquals(1, attempts);
    }

    @Test
    public void aChangeAfterAQuietPeriodIsSentAtOnce() {
        sender.onConnectionStarted(true, DEFAULT);
        scheduler.advance(StereoDepthSender.MIN_SEND_INTERVAL_MS);

        sender.onDepthChanged(depth(50, 1));

        assertEquals(Arrays.asList("50/0", "50/1"), sent);
    }

    @Test
    public void aDragIsCoalescedToTheNewestPairAtTheSendInterval() {
        sender.onConnectionStarted(true, DEFAULT);
        scheduler.advance(1_000L);

        // Cross the entire rail within one send interval.
        for (int front = 51; front <= StereoDepth.TOTAL; front++) {
            sender.onDepthChanged(depth(front, 0));
        }
        assertEquals(Arrays.asList("50/0", "51/0"), sent);
        scheduler.advance(StereoDepthSender.MIN_SEND_INTERVAL_MS - 1);
        assertEquals(2, sent.size());
        scheduler.advance(1);
        assertEquals(Arrays.asList("50/0", "51/0", "120/0"), sent);

        // Nothing further is pending once the newest value is with the host.
        scheduler.advance(10_000L);
        assertEquals(3, attempts);
    }

    @Test
    public void aLongDragSendsThroughoutButAtMostOneMessagePerInterval() {
        sender.onConnectionStarted(true, DEFAULT);
        for (int front = 1; front <= 40; front++) {
            sender.onDepthChanged(depth(front, 0));
            scheduler.advance(StereoDepthSender.MIN_SEND_INTERVAL_MS / 2);
            assertEquals(1 + front / 2, sent.size());
        }
        assertEquals("40/0", sent.get(sent.size() - 1));
        assertTrue(scheduler.posted == null);
    }

    @Test
    public void returningToTheValueTheHostHoldsCancelsThePendingMessage() {
        sender.onConnectionStarted(true, DEFAULT);
        scheduler.advance(1_000L);
        sender.onDepthChanged(depth(60, 0));
        sender.onDepthChanged(depth(61, 0));
        sender.onDepthChanged(depth(60, 0));

        scheduler.advance(10_000L);

        assertEquals(Arrays.asList("50/0", "60/0"), sent);
    }

    @Test
    public void aFailedSendIsRepairedOnTheNextModeEntryAndNotOnATimer() {
        transportAccepts = false;
        sender.onConnectionStarted(true, depth(40, 17));
        assertEquals(1, attempts);
        scheduler.advance(10_000L);
        assertEquals(1, attempts);

        transportAccepts = true;
        sender.onModeEntered();

        assertEquals(Collections.singletonList("40/17"), sent);
        sender.onModeEntered();
        assertEquals(2, attempts);
    }

    @Test
    public void aNewConnectionSendsAgainBecauseTheNewHostSessionHoldsNothing() {
        sender.onConnectionStarted(true, DEFAULT);
        sender.onConnectionStopped();
        sender.onDepthChanged(depth(42, 0));
        assertEquals(1, attempts);

        sender.onConnectionStarted(true, depth(42, 0));

        assertEquals(Arrays.asList("50/0", "42/0"), sent);
    }

    @Test
    public void stoppingTheConnectionDropsAPendingMessage() {
        sender.onConnectionStarted(true, DEFAULT);
        sender.onDepthChanged(depth(60, 0));
        assertTrue(scheduler.posted != null);

        sender.onConnectionStopped();
        scheduler.advance(10_000L);

        assertEquals(Collections.singletonList("50/0"), sent);
    }
}
