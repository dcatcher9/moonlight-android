package com.limelight.ui.xrcontrols;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.limelight.sbs.ClientSbsV2CoordinateContract;
import com.limelight.ui.PresentationMode;

import org.junit.Test;

public class StereoStrengthTest {
    @Test
    public void rangeDefaultAndStepAreTheOwnerContract() {
        assertEquals(1.5f, StereoStrength.MIN, 0.0f);
        assertEquals(3.5f, StereoStrength.MAX, 0.0f);
        assertEquals(2.0f, StereoStrength.DEFAULT, 0.0f);
        assertEquals(40, StereoStrength.STEP_COUNT);
        assertEquals(StereoStrength.MIN, StereoStrength.fromStep(0), 0.0f);
        assertEquals(StereoStrength.MAX, StereoStrength.fromStep(StereoStrength.STEP_COUNT), 0.0f);
        // The default is a step, so an untouched slider reproduces the default bit for bit.
        assertEquals(10, StereoStrength.toStep(StereoStrength.DEFAULT));
        assertEquals(Float.floatToIntBits(2.0f),
                Float.floatToIntBits(StereoStrength.fromStep(10)));
    }

    @Test
    public void everyStepIsTheNearestFloatOfItsTwoDecimalValueAndRoundTrips() {
        for (int step = 0; step <= StereoStrength.STEP_COUNT; step++) {
            float value = StereoStrength.fromStep(step);
            String decimal = String.valueOf(150 + 5 * step);
            float expected = Float.parseFloat(
                    decimal.charAt(0) + "." + decimal.substring(1));
            assertEquals(Float.floatToIntBits(expected), Float.floatToIntBits(value));
            assertEquals(step, StereoStrength.toStep(value));
            assertEquals(value, StereoStrength.sanitize(value), 0.0f);
            assertTrue(ClientSbsV2CoordinateContract.isValidPopStrength(value));
            if (step > 0) {
                assertEquals(0.05f, value - StereoStrength.fromStep(step - 1), 1.0e-6f);
            }
        }
    }

    @Test
    public void sanitizeClampsSnapsAndReplacesNonFiniteValues() {
        assertEquals(StereoStrength.MIN, StereoStrength.sanitize(0.0f), 0.0f);
        assertEquals(StereoStrength.MIN, StereoStrength.sanitize(-3.0f), 0.0f);
        assertEquals(StereoStrength.MAX, StereoStrength.sanitize(9.0f), 0.0f);
        // A non-finite value carries no intent to clamp towards; it becomes the default.
        assertEquals(StereoStrength.DEFAULT,
                StereoStrength.sanitize(Float.POSITIVE_INFINITY), 0.0f);
        assertEquals(StereoStrength.DEFAULT,
                StereoStrength.sanitize(Float.NEGATIVE_INFINITY), 0.0f);
        assertEquals(StereoStrength.DEFAULT, StereoStrength.sanitize(Float.NaN), 0.0f);
        assertEquals(StereoStrength.fromStep(6), StereoStrength.sanitize(1.81f), 0.0f);
        assertEquals(StereoStrength.fromStep(7), StereoStrength.sanitize(1.84f), 0.0f);
        assertEquals(StereoStrength.MIN, StereoStrength.fromStep(-1), 0.0f);
        assertEquals(2.55f, StereoStrength.fromStep(21), 0.0f);
        assertEquals(StereoStrength.MAX, StereoStrength.fromStep(41), 0.0f);
    }

    @Test
    public void labelsUseTwoDecimalsInEveryLocale() {
        java.util.Locale previous = java.util.Locale.getDefault();
        java.util.Locale.setDefault(java.util.Locale.GERMANY);
        try {
            assertEquals("2.00", StereoStrength.label(StereoStrength.DEFAULT));
            assertEquals("1.50", StereoStrength.label(StereoStrength.MIN));
            assertEquals("3.50", StereoStrength.label(StereoStrength.MAX));
        } finally {
            java.util.Locale.setDefault(previous);
        }
    }

