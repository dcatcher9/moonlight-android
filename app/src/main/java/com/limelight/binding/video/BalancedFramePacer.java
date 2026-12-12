package com.limelight.binding.video;

/** Choreographer-thread clock for Balanced mode. Only successful releases consume a slot. */
final class BalancedFramePacer {
    private int streamFps;
    private long intervalNs;
    private long nextReleaseNs;

    boolean isDue(long vsyncNs, int fps) {
        if (fps != streamFps || intervalNs == 0) {
            streamFps = fps;
            intervalNs = 1_000_000_000L / Math.max(1, fps);
            nextReleaseNs = vsyncNs;
        }
        // Keep the existing one-fifth-frame tolerance for small timing errors.
        return vsyncNs >= nextReleaseNs - intervalNs / 5;
    }

    void onReleased(long vsyncNs) {
        // Preserve the phase across display rounding. A 60 FPS stream on a 90 Hz
        // panel needs both one- and two-vsync gaps. After starvation start afresh.
        if (vsyncNs - nextReleaseNs >= intervalNs) {
            nextReleaseNs = vsyncNs;
        }
        nextReleaseNs += intervalNs;
    }
}
