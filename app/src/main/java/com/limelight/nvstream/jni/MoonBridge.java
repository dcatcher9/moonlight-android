package com.limelight.nvstream.jni;

import com.limelight.nvstream.NvConnectionListener;
import com.limelight.nvstream.av.audio.AudioRenderer;
import com.limelight.nvstream.av.video.VideoDecoderRenderer;

public class MoonBridge {
    /* See documentation in Limelight.h for information about these functions and constants */

    public static final AudioConfiguration AUDIO_CONFIGURATION_STEREO = new AudioConfiguration(2, 0x3);
    public static final AudioConfiguration AUDIO_CONFIGURATION_51_SURROUND = new AudioConfiguration(6, 0x3F);
    public static final AudioConfiguration AUDIO_CONFIGURATION_71_SURROUND = new AudioConfiguration(8, 0x63F);

    public static final int VIDEO_FORMAT_H264 = 0x0001;
    public static final int VIDEO_FORMAT_H265 = 0x0100;
    public static final int VIDEO_FORMAT_H265_MAIN10 = 0x0200;
    public static final int VIDEO_FORMAT_AV1_MAIN8 = 0x1000;
    public static final int VIDEO_FORMAT_AV1_MAIN10 = 0x2000;

    public static final int VIDEO_FORMAT_MASK_H264 = 0x000F;
    public static final int VIDEO_FORMAT_MASK_H265 = 0x0F00;
    public static final int VIDEO_FORMAT_MASK_AV1 = 0xF000;
    public static final int VIDEO_FORMAT_MASK_10BIT = 0x2200;

    public static final int SERVER_CODEC_MODE_HEVC = 0x00000100;
    public static final int SERVER_CODEC_MODE_HEVC_MAIN10 = 0x00000200;
    public static final int SERVER_CODEC_MODE_AV1_MAIN8 = 0x00010000;
    public static final int SERVER_CODEC_MODE_AV1_MAIN10 = 0x00020000;
    public static final int SERVER_CODEC_MODE_MASK_HEVC =
            SERVER_CODEC_MODE_HEVC | SERVER_CODEC_MODE_HEVC_MAIN10;
    public static final int SERVER_CODEC_MODE_MASK_AV1 =
            SERVER_CODEC_MODE_AV1_MAIN8 | SERVER_CODEC_MODE_AV1_MAIN10;

    public static final int BUFFER_TYPE_PICDATA = 0;
    public static final int BUFFER_TYPE_SPS = 1;
    public static final int BUFFER_TYPE_PPS = 2;
    public static final int BUFFER_TYPE_VPS = 3;

    public static final int FRAME_TYPE_PFRAME = 0;
    public static final int FRAME_TYPE_IDR = 1;

    public static final int COLORSPACE_REC_601 = 0;
    public static final int COLORSPACE_REC_709 = 1;
    public static final int COLORSPACE_REC_2020 = 2;

    public static final int COLOR_RANGE_LIMITED = 0;
    public static final int COLOR_RANGE_FULL = 1;

    public static final int CAPABILITY_DIRECT_SUBMIT = 1;
    public static final int CAPABILITY_REFERENCE_FRAME_INVALIDATION_AVC = 2;
    public static final int CAPABILITY_REFERENCE_FRAME_INVALIDATION_HEVC = 4;
    public static final int CAPABILITY_REFERENCE_FRAME_INVALIDATION_AV1 = 0x40;

    public static final int DR_OK = 0;
    public static final int DR_NEED_IDR = -1;

    public static final int CONN_STATUS_OKAY = 0;
    public static final int CONN_STATUS_POOR = 1;

    public static final int ML_ERROR_GRACEFUL_TERMINATION = 0;
    public static final int ML_ERROR_NO_VIDEO_TRAFFIC = -100;
    public static final int ML_ERROR_NO_VIDEO_FRAME = -101;
    public static final int ML_ERROR_UNEXPECTED_EARLY_TERMINATION = -102;
    public static final int ML_ERROR_PROTECTED_CONTENT = -103;
    public static final int ML_ERROR_FRAME_CONVERSION = -104;

