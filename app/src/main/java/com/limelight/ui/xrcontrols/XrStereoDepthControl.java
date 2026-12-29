package com.limelight.ui.xrcontrols;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.AppCompatButton;

import com.limelight.R;
import com.limelight.ui.xrcontrols.StereoDepth.End;
import com.limelight.ui.xrcontrols.StereoDepth.Limits;
import com.limelight.ui.xrcontrols.StereoDepth.Note;

import java.util.Objects;

/**
 * Sets the 3D depth of Host AI 3D or Game 3D: a side view of the scene whose two ends can be
 * pulled, the two numbers with minus and plus, and a reset for this mode. The web page of the
 * host shows the same drawing. The numbers, the drawing and the picture follow the hand directly.
 *
 * <p>Main-thread only, like every view.</p>
 */
public final class XrStereoDepthControl extends LinearLayout {
    public interface Listener {
        /** Takes the viewer's depth, or null for the default; returns true when it was accepted. */
        boolean select(StereoDepth depth);
    }

    private final Listener listener;
    private int widthCentimetres = StereoDepth.REFERENCE_WIDTH_CENTIMETRES;
    private Limits limits = new Limits(widthCentimetres, StereoStrengthModel.HOST_UNKNOWN);
    /** What the viewer set, or null for the default, which goes along with the screen. */
    private StereoDepth set;
    /** What the screen and the host allow of it. */
    private StereoDepth shown = initial();
    private Note reason = Note.HINT;
    private final SideView drawing;
    private final EndRow front;
    private final EndRow behind;
    private final TextView note;
    private final AppCompatButton defaultButton;

    public XrStereoDepthControl(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        drawing = new SideView(context);
        addView(drawing, new LayoutParams(0, dp(440), 1.7f));

        LinearLayout column = new LinearLayout(context);
        column.setOrientation(VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        front = new EndRow(context, End.FRONT, R.string.xr_depth_front);
        column.addView(front);
        behind = new EndRow(context, End.BEHIND, R.string.xr_depth_behind);
        column.addView(behind);
        note = text(R.dimen.xr_text_emphasis, R.color.xr_text_primary);
        note.setGravity(Gravity.CENTER);
        // Room for two lines, so that nothing moves when the sentence changes under a moving hand.
        note.setMinLines(2);
        LayoutParams noteParams = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        noteParams.topMargin = noteParams.bottomMargin = dimen(R.dimen.xr_space_md);
        column.addView(note, noteParams);
        defaultButton = button();
        defaultButton.setText(R.string.xr_depth_default);
        defaultButton.setPadding(dp(32), 0, dp(32), 0);
        defaultButton.setOnClickListener(v -> {
            // A resize can make the saved pair look exactly like the current default.
            if (isEnabled() && set != null && listener.select(null)) {
                set = null;
                show(initial(), End.FRONT);
            }
        });
        LayoutParams defaultParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, dimen(R.dimen.xr_control_primary));
        column.addView(defaultButton, defaultParams);
        LayoutParams columnParams = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        columnParams.leftMargin = dimen(R.dimen.xr_space_xl);
        addView(column, columnParams);
        refresh();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        refresh();
    }

    /**
     * Shows {@code depth}, or the default where it is null, on a screen of this width and as far
     * as {@link StereoStrengthModel#hostTotal}, without notifying the listener.
     */
    public void setDepth(StereoDepth depth, int widthCentimetres, int hostTotal) {
        Limits next = new Limits(widthCentimetres, hostTotal);
        if (widthCentimetres == this.widthCentimetres && next.total == limits.total
                && Objects.equals(depth, set)) {
            return;
        }
        this.widthCentimetres = widthCentimetres;
        limits = next;
        set = depth;
        show(depth != null ? depth : initial(), End.FRONT);
    }

    private StereoDepth initial() {
        return StereoDepth.initialFor(widthCentimetres);
    }

