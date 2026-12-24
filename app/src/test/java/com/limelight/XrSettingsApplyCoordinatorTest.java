package com.limelight;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.os.Handler;
import android.os.Looper;

import com.limelight.preferences.XrSessionSettingsController;
import com.limelight.ui.XrStreamPresenter;
import com.limelight.ui.xrcontrols.StreamGammaState;
import com.limelight.ui.xrcontrols.StreamQualityTuple;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.util.ReflectionHelpers;

import java.time.Duration;

@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 35, shadows = com.limelight.shadows.ShadowMoonBridge.class)
public final class XrSettingsApplyCoordinatorTest {
    private static final class FakeHost implements XrSettingsApplyCoordinator.Host {
        XrSessionSettingsController controller;
        XrStreamPresenter presenter;
        boolean canAutoRestart = true;
        int staleMessages;
        int reconnects;
        int refreshes;

        @Override public boolean isConnected() { return true; }
        @Override public boolean isConnectionUiActive() { return true; }
        @Override public XrSessionSettingsController settingsController() { return controller; }
        @Override public XrStreamPresenter presenterOrNull() { return presenter; }
        @Override public boolean canAutoRestartPendingSettings() { return canAutoRestart; }
        @Override public void showStaleSettingsMessage() { staleMessages++; }
        @Override public void scheduleSessionReconnect() { reconnects++; }
        @Override public void refreshSettingsModels() { refreshes++; }
        boolean reconnectScheduled;
        int refusalReconnects;
        java.util.List<Boolean> mandatoryReconnects = new java.util.ArrayList<>();
        java.util.List<com.limelight.ui.PresentationMode> persistedModes =
                new java.util.ArrayList<>();
        int disconnects;
        @Override public boolean isReconnectScheduled() { return reconnectScheduled; }
        @Override public void scheduleReconnectForLiveVideoModeRefusal() { refusalReconnects++; }
        @Override public void scheduleMandatoryReconnect(boolean commit) {
            mandatoryReconnects.add(commit);
        }
        @Override public void persistLastSuccessfulMode(com.limelight.ui.PresentationMode mode) {
            persistedModes.add(mode);
        }
        @Override public void disconnectFromControls() { disconnects++; }
        java.util.List<Float> clientStrengths = new java.util.ArrayList<>();
        @Override public void applyClientStereoStrength(float strength, float zero) {
            clientStrengths.add(strength);
        }
    }

    private static final com.limelight.ui.PresentationMode HOST_AI =
            com.limelight.ui.PresentationMode.HOST_SBS_AI;
    private static final com.limelight.ui.PresentationMode GAME =
            com.limelight.ui.PresentationMode.GAME_3D;
    private static final com.limelight.ui.PresentationMode CLIENT_AI =
            com.limelight.ui.PresentationMode.CLIENT_SBS_AI;
    private static final int SOURCE_HOST_AI =
            com.limelight.nvstream.jni.MoonBridge.HOST_SBS_STRENGTH_SOURCE_HOST_AI;
    private static final int SOURCE_GAME =
            com.limelight.nvstream.jni.MoonBridge.HOST_SBS_STRENGTH_SOURCE_GAME;

    /** A mocked controller that keeps strengths the way the real one does. */
    private void stubStereoStrengths(float hostAi, float game, float clientAi) {
        java.util.EnumMap<com.limelight.ui.PresentationMode, Float> strengths =
                new java.util.EnumMap<>(com.limelight.ui.PresentationMode.class);
        strengths.put(HOST_AI, hostAi);
        strengths.put(GAME, game);
        strengths.put(CLIENT_AI, clientAi);
        when(host.controller.getStereoStrength(any())).thenAnswer(
                call -> strengths.get(call.<com.limelight.ui.PresentationMode>getArgument(0)));
        when(host.controller.getVolume(any())).thenReturn(100);
        when(host.controller.setStereoControls(any(), org.mockito.ArgumentMatchers.anyFloat(),
                org.mockito.ArgumentMatchers.anyFloat(), org.mockito.ArgumentMatchers.anyInt()))
                .thenAnswer(call -> {
                    Float next = call.getArgument(1);
                    return !next.equals(strengths.put(call.getArgument(0), next));
                });
        when(host.controller.commitStereoStrength(any())).thenReturn(true);
    }

