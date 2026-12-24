package com.limelight.shadows;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Resetter;

import java.util.ArrayList;
import java.util.List;

@Implements(value = com.limelight.nvstream.jni.MoonBridge.class, isInAndroidSdk = false)
public class ShadowMoonBridge {
    public static final List<Integer> focusRequests = new ArrayList<>();
    public static boolean focusSuccess = true;

    public static long focusStatus;
    public static int focusSequence;

    @Implementation public static long getFocusStatus() { return focusStatus; }

    @Implementation public static boolean sendFocus(int value, int sequence) {
        if (value != 2) focusRequests.add(value);
        if (focusSuccess) focusSequence = sequence;
        return focusSuccess;
    }

    public static void reportFocus(int status) {
        focusStatus = (1L << 32) | ((long) focusSequence << 16) | (1 << 8) | status;
    }

    public static int decoderFps;

    @Implementation public static void setVideoDecoderFrameRate(int fps) { decoderFps = fps; }
    @Implementation public static long getVideoDecoderDroppedFrames() { return 0; }
    @Implementation public static long getVideoFrameGaps() { return 0; }
    @Implementation public static long getVideoFramesReceived() { return 0; }

    // Static initializer override to prevent System.loadLibrary
    @Implementation
    protected static void __staticInitializer__() {
        // no-op
    }

    // Provide minimal nested AudioConfiguration
    public static class AudioConfiguration {
        public final int channelCount;
        public final int channelMask;
        public AudioConfiguration(int c, int m) {
            this.channelCount = c; this.channelMask = m;
        }
        public int toInt() { return 0; }
    }

    // Define constants minimally needed by code under test
    public static final AudioConfiguration AUDIO_CONFIGURATION_STEREO = new AudioConfiguration(2, 0x3);
    public static final AudioConfiguration AUDIO_CONFIGURATION_51_SURROUND = new AudioConfiguration(6, 0x3F);
    public static final AudioConfiguration AUDIO_CONFIGURATION_71_SURROUND = new AudioConfiguration(8, 0x63F);

    public static final int DR_OK = 0;

    public static int CAPABILITY_SLICES_PER_FRAME(byte s) { return 0; }

    @Implementation
    public static int getPendingAudioDuration() { return 0; }

    private static final List<Integer> hostSbsTelemetryResults = new ArrayList<>();
    private static final List<Boolean> hostSbsTelemetryEnabledCalls = new ArrayList<>();
    private static int setVideoModeV2CallCount;
    private static int setVideoModeV2Result = 1;
    private static int sbsDebugDumpCallCount;
    private static int hostFeatureFlags;
    private static int lastV2DesiredMode;
    private static int lastV2RequestId;
    private static int lastV2SourceWidth;
    private static int lastV2SourceHeight;
    private static boolean streamGammaSupported;
    private static int streamGammaResult = -1;
    private static int streamGammaCallCount;
    private static int lastStreamGammaMode;
    private static int lastStreamGammaRequestId;
    private static boolean hostSbsStrengthSupported;
    private static int hostSbsStrengthResult = 1;
    /** Every strength request as {source, Float.floatToIntBits(strength)}, in call order. */
    private static final List<int[]> hostSbsStrengthCalls = new ArrayList<>();

    public static void setHostSbsStrengthSupported(boolean supported) {
        hostSbsStrengthSupported = supported;
    }
    public static void setHostSbsStrengthResult(int result) { hostSbsStrengthResult = result; }
    /** Strengths requested for {@code source}, in call order. */
    public static List<Float> getHostSbsStrengthCalls(int source) {
        List<Float> strengths = new ArrayList<>();
        for (int[] call : hostSbsStrengthCalls) {
            if (call[0] == source) {
                strengths.add(Float.intBitsToFloat(call[1]));
            }
        }
        return strengths;
    }
    public static int getHostSbsStrengthCallCount() { return hostSbsStrengthCalls.size(); }

    public static void setStreamGammaResult(int result) { streamGammaResult = result; streamGammaSupported = true; }
    public static int getStreamGammaCallCount() { return streamGammaCallCount; }
    public static int[] getLastStreamGammaRequest() { return new int[] {lastStreamGammaMode, lastStreamGammaRequestId}; }

    public static void setHostSbsTelemetryResults(int... results) {
        hostSbsTelemetryResults.clear();
        if (results != null) {
            for (int result : results) {
                hostSbsTelemetryResults.add(result);
            }
        }
        hostSbsTelemetryEnabledCalls.clear();
    }

    public static int getHostSbsTelemetryEnabledCallCount() {
        int count = 0;
        for (boolean enabled : hostSbsTelemetryEnabledCalls) {
            if (enabled) {
                count++;
            }
        }
        return count;
    }

