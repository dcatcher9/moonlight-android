package com.limelight.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import android.app.Activity;
import androidx.xr.scenecore.SurfaceEntity;

import com.limelight.R;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.shadows.ShadowMoonBridge;
import com.limelight.ui.xrcontrols.XrControlUiState;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.util.ReflectionHelpers;

import java.util.Arrays;

/** The former Cinema tile is now a host-only action with no spatial side effects. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, shadows = ShadowMoonBridge.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class XrStreamPresenterCinemaEnvironmentTest {
    private ActivityController<Activity> activity;
    private XrStreamPresenter presenter;

    @Before public void setUp() {
        ShadowMoonBridge.reset();
        activity = Robolectric.buildActivity(Activity.class);
        activity.get().setTheme(R.style.AppTheme);
        activity.setup();
        presenter = new XrStreamPresenter(activity.get(),
                PreferenceConfiguration.readPreferences(activity.get()), ignored -> {}, ignored -> {});
        ReflectionHelpers.setField(presenter, "streamPresentationReady", true);
        ReflectionHelpers.setField(presenter, "sessionControlsEnabled", true);
        ReflectionHelpers.setField(presenter, "hostControlExtensionsSupported", true);
        ReflectionHelpers.setField(presenter, "currentPresenterMode", PresentationMode.HOST_SBS_AI);
        presenter.setFocusSupported(true, true);
        report(1);
    }

    private void report(int state) {
        ShadowMoonBridge.reportFocus(state);
        ReflectionHelpers.callInstanceMethod(presenter, "syncFocus");
    }

    @After public void tearDown() {
        presenter.onDestroy();
        activity.pause().stop().destroy();
    }

    private boolean enabled() {
        return ReflectionHelpers.getField(presenter, "focusEnabled");
    }

    private void tap() {
        ReflectionHelpers.callInstanceMethod(presenter, "onFocusTapped");
    }

    @Test public void twoTapsSendOnThenOffWithoutMovingVideoOrOpeningAPane() {
        SurfaceEntity surface = mock(SurfaceEntity.class);
        ReflectionHelpers.setField(presenter, "surfaceEntity", surface);
        XrControlUiState ui = ReflectionHelpers.getField(presenter, "controlUiState");
        tap();
        assertFalse(enabled());
        report(2);
        assertTrue(enabled());
        tap();
        report(1);
        assertFalse(enabled());
        assertEquals(Arrays.asList(1, 0), ShadowMoonBridge.focusRequests);
        assertEquals(XrControlUiState.Surface.NONE, ui.getVisibleSurface());
        verifyNoInteractions(surface);
        ReflectionHelpers.setField(presenter, "surfaceEntity", null);
    }

    @Test public void stalePendingAndFailedDrawsNeverSelectTheTile() {
        tap();
        report(3);
        assertFalse(enabled());
        ShadowMoonBridge.focusStatus = (1L << 32) | (1L << 16) | (1 << 8) | 2;
        ReflectionHelpers.callInstanceMethod(presenter, "syncFocus");
        assertFalse(enabled());
        report(0);
        assertFalse(enabled());
        tap();
        assertEquals(Arrays.asList(1, 0), ShadowMoonBridge.focusRequests);
    }

    @Test public void supersededPresentationDoesNotConfirmADraw() {
        tap();
        ReflectionHelpers.setField(presenter, "lastPresentationStateGeneration", 2);
        report(2);
        assertFalse(enabled());
        assertEquals(Arrays.asList(1, 0), ShadowMoonBridge.focusRequests);
    }

    @Test public void unsupportedHostAndDisabledControlsSendNothing() {
        presenter.setFocusSupported(false, false);
        tap();
        presenter.setFocusSupported(true, false);
        ReflectionHelpers.setField(presenter, "sessionControlsEnabled", false);
        tap();
        assertTrue(ShadowMoonBridge.focusRequests.isEmpty());
    }

    @Test public void failedSendDoesNotChangeTheTileAndRouteLossTurnsItOff() {
        ShadowMoonBridge.focusSuccess = false;
        tap();
        assertFalse(enabled());
        ShadowMoonBridge.focusSuccess = true;
        tap();
        assertFalse(enabled());
        report(2);
        assertTrue(enabled());
        ReflectionHelpers.setField(presenter, "currentPresenterMode", PresentationMode.CLIENT_SBS_AI);
        ReflectionHelpers.callInstanceMethod(presenter, "syncFocus");
        assertFalse(enabled());
        assertEquals(Arrays.asList(1, 1, 0), ShadowMoonBridge.focusRequests);
    }
}
