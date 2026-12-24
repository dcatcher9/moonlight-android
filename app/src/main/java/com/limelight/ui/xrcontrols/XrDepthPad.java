package com.limelight.ui.xrcontrols;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.AppCompatButton;

import com.limelight.R;

/** A single gaze/pinch surface. A gesture always publishes one depth and placement pair. */
public final class XrDepthPad extends LinearLayout {
    public interface Listener {
        boolean select(float depth, float zero);
    }

    private final Listener listener;
    private final TextView value;
    private final AppCompatButton reset;
    private final SideView preview;
    private final Pad pad;
    private int xStep = StereoStrength.toStep(StereoStrength.DEFAULT);
    private int yStep;
    private final VolumeSlider volumeSlider;
    private java.util.function.IntPredicate volumeListener;
    private int volume = 100;

    public void setVolumeListener(java.util.function.IntPredicate listener) {
        volumeListener = listener;
    }

    public boolean showsVolume() {
        return volumeSlider.getVisibility() == VISIBLE;
    }

    private Runnable resetControls;

    public void setVolume(int percent, Runnable resetAll) {
        volume = StereoStrength.volume(percent);
        resetControls = resetAll;
        volumeSlider.setVisibility(resetAll == null ? GONE : VISIBLE);
        volumeSlider.sync();
        refresh();
    }

