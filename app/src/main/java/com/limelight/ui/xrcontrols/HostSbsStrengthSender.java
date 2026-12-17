package com.limelight.ui.xrcontrols;

/**
 * Decides when one source's 3D strength goes to the host (control message 0x300E). There is
 * one instance for Host AI 3D and one for Game 3D; the host stores the two apart, so neither
 * instance has to know about the other or about the mode-change message.
 *
 * <p>The host keeps the last strength it received from a source for the whole session and has
 * no reply, so this class only has to make sure that the host holds the viewer's value: it
 * sends the saved value once when a connection starts, the newest value while the slider moves,
 * and the value again on entering the source's mode when the host does not hold it yet. A host
 * that did not advertise the message never receives it.</p>
 *
 * <p>Slider movement is coalesced. The first change is sent at once; while changes keep coming,
 * at most one message goes out per {@link #MIN_SEND_INTERVAL_MS} and it always carries the
 * newest value, so the last position of a drag is never lost. A failed send is not retried on a
 * timer: the next slider change or the next entry into the mode sends again.</p>
 *
 * <p>Main-thread only. The transport and the scheduler are supplied by the owner.</p>
 */
public final class HostSbsStrengthSender {
    /** Sends one value; returns true when the control stream accepted it. */
    public interface Transport {
        boolean send(float strength);
    }

    /** The owner's main-thread timer and clock. */
    public interface Scheduler {
        long uptimeMillis();

        void postDelayed(Runnable action, long delayMillis);

        void removeCallbacks(Runnable action);
    }

    /** At most five messages a second while the slider is dragged. */
    public static final long MIN_SEND_INTERVAL_MS = 200L;

    private final Transport transport;
    private final Scheduler scheduler;
    private final Runnable delayedSend = this::sendDelayed;

    private boolean supported;
    private float desired = StereoStrength.DEFAULT;
    /** The value the host holds from this connection, or NaN when it has received none. */
    private float lastSent = Float.NaN;
    private long lastAttemptAtMillis;
    private boolean attempted;
    private boolean delayedSendPosted;

    public HostSbsStrengthSender(Transport transport, Scheduler scheduler) {
        this.transport = java.util.Objects.requireNonNull(transport, "transport");
        this.scheduler = java.util.Objects.requireNonNull(scheduler, "scheduler");
    }

    /** Whether the connected host takes the message. False before a connection and after it. */
    public boolean isSupported() {
        return supported;
    }

    /**
     * A connection's control stream is up. A supporting host receives the saved value now, so
     * that the first picture of this source's mode already uses it.
     */
    public void onConnectionStarted(boolean hostSupportsStrength, float savedStrength) {
        cancelDelayedSend();
        supported = hostSupportsStrength;
        desired = StereoStrength.sanitize(savedStrength);
        lastSent = Float.NaN;
        attempted = false;
        if (supported) {
            sendNow();
        }
    }

    /** The connection is going away; nothing may be sent until the next one starts. */
    public void onConnectionStopped() {
        cancelDelayedSend();
        supported = false;
        lastSent = Float.NaN;
        attempted = false;
    }

    /** The viewer moved this source's slider. */
    public void onStrengthChanged(float strength) {
        desired = StereoStrength.sanitize(strength);
        requestSend();
    }

    /** The mode was entered; repairs a value the host does not hold, such as a failed send. */
    public void onModeEntered() {
        requestSend();
    }

    private void requestSend() {
        if (!supported) {
            return;
        }
        if (!needsSend()) {
            // The slider came back to the value the host already holds.
            cancelDelayedSend();
            return;
        }
        if (delayedSendPosted) {
            // The pending message reads the newest value when it runs.
            return;
        }
        long wait = attempted
                ? lastAttemptAtMillis + MIN_SEND_INTERVAL_MS - scheduler.uptimeMillis() : 0L;
        if (wait <= 0L) {
            sendNow();
        } else {
            delayedSendPosted = true;
            scheduler.postDelayed(delayedSend, wait);
        }
    }

    private boolean needsSend() {
        // NaN compares unequal to every value, so a host that holds nothing always needs one.
        return lastSent != desired;
    }

    private void sendDelayed() {
        delayedSendPosted = false;
        if (supported && needsSend()) {
            sendNow();
        }
    }

    private void sendNow() {
        attempted = true;
        lastAttemptAtMillis = scheduler.uptimeMillis();
        if (transport.send(desired)) {
            lastSent = desired;
        }
    }

    private void cancelDelayedSend() {
        if (delayedSendPosted) {
            scheduler.removeCallbacks(delayedSend);
            delayedSendPosted = false;
        }
    }
}
