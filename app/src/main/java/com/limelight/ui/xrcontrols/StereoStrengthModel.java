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
        VOLUME,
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
    private final int hostVolume, gameVolume;
    private final float hostZero, gameZero, clientZero;

    public StereoStrengthModel(float hostStrength, float gameStrength, float clientStrength,
                               HostSupport hostSupport) {
        this(hostStrength, gameStrength, clientStrength, hostSupport, 0f, 0f, 0f);
    }

    public StereoStrengthModel(float hostStrength, float gameStrength, float clientStrength,
                               HostSupport hostSupport, float hostZero, float gameZero, float clientZero) {
        this(hostStrength, gameStrength, clientStrength, hostSupport, hostZero, gameZero, clientZero, 100, 100);
    }

    public StereoStrengthModel(float hostStrength, float gameStrength, float clientStrength,
                               HostSupport hostSupport, float hostZero, float gameZero, float clientZero,
                               int hostVolume, int gameVolume) {
        this.hostVolume = StereoStrength.volume(hostVolume);
        this.gameVolume = StereoStrength.volume(gameVolume);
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

    public int volumeFor(PresentationMode mode) {
        return mode == PresentationMode.HOST_SBS_AI ? hostVolume : mode == PresentationMode.GAME_3D ? gameVolume : 100;
    }

    public boolean hasVolume(PresentationMode mode) {
        return StereoStrength.isHostApplied(mode) && hostSupport == HostSupport.VOLUME;
    }

    public boolean hasPad(PresentationMode mode) {
        return mode == PresentationMode.CLIENT_SBS_AI
                || hasVolume(mode) || (StereoStrength.isHostApplied(mode) && hostSupport == HostSupport.DEPTH_PAD);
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
        return withControls(mode, strength, zero, volumeFor(mode));
    }

    public StereoStrengthModel withControls(PresentationMode mode, float strength, float zero, int volume) {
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
                mode == PresentationMode.CLIENT_SBS_AI ? zero : clientZero,
                mode == PresentationMode.HOST_SBS_AI ? volume : hostVolume,
                mode == PresentationMode.GAME_3D ? volume : gameVolume);
    }
}