    public XrDepthPad(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout summary = new LinearLayout(context);
        summary.setOrientation(VERTICAL);
        summary.setGravity(Gravity.CENTER);
        value = new TextView(context);
        value.setTextColor(context.getColor(R.color.xr_text_primary));
        value.setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimension(R.dimen.xr_text_display));
        value.setGravity(Gravity.CENTER);
        summary.addView(value, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        preview = new SideView(context);
        LayoutParams scene = new LayoutParams(LayoutParams.MATCH_PARENT, dp(260));
        scene.topMargin = scene.bottomMargin = dp(22);
        summary.addView(preview, scene);
        reset = new AppCompatButton(context);
        reset.setBackgroundResource(R.drawable.xr_home_action_background);
        reset.setBackgroundTintList(null);
        reset.setText(R.string.xr_stereo_strength_default);
        reset.setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimension(R.dimen.xr_text_title));
        reset.setContentDescription(context.getString(R.string.xr_stereo_strength_reset));
        reset.setAllCaps(false);
        reset.setFocusableInTouchMode(false);
        reset.setPadding(dp(32), 0, dp(32), 0);
        reset.setOnClickListener(v -> {
            if (resetControls != null) resetControls.run();
            else select(StereoStrength.toStep(StereoStrength.DEFAULT), 0);
        });
        summary.addView(reset, new LayoutParams(LayoutParams.WRAP_CONTENT,
                getResources().getDimensionPixelSize(R.dimen.xr_control_primary)));
        addView(summary, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.48f));
        pad = new Pad(context);
        LayoutParams params = new LayoutParams(0, dp(496), 0.52f);
        params.leftMargin = dp(24);
        addView(pad, params);
        volumeSlider = new VolumeSlider(context);
        volumeSlider.setVisibility(GONE);
        LayoutParams rail = new LayoutParams(dp(132), params.height);
        rail.leftMargin = dp(24);
        addView(volumeSlider, rail);
        refresh();
    }

    private int dp(int size) {
        return Math.round(getResources().getDisplayMetrics().density * size);
    }

    private Paint labelPaint() {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setTextSize(getResources().getDimension(R.dimen.xr_text_display));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setColor(getContext().getColor(R.color.xr_text_primary));
        return paint;
    }

    public void setPosition(float strength, float zero) {
        xStep = StereoStrength.toStep(strength);
        yStep = StereoStrength.zeroStep(zero);
        refresh();
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        pad.setEnabled(enabled);
        volumeSlider.setEnabled(enabled);
        if (!enabled) {
            pad.endDrag();
            volumeSlider.endDrag();
        }
        setAlpha(enabled ? 1f : 0.5f);
        refresh();
    }

    private void select(int x, int y) {
        float strength = StereoStrength.fromStep(x);
        int step = Math.max(StereoStrength.MIN_ZERO_STEP, Math.min(StereoStrength.MAX_ZERO_STEP, y));
        if (isEnabled() && (strength != StereoStrength.fromStep(xStep) || step != yStep)
                && listener.select(strength, step / 100f)) {
            setPosition(strength, step / 100f);
        }
    }

    private void refresh() {
        String label = getContext().getString(resetControls == null ? R.string.xr_pad_readout : R.string.xr_volume_pad_readout,
                StereoStrength.label(StereoStrength.fromStep(xStep)),
                (yStep > 0 ? "+" : "") + StereoStrength.label(yStep / 100f));
        value.setText(label);
        pad.setContentDescription(label);
        updateReset();
        preview.invalidate();
        pad.invalidate();
    }

    private void updateReset() {
        reset.setEnabled(isEnabled() && (volume != 100 || yStep != 0 || xStep != StereoStrength.toStep(StereoStrength.DEFAULT)));
        reset.setTextColor(getContext().getColor(reset.isEnabled() ? R.color.xr_text_primary : R.color.xr_text_disabled));
    }

    /** One full-height gaze target. Pinching the grip preserves the initial finger offset. */
    private final class VolumeSlider extends View {
        private final Paint paint = labelPaint();
        private final String title = getContext().getString(R.string.xr_volume);
        private int pointer = -1;
        private float offset;
        private String readout = "";

        VolumeSlider(Context context) {
            super(context);
            setClickable(true);
            setFocusable(true);
            setFocusableInTouchMode(false);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setTextSize(Math.min(getResources().getDimension(R.dimen.xr_text_title),
                    paint.getTextSize() * dp(108) / Math.max(1f, paint.measureText(title))));
        }

        void sync() {
            readout = volume + "%";
            setContentDescription(title + " " + readout);
            if (getVisibility() != VISIBLE) endDrag();
            invalidate();
        }

        private float y(int percent) {
            return getHeight() - dp(76) - (getHeight() - 2f * dp(76)) * percent / StereoStrength.VOLUME_MAX;
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() * .5f, cy = y(volume);
            float top = y(StereoStrength.VOLUME_MAX), bottom = y(0);
            float radius = getResources().getDimension(R.dimen.xr_radius_card);
            paint.setColor(getContext().getColor(R.color.xr_surface_sunken));
            canvas.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, paint);
            paint.setColor(getContext().getColor(R.color.xr_text_primary));
            canvas.drawText(title, cx, dp(12) - paint.ascent(), paint);
            canvas.drawText(readout, cx, getHeight() - dp(12) - paint.descent(), paint);
            paint.setStrokeWidth(dp(10));
            paint.setColor(getContext().getColor(R.color.xr_border));
            canvas.drawLine(cx, top, cx, bottom, paint);
            paint.setColor(getContext().getColor(R.color.xr_accent));
            canvas.drawLine(cx, cy, cx, bottom, paint);
            paint.setStrokeWidth(dp(3));
            for (int p = 0; p <= StereoStrength.VOLUME_MAX; p += 50) {
                paint.setColor(getContext().getColor(p == 100 ? R.color.xr_accent : R.color.xr_border));
                float width = dp(p == 100 ? 21 : 10);
                canvas.drawLine(cx - dp(18) - width, y(p), cx - dp(18), y(p), paint);
                canvas.drawLine(cx + dp(18), y(p), cx + dp(18) + width, y(p), paint);
            }
            paint.setColor(getContext().getColor(R.color.xr_accent));
            canvas.drawCircle(cx, cy, dp(isPressed() ? 29 : 26), paint);
            paint.setColor(getContext().getColor(R.color.xr_surface_sunken));
            canvas.drawLine(cx - dp(11), cy, cx + dp(11), cy, paint);
        }

        private boolean choose(int percent) {
            int next = StereoStrength.volume(percent);
            if (!isEnabled() || !showsVolume() || volumeListener == null || next == volume
                    || !volumeListener.test(next)) return false;
            volume = next;
            sync();
            updateReset();
            return true;
        }

        private void move(float touchY) {
            float travel = y(0) - y(StereoStrength.VOLUME_MAX);
            if (travel > 0) choose(Math.round((y(0) - touchY + offset) * StereoStrength.VOLUME_MAX / travel));
        }

        void endDrag() {
            if (pointer < 0) return;
            pointer = -1;
            setPressed(false);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
        }

        @Override protected void onDetachedFromWindow() {
            endDrag();
            super.onDetachedFromWindow();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pointer = event.getPointerId(0);
                getParent().requestDisallowInterceptTouchEvent(true);
                setPressed(true);
                offset = event.getY() - y(volume);
                if (Math.abs(offset) > dp(29)) offset = 0;
                move(event.getY());
                invalidate();
            } else if (action == MotionEvent.ACTION_CANCEL) {
                endDrag();
            } else if (pointer >= 0) {
                int index = event.findPointerIndex(pointer);
                if (index < 0) endDrag();
                else if (action == MotionEvent.ACTION_MOVE) move(event.getY(index));
                else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                        && index == event.getActionIndex()) {
                    move(event.getY(index));
                    endDrag();
                    performClick();
                }
            }
            return true;
        }

        @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return choose(volume + StereoStrength.VOLUME_STEP);
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return choose(volume - StereoStrength.VOLUME_STEP);
            if (keyCode == KeyEvent.KEYCODE_MOVE_HOME) return choose(100);
            return super.onKeyDown(keyCode, event);
        }

        @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(android.widget.SeekBar.class.getName());
            info.setRangeInfo(android.view.accessibility.AccessibilityNodeInfo.RangeInfo.obtain(
                    android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,
                    0, StereoStrength.VOLUME_MAX, volume));
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
        }

        @Override public boolean performAccessibilityAction(int action, android.os.Bundle args) {
            if (action == android.R.id.accessibilityActionSetProgress && args != null) {
                float value = args.getFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,
                        Float.NaN);
                return Float.isFinite(value) && choose(Math.round(value));
            }
            return super.performAccessibilityAction(action, args);
        }
    }

    /** Illustrative raw coordinates, anchored to the screen, independent of stream content. */
    private final class SideView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labels = labelPaint();
        private final String screen = getContext().getString(R.string.xr_pad_screen);
        private final String viewer = getContext().getString(R.string.xr_pad_viewer);

        SideView(Context context) {
            super(context);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), base = getHeight() * .90f;
            // Keep both endpoints clear of the left edge and the viewer label at maximum depth.
            float plane = .46f * w;
            float span = .10f * w * StereoStrength.fromStep(xStep);
            float subject = plane + span * .2f + (resetControls == null ? span : .35f * w) * yStep / 100f;
            float far = subject - span;
            paint.setColor(getContext().getColor(R.color.xr_border));
            canvas.drawLine(.04f * w, base, .96f * w, base, paint);
            paint.setColor(getContext().getColor(R.color.xr_text_secondary));
            float baseline = dp(8) - labels.ascent();
            float screenTop = baseline + labels.descent() + dp(12);
            canvas.drawText(screen, plane, baseline, labels);
            for (float tick = base; tick > screenTop + dp(7); tick -= dp(13)) {
                canvas.drawLine(plane, tick, plane, tick - dp(7), paint);
            }
            float viewerX = Math.min(.92f * w, w - labels.measureText(viewer) / 2f - dp(6));
            canvas.drawText(viewer, viewerX, (base + screenTop - labels.ascent() - labels.descent()) / 2f, labels);
            // Mountains and a standing person. Up moves both toward the viewer.
            float scale = Math.min((base - screenTop) / dp(46), w / dp(290));
            canvas.save();
            canvas.scale(scale, scale, far, base);
            paint.setStrokeWidth(dp(3));
            canvas.drawLine(far - dp(25), base, far - dp(5), base - dp(32), paint);
            canvas.drawLine(far - dp(5), base - dp(32), far + dp(15), base, paint);
            canvas.drawLine(far + dp(6), base - dp(15), far + dp(13), base - dp(23), paint);
            canvas.drawLine(far + dp(13), base - dp(23), far + dp(28), base, paint);
            canvas.restore();
            canvas.save();
            canvas.scale(scale, scale, subject, base);
            paint.setColor(getContext().getColor(R.color.xr_accent));
            canvas.drawCircle(subject, base - dp(39), dp(6), paint);
            paint.setStrokeWidth(dp(5));
            canvas.drawLine(subject, base - dp(29), subject, base - dp(15), paint);
            canvas.drawLine(subject - dp(10), base - dp(19), subject, base - dp(29), paint);
            canvas.drawLine(subject + dp(10), base - dp(19), subject, base - dp(29), paint);
            canvas.drawLine(subject, base - dp(15), subject - dp(7), base - dp(2), paint);
            canvas.drawLine(subject, base - dp(15), subject + dp(7), base - dp(2), paint);
            canvas.restore();
            paint.setStrokeWidth(dp(2));
        }
    }

    private final class Pad extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labels = labelPaint();
        private final String nearer = getContext().getString(R.string.xr_pad_nearer);
        private final String farther = getContext().getString(R.string.xr_pad_farther);
        private final String less = getContext().getString(R.string.xr_pad_less);
        private final String more = getContext().getString(R.string.xr_pad_more);
        private final String depthLabel = getContext().getString(R.string.xr_pad_depth);
        // Cache all selectable positions so a drag only needs one draw call for the grid.
        private final float[] grid = new float[2 * (StereoStrength.STEP_COUNT + 1)
                * (StereoStrength.ZERO_STEP_COUNT + 1)];
        private int pointer = -1;
        private float dx, dy;
        private float dragX, dragY;
        private float insetX, insetY;

        Pad(Context context) {
            super(context);
            setClickable(true);
            setFocusable(true);
            setFocusableInTouchMode(false);
        }

        private float x(int step) {
            return insetX + (getWidth() - 2 * insetX) * step / StereoStrength.STEP_COUNT;
        }
        private float y(int step) {
            return insetY + (getHeight() - 2 * insetY)
                    * (StereoStrength.MAX_ZERO_STEP - step) / StereoStrength.ZERO_STEP_COUNT;
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            endDrag();
            // Reserve room for the labels and the full grip, even at an edge of the grid.
            labels.setTextSize(getResources().getDimension(w < dp(420)
                    ? R.dimen.xr_text_title : R.dimen.xr_text_display));
            float widest = Math.max(labels.measureText(depthLabel),
                    Math.max(labels.measureText(less), labels.measureText(more)));
            insetX = Math.min(w * .32f, widest + dp(60));
            insetY = labels.descent() - labels.ascent() + dp(53);
            int index = 0;
            for (int col = 0; col <= StereoStrength.STEP_COUNT; col++) {
                for (int row = StereoStrength.MIN_ZERO_STEP; row <= StereoStrength.MAX_ZERO_STEP; row++) {
                    grid[index++] = x(col);
                    grid[index++] = y(row);
                }
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth(), h = getHeight();
            float cx = pointer == -1 ? x(xStep) : dragX;
            float cy = pointer == -1 ? y(yStep) : dragY;
            paint.setColor(getContext().getColor(R.color.xr_surface_sunken));
            float radius = getResources().getDimension(R.dimen.xr_radius_card);
            canvas.drawRoundRect(0, 0, w, h, radius, radius, paint);
            paint.setColor(getContext().getColor(R.color.xr_border));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(Math.min(dp(2), Math.min(x(1) - x(0), y(0) - y(1)) * .4f));
            canvas.drawPoints(grid, paint);
            paint.setStrokeCap(Paint.Cap.BUTT);
            paint.setColor(getContext().getColor(R.color.xr_accent_deep));
            paint.setStrokeWidth(dp(2));
            canvas.drawLine(cx, insetY, cx, h - insetY, paint);
            canvas.drawLine(insetX, cy, w - insetX, cy, paint);
            float center = (h - labels.ascent() - labels.descent()) / 2f;
            canvas.drawText(nearer, w / 2f, dp(12) - labels.ascent(), labels);
            canvas.drawText(farther, w / 2f, h - dp(12) - labels.descent(), labels);
            float labelX = (insetX - dp(29)) / 2f;
            float line = labels.getFontSpacing() / 2f;
            canvas.drawText(less, labelX, center - line, labels);
            canvas.drawText(more, w - labelX, center - line, labels);
            canvas.drawText(depthLabel, labelX, center + line, labels);
            canvas.drawText(depthLabel, w - labelX, center + line, labels);
            float home = x(StereoStrength.toStep(StereoStrength.DEFAULT));
            canvas.save();
            canvas.rotate(45, home, y(0));
            canvas.drawRect(home - dp(7), y(0) - dp(7), home + dp(7), y(0) + dp(7), paint);
            canvas.restore();
            paint.setColor(getContext().getColor(R.color.xr_accent_deep));
            canvas.drawCircle(cx, cy, dp(29), paint);
            paint.setColor(getContext().getColor(isPressed() || isFocused()
                    ? R.color.xr_accent_bright : R.color.xr_accent));
            canvas.drawCircle(cx, cy, dp(25), paint);
            paint.setColor(getContext().getColor(R.color.xr_on_accent));
            canvas.drawCircle(cx, cy, dp(6), paint);
        }

        private void move(float x, float y) {
            // Follow the pinch continuously. Quantize only the values sent to the renderer.
            dragX = Math.max(insetX, Math.min(getWidth() - insetX, x - dx));
            dragY = Math.max(insetY, Math.min(getHeight() - insetY, y - dy));
            float horizontal = (dragX - insetX) / Math.max(1f, getWidth() - 2 * insetX);
            float vertical = (getHeight() - insetY - dragY) / Math.max(1f, getHeight() - 2 * insetY);
            int col = Math.round(horizontal * StereoStrength.STEP_COUNT);
            int row = StereoStrength.MIN_ZERO_STEP + Math.round(vertical * StereoStrength.ZERO_STEP_COUNT);
            select(col, row);
            if (xStep != col || yStep != row) {
                dragX = x(xStep);
                dragY = y(yStep);
            }
            invalidate();
        }

        void endDrag() {
            if (pointer == -1) return;
            pointer = -1;
            setPressed(false);
            invalidate();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        }

        @Override protected void onDetachedFromWindow() {
            endDrag();
            super.onDetachedFromWindow();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled()) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pointer = event.getPointerId(0);
                getParent().requestDisallowInterceptTouchEvent(true);
                setPressed(true);
                dx = event.getX() - x(xStep);
                dy = event.getY() - y(yStep);
                // Hold anywhere on the grip without jumping. A pinch elsewhere jumps directly.
                if (Math.hypot(dx, dy) > dp(29)) dx = dy = 0;
                move(event.getX(), event.getY());
            } else if (action == MotionEvent.ACTION_CANCEL) {
                endDrag();
            } else if (pointer != -1) {
                int index = event.findPointerIndex(pointer);
                if (index < 0) {
                    endDrag();
                } else if (action == MotionEvent.ACTION_MOVE) {
                    move(event.getX(index), event.getY(index));
                } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                        && index == event.getActionIndex()) {
                    move(event.getX(index), event.getY(index));
                    endDrag();
                    performClick();
                }
            }
            return true;
        }

        @Override public boolean performClick() {
            super.performClick();
            return true;
        }

        @Override public boolean onKeyDown(int key, KeyEvent event) {
            if (!isEnabled()) return false;
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_LEFT: select(xStep - 1, yStep); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT: select(xStep + 1, yStep); return true;
                case KeyEvent.KEYCODE_DPAD_UP: select(xStep, yStep + 1); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: select(xStep, yStep - 1); return true;
                default: return super.onKeyDown(key, event);
            }
        }
    }
}