    public static final int ML_PORT_FLAG_ALL = 0xFFFFFFFF;
    public static final int ML_PORT_FLAG_TCP_47984 = 0x0001;
    public static final int ML_PORT_FLAG_TCP_47989 = 0x0002;
    public static final int ML_PORT_FLAG_TCP_48010 = 0x0004;
    public static final int ML_PORT_FLAG_UDP_47998 = 0x0100;
    public static final int ML_PORT_FLAG_UDP_47999 = 0x0200;
    public static final int ML_PORT_FLAG_UDP_48000 = 0x0400;
    public static final int ML_PORT_FLAG_UDP_48010 = 0x0800;

    public static final int ML_TEST_RESULT_INCONCLUSIVE = 0xFFFFFFFF;

    public static final byte SS_KBE_FLAG_NON_NORMALIZED = 0x01;

    public static final int LI_ERR_UNSUPPORTED = -5501;

    public static final byte LI_TOUCH_EVENT_HOVER       = 0x00;
    public static final byte LI_TOUCH_EVENT_DOWN        = 0x01;
    public static final byte LI_TOUCH_EVENT_UP          = 0x02;
    public static final byte LI_TOUCH_EVENT_MOVE        = 0x03;
    public static final byte LI_TOUCH_EVENT_CANCEL      = 0x04;
    public static final byte LI_TOUCH_EVENT_BUTTON_ONLY = 0x05;
    public static final byte LI_TOUCH_EVENT_HOVER_LEAVE = 0x06;
    public static final byte LI_TOUCH_EVENT_CANCEL_ALL  = 0x07;

    public static final byte LI_TOOL_TYPE_UNKNOWN = 0x00;
    public static final byte LI_TOOL_TYPE_PEN = 0x01;
    public static final byte LI_TOOL_TYPE_ERASER = 0x02;

    public static final byte LI_PEN_BUTTON_PRIMARY = 0x01;
    public static final byte LI_PEN_BUTTON_SECONDARY = 0x02;
    public static final byte LI_PEN_BUTTON_TERTIARY = 0x04;

    public static final byte LI_TILT_UNKNOWN = (byte)0xFF;
    public static final short LI_ROT_UNKNOWN = (short)0xFFFF;

    public static final byte LI_CTYPE_UNKNOWN  = 0x00;
    public static final byte LI_CTYPE_XBOX     = 0x01;
    public static final byte LI_CTYPE_PS       = 0x02;
    public static final byte LI_CTYPE_NINTENDO = 0x03;

    public static final short LI_CCAP_ANALOG_TRIGGERS = 0x01;
    public static final short LI_CCAP_RUMBLE          = 0x02;
    public static final short LI_CCAP_TRIGGER_RUMBLE  = 0x04;
    public static final short LI_CCAP_TOUCHPAD        = 0x08;
    public static final short LI_CCAP_ACCEL           = 0x10;
    public static final short LI_CCAP_GYRO            = 0x20;
    public static final short LI_CCAP_BATTERY_STATE   = 0x40;
    public static final short LI_CCAP_RGB_LED         = 0x80;

    public static final byte LI_MOTION_TYPE_ACCEL = 0x01;
    public static final byte LI_MOTION_TYPE_GYRO  = 0x02;

    public static final byte LI_BATTERY_STATE_UNKNOWN      = 0x00;
    public static final byte LI_BATTERY_STATE_NOT_PRESENT  = 0x01;
    public static final byte LI_BATTERY_STATE_DISCHARGING  = 0x02;
    public static final byte LI_BATTERY_STATE_CHARGING     = 0x03;
    public static final byte LI_BATTERY_STATE_NOT_CHARGING = 0x04; // Connected to power but not charging
    public static final byte LI_BATTERY_STATE_FULL         = 0x05;

    public static final byte LI_BATTERY_PERCENTAGE_UNKNOWN = (byte)0xFF;

    private static final class BridgeSession {
        final long sessionId;
        final AudioRenderer audioRenderer;
        final VideoDecoderRenderer videoRenderer;
        final NvConnectionListener connectionListener;

        BridgeSession(long sessionId, VideoDecoderRenderer videoRenderer, AudioRenderer audioRenderer,
                      NvConnectionListener connectionListener) {
            this.sessionId = sessionId;
            this.audioRenderer = audioRenderer;
            this.videoRenderer = videoRenderer;
            this.connectionListener = connectionListener;
        }
    }

