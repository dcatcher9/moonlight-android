package com.limelight.ui.xrcontrols;

import com.limelight.ui.PresentationMode;

/**
 * What the mode options pane shows for the 3D strength: the value of each mode that has one,
 * and whether the connected host can take the two values it applies (Host AI 3D and Game 3D).
 * Client AI 3D can always be adjusted, because the headset applies it.
 *
 * <p>Immutable.</p>
 */
public final class StereoStrengthModel {
    /** Whether the host takes the depth control message. */
    public enum HostSupport {
        /** No connection has finished starting, so nothing is known and nothing is sent. */
        UNKNOWN,
        SUPPORTED,
        /** The connected host did not advertise the message. */
        UNSUPPORTED
    }

    public static final StereoStrengthModel DEFAULTS = new StereoStrengthModel(
            null, null, StereoStrength.DEFAULT, 0f, HostSupport.UNKNOWN);

    private final StereoDepth hostDepth;
    private final StereoDepth gameDepth;
    public final float clientStrength;
    public final float clientZero;
    public final HostSupport hostSupport;

    public StereoStrengthModel(StereoDepth hostDepth, StereoDepth gameDepth, float clientStrength,
                               float clientZero, HostSupport hostSupport) {
        this.hostDepth = hostDepth;
        this.gameDepth = gameDepth;
        this.clientStrength = StereoStrength.sanitize(clientStrength);
        this.clientZero = StereoStrength.sanitizeZero(clientZero);
        this.hostSupport = java.util.Objects.requireNonNull(hostSupport, "hostSupport");
    }

    /** The viewer's depth for {@code mode}; null for the default, which each screen has its own of. */
    public StereoDepth depthFor(PresentationMode mode) {
        return mode == PresentationMode.HOST_SBS_AI ? hostDepth
                : mode == PresentationMode.GAME_3D ? gameDepth : null;
    }

    /** Whether moving {@code mode}'s control can change the picture on this connection. */
    public boolean isAdjustable(PresentationMode mode) {
        return mode == PresentationMode.CLIENT_SBS_AI
                || (StereoDepth.appliesTo(mode) && hostSupport == HostSupport.SUPPORTED);
    }

    /** Whether {@code mode}'s control is missing because this host lacks the capability. */
    public boolean isRefusedByHost(PresentationMode mode) {
        return StereoDepth.appliesTo(mode) && hostSupport == HostSupport.UNSUPPORTED;
    }

    /** This model with {@code mode}'s depth replaced. */
    public StereoStrengthModel withDepth(PresentationMode mode, StereoDepth depth) {
        return new StereoStrengthModel(mode == PresentationMode.HOST_SBS_AI ? depth : hostDepth,
                mode == PresentationMode.GAME_3D ? depth : gameDepth,
                clientStrength, clientZero, hostSupport);
    }

    /** This model with Client AI 3D's strength replaced. */
    public StereoStrengthModel withStrength(float strength, float zero) {
        return new StereoStrengthModel(hostDepth, gameDepth, strength, zero, hostSupport);
    }
}
