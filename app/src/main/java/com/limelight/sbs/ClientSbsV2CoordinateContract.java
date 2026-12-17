package com.limelight.sbs;

/**
 * Model-independent linear-coordinate and source-time camera constants shared with Apollo. The
 * GPU depth and disparity shaders compile them in, except the pop strength, which the disparity
 * shader reads as a uniform so the viewer can change it while streaming.
 * {@code tools/calibrate-zipdepth-v2-scale.py} reads {@link #COLLAPSE_ABS_EPSILON} from this file.
 */
public final class ClientSbsV2CoordinateContract {
    /** Strength the client uses until the viewer chooses another; also the host's default. */
    public static final float DEFAULT_POP_STRENGTH = 2.0f;
    /** Inclusive range of the viewer's strength; the host accepts the same range. */
    public static final float MIN_POP_STRENGTH = 1.5f;
    public static final float MAX_POP_STRENGTH = 3.5f;
    public static final int MIN_ZERO_HUNDREDTHS = -20;
    public static final int MAX_ZERO_HUNDREDTHS = 80;
    public static final float PARALLAX_PER_POP = 0.00375f;
    public static final float CONTAINER_LIMIT = 0.04f;
    public static final float COLLAPSE_ABS_EPSILON = 1.0e-6f;
    public static final float ADAPTIVE_TIME_CONSTANT_SECONDS = 0.5f;
    public static final float ADAPTIVE_LOG_SCALE_RATE = (float) Math.log(2.0);
    public static final long ADAPTIVE_MAX_TICK_GAP_US = 250_000L;

    public static boolean isValidZero(float zero) {
        return zero >= MIN_ZERO_HUNDREDTHS / 100f && zero <= MAX_ZERO_HUNDREDTHS / 100f;
    }

    private ClientSbsV2CoordinateContract() {
    }

    /** A finite strength inside the inclusive range. */
    public static boolean isValidPopStrength(float strength) {
        return Float.isFinite(strength)
                && strength >= MIN_POP_STRENGTH && strength <= MAX_POP_STRENGTH;
    }
}
