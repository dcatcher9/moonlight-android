package com.limelight.ui.xrcontrols;

import android.content.Context;
import android.content.res.ColorStateList;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatButton;
import androidx.core.content.ContextCompat;

import com.limelight.R;

/**
 * The 3D strength slider of an AI mode: a step-down button, a seek bar, the value and a step-up
 * button, followed by a reset for this mode.
 *
 * <p>The seek bar covers the whole range in {@link StereoStrength#STEP_COUNT} steps and reports
 * every step it crosses while it is dragged, so the picture follows the hand. Dragging by gaze
 * and pinch is coarse, which is why the stream-quality settings use {@link XrSegmentedLadder}
 * instead; here the value is continuous and is judged by looking at the picture, and the two
 * buttons move it one exact step for the fine adjustment a drag cannot give.</p>
 *
 * <p>Main-thread only, like every view.</p>
 */
public final class XrStrengthControl extends LinearLayout {
    public interface OnStrengthChangedListener {
        /** Returns true when the new strength was accepted. */
        boolean onStrengthChanged(float strength);
    }

    private final AppCompatButton decrease;
    private final SeekBar seekBar;
    private final TextView value;
    private final AppCompatButton increase;
    private final AppCompatButton reset;
    private OnStrengthChangedListener listener;
    private int step = StereoStrength.toStep(StereoStrength.DEFAULT);
    /** Set while this class moves the seek bar itself, so that is not taken for a drag. */
    private boolean updating;

    public XrStrengthControl(@NonNull Context context) {
        this(context, null);
    }

    public XrStrengthControl(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        int target = dimen(R.dimen.xr_control_primary);
        int gap = dimen(R.dimen.xr_space_md);

        decrease = stepButton(R.string.xr_setting_minus, R.string.xr_setting_decrease);
        addView(decrease, new LayoutParams(target, target));

        seekBar = new SeekBar(context);
        // Keep the whole grip inside the hit area, including at the two track endpoints.
        seekBar.setThumbTintList(null);
        seekBar.setThumb(ContextCompat.getDrawable(context, R.drawable.xr_strength_thumb));
        int halfGrip = (seekBar.getThumb().getIntrinsicWidth() + 1) / 2;
        seekBar.setThumbOffset(halfGrip);
        seekBar.setPadding(halfGrip, 0, halfGrip, 0);
        seekBar.setMax(StereoStrength.STEP_COUNT);
        seekBar.setKeyProgressIncrement(1);
        seekBar.setFocusable(true);
        // Matches every other XR control: gaze drives hover, so touch-mode focus would swallow
        // the first pinch just to focus the bar.
        seekBar.setFocusableInTouchMode(false);
        seekBar.setContentDescription(context.getString(R.string.xr_stereo_strength_title));
        LayoutParams seekParams = new LayoutParams(0, dimen(R.dimen.xr_control_choice), 1.0f);
        seekParams.leftMargin = gap;
        addView(seekBar, seekParams);

        value = new TextView(context);
        value.setGravity(Gravity.CENTER);
        value.setSingleLine(true);
        value.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                getResources().getDimension(R.dimen.xr_text_title));
        value.setTypeface(value.getTypeface(), android.graphics.Typeface.BOLD);
        // Wide enough for the widest value, so the bar does not change length as it moves.
        value.setMinWidth(Math.round(value.getPaint().measureText("0.000")));
        LayoutParams valueParams = new LayoutParams(LayoutParams.WRAP_CONTENT, target);
        valueParams.leftMargin = gap;
        addView(value, valueParams);

        increase = stepButton(R.string.xr_setting_plus, R.string.xr_setting_increase);
        LayoutParams increaseParams = new LayoutParams(target, target);
        increaseParams.leftMargin = gap;
        addView(increase, increaseParams);

        reset = stepButton(R.string.xr_stereo_strength_default, R.string.xr_stereo_strength_reset);
        reset.setAllCaps(false);
        reset.setTextSize(TypedValue.COMPLEX_UNIT_PX, dimen(R.dimen.xr_text_emphasis));
        reset.setPadding(gap, 0, gap, 0);
        LayoutParams resetParams = new LayoutParams(LayoutParams.WRAP_CONTENT, target);
        resetParams.leftMargin = gap;
        addView(reset, resetParams);

        decrease.setOnClickListener(v -> selectStep(step - 1));
        increase.setOnClickListener(v -> selectStep(step + 1));
        reset.setOnClickListener(v -> selectStep(StereoStrength.toStep(StereoStrength.DEFAULT)));
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && !updating) {
                    selectStep(progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });
        updateViews();
    }

    public void setOnStrengthChangedListener(@Nullable OnStrengthChangedListener listener) {
        this.listener = listener;
    }

    /** Shows {@code strength} without notifying the listener, for host-driven updates. */
    public void setStrength(float strength) {
        int next = StereoStrength.toStep(strength);
        if (next != step) {
            step = next;
            updateViews();
        }
    }

    public float getStrength() {
        return StereoStrength.fromStep(step);
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        updateViews();
    }

    /** The seek bar. Exposed so tests need not guess at the view hierarchy. */
    SeekBar seekBar() {
        return seekBar;
    }

    AppCompatButton decreaseButton() {
        return decrease;
    }

    AppCompatButton increaseButton() {
        return increase;
    }

    AppCompatButton defaultButton() {
        return reset;
    }

    TextView valueView() {
        return value;
    }

    private void selectStep(int requestedStep) {
        int next = Math.max(0, Math.min(StereoStrength.STEP_COUNT, requestedStep));
        boolean accepted = isEnabled() && next != step && (listener == null
                || listener.onStrengthChanged(StereoStrength.fromStep(next)));
        if (accepted) {
            step = next;
        }
        // Also puts the bar back when the change was refused.
        updateViews();
    }

    private void updateViews() {
        boolean enabled = isEnabled();
        updating = true;
        seekBar.setProgress(step);
        updating = false;
        seekBar.setEnabled(enabled);
        decrease.setEnabled(enabled && step > 0);
        increase.setEnabled(enabled && step < StereoStrength.STEP_COUNT);
        reset.setEnabled(enabled && step != StereoStrength.toStep(StereoStrength.DEFAULT));
        reset.setTextColor(color(reset.isEnabled() ? R.color.xr_text_primary : R.color.xr_text_disabled));
        String label = StereoStrength.label(StereoStrength.fromStep(step));
        value.setText(label);
        value.setTextColor(color(enabled ? R.color.xr_text_primary : R.color.xr_text_disabled));
        ColorStateList accent = ColorStateList.valueOf(color(
                enabled ? R.color.xr_accent : R.color.xr_text_disabled));
        seekBar.setProgressTintList(accent);
        seekBar.setProgressBackgroundTintList(
                ColorStateList.valueOf(color(R.color.xr_segment_empty)));
        setContentDescription(label);
    }

    private AppCompatButton stepButton(int text, int description) {
        AppCompatButton button = new AppCompatButton(getContext());
        button.setBackgroundResource(R.drawable.xr_home_action_background);
        button.setBackgroundTintList(null);
        button.setText(text);
        button.setTextColor(color(R.color.xr_text_primary));
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX,
                getResources().getDimension(R.dimen.xr_text_title));
        button.setPadding(0, 0, 0, 0);
        button.setContentDescription(getContext().getString(description));
        button.setFocusable(true);
        button.setFocusableInTouchMode(false);
        return button;
    }

    private int color(int resourceId) {
        return ContextCompat.getColor(getContext(), resourceId);
    }

    private int dimen(int resourceId) {
        return getResources().getDimensionPixelSize(resourceId);
    }
}
