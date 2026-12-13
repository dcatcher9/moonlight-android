package com.limelight.binding.audio;

import android.os.SystemClock;

/** Owned by AudioDec. Only the last interleaved frame accepted by AudioTrack survives a callback. */
final class PcmBacklogSmoother {
    private static final int RAMP_MS = 2;
    // A heuristic, not a measurement of mixer occupancy. Long bursts on XR can exhaust the
    // route before delivery resumes. Replaying a pre-gap sample then creates a second click.
    private static final int LIKELY_UNDERRUN_MS = 60;
    private final short[] lastFrame = new short[8]; // Up to 7.1.
    private long generation;
    private long lastAcceptedMs = -1;
    private long droppedFrames;
    private String join = "none";

    void beginPacket(long playbackGeneration) {
        if (generation != playbackGeneration) {
            generation = playbackGeneration;
            lastAcceptedMs = -1;
            droppedFrames = 0;
        }
    }

    void dropped(int frames) {
        droppedFrames += frames;
    }

    void accepted(short[] pcm, int endOffset, int channels) {
        System.arraycopy(pcm, endOffset - channels, lastFrame, 0, channels);
        lastAcceptedMs = SystemClock.uptimeMillis();
        droppedFrames = 0;
    }

    /** Apply once after gain, before any write retries. Zero-progress writes retain the gap. */
    void smooth(short[] pcm, int validShortCount, int channels, int sampleRate) {
        join = "none";
        if (droppedFrames == 0) {
            return;
        }
        boolean fromSilence = lastAcceptedMs < 0
                || droppedFrames * 1000 >= (long) sampleRate * LIKELY_UNDERRUN_MS
                || SystemClock.uptimeMillis() - lastAcceptedMs >= LIKELY_UNDERRUN_MS;
        int rampFrames = Math.min(validShortCount / channels, sampleRate * RAMP_MS / 1000);
        if (rampFrames < 2) return;
        join = fromSilence ? "silence" : "previous";
        // Shared weight preserves channel alignment. The final ramp frame is already at unity.
        for (int frame = 0; frame < rampFrames - 1; frame++) {
            float weight = (float) frame / (rampFrames - 1);
            for (int channel = 0; channel < channels; channel++) {
                int index = frame * channels + channel;
                int start = fromSilence ? 0 : lastFrame[channel];
                pcm[index] = (short) Math.round(start + weight * (pcm[index] - start));
            }
        }
    }

    String currentJoin() {
        return join;
    }
}
