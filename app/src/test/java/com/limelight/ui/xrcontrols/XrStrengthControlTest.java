package com.limelight.ui.xrcontrols;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;

import androidx.appcompat.view.ContextThemeWrapper;
import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class XrStrengthControlTest {
    private XrStrengthControl control;
    private final List<Float> changes = new ArrayList<>();
    private boolean accept = true;

    @Before
    public void setUp() {
        Context context = new ContextThemeWrapper(ApplicationProvider.getApplicationContext(),
                androidx.appcompat.R.style.Theme_AppCompat);
        control = new XrStrengthControl(context);
        control.setOnStrengthChangedListener(strength -> {
            changes.add(strength);
            return accept;
        });
    }

    @Test
    public void startsAtTheDefaultOnTheFullRangeBar() {
        assertEquals(2.0f, control.getStrength(), 0.0f);
        assertEquals(StereoStrength.STEP_COUNT, control.seekBar().getMax());
        assertEquals(10, control.seekBar().getProgress());
        assertEquals("2.00", control.valueView().getText().toString());
        assertEquals("2.00", control.getContentDescription().toString());
    }

    @Test
    public void largeGripFitsWithinTheTouchAreaAtBothEnds() {
        android.widget.SeekBar bar = control.seekBar();
        float density = bar.getResources().getDisplayMetrics().density;
        int width = bar.getThumb().getIntrinsicWidth();
        int height = bar.getThumb().getIntrinsicHeight();
        assertTrue(width >= Math.round(48 * density));
        assertTrue(height >= Math.round(56 * density));
        assertTrue(bar.getLayoutParams().height >= Math.round(80 * density));
        assertTrue(bar.getLayoutParams().height >= height);
        assertTrue(bar.getPaddingLeft() >= bar.getThumbOffset());
        assertTrue(bar.getPaddingRight() >= width - bar.getThumbOffset());
        control.setStrength(3.5f);
        assertEquals(40, bar.getProgress());
        assertEquals("3.50", control.valueView().getText().toString());
    }

    @Test
    public void defaultButtonSendsOneLiveChangeAndReflectsAcceptance() {
        assertFalse(control.defaultButton().isEnabled());
        control.setStrength(3.5f);
        assertTrue(control.defaultButton().isEnabled());
        control.defaultButton().performClick();
        assertEquals(Collections.singletonList(2.0f), changes);
        assertEquals(2.0f, control.getStrength(), 0.0f);
        assertFalse(control.defaultButton().isEnabled());

        control.setStrength(1.5f);
        accept = false;
        control.defaultButton().performClick();
        assertEquals(1.5f, control.getStrength(), 0.0f);
        assertTrue(control.defaultButton().isEnabled());
        control.setEnabled(false);
        assertFalse(control.defaultButton().isEnabled());
    }

    @Test
    public void stepButtonsMoveExactlyOneStepAndStopAtTheEnds() {
        control.increaseButton().performClick();
        control.decreaseButton().performClick();
        control.decreaseButton().performClick();
        assertEquals(Arrays.asList(2.05f, 2.0f, 1.95f), changes);

        control.setStrength(StereoStrength.MAX);
        assertFalse(control.increaseButton().isEnabled());
        assertTrue(control.decreaseButton().isEnabled());
        control.setStrength(StereoStrength.MIN);
        assertTrue(control.increaseButton().isEnabled());
        assertFalse(control.decreaseButton().isEnabled());
        assertEquals("1.50", control.valueView().getText().toString());
    }

    @Test
    public void draggingReportsEveryStepWhileItMoves() {
        // SeekBar reports user movement through the same callback a drag uses.
        for (int step = 6; step <= 9; step++) {
            control.seekBar().setProgress(step);
            org.robolectric.Shadows.shadowOf(control.seekBar())
                    .getOnSeekBarChangeListener()
                    .onProgressChanged(control.seekBar(), step, true);
        }

        assertEquals(Arrays.asList(1.8f, 1.85f, 1.9f, 1.95f), changes);
        assertEquals(1.95f, control.getStrength(), 0.0f);
        assertEquals("1.95", control.valueView().getText().toString());
    }

    @Test
    public void programmaticUpdatesDoNotNotifyTheListener() {
        control.setStrength(2.2f);

        assertTrue(changes.isEmpty());
        assertEquals(14, control.seekBar().getProgress());
        assertEquals("2.20", control.valueView().getText().toString());
    }

    @Test
    public void aRefusedChangePutsTheBarBack() {
        accept = false;
        control.seekBar().setProgress(12);
        org.robolectric.Shadows.shadowOf(control.seekBar()).getOnSeekBarChangeListener()
                .onProgressChanged(control.seekBar(), 12, true);

        assertEquals(Collections.singletonList(2.1f), changes);
        assertEquals(2.0f, control.getStrength(), 0.0f);
        assertEquals(10, control.seekBar().getProgress());
    }

    @Test
    public void aDisabledControlDisablesEveryTargetAndReportsNothing() {
        control.setEnabled(false);

        assertFalse(control.seekBar().isEnabled());
        assertFalse(control.increaseButton().isEnabled());
        assertFalse(control.decreaseButton().isEnabled());
        control.increaseButton().performClick();
        org.robolectric.Shadows.shadowOf(control.seekBar()).getOnSeekBarChangeListener()
                .onProgressChanged(control.seekBar(), 12, true);
        assertTrue(changes.isEmpty());
        assertEquals(2.0f, control.getStrength(), 0.0f);

        control.setEnabled(true);
        assertTrue(control.seekBar().isEnabled());
        assertTrue(control.increaseButton().isEnabled());
    }

    @Test
    public void everyTargetIsGazeFocusableWithoutTouchModeFocus() {
        for (View target : new View[] {
                control.seekBar(), control.increaseButton(), control.decreaseButton()}) {
            assertTrue(target.isFocusable());
            // Gaze drives hover; touch-mode focus would eat the first pinch just to focus.
            assertFalse(target.isFocusableInTouchMode());
        }
    }
}
