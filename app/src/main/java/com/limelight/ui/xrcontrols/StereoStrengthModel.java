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
    /** Whether the host takes the strength control message. */
    public enum HostSupport {
        /** No connection has finished starting, so nothing is known and nothing is sent. */
        UNKNOWN,
        SUPPORTED,
        DEPTH_PAD,
        /** The connected host did not advertise the message. */
        UNSUPPORTED
    }

    public static final StereoStrengthModel DEFAULTS = new StereoStrengthModel(
            StereoStrength.DEFAULT, StereoStrength.DEFAULT, StereoStrength.DEFAULT,
            HostSupport.UNKNOWN);

    public final float hostStrength;
    public final float gameStrength;
    public final float clientStrength;
    public final HostSupport hostSupport;
    private final float hostZero, gameZero, clientZero;

    public StereoStrengthModel(float hostStrength, float gameStrength, float clientStrength,
                               HostSupport hostSupport) {
        this(hostStrength, gameStrength, clientStrength, hostSupport, 0f, 0f, 0f);
    }

    public StereoStrengthModel(float hostStrength, float gameStrength, float clientStrength,
                               HostSupport hostSupport, float hostZero, float gameZero, float clientZero) {
        this.hostZero = StereoStrength.sanitizeZero(hostZero);
        this.gameZero = StereoStrength.sanitizeZero(gameZero);
        this.clientZero = StereoStrength.sanitizeZero(clientZero);
        this.hostStrength = StereoStrength.sanitize(hostStrength);
        this.gameStrength = StereoStrength.sanitize(gameStrength);
        this.clientStrength = StereoStrength.sanitize(clientStrength);
        this.hostSupport = java.util.Objects.requireNonNull(hostSupport, "hostSupport");
    }

    /** The value of {@code mode}; the default for a mode without a strength. */
    public float strengthFor(PresentationMode mode) {
        if (mode == PresentationMode.HOST_SBS_AI) {
            return hostStrength;
        }
        if (mode == PresentationMode.GAME_3D) {
            return gameStrength;
        }
        return mode == PresentationMode.CLIENT_SBS_AI ? clientStrength : StereoStrength.DEFAULT;
    }

    public float zeroFor(PresentationMode mode) {
        if (mode == PresentationMode.HOST_SBS_AI) return hostZero;
        if (mode == PresentationMode.GAME_3D) return gameZero;
        return mode == PresentationMode.CLIENT_SBS_AI ? clientZero : 0f;
    }

    public boolean hasPad(PresentationMode mode) {
        return mode == PresentationMode.CLIENT_SBS_AI
                || (StereoStrength.isHostApplied(mode) && hostSupport == HostSupport.DEPTH_PAD);
    }

    /** Whether moving {@code mode}'s slider can change the picture on this connection. */
    public boolean isAdjustable(PresentationMode mode) {
        return hasPad(mode) || (StereoStrength.isHostApplied(mode) && hostSupport == HostSupport.SUPPORTED);
    }

    /** Whether {@code mode}'s slider is off because this host lacks the capability. */
    public boolean isRefusedByHost(PresentationMode mode) {
        return StereoStrength.isHostApplied(mode) && hostSupport == HostSupport.UNSUPPORTED;
    }

    /** This model with {@code mode}'s value replaced; unchanged for a mode without one. */
    public StereoStrengthModel withStrength(PresentationMode mode, float strength) {
        return withStrength(mode, strength, zeroFor(mode));
    }

    public StereoStrengthModel withStrength(PresentationMode mode, float strength, float zero) {
        if (!StereoStrength.appliesTo(mode)) {
            return this;
        }
        return new StereoStrengthModel(
                mode == PresentationMode.HOST_SBS_AI ? strength : hostStrength,
                mode == PresentationMode.GAME_3D ? strength : gameStrength,
                mode == PresentationMode.CLIENT_SBS_AI ? strength : clientStrength,
                hostSupport,
                mode == PresentationMode.HOST_SBS_AI ? zero : hostZero,
                mode == PresentationMode.GAME_3D ? zero : gameZero,
                mode == PresentationMode.CLIENT_SBS_AI ? zero : clientZero);
    }
}
