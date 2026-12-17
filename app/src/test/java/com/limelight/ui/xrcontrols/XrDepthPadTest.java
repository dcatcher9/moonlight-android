package com.limelight.ui.xrcontrols;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.appcompat.view.ContextThemeWrapper;
import androidx.test.core.app.ApplicationProvider;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
public class XrDepthPadTest {
    private XrDepthPad control;
    private View pad, reset;
    private float depth, zero;
    private int changes;
    private boolean accepted = true;

    @Before public void create() {
        control = new XrDepthPad(new ContextThemeWrapper(ApplicationProvider.getApplicationContext(),
                androidx.appcompat.R.style.Theme_AppCompat), (x, y) -> {
            changes++;
            depth = x;
            zero = y;
            return accepted;
        });
        control.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        control.layout(0, 0, 1000, control.getMeasuredHeight());
        pad = control.getChildAt(1);
        reset = ((ViewGroup)control.getChildAt(0)).getChildAt(2);
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void previewAndControlsFillTheRowAndClearTheGripAtHeadsetDensity() {
        float density = control.getResources().getDisplayMetrics().density;
        for (int widthDp : new int[] {640, 1000, 2476}) {
            int width = Math.round(widthDp * density);
            control.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            control.layout(0, 0, control.getMeasuredWidth(), control.getMeasuredHeight());
            ViewGroup left = (ViewGroup) control.getChildAt(0);
            assertEquals(0, left.getLeft());
            assertEquals(Math.round(24 * density), pad.getLeft() - left.getRight());
            assertEquals(left.getWidth(), left.getChildAt(1).getWidth());
            assertEquals(.48f * (width - Math.round(24 * density)), left.getWidth(), 1f);
            assertTrue(left.getTop() >= 0 && left.getBottom() <= pad.getBottom());
            assertTrue(pad.getWidth() >= 300 * density);
            assertEquals(width, pad.getRight());
            Paint axis = ReflectionHelpers.getField(pad, "labels");
            Paint preview = ReflectionHelpers.getField(left.getChildAt(1), "labels");
            float[] grid = ReflectionHelpers.getField(pad, "grid");
            assertTrue(grid[0] >= axis.measureText("depth") + 29 * density);
            assertTrue(grid[grid.length - 1] >= axis.descent() - axis.ascent() + 29 * density);
            assertTrue(axis.getTextSize() >= 23 * density);
            assertEquals(28 * density, preview.getTextSize(), 1f);
            if (widthDp == 2476) {
                assertEquals(3714, width);
                assertEquals(28 * density, axis.getTextSize(), 1f);
            }
            Bitmap surface = Bitmap.createBitmap(width, control.getHeight(), Bitmap.Config.ARGB_8888);
            control.draw(new Canvas(surface));
            surface.recycle();
        }
    }

    private void touch(int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, x * pad.getWidth(), y * pad.getHeight(), 0);
        pad.dispatchTouchEvent(event);
        event.recycle();
    }

    @Test public void gridMatchesEachSelectableStepAndDragCanTravelBetweenDots() {
        float[] grid = ReflectionHelpers.getField(pad, "grid");
        assertEquals(41 * 101 * 2, grid.length);
        touch(MotionEvent.ACTION_DOWN, 0, 1);
        for (int i = 0; i <= 100; i++) {
            int col = Math.round(i * 40f / 100);
            int index = 2 * (col * 101 + i);
            touch(MotionEvent.ACTION_MOVE, grid[index] / pad.getWidth(), grid[index + 1] / pad.getHeight());
            assertEquals(StereoStrength.fromStep(col), depth, 0f);
            assertEquals((i - 20) / 100f, zero, 0f);
        }
        int last = grid.length - 2;
        float between = grid[last] - .3f * (grid[last] - grid[last - 2 * 101]);
        touch(MotionEvent.ACTION_MOVE, between / pad.getWidth(), grid[last + 1] / pad.getHeight());
        assertEquals(between, (float) ReflectionHelpers.getField(pad, "dragX"), .001f);
        touch(MotionEvent.ACTION_UP, between / pad.getWidth(), grid[last + 1] / pad.getHeight());
        assertEquals(101, changes);
        assertEquals(3.5f, depth, 0f);
        assertEquals(.8f, zero, 0f);
    }

    @Test public void cornersDiagonalClampingAndReset() {
        assertFalse(reset.isEnabled());
        touch(MotionEvent.ACTION_DOWN, 0, 1);
        assertEquals(1.5f, depth, 0);
        assertEquals(-.2f, zero, 0);
        touch(MotionEvent.ACTION_MOVE, 1.1f, -.1f);
        assertEquals(3.5f, depth, 0);
        assertEquals(.8f, zero, 0);
        touch(MotionEvent.ACTION_UP, 1, 0);
        assertEquals(2, changes);
        reset.performClick();
        assertEquals(2f, depth, 0);
        assertEquals(0f, zero, 0);
        assertFalse(reset.isEnabled());
    }

    @Test public void grabbingTheHandleDoesNotJumpAndVerticalMotionKeepsDepth() {
        control.setPosition(2.5f, 0);
        float[] grid = ReflectionHelpers.getField(pad, "grid");
        float neutralY = grid[2 * 20 + 1] / pad.getHeight();
        assertTrue(neutralY > .5f);
        touch(MotionEvent.ACTION_DOWN, .51f, neutralY);
        assertEquals(0, changes);
        touch(MotionEvent.ACTION_MOVE, .51f, 0);
        assertEquals(2.5f, depth, 0);
        assertEquals(.80f, zero, 0);
        touch(MotionEvent.ACTION_CANCEL, .51f, 0);
        touch(MotionEvent.ACTION_MOVE, 1, 1);
        assertEquals(1, changes);
    }

    @Test public void rejectedAndDisabledStepsAreNotAdopted() {
        accepted = false;
        pad.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, null);
        assertFalse(reset.isEnabled());
        accepted = true;
        pad.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, null);
        assertEquals(.01f, zero, 0);
        pad.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, null);
        assertEquals(2.05f, depth, 0);
        control.setEnabled(false);
        touch(MotionEvent.ACTION_DOWN, 1, 1);
        assertEquals(3, changes);
    }
}