    @Test
    public void onlyTheThreeDepthModesHaveAStrengthAndTheHostAppliesTwoOfThem() {
        for (PresentationMode mode : PresentationMode.values()) {
            boolean expected = mode == PresentationMode.HOST_SBS_AI
                    || mode == PresentationMode.GAME_3D
                    || mode == PresentationMode.CLIENT_SBS_AI;
            assertEquals(mode.name(), expected, StereoStrength.appliesTo(mode));
            assertEquals(mode.name(), expected && mode != PresentationMode.CLIENT_SBS_AI,
                    StereoStrength.isHostApplied(mode));
        }
    }

    @Test
    public void modelKeepsOneValueForEachModeAndGatesOnlyTheHostAppliedOnes() {
        StereoStrengthModel model = new StereoStrengthModel(2.0f, 1.6f, 2.5f,
                StereoStrengthModel.HostSupport.UNSUPPORTED);
        assertEquals(2.0f, model.strengthFor(PresentationMode.HOST_SBS_AI), 0.0f);
        assertEquals(1.6f, model.strengthFor(PresentationMode.GAME_3D), 0.0f);
        assertEquals(2.5f, model.strengthFor(PresentationMode.CLIENT_SBS_AI), 0.0f);
        assertEquals(StereoStrength.DEFAULT,
                model.strengthFor(PresentationMode.MOVIE_3D), 0.0f);
        assertFalse(model.isAdjustable(PresentationMode.HOST_SBS_AI));
        assertFalse(model.isAdjustable(PresentationMode.GAME_3D));
        assertTrue(model.isAdjustable(PresentationMode.CLIENT_SBS_AI));
        assertFalse(model.isAdjustable(PresentationMode.NORMAL));
        assertFalse(model.isAdjustable(PresentationMode.MOVIE_3D));
        assertTrue(model.isRefusedByHost(PresentationMode.HOST_SBS_AI));
        assertTrue(model.isRefusedByHost(PresentationMode.GAME_3D));
        assertFalse(model.isRefusedByHost(PresentationMode.CLIENT_SBS_AI));

        // Between connections the host-applied sliders are off, but no host has refused them.
        StereoStrengthModel unknown = StereoStrengthModel.DEFAULTS;
        assertFalse(unknown.isAdjustable(PresentationMode.HOST_SBS_AI));
        assertFalse(unknown.isAdjustable(PresentationMode.GAME_3D));
        assertTrue(unknown.isAdjustable(PresentationMode.CLIENT_SBS_AI));
        assertFalse(unknown.isRefusedByHost(PresentationMode.HOST_SBS_AI));
        assertFalse(unknown.isRefusedByHost(PresentationMode.GAME_3D));

        StereoStrengthModel supported = new StereoStrengthModel(2.0f, 1.6f, 2.5f,
                StereoStrengthModel.HostSupport.SUPPORTED);
        assertTrue(supported.isAdjustable(PresentationMode.HOST_SBS_AI));
        assertTrue(supported.isAdjustable(PresentationMode.GAME_3D));
        assertFalse(supported.isAdjustable(PresentationMode.MOVIE_3D));
        assertFalse(supported.isRefusedByHost(PresentationMode.HOST_SBS_AI));

        StereoStrengthModel moved = supported.withStrength(PresentationMode.GAME_3D, 2.2f);
        assertEquals(2.0f, moved.hostStrength, 0.0f);
        assertEquals(2.2f, moved.gameStrength, 0.0f);
        assertEquals(2.5f, moved.clientStrength, 0.0f);
        assertEquals(StereoStrengthModel.HostSupport.SUPPORTED, moved.hostSupport);
        assertNotEquals(supported.gameStrength, moved.gameStrength, 0.0f);
        assertTrue(supported == supported.withStrength(PresentationMode.NORMAL, 2.2f));
    }
}
