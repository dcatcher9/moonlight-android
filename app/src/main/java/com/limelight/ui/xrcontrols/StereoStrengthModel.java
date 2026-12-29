package com.limelight.ui.xrcontrols;

import com.limelight.ui.PresentationMode;

/**
 * What the mode options pane shows for the 3D strength: the value of each mode that has one,
 * and how far the connected host takes the two values it applies (Host AI 3D and Game 3D).
 * Client AI 3D can always be adjusted, because the headset applies it.
 *
 * <p>Immutable.</p>
 */
public final class StereoStrengthModel {
    /** {@link #hostTotal} while no connection has finished starting: nothing is known or sent. */
    public static final int HOST_UNKNOWN = -1;
    /** {@link #hostTotal} of a connected host that did not advertise the depth control message. */
    public static final int HOST_TAKES_NONE = 0;

    public static final StereoStrengthModel DEFAULTS = new StereoStrengthModel(
            null, null, StereoStrength.DEFAULT, 0f, HOST_UNKNOWN);

    private final StereoDepth hostDepth;
    private final StereoDepth gameDepth;
    public final float clientStrength;
    public final float clientZero;
    /**
     * How far both ends of a depth go together on the connected host, in tenths of a percent, or
     * one of the two above.
     */
    public final int hostTotal;

    public StereoStrengthModel(StereoDepth hostDepth, StereoDepth gameDepth, float clientStrength,
                               float clientZero, int hostTotal) {
        this.hostDepth = hostDepth;
        this.gameDepth = gameDepth;
        this.clientStrength = StereoStrength.sanitize(clientStrength);
        this.clientZero = StereoStrength.sanitizeZero(clientZero);
        this.hostTotal = hostTotal;
    }

    /** The viewer's depth for {@code mode}; null for the default, which each screen has its own of. */
    public StereoDepth depthFor(PresentationMode mode) {
        return mode == PresentationMode.HOST_SBS_AI ? hostDepth
                : mode == PresentationMode.GAME_3D ? gameDepth : null;
    }

    /** Whether moving {@code mode}'s control can change the picture on this connection. */
    public boolean isAdjustable(PresentationMode mode) {
        return mode == PresentationMode.CLIENT_SBS_AI
                || (StereoDepth.appliesTo(mode) && hostTotal > 0);
    }

    /** Whether {@code mode}'s control is missing because this host lacks the capability. */
    public boolean isRefusedByHost(PresentationMode mode) {
        return StereoDepth.appliesTo(mode) && hostTotal == HOST_TAKES_NONE;
    }

    /** This model with {@code mode}'s depth replaced. */
    public StereoStrengthModel withDepth(PresentationMode mode, StereoDepth depth) {
        return new StereoStrengthModel(mode == PresentationMode.HOST_SBS_AI ? depth : hostDepth,
                mode == PresentationMode.GAME_3D ? depth : gameDepth,
                clientStrength, clientZero, hostTotal);
    }

    /** This model with Client AI 3D's strength replaced. */
    public StereoStrengthModel withStrength(float strength, float zero) {
        return new StereoStrengthModel(hostDepth, gameDepth, strength, zero, hostTotal);
    }
}