    public static int getHostSbsTelemetryDisableCallCount() {
        return hostSbsTelemetryEnabledCalls.size()
                - getHostSbsTelemetryEnabledCallCount();
    }

    public static int getSetVideoModeV2CallCount() {
        return setVideoModeV2CallCount;
    }

    public static void setVideoModeV2Result(int result) {
        setVideoModeV2Result = result;
    }

    public static int[] getLastSetVideoModeV2Request() {
        return new int[] {lastV2DesiredMode, lastV2RequestId,
                lastV2SourceWidth, lastV2SourceHeight};
    }

    public static void setHostFeatureFlags(int flags) {
        hostFeatureFlags = flags;
    }

    public static int getSbsDebugDumpCallCount() {
        return sbsDebugDumpCallCount;
    }

    @Implementation
    public static int sendHostSbsTelemetrySubscription(boolean enabled, boolean focused,
                                                        int requestId, int intervalMs) {
        hostSbsTelemetryEnabledCalls.add(enabled);
        if (hostSbsTelemetryResults.isEmpty()) {
            return 1;
        }
        if (hostSbsTelemetryResults.size() == 1) {
            return hostSbsTelemetryResults.get(0);
        }
        return hostSbsTelemetryResults.remove(0);
    }

    @Implementation
    public static int sendSetVideoModeV2(int desiredMode, int requestId,
                                         int sourceWidth, int sourceHeight,
                                         int framerateX100, int totalWireBitrateKbps) {
        setVideoModeV2CallCount++;
        lastV2DesiredMode = desiredMode;
        lastV2RequestId = requestId;
        lastV2SourceWidth = sourceWidth;
        lastV2SourceHeight = sourceHeight;
        return setVideoModeV2Result;
    }

    @Implementation
    public static int getHostFeatureFlags() {
        return hostFeatureFlags;
    }

    @Implementation
    public static boolean isStreamGammaSupported() { return streamGammaSupported; }

    @Implementation
    public static int sendStreamGamma(int mode, int requestId) {
        streamGammaCallCount++;
        lastStreamGammaMode = mode;
        lastStreamGammaRequestId = requestId;
        return streamGammaResult;
    }

    @Implementation
    public static boolean isHostSbsStrengthSupported() { return hostSbsStrengthSupported; }

    @Implementation
    public static boolean isHostSbsDepthPadSupported() { return false; }

    @Implementation
    public static int sendHostSbsDepthPad(int source, float strength, int zero) {
        hostSbsStrengthCalls.add(new int[] {source, Float.floatToIntBits(strength), zero});
        return hostSbsStrengthResult;
    }

    @Implementation
    public static boolean isHostSbsVolumeSupported() { return false; }

    @Implementation
    public static int sendHostSbsVolume(int source, float strength, int zero, int volume) {
        hostSbsStrengthCalls.add(new int[] {source, Float.floatToIntBits(strength), zero, volume});
        return hostSbsStrengthResult;
    }

    public static int lastVolume() {
        return hostSbsStrengthCalls.get(hostSbsStrengthCalls.size() - 1)[3];
    }

    public static int lastZeroStep() {
        return hostSbsStrengthCalls.get(hostSbsStrengthCalls.size() - 1)[2];
    }

    @Implementation
    public static int sendHostSbsStrength(int source, float strength) {
        hostSbsStrengthCalls.add(new int[] {source, Float.floatToIntBits(strength)});
        return hostSbsStrengthResult;
    }

    @Implementation
    public static void sendSbsDebugDump() {
        sbsDebugDumpCallCount++;
    }

    @Resetter
    public static void reset() {
        focusRequests.clear();
        focusStatus = focusSequence = 0;
        focusSuccess = true;
        decoderFps = 0;
        hostSbsTelemetryResults.clear();
        hostSbsTelemetryEnabledCalls.clear();
        setVideoModeV2CallCount = 0;
        setVideoModeV2Result = 1;
        sbsDebugDumpCallCount = 0;
        hostFeatureFlags = 0;
        lastV2DesiredMode = 0;
        lastV2RequestId = 0;
        lastV2SourceWidth = 0;
        lastV2SourceHeight = 0;
        streamGammaSupported = false;
        streamGammaResult = -1;
        streamGammaCallCount = 0;
        lastStreamGammaMode = 0;
        lastStreamGammaRequestId = 0;
        hostSbsStrengthSupported = false;
        hostSbsStrengthResult = 1;
        hostSbsStrengthCalls.clear();
    }

    // stubbed methods used by code but not relevant to unit tests
    public static void cleanupBridge() {}
}