    // Native callback threads snapshot one immutable session. This prevents cleanup/setup races
    // from mixing a renderer from one session with a listener from another.
    private static volatile BridgeSession bridgeSession;
    private static long nextBridgeSessionId;

    static {
        System.loadLibrary("moonlight-core");
        init();
    }

    public static int CAPABILITY_SLICES_PER_FRAME(byte slices) {
        return slices << 24;
    }

    public static class AudioConfiguration {
        public final int channelCount;
        public final int channelMask;

        public AudioConfiguration(int channelCount, int channelMask) {
            this.channelCount = channelCount;
            this.channelMask = channelMask;
        }

        // Creates an AudioConfiguration from the integer value returned by moonlight-common-c
        // See CHANNEL_COUNT_FROM_AUDIO_CONFIGURATION() and CHANNEL_MASK_FROM_AUDIO_CONFIGURATION()
        // in Limelight.h
        private AudioConfiguration(int audioConfiguration) {
            // Check the magic byte before decoding to make sure we got something that's actually
            // a MAKE_AUDIO_CONFIGURATION()-based value and not something else like an older version
            // hardcoded AUDIO_CONFIGURATION value from an earlier version of moonlight-common-c.
            if ((audioConfiguration & 0xFF) != 0xCA) {
                throw new IllegalArgumentException("Audio configuration has invalid magic byte!");
            }

            this.channelCount = (audioConfiguration >> 8) & 0xFF;
            this.channelMask = (audioConfiguration >> 16) & 0xFFFF;
        }

        // See SURROUNDAUDIOINFO_FROM_AUDIO_CONFIGURATION() in Limelight.h
        public int getSurroundAudioInfo() {
            return channelMask << 16 | channelCount;
        }

        @Override
        public boolean equals(Object obj) {
            if (obj instanceof AudioConfiguration) {
                AudioConfiguration that = (AudioConfiguration)obj;
                return this.toInt() == that.toInt();
            }

            return false;
        }

        @Override
        public int hashCode() {
            return toInt();
        }

        // Returns the integer value expected by moonlight-common-c
        // See MAKE_AUDIO_CONFIGURATION() in Limelight.h
        public int toInt() {
            return ((channelMask) << 16) | (channelCount << 8) | 0xCA;
        }
    }

