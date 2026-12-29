package com.limelight.ui.xrcontrols;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.limelight.R;
import com.limelight.ui.xrcontrols.StereoDepth.End;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The control as the headset lays it out: 1.5 pixels per dp, and almost as wide as the panel. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class XrStereoDepthControlTest {
    private static final int WIDTH_DP = 2476;
    /** A host that goes as far as this app. */
    private static final int HOST = StereoDepth.TOTAL;

    private ActivityController<Activity> controller;
    private Activity activity;
    private XrStereoDepthControl control;
    private View drawing;
    /** Every depth the viewer chose, in order. */
    private final List<String> chosen = new ArrayList<>();
    private boolean accepts = true;

    @Before
    public void create() {
        controller = Robolectric.buildActivity(Activity.class);
        activity = controller.get();
        activity.setTheme(R.style.AppTheme);
        controller.setup();
        control = new XrStereoDepthControl(activity, depth -> {
            chosen.add(depth == null ? "default" : depth.front + "/" + depth.behind);
            return accepts;
        });
        FrameLayout parent = new FrameLayout(activity);
        parent.addView(control);
        activity.setContentView(parent);
        layout(WIDTH_DP);
        drawing = control.getChildAt(0);
        draw();
    }

    @After
    public void destroy() {
        controller.destroy();
    }

    private float dp(float size) {
        return size * activity.getResources().getDisplayMetrics().density;
    }

    private void layout(int widthDp) {
        control.measure(View.MeasureSpec.makeMeasureSpec(Math.round(dp(widthDp)), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        // The activity's window is small, and it lays the control out again when a sentence changes.
        control.setLayoutParams(new FrameLayout.LayoutParams(
                control.getMeasuredWidth(), control.getMeasuredHeight()));
        control.layout(0, 0, control.getMeasuredWidth(), control.getMeasuredHeight());
    }

    private Bitmap draw() {
        Bitmap picture = Bitmap.createBitmap(control.getWidth(), control.getHeight(),
                Bitmap.Config.ARGB_8888);
        control.draw(new Canvas(picture));
        return picture;
    }

    private float number(String field) {
        return ReflectionHelpers.getField(drawing, field);
    }

    /** Where {@code (unitX, unitY)} of a thing standing at {@code percent} is in the drawing's view. */
    private float[] thing(float percent, float unitX, float unitY) {
        float x = number("origin") + percent * number("scale") + 1.04f * unitX;
        float y = 198f + percent * number("fall") - 122f - .38f * unitX + 1.22f * unitY;
        return new float[] {number("cornerX") + x * number("unit"), number("cornerY") + y * number("unit")};
    }

    private float[] person() {
        return thing(depth().front / 10f, 50f, 60f);
    }

    private float[] mountains() {
        return thing(-depth().behind / 10f, 8f, 80f);
    }

    private float[] grip(End end) {
        float x = number(end == End.FRONT ? "gripFront" : "gripBehind");
        float y = 198f + (x + 9f - number("origin")) / number("scale") * number("fall") + 17f;
        return new float[] {number("cornerX") + x * number("unit"), number("cornerY") + y * number("unit")};
    }

    private boolean touch(View view, int action, float x, float y) {
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, action, x, y, 0);
        boolean taken = view.dispatchTouchEvent(event);
        event.recycle();
        return taken;
    }

    /** Takes hold at {@code from}, moves the hand sideways by {@code dps} and lets go. */
    private void drag(float[] from, float dps) {
        assertTrue(touch(drawing, MotionEvent.ACTION_DOWN, from[0], from[1]));
        touch(drawing, MotionEvent.ACTION_MOVE, from[0] + dp(dps), from[1]);
        touch(drawing, MotionEvent.ACTION_UP, from[0] + dp(dps), from[1]);
        shadowOf(Looper.getMainLooper()).idle();
        draw();
    }

    private StereoDepth depth() {
        return ReflectionHelpers.getField(control, "shown");
    }

    private String shown() {
        return depth().front + "/" + depth().behind;
    }

    private void show(int front, int behind) {
        control.setDepth(new StereoDepth(front, behind), 356, HOST);
        draw();
    }

    private List<TextView> textViews(View root) {
        List<TextView> found = new ArrayList<>();
        if (root instanceof TextView) {
            found.add((TextView) root);
        } else if (root instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
                found.addAll(textViews(((ViewGroup) root).getChildAt(i)));
            }
        }
        return found;
    }

    private TextView button(int action, int end) {
        String description = activity.getString(action, activity.getString(end));
        for (TextView view : textViews(control)) {
            if (description.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription())) {
                return view;
            }
        }
        throw new AssertionError(description);
    }

    private TextView text(String shown) {
        for (TextView view : textViews(control)) {
            if (shown.contentEquals(view.getText())) {
                return view;
            }
        }
        throw new AssertionError(shown);
    }

    /** Dp the hand moves for one percent, once the drag has started. */
    private float dpPerPercent() {
        return number("unit") * number("scale") / dp(1f);
    }

    @Test
    public void theThingsStandWhereTheNumbersSay() {
        for (int[] depth : new int[][] {{50, 0}, {0, 0}, {120, 0}, {40, 17}, {103, 17}}) {
            control.setDepth(new StereoDepth(depth[0], depth[1]), 356, HOST);
            Bitmap picture = draw();
            float[] chest = person();
            // At 0 the person is seen through the screen's glass, which tints it.
            assertEquals(depth[0] > 0, activity.getColor(R.color.xr_depth_person)
                    == picture.getPixel(Math.round(chest[0]), Math.round(chest[1] + drawing.getTop())));
            float[] grip = grip(End.FRONT);
            assertEquals(activity.getColor(R.color.xr_accent), picture.getPixel(
                    Math.round(grip[0]), Math.round(grip[1] + drawing.getTop() + 11f * number("unit"))));
            assertTrue(number("gripFront") - number("gripBehind") >= 41.99f);
            picture.recycle();
        }
        assertTrue(chosen.isEmpty());
    }

    @Test
    public void theNumbersUnderTheRailAreNotCut() {
        Bitmap picture = draw();
        int lowest = drawing.getTop() + drawing.getHeight() - 1;
        for (int x = 0; x < picture.getWidth(); x++) {
            assertEquals("at " + x, picture.getPixel(0, lowest), picture.getPixel(x, lowest));
        }
        picture.recycle();
    }

    @Test
    public void everythingFitsAtEveryWidthOfThePanel() {
        for (int widthDp : new int[] {900, 1400, WIDTH_DP}) {
            layout(widthDp);
            draw().recycle();
            for (TextView view : textViews(control)) {
                assertTrue(view.getText() + " at " + widthDp,
                        view.getLayout().getLineCount() <= 2 && view.getWidth() > 0);
            }
            float unit = number("unit");
            assertTrue(number("cornerX") >= 0 && number("cornerY") >= 0);
            assertTrue(number("cornerX") + number("width") * unit <= drawing.getWidth() + 1f);
            assertTrue(274f * unit <= drawing.getHeight() + 1f);
        }
    }

    @Test
    public void thePersonAndTheMountainsCanBePulledAndNothingJumps() {
        float percent = dpPerPercent();
        drag(person(), 16f + percent);
        assertEquals("60/0", shown());
        drag(mountains(), -16f - percent);
        assertEquals("60/10", shown());
        // Only the way counts: back by as much gives the old place again.
        drag(person(), -16f - percent);
        assertEquals("50/10", shown());
        drag(mountains(), 16f + percent);
        assertEquals("50/0", shown());
        assertEquals(Arrays.asList("60/0", "60/10", "50/10", "default"), chosen);
    }

    @Test
    public void everyPlaceOfAPullIsChosenAtOnce() {
        float[] at = person();
        float percent = dp(dpPerPercent());
        touch(drawing, MotionEvent.ACTION_DOWN, at[0], at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(16f) + .5f * percent, at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(16f) + percent, at[1]);
        // Beyond the end of the rail nothing more is chosen, and the way back starts at the hand.
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(16f) + 8f * percent, at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(16f) + 9f * percent, at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(16f) + 2f * percent, at[1]);
        touch(drawing, MotionEvent.ACTION_UP, at[0] + dp(16f) + 2f * percent, at[1]);
        assertEquals(Arrays.asList("55/0", "60/0", "120/0", "70/0"), chosen);
    }

    @Test
    public void theFarEndComesBackWhenAPullGoesBack() {
        show(90, 17);
        float[] at = person();
        float percent = dp(dpPerPercent());
        touch(drawing, MotionEvent.ACTION_DOWN, at[0], at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(16f) + 2f * percent, at[1]);
        assertEquals("110/10", shown());
        text(activity.getString(R.string.xr_depth_note_gives_way, 12));
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(16f), at[1]);
        touch(drawing, MotionEvent.ACTION_UP, at[0] + dp(16f), at[1]);
        assertEquals("90/17", shown());
    }

    @Test
    public void theGripsCanBePulled() {
        float percent = dpPerPercent();
        drag(grip(End.FRONT), -16f - 2f * percent);
        assertEquals("30/0", shown());
        drag(grip(End.BEHIND), -16f - percent);
        assertEquals("30/10", shown());
    }

    @Test
    public void theEmptyFloorTakesTheNearerEnd() {
        float floorY = number("cornerY") + 200f * number("unit");
        float percent = dpPerPercent();
        float right = number("cornerX") + (number("width") - 160f) * number("unit");
        drag(new float[] {right, floorY}, 16f + percent);
        assertEquals("60/0", shown());
        drag(new float[] {number("cornerX") + 2f, floorY}, -16f - percent);
        assertEquals("60/10", shown());
    }

    @Test
    public void aTremblingHandChangesNothing() {
        float[] at = person();
        touch(drawing, MotionEvent.ACTION_DOWN, at[0], at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(15f), at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] - dp(15f), at[1]);
        touch(drawing, MotionEvent.ACTION_UP, at[0], at[1]);
        assertEquals("50/0", shown());
        assertTrue(chosen.isEmpty());
    }

    @Test
    public void aCancelledPullKeepsTheLastPlaceAndTheNextMoveIsNoPull() {
        float[] at = person();
        float percent = dp(dpPerPercent());
        touch(drawing, MotionEvent.ACTION_DOWN, at[0], at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(16f) + percent, at[1]);
        touch(drawing, MotionEvent.ACTION_CANCEL, at[0], at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + 3f * percent, at[1]);
        assertEquals("60/0", shown());
        assertEquals(Collections.singletonList("60/0"), chosen);
    }

    @Test
    public void aButtonMovesOneExactStepAndTheEndOfTheRailStopsIt() {
        TextView more = button(R.string.xr_depth_more, R.string.xr_depth_front);
        TextView less = button(R.string.xr_depth_less, R.string.xr_depth_front);
        more.performClick();
        assertEquals("51/0", shown());
        less.performClick();
        less.performClick();
        assertEquals("49/0", shown());
        assertEquals(Arrays.asList("51/0", "default", "49/0"), chosen);
        show(119, 0);
        more.performClick();
        assertEquals("120/0", shown());
        assertFalse(more.isEnabled());
        less.performClick();
        assertTrue(more.isEnabled());
        show(0, 0);
        assertFalse(less.isEnabled());
    }

    @Test
    public void aRefusedChangeStaysWhereItWas() {
        accepts = false;
        button(R.string.xr_depth_more, R.string.xr_depth_front).performClick();
        assertEquals(Collections.singletonList("51/0"), chosen);
        assertEquals("50/0", shown());
        text("5.0 %");
    }

    @Test
    public void theFarEndCannotGoBelowNothingAndOneSentenceSaysWhyItStops() {
        assertFalse(button(R.string.xr_depth_less, R.string.xr_depth_behind).isEnabled());
        TextView farther = button(R.string.xr_depth_more, R.string.xr_depth_behind);
        for (int i = 0; i < 17; i++) {
            farther.performClick();
        }
        assertEquals("50/17", shown());
        assertFalse(farther.isEnabled());
        text(activity.getString(R.string.xr_depth_note_behind_eyes));
        text("1.7 %");
        text("5.0 %");
    }

    @Test
    public void defaultTakesBothEndsBack() {
        TextView button = text(activity.getString(R.string.xr_depth_default));
        assertFalse(button.isEnabled());
        show(63, 17);
        assertTrue(button.isEnabled());
        button.performClick();
        assertEquals("50/0", shown());
        assertEquals(Collections.singletonList("default"), chosen);
        assertFalse(button.isEnabled());
    }

    @Test
    public void defaultClearsAnOverrideEvenIfResizingMadeItLookLikeTheDefault() {
        StereoDepth saved = new StereoDepth(40, 0);
        control.setDepth(saved, 356, HOST);
        control.setDepth(saved, 445, HOST);
        assertEquals("40/0", shown());
        TextView reset = text(activity.getString(R.string.xr_depth_default));
        assertTrue(reset.isEnabled());
        accepts = false;
        reset.performClick();
        assertTrue(reset.isEnabled());
        accepts = true;
        reset.performClick();
        assertEquals(java.util.Arrays.asList("default", "default"), chosen);
        assertFalse(reset.isEnabled());
        assertEquals("40/0", shown());
        control.setDepth(null, 356, HOST);
        assertEquals("50/0", shown());
    }

    @Test
    public void aWiderScreenShowsLessAndTheDefaultGoesAlong() {
        control.setDepth(null, 712, HOST);
        assertEquals("25/0", shown());
        control.setDepth(new StereoDepth(40, 17), 712, HOST);
        assertEquals("40/8", shown());
        assertTrue(chosen.isEmpty());
        // What is chosen there is what is shown there.
        button(R.string.xr_depth_less, R.string.xr_depth_front).performClick();
        assertEquals(Collections.singletonList("39/8"), chosen);
        text(activity.getString(R.string.xr_depth_default)).performClick();
        assertEquals("25/0", shown());
        control.setDepth(null, 356, HOST);
        assertEquals("50/0", shown());
    }

    @Test
    public void anOlderHostEndsTheRailEarlierAndTheSavedNumberComesBack() {
        StereoDepth saved = new StereoDepth(120, 0);
        control.setDepth(saved, 356, HOST);
        draw().recycle();
        float end = number("gripFront");
        control.setDepth(saved, 356, 80);
        draw().recycle();
        assertEquals("80/0", shown());
        text("8.0 %");
        text(activity.getString(R.string.xr_depth_note_most, 8));
        assertFalse(button(R.string.xr_depth_more, R.string.xr_depth_front).isEnabled());
        // The rail still fills the drawing, and pulling past its end leaves the saved number alone.
        assertEquals(end, number("gripFront"), 5f);
        drag(person(), 16f + 2f * dpPerPercent());
        assertEquals("80/0", shown());
        assertTrue(chosen.isEmpty());

        control.setDepth(saved, 356, HOST);
        draw().recycle();
        assertEquals("120/0", shown());
        text(activity.getString(R.string.xr_depth_note_most, 12));
        assertTrue(chosen.isEmpty());

        // What the viewer moves on the older host is chosen as it is shown there.
        control.setDepth(saved, 356, 80);
        button(R.string.xr_depth_less, R.string.xr_depth_front).performClick();
        button(R.string.xr_depth_more, R.string.xr_depth_behind).performClick();
        button(R.string.xr_depth_more, R.string.xr_depth_behind).performClick();
        assertEquals(Arrays.asList("79/0", "79/1", "78/2"), chosen);
        text(activity.getString(R.string.xr_depth_note_gives_way, 8));
    }

    @Test
    public void nothingCanBeMovedWhileItIsDimmed() {
        float[] at = person();
        touch(drawing, MotionEvent.ACTION_DOWN, at[0], at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(60f), at[1]);
        String before = shown();
        control.setEnabled(false);
        assertEquals(.5f, control.getAlpha(), 0f);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(300f), at[1]);
        touch(drawing, MotionEvent.ACTION_DOWN, at[0], at[1]);
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(300f), at[1]);
        TextView more = button(R.string.xr_depth_more, R.string.xr_depth_front);
        assertFalse(more.isEnabled());
        assertFalse(text(activity.getString(R.string.xr_depth_default)).isEnabled());
        more.performClick();
        assertEquals(before, shown());
        assertEquals(1, chosen.size());

        control.setEnabled(true);
        assertEquals(1f, control.getAlpha(), 0f);
        // The old pull does not go on.
        touch(drawing, MotionEvent.ACTION_MOVE, at[0] + dp(300f), at[1]);
        assertEquals(before, shown());
        assertTrue(more.isEnabled());
    }
}
