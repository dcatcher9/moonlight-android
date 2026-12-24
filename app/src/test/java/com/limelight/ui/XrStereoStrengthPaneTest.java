package com.limelight.ui;

import static com.limelight.ui.xrcontrols.StereoStrengthModel.HostSupport.SUPPORTED;
import static com.limelight.ui.xrcontrols.StereoStrengthModel.HostSupport.UNSUPPORTED;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.limelight.R;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.ui.xrcontrols.StereoStrengthModel;
import com.limelight.ui.xrcontrols.XrControlUiState;
import com.limelight.ui.xrcontrols.XrStrengthControl;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.List;

/** The 3D strength card of the mode options pane, driven through the real presenter. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = {
        com.limelight.shadows.ShadowMoonBridge.class,
        com.limelight.shadows.ShadowGameManager.class,
})
public final class XrStereoStrengthPaneTest {
    private ActivityController<Activity> controller;
    private Activity activity;
    private XrStreamPresenter presenter;
    private XrModeOptionsPane pane;
    private FrameLayout paneHost;
    private final List<String> selections = new ArrayList<>();
    private boolean listenerAccepts = true;

    @Before
    public void setUp() {
        controller = Robolectric.buildActivity(Activity.class);
        activity = controller.get();
        activity.setTheme(R.style.AppTheme);
        controller.setup();
        presenter = new XrStreamPresenter(activity,
                PreferenceConfiguration.readPreferences(activity), surface -> { }, visible -> { });
        presenter.setControlActionListener(new XrStreamPresenter.ControlActionListener() {
            @Override
            public boolean onStereoStrengthSelected(PresentationMode mode, float strength) {
                selections.add(mode + "=" + strength);
                return listenerAccepts;
            }
        });
        pane = ReflectionHelpers.getField(presenter, "modeOptionsPane");
        paneHost = new FrameLayout(activity);
        ReflectionHelpers.setField(pane, "modeOptionsHost", paneHost);
    }

    @After
    public void tearDown() {
        presenter.onDestroy();
        controller.destroy();
    }

    private XrStrengthControl open(PresentationMode mode) {
        XrControlUiState state = ReflectionHelpers.getField(presenter, "controlUiState");
        if (!mode.name().equals(state.getModeOptionsId())) {
            state.toggleModeOptions(mode.name());
        }
        pane.renderModeOptions();
        return ReflectionHelpers.getField(pane, "stereoStrengthControl");
    }

    private String hint() {
        TextView view = ReflectionHelpers.getField(pane, "stereoStrengthHintView");
        return view.getText().toString();
    }

    private static List<String> texts(View root) {
        List<String> result = new ArrayList<>();
        if (root instanceof TextView) {
            result.add(((TextView) root).getText().toString());
        }
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                result.addAll(texts(group.getChildAt(i)));
            }
        }
        return result;
    }

    @Test
    public void onlyTheThreeDepthModesShowTheStrengthCard() {
        String title = activity.getString(R.string.xr_stereo_strength_title);
        for (PresentationMode mode : new PresentationMode[] {
                PresentationMode.HOST_SBS_AI, PresentationMode.GAME_3D,
                PresentationMode.CLIENT_SBS_AI}) {
            assertNotNull(mode.name(), open(mode));
            assertTrue(mode.name(), texts(paneHost).contains(title));
        }
        for (PresentationMode mode : new PresentationMode[] {
                PresentationMode.NORMAL, PresentationMode.MOVIE_3D}) {
            assertNull(mode.name(), open(mode));
            assertFalse(mode.name(), texts(paneHost).contains(title));
        }
    }

    @Test
    public void eachModeShowsItsOwnSavedValue() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(2.0f, 1.6f, 2.45f, SUPPORTED));

        assertEquals(2.0f, open(PresentationMode.HOST_SBS_AI).getStrength(), 0.0f);
        assertEquals(1.6f, open(PresentationMode.GAME_3D).getStrength(), 0.0f);
        assertEquals(2.45f, open(PresentationMode.CLIENT_SBS_AI).getStrength(), 0.0f);
    }

    @Test
    public void theDefaultModelShowsTwo() {
        assertEquals(2.0f, open(PresentationMode.CLIENT_SBS_AI).getStrength(), 0.0f);
    }

    @Test
    public void movingTheSliderReportsTheOpenModeAtOnceAndKeepsTheValue() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(1.75f, 1.75f, 1.75f, SUPPORTED));
        XrStrengthControl control = open(PresentationMode.GAME_3D);

        ReflectionHelpers.<View>callInstanceMethod(control, "increaseButton").performClick();

        assertEquals(java.util.Collections.singletonList("GAME_3D=1.8"), selections);
        assertEquals(1.8f, control.getStrength(), 0.0f);
        // The presenter's copy follows, so a rebuild of the pane does not snap back.
        assertEquals(1.8f, open(PresentationMode.GAME_3D).getStrength(), 0.0f);
        assertEquals(1.75f, open(PresentationMode.HOST_SBS_AI).getStrength(), 0.0f);
    }

    @Test
    public void aRefusedChangeLeavesTheSliderWhereItWas() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(1.75f, 1.75f, 1.75f, SUPPORTED));
        XrStrengthControl control = open(PresentationMode.HOST_SBS_AI);
        listenerAccepts = false;

        ReflectionHelpers.<View>callInstanceMethod(control, "increaseButton").performClick();

        assertEquals(1, selections.size());
        assertEquals(1.75f, control.getStrength(), 0.0f);
    }

    @Test
    public void aHostWithoutTheCapabilityDisablesBothHostAppliedSlidersAndSaysWhy() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(2.0f, 1.6f, 2.2f, UNSUPPORTED));
        String unsupported = activity.getString(R.string.xr_stereo_strength_host_unsupported);

        for (PresentationMode mode : new PresentationMode[] {
                PresentationMode.HOST_SBS_AI, PresentationMode.GAME_3D}) {
            XrStrengthControl control = open(mode);
            assertFalse(mode.name(), control.isEnabled());
            assertEquals(mode.name(), unsupported, hint());
            ReflectionHelpers.<View>callInstanceMethod(control, "increaseButton").performClick();
        }
        assertTrue(selections.isEmpty());

        // Client AI 3D is the headset's own and works with every host.
        XrStrengthControl client = open(PresentationMode.CLIENT_SBS_AI);
        assertEquals(View.GONE, client.getVisibility());
        ViewGroup pad = ReflectionHelpers.getField(pane, "depthPad");
        assertTrue(pad.isEnabled());
        assertEquals(View.VISIBLE, pad.getVisibility());
        assertEquals(activity.getString(R.string.xr_stereo_strength_client_hint), hint());
        pad.getChildAt(1).onKeyDown(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, null);
        assertEquals(java.util.Collections.singletonList("CLIENT_SBS_AI=2.25"), selections);
    }

    @Test
    public void eachModeExplainsItsOwnValue() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(1.75f, 1.75f, 1.75f, SUPPORTED));

        open(PresentationMode.HOST_SBS_AI);
        assertEquals(activity.getString(R.string.xr_stereo_strength_host_hint), hint());
        open(PresentationMode.GAME_3D);
        assertEquals(activity.getString(R.string.xr_stereo_strength_game_hint), hint());
        assertTrue(hint().contains("1.75"));
    }

    @Test
    public void aCapabilityThatArrivesWhileThePaneIsOpenEnablesTheSliderInPlace() {
        // Before a connection has started the capability is unknown: the slider is off, but
        // the pane does not claim that the host lacks it.
        XrStrengthControl control = open(PresentationMode.HOST_SBS_AI);
        assertFalse(control.isEnabled());
        assertEquals(activity.getString(R.string.xr_stereo_strength_host_hint), hint());

        presenter.setStereoStrengthModel(new StereoStrengthModel(2.1f, 1.75f, 1.75f, SUPPORTED));

        assertSame(control, ReflectionHelpers.getField(pane, "stereoStrengthControl"));
        assertTrue(control.isEnabled());
        assertEquals(2.1f, control.getStrength(), 0.0f);
        assertEquals(activity.getString(R.string.xr_stereo_strength_host_hint), hint());
    }

    @Test
    public void rightRailDragReachesBothEndsWithoutChangingPad() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(2.75f, 2f, 2f,
                StereoStrengthModel.HostSupport.VOLUME, .31f, 0f, 0f, 100, 100));
        open(PresentationMode.HOST_SBS_AI);
        ViewGroup group = ReflectionHelpers.getField(pane, "depthPad");
        float density = activity.getResources().getDisplayMetrics().density;
        int width = Math.round(1160 * density);
        group.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        group.layout(0, 0, width, group.getMeasuredHeight());
        View pad = group.getChildAt(1), rail = group.getChildAt(2);
        assertTrue(rail.getLeft() > pad.getRight());
        assertEquals(rail.getHeight(), pad.getHeight());
        String initial = pad.getContentDescription().toString();
        for (int i = 0; i < 3; ++i) {
            int action = i == 0 ? android.view.MotionEvent.ACTION_DOWN
                    : i == 1 ? android.view.MotionEvent.ACTION_MOVE : android.view.MotionEvent.ACTION_UP;
            float y = i == 0 ? rail.getHeight() : i == 1 ? 0 : rail.getHeight() * .5f;
            android.view.MotionEvent event = android.view.MotionEvent.obtain(0, i * 22L,
                    action, rail.getWidth() * .5f, y, 0);
            assertTrue(rail.dispatchTouchEvent(event));
            event.recycle();
            assertTrue(rail.getContentDescription().toString().endsWith(i == 0 ? " 0%" : i == 1 ? " 350%" : " 175%"));
            assertEquals(initial, pad.getContentDescription().toString());
        }
        presenter.setSessionControlsEnabled(false);
        assertFalse(rail.isEnabled());
    }

    @Test
    public void volumeSharesOnePanelWithPadOnlyInHostModesAndResetRestoresAll() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(3.2f, 2f, 2f,
                StereoStrengthModel.HostSupport.VOLUME, .13f, -.04f, 0f, 185, 5));
        for (PresentationMode mode : new PresentationMode[] {
                PresentationMode.HOST_SBS_AI, PresentationMode.GAME_3D}) {
            open(mode);
            ViewGroup pad = ReflectionHelpers.getField(pane, "depthPad");
            View slider = pad.getChildAt(2);
            assertEquals(View.VISIBLE, slider.getVisibility());
            assertTrue(slider.getContentDescription().toString().endsWith(
                    mode == PresentationMode.HOST_SBS_AI ? "185%" : "5%"));
            slider.onKeyDown(android.view.KeyEvent.KEYCODE_DPAD_UP, null);
            assertTrue(slider.getContentDescription().toString().endsWith(
                    mode == PresentationMode.HOST_SBS_AI ? "190%" : "10%"));
            ReflectionHelpers.<View>getField(pad, "reset").performClick();
            assertTrue(slider.getContentDescription().toString().endsWith("100%"));
        }
        open(PresentationMode.CLIENT_SBS_AI);
        assertEquals(View.GONE, ReflectionHelpers.<ViewGroup>getField(pane, "depthPad").getChildAt(2).getVisibility());
    }

    @Test
    public void padReplacesLegacyControlOnBothNegotiatedHostModes() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(3.2f, 2f, 2f,
                StereoStrengthModel.HostSupport.DEPTH_PAD, .13f, -.04f, 0f));
        for (PresentationMode mode : new PresentationMode[] {
                PresentationMode.HOST_SBS_AI, PresentationMode.GAME_3D}) {
            assertEquals(View.GONE, open(mode).getVisibility());
            ViewGroup pad = ReflectionHelpers.getField(pane, "depthPad");
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, pad.getLayoutParams().width);
            assertEquals(View.VISIBLE, pad.getVisibility());
            assertTrue(pad.isEnabled());
            pad.getChildAt(1).onKeyDown(android.view.KeyEvent.KEYCODE_DPAD_UP, null);
            assertTrue(pad.getChildAt(1).getContentDescription().toString().contains(
                    mode == PresentationMode.HOST_SBS_AI ? "+0.14" : "-0.03"));
        }
        presenter.setSessionControlsEnabled(false);
        assertFalse(ReflectionHelpers.<View>getField(pane, "depthPad").isEnabled());
    }

    @Test
    public void theSliderStaysUsableDuringASettingsTransactionButNotAfterTeardownBegins() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(1.75f, 1.75f, 1.75f, SUPPORTED));
        XrStrengthControl control = open(PresentationMode.HOST_SBS_AI);

        ReflectionHelpers.setField(presenter, "settingsTransactionPending", true);
        pane.updateModeOptionsView();
        assertTrue(control.isEnabled());

        presenter.setSessionControlsEnabled(false);
        assertFalse(control.isEnabled());
        ReflectionHelpers.<View>callInstanceMethod(control, "increaseButton").performClick();
        assertTrue(selections.isEmpty());
    }
}
