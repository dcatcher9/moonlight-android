package com.limelight.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.limelight.R;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.ui.xrcontrols.StereoDepth;
import com.limelight.ui.xrcontrols.StereoStrengthModel;
import com.limelight.ui.xrcontrols.XrControlUiState;
import com.limelight.ui.xrcontrols.XrStereoDepthControl;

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
import java.util.Collections;
import java.util.List;

/** The 3D depth and 3D strength cards of the mode options pane, driven through the real presenter. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = {
        com.limelight.shadows.ShadowMoonBridge.class,
        com.limelight.shadows.ShadowGameManager.class,
})
public final class XrStereoDepthPaneTest {
    /** How far the connected host goes: as far as this app, and not at all. */
    private static final int SUPPORTED = StereoDepth.TOTAL;
    private static final int UNSUPPORTED = StereoStrengthModel.HOST_TAKES_NONE;

    private ActivityController<Activity> controller;
    private Activity activity;
    private XrStreamPresenter presenter;
    private XrModeOptionsPane pane;
    private FrameLayout paneHost;
    private final List<String> selections = new ArrayList<>();
    private final List<Integer> screenWidths = new ArrayList<>();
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
            public boolean onStereoDepthSelected(PresentationMode mode, StereoDepth depth) {
                selections.add(mode + "=" + (depth == null ? "default" : depth.front + "/" + depth.behind));
                return listenerAccepts;
            }

            @Override
            public boolean onClientStereoStrengthSelected(float strength, float zero) {
                selections.add(strength + "/" + zero);
                return listenerAccepts;
            }

            @Override
            public void onScreenWidthChanged(int centimetres) {
                screenWidths.add(centimetres);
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

    private void open(PresentationMode mode) {
        XrControlUiState state = ReflectionHelpers.getField(presenter, "controlUiState");
        if (!mode.name().equals(state.getModeOptionsId())) {
            state.toggleModeOptions(mode.name());
        }
        pane.renderModeOptions();
    }

    private XrStereoDepthControl depthControl() {
        return ReflectionHelpers.getField(pane, "stereoDepthControl");
    }

    private ViewGroup pad() {
        return ReflectionHelpers.getField(pane, "depthPad");
    }

    private void publish(StereoDepth host, StereoDepth game, float client, int hostTotal) {
        presenter.setStereoStrengthModel(new StereoStrengthModel(host, game, client, 0f, hostTotal));
    }

    private View frontMore() {
        return described(depthControl(), activity.getString(R.string.xr_depth_more,
                activity.getString(R.string.xr_depth_front)));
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

    private boolean shows(int text) {
        return texts(paneHost).contains(activity.getString(text));
    }

    @Test
    public void theHostsTwoModesHaveTheDepthAndTheHeadsetsOwnModeHasItsStrength() {
        for (PresentationMode mode : PresentationMode.values()) {
            open(mode);
            boolean depth = mode == PresentationMode.HOST_SBS_AI || mode == PresentationMode.GAME_3D;
            boolean strength = mode == PresentationMode.CLIENT_SBS_AI;
            assertEquals(mode.name(), depth, depthControl() != null);
            assertEquals(mode.name(), depth, shows(R.string.xr_depth_title));
            assertEquals(mode.name(), strength, pad() != null);
            assertEquals(mode.name(), strength, shows(R.string.xr_stereo_strength_title));
            assertEquals(mode.name(), strength, shows(R.string.xr_stereo_strength_client_hint));
        }
    }

    @Test
    public void eachModeShowsItsOwnSavedValue() {
        publish(new StereoDepth(42, 7), null, 2.45f, SUPPORTED);

        open(PresentationMode.HOST_SBS_AI);
        assertTrue(depthControl().isEnabled());
        assertTrue(texts(paneHost).contains("4.2 %"));
        assertTrue(texts(paneHost).contains("0.7 %"));
        assertTrue(shows(R.string.xr_depth_hint));
        // The other mode has none of its own yet.
        open(PresentationMode.GAME_3D);
        assertTrue(texts(paneHost).contains("5.0 %"));
        assertTrue(texts(paneHost).contains("0.0 %"));
        open(PresentationMode.CLIENT_SBS_AI);
        assertTrue(pad().getChildAt(1).getContentDescription().toString().contains("2.45"));
        assertTrue(selections.isEmpty());
    }

    @Test
    public void movingTheControlReportsTheOpenModeAtOnceAndKeepsTheValue() {
        publish(null, null, 2f, SUPPORTED);
        open(PresentationMode.GAME_3D);

        frontMore().performClick();

        assertEquals(Collections.singletonList("GAME_3D=51/0"), selections);
        assertTrue(texts(paneHost).contains("5.1 %"));
        // The presenter's copy follows, so a rebuild of the pane does not snap back.
        open(PresentationMode.HOST_SBS_AI);
        assertTrue(texts(paneHost).contains("5.0 %"));
        open(PresentationMode.GAME_3D);
        assertTrue(texts(paneHost).contains("5.1 %"));
    }

    @Test
    public void aRefusedChangeLeavesTheControlWhereItWas() {
        publish(null, null, 2f, SUPPORTED);
        open(PresentationMode.HOST_SBS_AI);
        listenerAccepts = false;

        frontMore().performClick();

        assertEquals(1, selections.size());
        assertTrue(texts(paneHost).contains("5.0 %"));
    }

    @Test
    public void aHostWithoutTheDepthLeavesOneSentence() {
        // Before a connection has started nobody claims that the host lacks it.
        open(PresentationMode.HOST_SBS_AI);
        XrStereoDepthControl control = depthControl();
        assertEquals(View.VISIBLE, control.getVisibility());
        assertFalse(control.isEnabled());
        assertTrue(shows(R.string.xr_depth_hint));

        publish(null, null, 2f, UNSUPPORTED);
        assertEquals(View.GONE, control.getVisibility());
        assertTrue(shows(R.string.xr_depth_unsupported));
        assertFalse(shows(R.string.xr_depth_hint));
        open(PresentationMode.GAME_3D);
        assertEquals(View.GONE, depthControl().getVisibility());
        assertTrue(shows(R.string.xr_depth_unsupported));
        // Client AI 3D is the headset's own and works with every host.
        open(PresentationMode.CLIENT_SBS_AI);
        assertTrue(pad().isEnabled());
        assertFalse(shows(R.string.xr_depth_unsupported));

        open(PresentationMode.HOST_SBS_AI);
        control = depthControl();
        publish(new StereoDepth(61, 0), null, 2f, SUPPORTED);
        assertSame(control, depthControl());
        assertEquals(View.VISIBLE, control.getVisibility());
        assertTrue(control.isEnabled());
        assertTrue(texts(paneHost).contains("6.1 %"));
        assertTrue(shows(R.string.xr_depth_hint));
    }

    @Test
    public void theOpenPaneShowsWhatTheHostOfEachConnectionTakes() {
        StereoDepth saved = new StereoDepth(120, 0);
        open(PresentationMode.HOST_SBS_AI);
        for (int hostTotal : new int[] {80, SUPPORTED, 80}) {
            publish(saved, new StereoDepth(81, 0), 2f, StereoStrengthModel.HOST_UNKNOWN);
            assertFalse(depthControl().isEnabled());
            publish(saved, new StereoDepth(81, 0), 2f, hostTotal);
            assertTrue(depthControl().isEnabled());
            assertTrue(texts(paneHost).contains(hostTotal == 80 ? "8.0 %" : "12.0 %"));
            open(PresentationMode.GAME_3D);
            assertTrue(texts(paneHost).contains(hostTotal == 80 ? "8.0 %" : "8.1 %"));
            open(PresentationMode.HOST_SBS_AI);
        }
        assertTrue(selections.isEmpty());
    }

    @Test
    public void theDepthStaysUsableDuringASettingsTransactionButNotAfterTeardownBegins() {
        publish(null, null, 2f, SUPPORTED);
        open(PresentationMode.HOST_SBS_AI);
        presenter.setSettingsTransactionPending(true);
        assertTrue(depthControl().isEnabled());
        presenter.setSessionControlsEnabled(false);
        assertFalse(depthControl().isEnabled());
        assertEquals(.5f, depthControl().getAlpha(), 0f);
        frontMore().performClick();
        assertTrue(selections.isEmpty());
    }

    @Test
    public void aWiderScreenShowsLessInTheOpenPaneAndTellsTheListenerOnce() {
        publish(null, new StereoDepth(40, 17), 2f, SUPPORTED);
        open(PresentationMode.HOST_SBS_AI);
        screenWidths.clear();

        for (float metres : new float[] {7.12f, 7.121f, 0f, Float.NaN}) {
            ReflectionHelpers.callInstanceMethod(presenter, "setScreenWidth",
                    ReflectionHelpers.ClassParameter.from(float.class, metres));
        }

        assertEquals(Collections.singletonList(712), screenWidths);
        assertTrue(texts(paneHost).contains("2.5 %"));
        open(PresentationMode.GAME_3D);
        assertTrue(texts(paneHost).contains("4.0 %"));
        assertTrue(texts(paneHost).contains("0.8 %"));
        assertTrue(selections.isEmpty());
    }

    @Test
    public void aClosedPaneTakesNoChanges() {
        publish(null, null, 2f, SUPPORTED);
        open(PresentationMode.HOST_SBS_AI);
        assertNotNull(depthControl());
        open(PresentationMode.MOVIE_3D);
        assertNull(depthControl());
        publish(new StereoDepth(30, 0), null, 2f, UNSUPPORTED);
    }

    private static View described(View root, String description) {
        if (description.contentEquals(String.valueOf(root.getContentDescription()))) {
            return root;
        }
        if (root instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
                View found = described(((ViewGroup) root).getChildAt(i), description);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @Test
    public void theClientsPadReportsAtOnceAndARefusedChangeLeavesIt() {
        presenter.setStereoStrengthModel(new StereoStrengthModel(null, null, 2.2f, .1f, UNSUPPORTED));
        open(PresentationMode.CLIENT_SBS_AI);
        assertTrue(pad().isEnabled());
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, pad().getLayoutParams().width);
        View grid = pad().getChildAt(1);
        assertTrue(grid.getContentDescription().toString().contains("2.20"));
        assertTrue(grid.getContentDescription().toString().contains("+0.10"));
        grid.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, null);
        assertEquals(Collections.singletonList("2.25/0.1"), selections);
        // The presenter's copy follows, so a rebuild of the pane does not snap back.
        open(PresentationMode.HOST_SBS_AI);
        open(PresentationMode.CLIENT_SBS_AI);
        grid = pad().getChildAt(1);
        assertTrue(grid.getContentDescription().toString().contains("2.25"));

        listenerAccepts = false;
        grid.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, null);
        assertTrue(grid.getContentDescription().toString().contains("2.25"));
        presenter.setSessionControlsEnabled(false);
        assertFalse(pad().isEnabled());
    }
}
