package com.limelight.ui.xrcontrols;

/**
 * Decides when one mode's 3D depth goes to the host (control message 0x300E). There is one
 * instance for Host AI 3D and one for Game 3D; the host stores the two apart, so neither
 * instance has to know about the other or about the mode-change message.
 *
 * <p>The host keeps the last depth it received for a mode for the whole session and has no
 * reply, so this class only has to make sure that the host holds the viewer's value: it
 * sends the value once when a connection starts, the newest value while the control moves,
 * and the value again on entering its mode when the host does not hold it yet. A host
 * that did not advertise the message never receives it.</p>
 *
 * <p>Movement is coalesced. The first change after idle goes out at once. During a drag,
 * at most one message goes out per {@link #MIN_SEND_INTERVAL_MS} and it always carries the
 * newest value, so the last position of a drag is never lost. A failed send is not retried on a
 * timer: the next change or the next entry into the mode sends again.</p>
 *
 * <p>Main-thread only. The transport and the scheduler are supplied by the owner.</p>
 */
public final class StereoDepthSender {
    /** Sends one depth; returns true when the control stream accepted it. */
    public interface Transport {
        boolean send(int front, int behind);
    }

    /** The owner's main-thread timer and clock. */
    public interface Scheduler {
        long uptimeMillis();

        void postDelayed(Runnable action, long delayMillis);

        void removeCallbacks(Runnable action);
    }

    /** Approximately two pictures of a 90 Hz stream. */
    public static final long MIN_SEND_INTERVAL_MS = 22L;

    private final Transport transport;
    private final Scheduler scheduler;
    private final Runnable delayedSend = this::sendDelayed;

    private boolean supported;
    private StereoDepth desired;
    /** The depth the host holds from this connection, or null when it has received none. */
    private StereoDepth lastSent;
    private long lastAttemptAtMillis;
    private boolean attempted;
    private boolean delayedSendPosted;

    public StereoDepthSender(Transport transport, Scheduler scheduler) {
        this.transport = java.util.Objects.requireNonNull(transport, "transport");
        this.scheduler = java.util.Objects.requireNonNull(scheduler, "scheduler");
    }

    /**
     * A connection's control stream is up. A supporting host receives the depth now, so that the
     * first picture of this mode already uses it.
     */
    public void onConnectionStarted(boolean hostTakesDepth, StereoDepth depth) {
        cancelDelayedSend();
        supported = hostTakesDepth;
        desired = depth;
        lastSent = null;
        attempted = false;
        if (supported) {
            sendNow();
        }
    }

    /** The connection is going away; nothing may be sent until the next one starts. */
    public void onConnectionStopped() {
        cancelDelayedSend();
        supported = false;
        lastSent = null;
        attempted = false;
    }

    /** The viewer moved the control, or the screen changed its width. */
    public void onDepthChanged(StereoDepth depth) {
        desired = depth;
        requestSend();
    }

    /** A geometry request must follow its depth on the reliable stream, even during a drag. */
    public boolean prepareForVideoMode(StereoDepth depth) {
        cancelDelayedSend();
        desired = depth;
        if (!supported || desired.equals(lastSent)) {
            return true;
        }
        sendNow();
        return desired.equals(lastSent);
    }

    /** The mode was entered; repairs a value the host does not hold, such as a failed send. */
    public void onModeEntered() {
        requestSend();
    }

    private void requestSend() {
        if (!supported) {
            return;
        }
        if (desired.equals(lastSent)) {
            // The control came back to the value the host already holds.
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

    private void sendDelayed() {
        delayedSendPosted = false;
        sendNow();
    }

    private void sendNow() {
        attempted = true;
        lastAttemptAtMillis = scheduler.uptimeMillis();
        if (transport.send(desired.front, desired.behind)) {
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
