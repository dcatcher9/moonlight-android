package com.limelight.binding.video;

import com.limelight.nvstream.jni.MoonBridge;

/** One visible Stats interval. Counts reassembled frames before decoder queue policy. */
final class VideoDeliveryStats {
    private long received;
    private long gaps;
    private long decoderDrops;
    private long sampledAtMs;
    private boolean initialized;

    static final class Sample {
        final float sequenceFps;
        final float receivedFps;
        final float transportGapPercent;
        final long decoderDrops;

        Sample(long received, long gaps, long decoderDrops, long elapsedMs) {
            long total = received + gaps;
            this.sequenceFps = elapsedMs > 0 ? total * 1000f / elapsedMs : Float.NaN;
            this.receivedFps = elapsedMs > 0 ? received * 1000f / elapsedMs : Float.NaN;
            this.transportGapPercent = total == 0 ? Float.NaN : 100f * gaps / total;
            this.decoderDrops = decoderDrops;
        }
    }

    void reset() {
        initialized = false;
    }

    // Called from the decoder feed thread under videoStatsLock, never during native startup.
    Sample sample(boolean windowComplete, long nowMs) {
        if (initialized && !windowComplete) {
            return null;
        }
        return record(MoonBridge.getVideoFramesReceived(), MoonBridge.getVideoFrameGaps(),
                MoonBridge.getVideoDecoderDroppedFrames(), nowMs);
    }

    Sample record(long currentReceived, long currentGaps, long currentDecoderDrops, long nowMs) {
        // All three native counters are per stream and wrap independently at 2^32.
        Sample result = initialized ? new Sample((currentReceived - received) & 0xffffffffL,
                (currentGaps - gaps) & 0xffffffffL, (currentDecoderDrops - decoderDrops) & 0xffffffffL,
                nowMs - sampledAtMs)
                : null;
        received = currentReceived;
        gaps = currentGaps;
        decoderDrops = currentDecoderDrops;
        sampledAtMs = nowMs;
        initialized = true;
        return result;
    }
}