    private static java.util.List<Float> sentTo(int source) {
        return com.limelight.shadows.ShadowMoonBridge.getHostSbsStrengthCalls(source);
    }

    private static int sentCount() {
        return com.limelight.shadows.ShadowMoonBridge.getHostSbsStrengthCallCount();
    }

    private void advance(long millis) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }

    @Test public void connectionStartSendsBothSavedHostValuesEachUnderItsOwnSource() {
        stubStereoStrengths(2.0f, 1.6f, 2.5f);

        coordinator.onConnectionStarted(true);

        assertEquals(java.util.Collections.singletonList(2.0f), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Collections.singletonList(1.6f), sentTo(SOURCE_GAME));
        assertEquals(2, sentCount());
        assertEquals(com.limelight.ui.xrcontrols.StereoStrengthModel.HostSupport.SUPPORTED,
                coordinator.hostSbsStrengthSupport());
        // The Client AI 3D value never goes to the host.
        assertTrue(host.clientStrengths.isEmpty());
    }

    @Test public void volumeNegotiationSendsEachSavedTriplet() {
        stubStereoStrengths(2f, 1.6f, 2.5f);
        when(host.controller.getVolume(GAME)).thenReturn(175);
        coordinator.onConnectionStarted(true, true, true);
        assertEquals(2, sentCount());
        assertEquals(175, com.limelight.shadows.ShadowMoonBridge.lastVolume());
        assertTrue(coordinator.controlActionListener().onStereoControlsSelected(HOST_AI, 3.2f, 0f, 195));
        advance(33);
        assertEquals(195, com.limelight.shadows.ShadowMoonBridge.lastVolume());
        assertFalse(coordinator.controlActionListener().onStereoControlsSelected(HOST_AI, 2f, 0f, 351));
    }

    @Test public void padNegotiationSendsPositionAndStrengthTogether() {
        stubStereoStrengths(2.0f, 1.6f, 2.5f);
        when(host.controller.getZeroAdjustment(GAME)).thenReturn(-.12f);
        coordinator.onConnectionStarted(true, true);
        assertEquals(com.limelight.ui.xrcontrols.StereoStrengthModel.HostSupport.DEPTH_PAD,
                coordinator.hostSbsStrengthSupport());
        assertEquals(2, sentCount());
        when(host.controller.getZeroAdjustment(HOST_AI)).thenReturn(.17f);
        assertTrue(coordinator.controlActionListener().onStereoPadSelected(HOST_AI, 3.2f, .17f));
        advance(33);
        assertEquals(java.util.Arrays.asList(2.0f, 3.2f), sentTo(SOURCE_HOST_AI));
        assertEquals(17, com.limelight.shadows.ShadowMoonBridge.lastZeroStep());
    }

    @Test public void anUnsupportedHostNeverReceivesAStrength() {
        stubStereoStrengths(2.0f, 1.6f, 2.5f);

        coordinator.onConnectionStarted(false);
        assertTrue(coordinator.controlActionListener().onStereoStrengthSelected(HOST_AI, 2.2f));
        assertTrue(coordinator.controlActionListener().onStereoStrengthSelected(GAME, 2.2f));
        coordinator.controlActionListener().onPresentationModeCommitted(HOST_AI);
        coordinator.controlActionListener().onPresentationModeCommitted(GAME);
        advance(5_000L);

        assertEquals(0, sentCount());
        assertEquals(com.limelight.ui.xrcontrols.StereoStrengthModel.HostSupport.UNSUPPORTED,
                coordinator.hostSbsStrengthSupport());
        // The values are still kept and saved, for a host that supports them later.
        verify(host.controller).commitStereoStrength(HOST_AI);
        verify(host.controller).commitStereoStrength(GAME);
    }

    @Test public void movingOneSliderSendsOnlyItsSourceAndCoalescesTheDrag() {
        stubStereoStrengths(1.75f, 1.75f, 1.75f);
        coordinator.onConnectionStarted(true);
        advance(1_000L);

        for (int hundredths = 180; hundredths <= 220; hundredths += 5) {
            assertTrue(coordinator.controlActionListener()
                    .onStereoStrengthSelected(GAME, hundredths / 100.0f));
        }
        // The first step went out at once; the rest wait for one message.
        assertEquals(java.util.Arrays.asList(1.75f, 1.80f), sentTo(SOURCE_GAME));

        advance(com.limelight.ui.xrcontrols.HostSbsStrengthSender.MIN_SEND_INTERVAL_MS);

        assertEquals(java.util.Arrays.asList(1.75f, 1.80f, 2.20f), sentTo(SOURCE_GAME));
        assertEquals(java.util.Collections.singletonList(1.75f), sentTo(SOURCE_HOST_AI));
        advance(5_000L);
        assertEquals(4, sentCount());
    }

    @Test public void enteringAModeResendsOnlyAValueTheHostDoesNotHold() {
        stubStereoStrengths(2.0f, 1.6f, 1.75f);
        com.limelight.shadows.ShadowMoonBridge.setHostSbsStrengthResult(0);
        coordinator.onConnectionStarted(true);
        assertEquals(2, sentCount());

        // Both first sends failed and nothing retries them on a timer.
        advance(1_000L);
        assertEquals(2, sentCount());
        // Entering Host AI 3D repairs its value and no other.
        com.limelight.shadows.ShadowMoonBridge.setHostSbsStrengthResult(1);
        coordinator.controlActionListener().onPresentationModeCommitted(HOST_AI);
        assertEquals(java.util.Arrays.asList(2.0f, 2.0f), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Collections.singletonList(1.6f), sentTo(SOURCE_GAME));

        // Held now: entering again, or entering a mode without a host strength, sends nothing.
        coordinator.controlActionListener().onPresentationModeCommitted(HOST_AI);
        coordinator.controlActionListener().onPresentationModeCommitted(CLIENT_AI);
        coordinator.controlActionListener().onPresentationModeCommitted(
                com.limelight.ui.PresentationMode.MOVIE_3D);
        assertEquals(3, sentCount());

        coordinator.controlActionListener().onPresentationModeCommitted(GAME);
        assertEquals(java.util.Arrays.asList(1.6f, 1.6f), sentTo(SOURCE_GAME));
        assertEquals(4, sentCount());
    }

    @Test public void modeEntrySendsTheStrengthEvenWhileASettingsTransactionIsPending() {
        stubStereoStrengths(2.0f, 1.6f, 1.75f);
        com.limelight.shadows.ShadowMoonBridge.setHostSbsStrengthResult(0);
        coordinator.onConnectionStarted(true);
        advance(1_000L);
        com.limelight.shadows.ShadowMoonBridge.setHostSbsStrengthResult(1);
        coordinator.liveQualityPending = true;

        coordinator.controlActionListener().onPresentationModeCommitted(HOST_AI);

        assertEquals(java.util.Arrays.asList(2.0f, 2.0f), sentTo(SOURCE_HOST_AI));
        verify(host.controller, never()).selectPresentationMode(any());
    }

    @Test public void clientStrengthGoesToTheRendererAtOnceAndNeverToTheHost() {
        stubStereoStrengths(1.75f, 1.75f, 1.75f);
        coordinator.onConnectionStarted(true);
        int afterStart = sentCount();

        assertTrue(coordinator.controlActionListener().onStereoStrengthSelected(CLIENT_AI, 2.0f));
        assertTrue(coordinator.controlActionListener().onStereoStrengthSelected(CLIENT_AI, 2.05f));

        assertEquals(java.util.Arrays.asList(2.0f, 2.05f), host.clientStrengths);
        assertEquals(afterStart, sentCount());
    }

    @Test public void clientStrengthWorksWithoutAnyConnectionCapability() {
        stubStereoStrengths(1.75f, 1.75f, 1.75f);

        assertTrue(coordinator.controlActionListener().onStereoStrengthSelected(CLIENT_AI, 2.3f));

        assertEquals(java.util.Collections.singletonList(2.3f), host.clientStrengths);
        assertEquals(0, sentCount());
    }

    @Test public void anUnchangedOrInvalidSelectionDoesNothing() {
        stubStereoStrengths(1.75f, 1.75f, 1.75f);
        coordinator.onConnectionStarted(true);
        int afterStart = sentCount();

        assertTrue(coordinator.controlActionListener().onStereoStrengthSelected(HOST_AI, 1.75f));
        assertFalse(coordinator.controlActionListener().onStereoStrengthSelected(
                HOST_AI, Float.NaN));
        assertFalse(coordinator.controlActionListener().onStereoStrengthSelected(
                com.limelight.ui.PresentationMode.MOVIE_3D, 2.0f));
        assertFalse(coordinator.controlActionListener().onStereoStrengthSelected(
                com.limelight.ui.PresentationMode.NORMAL, 2.0f));
        advance(5_000L);

        assertEquals(afterStart, sentCount());
        assertTrue(host.clientStrengths.isEmpty());
        verify(host.controller, never()).commitStereoStrength(any());
    }

    @Test public void strengthIsSavedOnceAfterTheSliderRestsAndNeverStagesAReconnect() {
        stubStereoStrengths(1.75f, 1.75f, 1.75f);
        coordinator.onConnectionStarted(true);

        coordinator.controlActionListener().onStereoStrengthSelected(HOST_AI, 1.9f);
        advance(XrSettingsApplyCoordinator.STEREO_STRENGTH_SAVE_DELAY_MS - 1);
        coordinator.controlActionListener().onStereoStrengthSelected(HOST_AI, 2.0f);
        advance(XrSettingsApplyCoordinator.STEREO_STRENGTH_SAVE_DELAY_MS - 1);
        verify(host.controller, never()).commitStereoStrength(any());

        advance(1);

        verify(host.controller).commitStereoStrength(HOST_AI);
        verify(host.controller, never()).commitStereoStrength(GAME);
        verify(host.controller, never()).commitPending();
        assertEquals(0, host.reconnects);
        assertFalse(coordinator.autoApplyQueued);
    }

    @Test public void stoppingTheConnectionSavesAMovedStrengthAndStopsEverySend() {
        stubStereoStrengths(1.75f, 1.75f, 1.75f);
        coordinator.onConnectionStarted(true);
        coordinator.controlActionListener().onStereoStrengthSelected(GAME, 1.9f);
        coordinator.controlActionListener().onStereoStrengthSelected(GAME, 2.0f);
        int beforeStop = sentCount();

        coordinator.onConnectionStopping();

        verify(host.controller).commitStereoStrength(GAME);
        // Unknown again, so a reconnect does not call a capable host incapable.
        assertEquals(com.limelight.ui.xrcontrols.StereoStrengthModel.HostSupport.UNKNOWN,
                coordinator.hostSbsStrengthSupport());
        coordinator.controlActionListener().onStereoStrengthSelected(GAME, 2.1f);
        coordinator.controlActionListener().onPresentationModeCommitted(GAME);
        advance(5_000L);
        assertEquals(beforeStop, sentCount());
    }

    @Test public void aNewConnectionSendsBothValuesAgain() {
        stubStereoStrengths(2.0f, 1.6f, 1.75f);
        coordinator.onConnectionStarted(true);
        coordinator.onConnectionStopping();

        coordinator.onConnectionStarted(true);

        assertEquals(java.util.Arrays.asList(2.0f, 2.0f), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Arrays.asList(1.6f, 1.6f), sentTo(SOURCE_GAME));
    }

    private FakeHost host;
    private XrSettingsApplyCoordinator coordinator;

    @Before public void setUp() {
        com.limelight.shadows.ShadowMoonBridge.reset();
        host = new FakeHost();
        host.controller = mock(XrSessionSettingsController.class);
        when(host.controller.getStreamGammaState()).thenReturn(
                new StreamGammaState(com.limelight.nvstream.StreamGamma.WINDOWS_DEFAULT));
        when(host.controller.commitPending()).thenReturn(true);
        host.presenter = mock(XrStreamPresenter.class);
        when(host.presenter.applyLiveStreamQuality(any())).thenReturn(true);
        coordinator = new XrSettingsApplyCoordinator(host, new Handler(Looper.getMainLooper()));
    }

    @Test public void refusedRestartDoesNotForceALaterLiveEditToReconnect() {
        // A mode that needs a reconnect, refused because this Activity no longer owns the resume.
        host.canAutoRestart = false;
        coordinator.forcedReconnect = true;
        coordinator.scheduleAutoApply(false);
        debounce();
        assertEquals(1, host.staleMessages);
        assertFalse(coordinator.forcedReconnect);

        // Ownership returns; a live-applicable quality edit must stay live.
        host.canAutoRestart = true;
        when(host.controller.hasPendingChanges()).thenReturn(true);
        when(host.controller.selectedModeHasLiveApplicableChange()).thenReturn(true);
        when(host.controller.getSelectedModePendingQuality())
                .thenReturn(new StreamQualityTuple("1920x1080", "60", 80000));
        coordinator.scheduleAutoApply(false);
        debounce();

        assertEquals(0, host.reconnects);
        verify(host.presenter).applyLiveStreamQuality(
                new StreamQualityTuple("1920x1080", "60", 80000));
    }

    @Test public void failedLiveQualityLeavesNoQueuedStep() {
        coordinator.scheduleAutoApply(true);
        coordinator.liveQualityPending = true;

        coordinator.onLiveStreamQualityFailed();

        assertFalse(coordinator.liveQualityPending);
        assertFalse(coordinator.autoApplyQueued);
        assertFalse((Boolean) ReflectionHelpers.getField(coordinator, "gammaChangeQueued"));
        debounce();
        verify(host.presenter, never()).applyLiveStreamQuality(any());
    }

    @Test public void liveCommittedModeWithoutPendingEditsIsPersisted() {
        coordinator.forcedReconnect = true;

        coordinator.controlActionListener().onPresentationModeCommitted(
                com.limelight.ui.PresentationMode.MOVIE_3D);

        verify(host.controller).selectPresentationMode(com.limelight.ui.PresentationMode.MOVIE_3D);
        assertFalse(coordinator.forcedReconnect);
        assertEquals(java.util.Collections.singletonList(
                com.limelight.ui.PresentationMode.MOVIE_3D), host.persistedModes);
    }

    @Test public void modeThatNeedsAReconnectForcesItThroughTheDebounce() {
        when(host.controller.hasPendingChanges()).thenReturn(false);

        coordinator.controlActionListener().onPresentationModeNeedsReconnect(
                com.limelight.ui.PresentationMode.HOST_SBS_AI);
        assertTrue(coordinator.forcedReconnect);
        debounce();

        verify(host.controller).commitPending();
        assertEquals(1, host.reconnects);
        assertFalse(coordinator.forcedReconnect);
    }

    @Test public void gesturesAreRefusedWhileAReconnectIsScheduled() {
        host.reconnectScheduled = true;

        assertFalse(coordinator.controlActionListener().onSharedSettingSelected(
                com.limelight.ui.xrcontrols.SessionSettingsModel.Key.HDR, "true", null));
        coordinator.controlActionListener().onPresentationModeNeedsReconnect(
                com.limelight.ui.PresentationMode.HOST_SBS_AI);

        verify(host.controller, never()).selectSharedSetting(any(), any());
        assertFalse(coordinator.forcedReconnect);
    }

    @Test public void hostRequestsAreRoutedToTheHost() {
        coordinator.controlActionListener().onLiveStreamQualityNeedsReconnect();
        coordinator.controlActionListener().onLiveStreamQualityResyncRequired(true);
        assertTrue(coordinator.controlActionListener().onDisconnectRequested());

        assertEquals(1, host.refusalReconnects);
        assertEquals(java.util.Collections.singletonList(true), host.mandatoryReconnects);
        assertEquals(1, host.disconnects);
    }

    private void debounce() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350));
    }
}
