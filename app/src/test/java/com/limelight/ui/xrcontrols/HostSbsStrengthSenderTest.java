package com.limelight.ui.xrcontrols;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class HostSbsStrengthSenderTest {
    /** A manual clock with one timer slot, which is all the sender ever uses. */
    private static final class FakeScheduler implements HostSbsStrengthSender.Scheduler {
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

    @Test public void volumeOnlyDragDeliversLastValueAndCancelsOnStop() {
        List<Integer> values = new ArrayList<>();
        HostSbsStrengthSender control = new HostSbsStrengthSender(
                (strength, zero, volume) -> values.add(volume), scheduler);
        control.onConnectionStarted(true, 2f, 0f, true, 100);
        for (int i = 0; i <= 350; i += 5) control.onStrengthChanged(2f, 0f, true, i);
        scheduler.advance(21);
        assertEquals(Arrays.asList(100), values);
        scheduler.advance(1);
        control.onStrengthChanged(2f, 0f, true, 0);
        control.onConnectionStopped();
        scheduler.advance(100);
        assertEquals(Arrays.asList(100, 350), values);
    }

    private final List<Float> sent = new ArrayList<>();
    private final List<Integer> zeroSteps = new ArrayList<>();
    private boolean transportAccepts = true;
    private int attempts;
    private FakeScheduler scheduler;
    private HostSbsStrengthSender sender;

    @Before
    public void setUp() {
        scheduler = new FakeScheduler();
        sender = new HostSbsStrengthSender((strength, zero) -> {
            attempts++;
            if (transportAccepts) {
                sent.add(strength);
                zeroSteps.add(zero);
            }
            return transportAccepts;
        }, scheduler);
    }

    @Test
    public void verticalAndDiagonalGesturesDeliverTheFinalPair() {
        sender.onConnectionStarted(true, 2f, -.2f, true);
        sender.onStrengthChanged(2f, .02f);
        sender.onStrengthChanged(2f, .15f);
        scheduler.advance(32);
        assertEquals(1, sent.size());
        scheduler.advance(1);
        assertEquals(Arrays.asList(-20, 15), zeroSteps);
        sender.onStrengthChanged(3.5f, .80f);
        scheduler.advance(33);
        assertEquals(java.util.Arrays.asList(2f, 2f, 3.5f), sent);
        assertEquals(java.util.Arrays.asList(-20, 15, 80), zeroSteps);
    }

    @Test
    public void intermediatePadPositionsAreSentThroughoutTheDragAndLastPositionIsKept() {
        sender.onConnectionStarted(true, 2f, 0f, true);
        for (int i = 1; i <= 40; ++i) {
            sender.onStrengthChanged(StereoStrength.fromStep(i), (i - 20) / 100f);
            scheduler.advance(11);
            assertEquals(1 + i / 3, sent.size());
            if (i % 3 == 0) {
                assertEquals(Integer.valueOf(i - 20), zeroSteps.get(i / 3));
                assertEquals(StereoStrength.fromStep(i), sent.get(i / 3), 0f);
            }
        }
        scheduler.advance(33);
        assertEquals(3.5f, sent.get(sent.size() - 1), 0f);
        assertEquals(Integer.valueOf(20), zeroSteps.get(zeroSteps.size() - 1));
        assertTrue(scheduler.posted == null);
    }

    @Test
    public void hostAi90HzCoalescesLatestPairAndReschedulesAcrossLiveRateChanges() {
        sender.onConnectionStarted(true, 2f, 0f, true);
        sender.onStrengthChanged(2.1f, .01f);
        scheduler.advance(11);
        sender.onStrengthChanged(2.2f, .02f, true);
        scheduler.advance(10);
        assertEquals(1, sent.size());
        scheduler.advance(1);
        assertEquals(Arrays.asList(2f, 2.2f), sent);
        sender.onStrengthChanged(2.3f, .03f, true);
        scheduler.advance(11);
        sender.onStrengthChanged(2.4f, .04f, false);
        scheduler.advance(21);
        assertEquals(2, sent.size());
        scheduler.advance(1);
        assertEquals(Arrays.asList(0, 2, 4), zeroSteps);
        assertTrue(scheduler.posted == null);
        sender.onConnectionStarted(true, 2f);
        sender.onStrengthChanged(2.5f, 0f, true);
        scheduler.advance(199);
        assertEquals(4, sent.size());
        scheduler.advance(1);
        assertEquals(5, sent.size());
    }

    @Test
    public void nothingIsSentBeforeAConnection() {
        sender.onStrengthChanged(2.0f);
        sender.onModeEntered();
        assertEquals(0, attempts);
        assertFalse(sender.isSupported());
    }

    @Test
    public void anUnsupportedHostNeverReceivesTheMessage() {
        sender.onConnectionStarted(false, 2.0f);
        sender.onStrengthChanged(2.2f);
        sender.onModeEntered();
        scheduler.advance(10_000L);
        assertEquals(0, attempts);
        assertFalse(sender.isSupported());
    }

    @Test
    public void connectionStartSendsTheSavedValueOnceEvenWhenItIsTheDefault() {
        sender.onConnectionStarted(true, StereoStrength.DEFAULT);
        assertEquals(Collections.singletonList(StereoStrength.DEFAULT), sent);
        assertTrue(sender.isSupported());

        // The host holds it now; entering the mode adds nothing.
        sender.onModeEntered();
        scheduler.advance(10_000L);
        assertEquals(1, attempts);
    }

    @Test
    public void aSliderChangeAfterAQuietPeriodIsSentAtOnce() {
        sender.onConnectionStarted(true, 1.75f);
        scheduler.advance(HostSbsStrengthSender.MIN_SEND_INTERVAL_MS);

        sender.onStrengthChanged(1.80f);

        assertEquals(Arrays.asList(1.75f, 1.80f), sent);
    }

    @Test
    public void aDragIsCoalescedToTheNewestValueAtTheSendInterval() {
        sender.onConnectionStarted(true, 1.75f);
        scheduler.advance(1_000L);

        // Cross the entire bar within one send interval.
        long stepMillis = (HostSbsStrengthSender.MIN_SEND_INTERVAL_MS - 1) / StereoStrength.STEP_COUNT;
        for (int step = 1; step <= StereoStrength.STEP_COUNT; step++) {
            sender.onStrengthChanged(StereoStrength.fromStep(step));
            scheduler.advance(stepMillis);
        }
        assertEquals(Arrays.asList(1.75f, StereoStrength.fromStep(1)), sent);

        scheduler.advance(HostSbsStrengthSender.MIN_SEND_INTERVAL_MS);
        assertEquals(Arrays.asList(1.75f, StereoStrength.fromStep(1), StereoStrength.MAX), sent);

        // Nothing further is pending once the newest value is with the host.
        scheduler.advance(10_000L);
        assertEquals(3, attempts);
    }

    @Test
    public void aLongDragSendsAtMostOneMessagePerInterval() {
        sender.onConnectionStarted(true, 1.75f);
        scheduler.advance(1_000L);
        int before = attempts;

        // One second of continuous movement, one change every 10 ms.
        for (int i = 0; i < 100; i++) {
            sender.onStrengthChanged(StereoStrength.fromStep(i % 2 == 0 ? 10 : 12));
            scheduler.advance(10L);
        }

        long limit = 1_000L / HostSbsStrengthSender.MIN_SEND_INTERVAL_MS + 1;
        assertTrue("sent " + (attempts - before), attempts - before <= limit);
        assertTrue(attempts - before >= 4);
    }

    @Test
    public void returningToTheValueTheHostHoldsCancelsThePendingMessage() {
        sender.onConnectionStarted(true, 1.75f);
        scheduler.advance(1_000L);
        sender.onStrengthChanged(2.0f);
        sender.onStrengthChanged(2.1f);
        sender.onStrengthChanged(2.0f);

        scheduler.advance(10_000L);

        assertEquals(Arrays.asList(1.75f, 2.0f), sent);
    }

    @Test
    public void aFailedSendIsRepairedOnTheNextModeEntryAndNotOnATimer() {
        transportAccepts = false;
        sender.onConnectionStarted(true, 2.0f);
        assertEquals(1, attempts);
        scheduler.advance(10_000L);
        assertEquals(1, attempts);

        transportAccepts = true;
        sender.onModeEntered();

        assertEquals(Collections.singletonList(2.0f), sent);
        sender.onModeEntered();
        assertEquals(2, attempts);
    }

    @Test
    public void aNewConnectionSendsAgainBecauseTheNewHostSessionHoldsNothing() {
        sender.onConnectionStarted(true, 2.0f);
        sender.onConnectionStopped();
        sender.onStrengthChanged(2.2f);
        assertEquals(1, attempts);
        assertFalse(sender.isSupported());

        sender.onConnectionStarted(true, 2.2f);

        assertEquals(Arrays.asList(2.0f, 2.2f), sent);
    }

    @Test
    public void stoppingTheConnectionDropsAPendingMessage() {
        sender.onConnectionStarted(true, 1.75f);
        sender.onStrengthChanged(2.0f);
        assertTrue(scheduler.posted != null);

        sender.onConnectionStopped();
        scheduler.advance(10_000L);

        assertEquals(Collections.singletonList(1.75f), sent);
    }

    @Test
    public void valuesAreSnappedToAStepBeforeTheyAreSent() {
        sender.onConnectionStarted(true, 9.0f);
        assertEquals(Collections.singletonList(StereoStrength.MAX), sent);
    }
}