    /** Publishes what the limits allow of {@code wish}, whose end {@code moved} keeps its place. */
    private void select(StereoDepth wish, End moved) {
        StereoDepth next = StereoDepth.fit(wish, moved, limits);
        if (!next.equals(shown)) {
            StereoDepth depth = next.equals(initial()) ? null : next;
            if (!isEnabled() || !listener.select(depth)) {
                return;
            }
            set = depth;
        }
        show(wish, moved);
    }

    private void show(StereoDepth wish, End moved) {
        shown = StereoDepth.fit(wish, moved, limits);
        reason = StereoDepth.noteOf(wish, moved, limits);
        refresh();
    }

    private void refresh() {
        boolean usable = isEnabled();
        if (!usable) {
            drawing.letGo();
        }
        setAlpha(usable ? 1f : 0.5f);
        drawing.setEnabled(usable);
        drawing.invalidate();
        front.refresh(usable);
        behind.refresh(usable);
        setText(note, noteText());
        enable(defaultButton, usable && set != null);
    }

    private String noteText() {
        switch (reason) {
            case STRONG: return getContext().getString(R.string.xr_depth_note_strong);
            case MOST: return getContext().getString(R.string.xr_depth_note_most,
                    limits.total / 10);
            case GIVES_WAY: return getContext().getString(R.string.xr_depth_note_gives_way,
                    limits.total / 10);
            case BEHIND_EYES: return getContext().getString(R.string.xr_depth_note_behind_eyes);
            case BEHIND_MAXIMUM: return getContext().getString(R.string.xr_depth_note_behind_maximum,
                    StereoDepth.label(StereoDepth.BEHIND_MAXIMUM));
            default: return getContext().getString(R.string.xr_depth_note_hint);
        }
    }

    private static void setText(TextView view, String text) {
        if (!text.contentEquals(view.getText())) {
            view.setText(text);
        }
    }

    private void enable(AppCompatButton button, boolean enabled) {
        button.setEnabled(enabled);
        button.setTextColor(getContext().getColor(
                enabled ? R.color.xr_text_primary : R.color.xr_text_disabled));
    }

    private int dp(int size) {
        return Math.round(getResources().getDisplayMetrics().density * size);
    }

    private int dimen(int resource) {
        return getResources().getDimensionPixelSize(resource);
    }

