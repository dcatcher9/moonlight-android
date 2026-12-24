package com.limelight.ui.xrcontrols;

/**
 * Decides when one source's 3D strength goes to the host (control message 0x300E). There is
 * one instance for Host AI 3D and one for Game 3D; the host stores the two apart, so neither
 * instance has to know about the other or about the mode-change message.
 *
 * <p>The host keeps the last strength it received from a source for the whole session and has
 * no reply, so this class only has to make sure that the host holds the viewer's value: it
 * sends the saved value once when a connection starts, the newest value while the pad moves,
 * and the value again on entering the source's mode when the host does not hold it yet. A host
 * that did not advertise the message never receives it.</p>
 *
 * <p>Movement is coalesced. The first change after idle goes out at once. During a drag,
 * at most one message goes out per negotiated control interval and it always carries the
 * newest value, so the last position of a drag is never lost. A failed send is not retried on a
 * timer: the next pad change or the next entry into the mode sends again.</p>
 *
 * <p>Main-thread only. The transport and the scheduler are supplied by the owner.</p>
 */
public final class HostSbsStrengthSender {
    /** Sends one value; returns true when the control stream accepted it. */
    public interface Transport {
        boolean send(float strength, int zeroHundredths);
    }

    /** The owner's main-thread timer and clock. */
    public interface Scheduler {
        long uptimeMillis();

        void postDelayed(Runnable action, long delayMillis);

        void removeCallbacks(Runnable action);
    }

    /** Preserve the original slider cadence for strength-only hosts. */
    public static final long MIN_SEND_INTERVAL_MS = 200L;
    /** About 30 updates per second during a continuous two-axis gesture. */
    public static final long PAD_SEND_INTERVAL_MS = 33L;
    // Approximately two encode slots. Leave room for a matched depth/matte delivery.
    private static final long HOST_AI_90HZ_INTERVAL_MS = 22L;

    public interface VolumeTransport {
        boolean send(float strength, int zeroHundredths, int volume);
    }

    private int desiredVolume, lastSentVolume;
    private final VolumeTransport transport;
    private final Scheduler scheduler;
    private final Runnable delayedSend = this::sendDelayed;

    private boolean supported;
    private long intervalMillis = MIN_SEND_INTERVAL_MS;
    private float desired = StereoStrength.DEFAULT;
    /** The value the host holds from this connection, or NaN when it has received none. */
    private float lastSent = Float.NaN;
    private int desiredZero, lastSentZero;
    private long lastAttemptAtMillis;
    private boolean attempted;
    private boolean delayedSendPosted;

    public HostSbsStrengthSender(Transport transport, Scheduler scheduler) {
        this((strength, zero, volume) -> transport.send(strength, zero), scheduler);
        java.util.Objects.requireNonNull(transport);
    }

    public HostSbsStrengthSender(VolumeTransport transport, Scheduler scheduler) {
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
        onConnectionStarted(hostSupportsStrength, savedStrength, 0f, false);
    }

    public void onConnectionStarted(boolean hostSupportsStrength, float savedStrength, float zero,
                                    boolean padSupported) {
        onConnectionStarted(hostSupportsStrength, savedStrength, zero, padSupported, 100);
    }

    public void onConnectionStarted(boolean hostSupportsStrength, float savedStrength, float zero,
                                    boolean padSupported, int volume) {
        desiredVolume = StereoStrength.volume(volume);
        cancelDelayedSend();
        intervalMillis = padSupported ? PAD_SEND_INTERVAL_MS : MIN_SEND_INTERVAL_MS;
        desiredZero = StereoStrength.zeroStep(zero);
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

    /** The viewer moved this source's pad. */
    public void onStrengthChanged(float strength) {
        onStrengthChanged(strength, 0f);
    }

    public void onStrengthChanged(float strength, float zero) {
        onStrengthChanged(strength, zero, false);
    }

    public void onStrengthChanged(float strength, float zero, boolean hostAi90Hz) {
        onStrengthChanged(strength, zero, hostAi90Hz, desiredVolume);
    }

    public void onStrengthChanged(float strength, float zero, boolean hostAi90Hz, int volume) {
        desiredVolume = StereoStrength.volume(volume);
        if (intervalMillis != MIN_SEND_INTERVAL_MS) {
            long interval = hostAi90Hz ? HOST_AI_90HZ_INTERVAL_MS : PAD_SEND_INTERVAL_MS;
            if (intervalMillis != interval) {
                // A live FPS switch can move the pending deadline either way.
                cancelDelayedSend();
                intervalMillis = interval;
            }
        }
        desiredZero = StereoStrength.zeroStep(zero);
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
            // The pad came back to the value the host already holds.
            cancelDelayedSend();
            return;
        }
        if (delayedSendPosted) {
            // The pending message reads the newest value when it runs.
            return;
        }
        long wait = attempted
                ? lastAttemptAtMillis + intervalMillis - scheduler.uptimeMillis() : 0L;
        if (wait <= 0L) {
            sendNow();
        } else {
            delayedSendPosted = true;
            scheduler.postDelayed(delayedSend, wait);
        }
    }

    private boolean needsSend() {
        // NaN compares unequal to every value, so a host that holds nothing always needs one.
        return lastSent != desired || lastSentZero != desiredZero || lastSentVolume != desiredVolume;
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
        if (transport.send(desired, desiredZero, desiredVolume)) {
            lastSentVolume = desiredVolume;
            lastSent = desired;
            lastSentZero = desiredZero;
        }
    }

    private void cancelDelayedSend() {
        if (delayedSendPosted) {
            scheduler.removeCallbacks(delayedSend);
            delayedSendPosted = false;
        }
    }
}
