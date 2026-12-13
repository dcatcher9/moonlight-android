package com.limelight.preferences;

import com.limelight.ui.PresentationMode;
import com.limelight.ui.xrcontrols.StreamQualityTuple;
import com.limelight.utils.ClientSbsPipelineContract;

/**
 * Pure live-versus-reconnect classification for staged XR session settings.
 * {@link XrSessionSettingsController} owns the state and passes it in; nothing here reads or
 * writes controller fields.
 */
final class XrLiveApplyClassifier {
    private static final String CLIENT_MODEL_ID =
            PreferenceConfiguration.CLIENT_SBS_DEPTH_MODEL_ZIPDEPTH_BASE_FP16;

    /**
     * Classifies the pending-vs-live quality delta for one mode. Across modes even equal
     * logical tuples can change the encoded raster. The presenter checks that boundary
     * against the negotiated codec, Game capability and current decoder before sending.
     *
     * <p>v1 rules:</p>
     * <ul>
     *   <li>Bitrate deltas are always live: the host re-clamps its own wire budget.</li>
     *   <li>Frame-rate deltas apply live. The decoder adopts the acknowledged cadence.</li>
     *   <li>Resolution deltas are live when the new decoded frame fits the decoder's configured
     *       adaptive-playback envelope.</li>
     *   <li>Crossing between landscape and portrait reconnects. Decoder envelopes cover the real
     *       choices in their launch orientation instead of a synthetic square made from both
     *       independent long-axis maxima.</li>
     * </ul>
     */
    static boolean qualityDeltaRequiresReconnect(
            PresentationMode mode, StreamQualityTuple pending,
            StreamQualityTuple liveStreamQuality, boolean liveVideoModeSupported,
            int liveResolutionMaxWidth, int liveResolutionMaxHeight, Object appliedCodec) {
        if (pending.equals(liveStreamQuality)) {
            return false;
        }
        if (!liveVideoModeSupported) {
            return true;
        }
        if (pending.resolution.equals(liveStreamQuality.resolution)) {
            // Bitrate and/or frame rate only.
            return false;
        }
        return !resolutionChangeAppliesLive(mode, pending.resolution, liveStreamQuality,
                liveResolutionMaxWidth, liveResolutionMaxHeight, appliedCodec);
    }

    private static boolean resolutionChangeAppliesLive(
            PresentationMode mode, String resolution, StreamQualityTuple liveStreamQuality,
            int liveResolutionMaxWidth, int liveResolutionMaxHeight, Object appliedCodec) {
        if (liveResolutionMaxWidth <= 0 || liveResolutionMaxHeight <= 0) {
            return false;
        }
        int[] dimensions = StreamQualityTuple.parseResolutionSize(resolution);
        int[] liveDimensions = StreamQualityTuple.parseResolutionSize(liveStreamQuality.resolution);
        if (dimensions == null || liveDimensions == null) {
            // No size to check against the decoder envelope, and the presenter's live path
            // refuses the same value, so the change is classified as a reconnect.
            return false;
        }
        if ((dimensions[0] < dimensions[1]) != (liveDimensions[0] < liveDimensions[1])) {
            return false;
        }
        // Host SBS AI packs two eyes into one encoded frame, so the decoder sees the 2W x H raster
        // after the host's codec fit. Packed Game 3D (SBS_MODE_GAME_SBS) encodes exactly 2W x H
        // with no codec fit. The settings controller is not told the Game wire mode, so Game 3D
        // is always checked against that packed raster: a mono Game stream widens later at the
        // same W x H. Client SBS decodes a plain W x H — its 2W x H packing is produced
        // on-device for SceneCore and is not decoder-constrained. 2D and Movie 3D decode W x H.
        long decodedWidth;
        long decodedHeight;
        if (mode == PresentationMode.HOST_SBS_AI) {
            int[] packed = HostSbsGeometry.packedDimensions(
                    dimensions[0], dimensions[1], hostSbsFitVideoFormat(appliedCodec));
            decodedWidth = packed[0];
            decodedHeight = packed[1];
        } else if (mode == PresentationMode.GAME_3D) {
            decodedWidth = 2L * dimensions[0];
            decodedHeight = dimensions[1];
        } else {
            decodedWidth = dimensions[0];
            decodedHeight = dimensions[1];
        }
        return decodedWidth <= liveResolutionMaxWidth
                && decodedHeight <= liveResolutionMaxHeight;
    }

    /**
     * Codec family used for the Host SBS AI packed-raster fit. The caller is not told the
     * negotiated codec, so it passes the applied codec preference: forced H.264 selects the H.264
     * axis limit; every other choice, including Auto, selects the HEVC/AV1 limit. The HEVC/AV1
     * fit is never smaller than the H.264 fit in either axis, so an Auto session that negotiated
     * H.264 is classified against a raster at least as large as the encoded one.
     */
    private static int hostSbsFitVideoFormat(Object appliedCodec) {
        return XrSettingChoices.CODEC_H264.equals(appliedCodec)
                ? com.limelight.nvstream.jni.MoonBridge.VIDEO_FORMAT_H264
                : com.limelight.nvstream.jni.MoonBridge.VIDEO_FORMAT_H265;
    }

    static ClientSbsPipelineContract clientSbsPipelineFor(String resolution) {
        int[] size = StreamQualityTuple.parseResolutionSize(resolution);
        return size == null ? null : ClientSbsPipelineContract.forStream(
                CLIENT_MODEL_ID, (double) size[0] / size[1]);
    }

    /** This check is independent of any change in wire quality. */
    static boolean clientSbsPipelineMatches(ClientSbsPipelineContract renderer, String resolution) {
        return renderer != null && renderer.equals(clientSbsPipelineFor(resolution));
    }

    private XrLiveApplyClassifier() {
    }
}
