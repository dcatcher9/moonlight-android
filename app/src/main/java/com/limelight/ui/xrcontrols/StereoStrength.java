package com.limelight.ui.xrcontrols;

import com.limelight.sbs.ClientSbsV2CoordinateContract;
import com.limelight.ui.PresentationMode;

import java.util.Locale;

/**
 * The 3D strength the viewer sets for Host AI 3D, Game 3D and Client AI 3D: its steps, its
 * saved-value key and its text. Each of the three modes keeps its own value; 2D and Movie 3D
 * have none.
 *
 * <p>The headset applies the Client AI 3D value itself. The other two go to the host, each
 * under its own source number. Host AI 3D's value is the strength of the host's conversion.
 * Game 3D scales the game's add-on strength by {@code value / 1.75}. Text games using
 * host depth take the Game 3D value directly.</p>
 *
 * <p>The range and the default come from {@link ClientSbsV2CoordinateContract}; the host
 * accepts the same range for both of its sources. Values are whole steps of 0.05, so a value
 * read back from storage or from the slider is always one of the {@link #STEP_COUNT} + 1 exact
 * floats that {@link #fromStep} returns.</p>
 *
 * <p>Stateless; safe from any thread.</p>
 */
public final class StereoStrength {
    public static final String VOLUME_KEY = "xr_stereo_volume_percent";

    public static final int VOLUME_MAX = 350;
    public static final int VOLUME_STEP = 5;

    public static int volume(int percent) {
        int bounded = Math.max(0, Math.min(VOLUME_MAX, percent));
        return ((bounded + VOLUME_STEP / 2) / VOLUME_STEP) * VOLUME_STEP;
    }

    public static final float DEFAULT = ClientSbsV2CoordinateContract.DEFAULT_POP_STRENGTH;
    public static final float MIN = ClientSbsV2CoordinateContract.MIN_POP_STRENGTH;
    public static final float MAX = ClientSbsV2CoordinateContract.MAX_POP_STRENGTH;
    private static final int MIN_HUNDREDTHS = Math.round(MIN * 100);
    private static final int STEP_HUNDREDTHS = 5;
    /** Number of 0.05 steps between {@link #MIN} and {@link #MAX}. */
    public static final int STEP_COUNT = (Math.round(MAX * 100) - MIN_HUNDREDTHS) / STEP_HUNDREDTHS;
    /** Per-mode key in the session settings store; the value is a float. */
    public static final String PREFERENCE_KEY = "xr_stereo_strength";

    public static final String ZERO_KEY = "xr_stereo_zero_adjustment";
    public static final int MIN_ZERO_STEP = ClientSbsV2CoordinateContract.MIN_ZERO_HUNDREDTHS;
    public static final int MAX_ZERO_STEP = ClientSbsV2CoordinateContract.MAX_ZERO_HUNDREDTHS;
    public static final int ZERO_STEP_COUNT = MAX_ZERO_STEP - MIN_ZERO_STEP;

    public static int zeroStep(float adjustment) {
        return Float.isFinite(adjustment)
                ? Math.max(MIN_ZERO_STEP, Math.min(MAX_ZERO_STEP, Math.round(adjustment * 100f))) : 0;
    }

    public static float sanitizeZero(float adjustment) {
        return zeroStep(adjustment) / 100f;
    }

    private StereoStrength() {
    }

    /** Whether {@code mode} has a strength the viewer can set. */
    public static boolean appliesTo(PresentationMode mode) {
        return mode == PresentationMode.CLIENT_SBS_AI || isHostApplied(mode);
    }

    /** Whether the host applies {@code mode}'s strength, so that the host must support it. */
    public static boolean isHostApplied(PresentationMode mode) {
        return mode == PresentationMode.HOST_SBS_AI || mode == PresentationMode.GAME_3D;
    }

    /** The strength at {@code step}, clamped to the range. */
    public static float fromStep(int step) {
        int clamped = Math.max(0, Math.min(STEP_COUNT, step));
        return (MIN_HUNDREDTHS + STEP_HUNDREDTHS * clamped) / 100.0f;
    }

    /** The step nearest to {@code strength}; a non-finite value gives the default's step. */
    public static int toStep(float strength) {
        if (!Float.isFinite(strength)) {
            return toStep(DEFAULT);
        }
        float steps = (strength * 100.0f - MIN_HUNDREDTHS) / STEP_HUNDREDTHS;
        return Math.max(0, Math.min(STEP_COUNT, Math.round(steps)));
    }

    /** The nearest in-range step value; a non-finite value gives the default. */
    public static float sanitize(float strength) {
        return fromStep(toStep(strength));
    }

    /** Two decimals in every locale, for example {@code 1.75}. */
    public static String label(float strength) {
        return String.format(Locale.US, "%.2f", strength);
    }
}