    public static int bridgeDrSetup(int videoFormat, int width, int height, int redrawRate) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            return session.videoRenderer.setup(videoFormat, width, height, redrawRate);
        }
        else {
            return -1;
        }
    }

    public static void bridgeDrStart() {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.videoRenderer.start();
        }
    }

    public static void bridgeDrStop() {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.videoRenderer.stop();
        }
    }

    public static void bridgeDrCleanup() {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.videoRenderer.cleanup();
        }
    }

    // Called from native code; callbacks.c looks it up by name and signature.
    public static int bridgeDrSubmitDecodeUnit(byte[] decodeUnitData, int decodeUnitLength, int decodeUnitType,
                                               int frameNumber, int frameType, char frameHostProcessingLatency,
                                               int frameSourceId, long receiveTimeMs, long enqueueTimeMs,
                                               long hostFrameTimeMs) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.videoRenderer.noteHostFrameTime(frameNumber, hostFrameTimeMs);
            return session.videoRenderer.submitDecodeUnit(decodeUnitData, decodeUnitLength,
                    decodeUnitType, frameNumber, frameType, frameHostProcessingLatency,
                    frameSourceId, receiveTimeMs, enqueueTimeMs);
        }
        else {
            return DR_OK;
        }
    }

    public static int bridgeArInit(int audioConfiguration, int sampleRate, int samplesPerFrame) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            return session.audioRenderer.setup(
                    new AudioConfiguration(audioConfiguration), sampleRate, samplesPerFrame);
        }
        else {
            return -1;
        }
    }

    public static void bridgeArStart() {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.audioRenderer.start();
        }
    }

    public static void bridgeArStop() {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.audioRenderer.stop();
        }
    }

    public static void bridgeArCleanup() {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.audioRenderer.cleanup();
        }
    }

    public static void bridgeArPlaySample(short[] pcmData, int validShortCount) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.audioRenderer.playDecodedAudio(pcmData, validShortCount);
        }
    }

    public static void bridgeClStageStarting(int stage) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.stageStarting(getStageName(stage));
        }
    }

    public static void bridgeClStageComplete(int stage) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.stageComplete(getStageName(stage));
        }
    }

    public static void bridgeClStageFailed(int stage, int errorCode) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.stageFailed(
                    getStageName(stage), getPortFlagsFromStage(stage), errorCode);
        }
    }

    public static void bridgeClConnectionStarted() {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.connectionStarted();
        }
    }

    public static void bridgeClConnectionTerminated(int errorCode, long sessionId) {
        BridgeSession session = bridgeSession;
        // Native termination delivery can outlive stopConnection() and a replacement setupBridge().
        // The ID was captured when native code queued this callback, not when it reached Java.
        if (session != null && session.sessionId == sessionId) {
            session.connectionListener.connectionTerminated(errorCode);
        }
    }

    public static void bridgeClRumble(short controllerNumber, short lowFreqMotor, short highFreqMotor) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.rumble(controllerNumber, lowFreqMotor, highFreqMotor);
        }
    }

    public static void bridgeClConnectionStatusUpdate(int connectionStatus) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.connectionStatusUpdate(connectionStatus);
        }
    }

    public static void bridgeClSetHdrMode(boolean enabled, byte[] hdrMetadata) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.setHdrMode(enabled, hdrMetadata);
        }
    }

    public static void bridgeClRumbleTriggers(short controllerNumber, short leftTrigger, short rightTrigger) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.rumbleTriggers(controllerNumber, leftTrigger, rightTrigger);
        }
    }

    public static void bridgeClSetMotionEventState(short controllerNumber, byte eventType, short sampleRateHz) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.setMotionEventState(controllerNumber, eventType, sampleRateHz);
        }
    }

    public static void bridgeClSetControllerLED(short controllerNumber, byte r, byte g, byte b) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.setControllerLED(controllerNumber, r, g, b);
        }
    }

    // Host SBS depth-engine phase (Apollo extension 0x3006): 0 = idle, 1 = loading, 2 = ready.
    public static void bridgeClDepthStatus(int phase) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.depthStatus(phase);
        }
    }

    public static void bridgeClVideoModeAckV2(int status, int appliedMode, int flags,
                                              int requestId, int stateGeneration,
                                              int appliedSourceWidth, int appliedSourceHeight,
                                              int exactEncodedWidth, int exactEncodedHeight,
                                              int appliedFramerateX100,
                                              int effectiveEncoderBitrateKbps) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.videoModeAckV2(status, appliedMode, flags, requestId,
                    stateGeneration, appliedSourceWidth, appliedSourceHeight,
                    exactEncodedWidth, exactEncodedHeight, appliedFramerateX100,
                    effectiveEncoderBitrateKbps);
        }
    }

    /** Host SBS telemetry v2 state (Apollo extension 0x300A), preserved as its exact wire body. */
    public static void bridgeClHostSbsTelemetryState(byte[] payload) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.hostSbsTelemetryState(payload);
        }
    }

    public static void bridgeClGameSourceStatus(int state, int provider, int presentationGeneration,
                                               int sourceRevision, int sourceWidth, int sourceHeight,
                                               int packedWidth, int packedHeight) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.onGameSourceStatus(state, provider, presentationGeneration,
                    sourceRevision, sourceWidth, sourceHeight, packedWidth, packedHeight);
        }
    }

    public static void bridgeClStreamGammaAck(int status, int requestedMode, int appliedMode,
                                            int requestId, int generation, float whiteNits) {
        BridgeSession session = bridgeSession;
        if (session != null) {
            session.connectionListener.streamGammaAck(status, requestedMode, appliedMode,
                    requestId, generation, whiteNits);
        }
    }

    public static native boolean isStreamGammaSupported();
    public static native int sendStreamGamma(int mode, int requestId);

    /** True once the host's SDP advertised Host SBS strength v1 on an encrypted control stream. */
    public static native boolean isHostSbsStrengthSupported();
    public static native boolean isHostSbsDepthPadSupported();
    public static native boolean isHostSbsVolumeSupported();
    public static native int sendHostSbsVolume(int source, float strength, int zeroHundredths, int volume);
    public static native int sendHostSbsDepthPad(int source, float strength, int zeroHundredths);
    /** Sources of {@link #sendHostSbsStrength}: whose strength the value is. */
    public static final int HOST_SBS_STRENGTH_SOURCE_HOST_AI = 0;
    public static final int HOST_SBS_STRENGTH_SOURCE_GAME = 1;
    /**
     * Sends one source's 3D strength (reliable 0x300E, no acknowledgement). Returns a positive
     * value when queued; zero or negative for an unsupported host or a refused source or value.
     */
    public static native int sendHostSbsStrength(int source, float strength);

    public static synchronized long setupBridge(VideoDecoderRenderer videoRenderer, AudioRenderer audioRenderer, NvConnectionListener connectionListener) {
        long sessionId = ++nextBridgeSessionId;
        bridgeSession = new BridgeSession(sessionId, videoRenderer, audioRenderer, connectionListener);
        return sessionId;
    }

    public static void cleanupBridge() {
        bridgeSession = null;
    }

    public static native int startConnection(String address, String appVersion, String gfeVersion,
                                              String rtspSessionUrl, int serverCodecModeSupport,
                                              int width, int height, int fps,
                                              int bitrate, int packetSize, int streamingRemotely,
                                              int audioConfiguration, int supportedVideoFormats,
                                              int clientRefreshRateX100,
                                              byte[] riAesKey, byte[] riAesIv,
                                              int videoCapabilities,
                                              int colorSpace, int colorRange, long sessionId);

    public static native void stopConnection();

    public static native void interruptConnection();

    // Host-side SBS modes carried by atomic presentation v2 and the launch-time SBS setting.
    // Must match the SBS_MODE_* values in moonlight-common-c's Limelight.h.
    public static final int SBS_MODE_OFF = 0; // No host depth; plain W x H frame.
    public static final int SBS_MODE_AI = 1;  // Host AI depth; 2W x H frame.
    public static final int SBS_MODE_GAME_MONO = 2; // Armed provider; ordinary W x H frame.
    public static final int SBS_MODE_GAME_SBS = 3; // Exact provider SBS or duplicate-eye fallback.
    public static final int LI_FF_FOCUS_HDR_V1 = 0x00800000;
    public static final int LI_FF_FOCUS_V1 = 0x01000000;
    public static final int LI_FF_FOCUS_STATUS_V2 = 0x00400000;
    public static native boolean sendFocus(int mode, int sequence);
    public static native long getFocusStatus();

    public static final int LI_FF_GAME_PROVIDER_V1 = 0x02000000;
    public static final int GAME_SOURCE_WAITING = 0;
    public static final int GAME_SOURCE_READY = 1;
    public static final int GAME_SOURCE_UNSUPPORTED = 2;

    /** Host/client-negotiated atomic presentation transaction support. */
    public static final int LI_FF_ATOMIC_PRESENTATION_MODE_V2 = 0x20000000;

    // Video-mode acknowledgement statuses. Must match the VIDEO_MODE_ACK_* values in Limelight.h.
    /** The requested mode is live on the host. */
    public static final int VIDEO_MODE_ACK_APPLIED = 0;
    /** Failed host validation; do not retry the same request. */
    public static final int VIDEO_MODE_ACK_REJECTED_INVALID = 1;
    /** Valid, but only reachable by reconnecting (no virtual display, or mode not advertised). */
    public static final int VIDEO_MODE_ACK_REJECTED_NEEDS_RECONNECT = 2;
    /** Transient failure; the host attempted the change and rolled it back. Retry allowed. */
    public static final int VIDEO_MODE_ACK_FAILED = 3;

    /**
     * Sends the exact 20-byte atomic presentation v2 request on negotiated Apollo hosts, which
     * change the live video mode without a reconnect. framerateX100 is hundredths of a Hz
     * (6000 = 60 fps, 2997 = 29.97 fps). totalWireBitrateKbps is the total wire budget in the
     * units the client advertises as maximumBitrateKbps in RTSP ANNOUNCE; the host applies its
     * own clamp and FEC/audio deduction. requestId is an opaque correlation token that the host
     * echoes in {@code videoModeAckV2}.
     *
     * @return positive when queued, zero on send failure, or negative when atomic presentation
     * v2 was not negotiated or a parameter is out of range
     */
    public static native int sendSetVideoModeV2(int desiredMode, int requestId,
                                                int sourceWidth, int sourceHeight,
                                                int framerateX100,
                                                int totalWireBitrateKbps);

    /** Returns the feature flags advertised by the active host during RTSP negotiation. */
    public static native int getHostFeatureFlags();

    /**
     * Enables, changes cadence, or disables Apollo host SBS telemetry v2.
     *
     * @return positive when queued, zero when nothing was queued (a send failure, or a
     * requestId or intervalMs outside 0..65535), or negative when the host did not advertise
     * LI_FF_HOST_SBS_TELEMETRY_V2
     */
    public static native int sendHostSbsTelemetrySubscription(
            boolean enabled, boolean focused, int requestId, int intervalMs);

    /** Request a fresh video IDR after a client-side decoder/surface transition. */
    public static native void requestIdrFrame();

    // Ask the host (Apollo protocol extension) to dump one SBS debug frame (source/depth/SBS)
    // to the host's configured debug dir. For diagnosing 2D->3D reprojection artifacts.
    public static native void sendSbsDebugDump();

    public static native void sendEmptyPayload();

    public static native void sendMouseMove(short deltaX, short deltaY);

    public static native void sendMousePosition(short x, short y, short referenceWidth, short referenceHeight);

    public static native void sendMouseMoveAsMousePosition(short deltaX, short deltaY, short referenceWidth, short referenceHeight);

    public static native void sendMouseButton(byte buttonEvent, byte mouseButton);

    public static native void sendMultiControllerInput(short controllerNumber,
                                    short activeGamepadMask, int buttonFlags,
                                    byte leftTrigger, byte rightTrigger,
                                    short leftStickX, short leftStickY,
                                    short rightStickX, short rightStickY);

    public static native int sendTouchEvent(byte eventType, int pointerId, float x, float y, float pressure,
                                            float contactAreaMajor, float contactAreaMinor, short rotation);

    public static native int sendPenEvent(byte eventType, byte toolType, byte penButtons, float x, float y,
                                          float pressure, float contactAreaMajor, float contactAreaMinor,
                                          short rotation, byte tilt);

    public static native int sendControllerArrivalEvent(byte controllerNumber, short activeGamepadMask, byte type, int supportedButtonFlags, short capabilities);

    public static native int sendControllerTouchEvent(byte controllerNumber, byte eventType, int pointerId, float x, float y, float pressure);

    public static native int sendControllerMotionEvent(byte controllerNumber, byte motionType, float x, float y, float z);

    public static native int sendControllerBatteryEvent(byte controllerNumber, byte batteryState, byte batteryPercentage);

    public static native void sendKeyboardInput(short keyMap, byte keyDirection, byte modifier, byte flags);

    public static native void sendMouseHighResScroll(short scrollAmount);

    public static native void sendMouseHighResHScroll(short scrollAmount);

    /** Sends standard UTF-8 bytes, not JNI's modified UTF-8, as one text event. */
    public static native void sendUtf8Text(byte[] utf8Text);

    public static native String getStageName(int stage);

    public static native String findExternalAddressIP4(String stunHostName, int stunPort);

    public static native int getPendingAudioDuration();

    public static native int getPendingVideoFrames();

    public static native void setVideoDecoderFrameRate(int fps);

    // Unsigned 32-bit cumulative counters, reset at native stream initialization.
    public static native long getVideoDecoderDroppedFrames();
    public static native long getVideoFrameGaps();
    public static native long getVideoFramesReceived();

    public static native int testClientConnectivity(String testServerHostName, int referencePort, int testFlags);

    public static native int getPortFlagsFromStage(int stage);

    public static native int getPortFlagsFromTerminationErrorCode(int errorCode);

    public static native String stringifyPortFlags(int portFlags, String separator);

    // The RTT is in the top 32 bits, and the RTT variance is in the bottom 32 bits
    public static native long getEstimatedRttInfo();

    public static native String getLaunchUrlQueryParameters();

    public static native byte guessControllerType(int vendorId, int productId);

    public static native boolean guessControllerHasPaddles(int vendorId, int productId);

    public static native boolean guessControllerHasShareButton(int vendorId, int productId);

    public static native void init();
}