    private TextView text(int size, int color) {
        TextView view = new TextView(getContext());
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimension(size));
        view.setTextColor(getContext().getColor(color));
        return view;
    }

    /** Moves {@code end} by one exact step, for the fine adjustment a pull cannot give. */
    private AppCompatButton stepButton(End end, int sign, int name) {
        AppCompatButton button = button();
        button.setText(sign > 0 ? R.string.xr_setting_plus : R.string.xr_setting_minus);
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                getResources().getDimension(R.dimen.xr_text_display));
        button.setPadding(0, 0, 0, 0);
        button.setContentDescription(getContext().getString(
                sign > 0 ? R.string.xr_depth_more : R.string.xr_depth_less,
                getContext().getString(name)));
        button.setOnClickListener(v -> select(shown.with(end, shown.get(end) + sign), end));
        return button;
    }

    private AppCompatButton button() {
        AppCompatButton button = new AppCompatButton(getContext());
        button.setBackgroundResource(R.drawable.xr_home_action_background);
        button.setBackgroundTintList(null);
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                getResources().getDimension(R.dimen.xr_text_title));
        button.setAllCaps(false);
        button.setFocusableInTouchMode(false);
        return button;
    }

    /** One end's number between its minus and plus. */
    private final class EndRow extends LinearLayout {
        private final End end;
        private final TextView value;
        private final AppCompatButton less;
        private final AppCompatButton more;

        EndRow(Context context, End end, int name) {
            super(context);
            this.end = end;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(0, dimen(R.dimen.xr_space_sm), 0, dimen(R.dimen.xr_space_sm));
            int target = dimen(R.dimen.xr_control_choice);
            less = stepButton(end, -1, name);
            addView(less, new LayoutParams(target, target));
            LinearLayout middle = new LinearLayout(context);
            middle.setOrientation(VERTICAL);
            value = text(R.dimen.xr_text_display, R.color.xr_accent);
            value.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            value.setGravity(Gravity.CENTER);
            middle.addView(value);
            TextView label = text(R.dimen.xr_text_emphasis, R.color.xr_text_secondary);
            label.setGravity(Gravity.CENTER);
            label.setText(name);
            middle.addView(label);
            addView(middle, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            more = stepButton(end, 1, name);
            addView(more, new LayoutParams(target, target));
        }

        /** On a wide panel both buttons stay near the number between them. */
        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = Math.min(MeasureSpec.getSize(widthMeasureSpec), dp(480));
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec);
        }

        void refresh(boolean usable) {
            setText(value, getContext().getString(R.string.xr_depth_percent,
                    StereoDepth.label(shown.get(end))));
            enable(less, usable && shown.get(end) > 0);
            enable(more, usable && shown.get(end) < limits.most(end));
        }
    }

    /**
     * The scene from the side: mountains, trees and a person between the screen and the viewer,
     * and below them a rail with a grip for each end. The person, the mountains and the grips can
     * be taken; on the empty floor the nearer end is. Only the way of the hand counts, so nothing
     * jumps when it takes hold.
     */
    private final class SideView extends View {
        // The drawing's own units. The floor falls a little towards the viewer, and things stand
        // slanted on it, so that the row of them reads as depth.
        private static final float LEFT = 34f;
        private static final float RIGHT = 165f;
        private static final float HEIGHT = 274f;
        private static final float FLOOR = 198f;
        private static final float GRIPS_APART = 42f;
        private static final float GRIP_RADIUS = 19f;

        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sky = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint words = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path corners = new Path();
        private final Path farHills = path(0, 72, 18, 44, 33, 62, 55, 26, 78, 58, 90, 46, 100, 56, 100, 100, 0, 100);
        private final Path nearHills = path(0, 84, 26, 64, 50, 80, 72, 66, 100, 82, 100, 100, 0, 100);
        private final Path person = personPath();
        private final Path viewer = viewerPath();
        private final Path arrows = arrowsPath();
        private final Matrix thing = new Matrix();
        private final float[] thingValues = {1.04f, 0, 0, -.38f, 1.22f, 0, 0, 0, 1};
        private final String screenName = getContext().getString(R.string.xr_depth_screen);
        private final String viewerName = getContext().getString(R.string.xr_depth_viewer);

        /** Pixels per unit, and where the drawing's corner is. */
        private float unit = 1f;
        private float cornerX;
        private float cornerY;
        private float width;
        /** Units per percent, how far the floor falls towards the viewer for one, and the unit
         * where the screen stands. */
        private float scale;
        private float fall;
        private float origin;
        private float gripBehind;
        private float gripFront;

        private int pointer = -1;
        private End end;
        private float heldAt;
        /** The numbers when the hand took hold; a pull moves one of them. */
        private StereoDepth held;
        private boolean moving;

        SideView(Context context) {
            super(context);
            setClickable(true);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
            words.setTextAlign(Paint.Align.CENTER);
            words.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            words.setColor(color(R.color.xr_text_secondary));
            sky.setShader(new LinearGradient(0, 0, 0, 100, color(R.color.xr_depth_sky),
                    color(R.color.xr_depth_sky_low), Shader.TileMode.CLAMP));
        }

        private int color(int resource) {
            return getContext().getColor(resource);
        }

        /** Puts the drawing into the view and the ends of the scene into the drawing. */
        private void arrange() {
            unit = Math.min(getHeight() / HEIGHT, getWidth() / 540f);
            width = Math.min(getWidth() / unit, 960f);
            cornerX = (getWidth() - width * unit) / 2f;
            cornerY = (getHeight() - HEIGHT * unit) / 2f;
            float back = Math.max(1.9f, limits.behind / 10f + 0.2f);
            // The rail fills the drawing, however far the host goes.
            scale = (width - LEFT - RIGHT) / (back + limits.total / 10f + 0.15f);
            fall = 192f / limits.total;
            origin = LEFT + back * scale;
            gripBehind = railX(-shown.behind / 10f);
            gripFront = railX(shown.front / 10f);
            if (gripFront - gripBehind < GRIPS_APART) {
                float middle = (gripFront + gripBehind) / 2f;
                gripBehind = middle - GRIPS_APART / 2f;
                gripFront = middle + GRIPS_APART / 2f;
            }
        }

        private float x(float percent) {
            return origin + percent * scale;
        }

        private float y(float percent) {
            return FLOOR + percent * fall;
        }

        private float railX(float percent) {
            return x(percent) - 9f;
        }

        private float railY(float percent) {
            return y(percent) + 17f;
        }

        /** The rail at {@code x}; a grip that keeps its distance from the other stays on it. */
        private float railYAt(float x) {
            return railY((x + 9f - origin) / scale);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            arrange();
            float front = shown.front / 10f;
            float behind = shown.behind / 10f;
            float total = limits.total / 10f;
            canvas.save();
            canvas.translate(cornerX, cornerY);
            canvas.scale(unit, unit);

            drawFloor(canvas, LEFT, origin, R.color.xr_border);
            drawFloor(canvas, origin, x(total + 0.1f), R.color.xr_accent_deep);
            // What does not come out of the screen is seen through its glass.
            float trees = (front - behind) / 2f;
            drawThing(canvas, -behind, R.color.xr_depth_hill);
            if (trees < 0.03f) drawThing(canvas, trees, R.color.xr_depth_tree);
            if (front < 0.03f) drawThing(canvas, front, R.color.xr_depth_person);
            drawScreen(canvas);
            if (trees >= 0.03f) drawThing(canvas, trees, R.color.xr_depth_tree);
            if (front >= 0.03f) drawThing(canvas, front, R.color.xr_depth_person);

            float strong = limits.strongPercent;
            drawRail(canvas, -limits.behind / 10f, total, 7f, R.color.xr_text_disabled);
            if (strong < total) drawRail(canvas, strong, total, 7f, R.color.xr_depth_strong);
            for (int percent = 2; percent <= total; percent += 2) {
                float tickX = railX(percent);
                float tickY = railY(percent);
                line.setStrokeWidth(2f);
                line.setColor(color(R.color.xr_text_secondary));
                canvas.drawLine(tickX, tickY + 10f, tickX, tickY + 18f, line);
                words.setTextSize(getResources().getDimension(R.dimen.xr_text_emphasis) / unit);
                canvas.drawText(TICKS[percent / 2 - 1], tickX, tickY + 37f, words);
            }
            drawRail(canvas, -behind, front + 0.001f, 9f, R.color.xr_accent);
            if (limits.isStrong(front - 0.02f)) {
                drawRail(canvas, strong, front, 9f, R.color.xr_depth_strong);
            }
            line.setStrokeWidth(4f);
            line.setColor(color(R.color.xr_text_primary));
            canvas.drawLine(x(0f), y(0f), railX(0f), railY(0f), line);
            drawViewer(canvas);
            drawGrip(canvas, gripBehind, End.BEHIND);
            drawGrip(canvas, gripFront, End.FRONT);
            canvas.restore();
        }

        private void drawFloor(Canvas canvas, float from, float to, int colorResource) {
            float yFrom = y((from - origin) / scale);
            float yTo = y((to - origin) / scale);
            corners.rewind();
            corners.moveTo(from - 9f, yFrom + 17f);
            corners.lineTo(to - 9f, yTo + 17f);
            corners.lineTo(to + 104f, yTo - 38f);
            corners.lineTo(from + 104f, yFrom - 38f);
            corners.close();
            fill.setColor(color(colorResource));
            canvas.drawPath(corners, fill);
        }

        private void drawScreen(Canvas canvas) {
            float left = x(0f);
            corners.rewind();
            corners.moveTo(left, FLOOR);
            corners.lineTo(left + 104f, FLOOR - 38f);
            corners.lineTo(left + 104f, FLOOR - 160f);
            corners.lineTo(left, FLOOR - 122f);
            corners.close();
            fill.setColor(color(R.color.xr_surface_raised) & 0x40FFFFFF);
            canvas.drawPath(corners, fill);
            line.setStrokeWidth(4f);
            line.setColor(color(R.color.xr_text_primary));
            canvas.drawPath(corners, line);
            words.setTextSize(getResources().getDimension(R.dimen.xr_text_title) / unit);
            canvas.drawText(screenName, left + 58f, FLOOR - 168f, words);
        }

        /** One of the three things, known by its colour, standing at {@code percent}. */
        private void drawThing(Canvas canvas, float percent, int kind) {
            thingValues[2] = x(percent);
            thingValues[5] = y(percent) - 122f;
            thing.setValues(thingValues);
            canvas.save();
            canvas.concat(thing);
            line.setStrokeWidth(1f);
            line.setColor(color(R.color.xr_depth_edge));
            if (kind == R.color.xr_depth_hill) {
                canvas.drawRoundRect(0, 0, 100, 100, 2, 2, sky);
                fill.setColor(color(R.color.xr_depth_sun));
                canvas.drawCircle(76, 22, 8, fill);
                fill.setColor(color(R.color.xr_depth_hill_far));
                canvas.drawPath(farHills, fill);
                fill.setColor(color(kind));
                canvas.drawPath(nearHills, fill);
                if (end == End.BEHIND) {
                    line.setStrokeWidth(3f);
                    line.setColor(color(R.color.xr_accent_bright));
                }
                canvas.drawRoundRect(0, 0, 100, 100, 2, 2, line);
            } else if (kind == R.color.xr_depth_tree) {
                fill.setColor(color(R.color.xr_depth_trunk));
                canvas.drawRect(17, 66, 23, 100, fill);
                canvas.drawRect(80, 72, 85, 100, fill);
                fill.setColor(color(kind));
                canvas.drawOval(3, 26, 37, 74, fill);
                canvas.drawOval(3, 26, 37, 74, line);
                canvas.drawOval(69.5f, 42, 95.5f, 78, fill);
                canvas.drawOval(69.5f, 42, 95.5f, 78, line);
            } else {
                fill.setColor(color(end == End.FRONT ? R.color.xr_depth_person_held : kind));
                canvas.drawPath(person, fill);
                line.setColor(color(R.color.xr_depth_person_edge));
                canvas.drawPath(person, line);
            }
            canvas.restore();
        }

        private void drawRail(Canvas canvas, float from, float to, float thickness, int colorResource) {
            line.setStrokeWidth(thickness);
            line.setColor(color(colorResource));
            canvas.drawLine(railX(from), railY(from), railX(to), railY(to), line);
        }

        private void drawViewer(Canvas canvas) {
            words.setTextSize(getResources().getDimension(R.dimen.xr_text_title) / unit);
            canvas.drawText(viewerName, width - 56f, 103f, words);
            canvas.save();
            canvas.translate(width - 58f, 150f);
            fill.setColor(color(R.color.xr_text_secondary));
            canvas.drawPath(viewer, fill);
            fill.setColor(color(R.color.xr_accent));
            canvas.drawRoundRect(-32, -13, -5, 4, 6, 6, fill);
            canvas.restore();
        }

        private void drawGrip(Canvas canvas, float gripX, End grip) {
            canvas.save();
            canvas.translate(gripX, railYAt(gripX));
            fill.setColor(color(R.color.xr_surface));
            canvas.drawCircle(0, 0, GRIP_RADIUS + 2f, fill);
            fill.setColor(color(end == grip ? R.color.xr_accent_bright : R.color.xr_accent));
            canvas.drawCircle(0, 0, GRIP_RADIUS - 2f, fill);
            line.setStrokeWidth(3.4f);
            line.setColor(color(R.color.xr_on_accent));
            canvas.drawPath(arrows, line);
            canvas.restore();
        }

        /** The end that a hand at this place takes. */
        private End endAt(float touchX, float touchY) {
            arrange();
            float atX = (touchX - cornerX) / unit;
            float atY = (touchY - cornerY) / unit;
            float toBehind = (float) Math.hypot(atX - gripBehind, atY - railYAt(gripBehind));
            float toFront = (float) Math.hypot(atX - gripFront, atY - railYAt(gripFront));
            if (Math.min(toBehind, toFront) <= GRIP_RADIUS) {
                return toFront < toBehind ? End.FRONT : End.BEHIND;
            }
            // The person is drawn after the mountains, so it is taken where both are.
            if (isOn(atX, atY, shown.front / 10f, 25, 75)) {
                return End.FRONT;
            }
            if (isOn(atX, atY, -shown.behind / 10f, 0, 100)) {
                return End.BEHIND;
            }
            // Left of here the floor belongs to the far end. The things stand right of the rail.
            return atX > (gripBehind + gripFront) / 2f + 52f ? End.FRONT : End.BEHIND;
        }

        private boolean isOn(float atX, float atY, float percent, int left, int right) {
            float inX = (atX - x(percent)) / 1.04f;
            float inY = (atY - y(percent) + 122f + .38f * inX) / 1.22f;
            return inX >= left && inX <= right && inY >= 0 && inY <= 100;
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled()) {
                return false;
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                letGo();
                getParent().requestDisallowInterceptTouchEvent(true);
                pointer = event.getPointerId(0);
                heldAt = event.getX();
                end = endAt(event.getX(), event.getY());
                held = shown;
                invalidate();
                return true;
            }
            int index = pointer < 0 ? -1 : event.findPointerIndex(pointer);
            boolean lifted = action == MotionEvent.ACTION_UP || (index == event.getActionIndex()
                    && action == MotionEvent.ACTION_POINTER_UP);
            if (index >= 0 && action != MotionEvent.ACTION_CANCEL) {
                pull(event.getX(index));
            }
            if (index < 0 || lifted || action == MotionEvent.ACTION_CANCEL) {
                letGo();
            }
            return true;
        }

        private void pull(float touchX) {
            if (!moving) {
                float way = touchX - heldAt;
                // A trembling hand changes nothing.
                if (Math.abs(way) < dp(16)) {
                    return;
                }
                moving = true;
                heldAt += Math.signum(way) * dp(16);
            }
            float tenths = 10f * (touchX - heldAt) / (unit * scale);
            select(held.with(end, held.get(end) + Math.round(end == End.FRONT ? tenths : -tenths)), end);
        }

        void letGo() {
            if (pointer < 0) {
                return;
            }
            pointer = -1;
            end = null;
            moving = false;
            invalidate();
        }
    }

    private static final String[] TICKS = {"2", "4", "6", "8", "10", "12"};

    private static Path path(float... xy) {
        Path path = new Path();
        path.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) {
            path.lineTo(xy[i], xy[i + 1]);
        }
        path.close();
        return path;
    }

    private static Path personPath() {
        Path path = new Path();
        path.addOval(41, 20, 59, 40, Path.Direction.CW);
        path.moveTo(41, 43);
        path.lineTo(59, 43);
        path.quadTo(66, 43, 67, 51);
        path.lineTo(70, 73);
        path.lineTo(63, 73);
        path.lineTo(61, 60);
        path.lineTo(61, 100);
        path.lineTo(52, 100);
        path.lineTo(52, 80);
        path.lineTo(48, 80);
        path.lineTo(48, 100);
        path.lineTo(39, 100);
        path.lineTo(39, 60);
        path.lineTo(37, 73);
        path.lineTo(30, 73);
        path.lineTo(33, 51);
        path.quadTo(34, 43, 41, 43);
        path.close();
        return path;
    }

    private static Path viewerPath() {
        Path path = new Path();
        path.addCircle(-3, -3, 21, Path.Direction.CW);
        path.moveTo(-28, 66);
        path.quadTo(-28, 26, 2, 26);
        path.quadTo(32, 26, 32, 66);
        path.close();
        return path;
    }

    private static Path arrowsPath() {
        Path path = new Path();
        path.moveTo(-4, -5);
        path.lineTo(-9, 0);
        path.lineTo(-4, 5);
        path.moveTo(4, -5);
        path.lineTo(9, 0);
        path.lineTo(4, 5);
        return path;
    }
}
