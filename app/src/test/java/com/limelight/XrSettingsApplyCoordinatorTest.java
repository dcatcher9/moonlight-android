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
import com.limelight.ui.xrcontrols.StereoDepth;
import com.limelight.ui.xrcontrols.StereoStrengthModel;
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
            com.limelight.nvstream.jni.MoonBridge.HOST_SBS_DEPTH_SOURCE_HOST_AI;
    private static final int SOURCE_GAME =
            com.limelight.nvstream.jni.MoonBridge.HOST_SBS_DEPTH_SOURCE_GAME;

    /** How far a host goes that goes as far as this app. */
    private static final int HOST_TOTAL = StereoDepth.TOTAL;

    private static StereoDepth depth(int front, int behind) {
        return new StereoDepth(front, behind);
    }

    /** A mocked controller that keeps strengths the way the real one does. */
    private void stubStereoStrengths(StereoDepth hostAi, StereoDepth game, float clientAi) {
        java.util.EnumMap<com.limelight.ui.PresentationMode, StereoDepth> depths =
                new java.util.EnumMap<>(com.limelight.ui.PresentationMode.class);
        depths.put(HOST_AI, hostAi);
        depths.put(GAME, game);
        when(host.controller.getStereoDepth(any())).thenAnswer(
                call -> depths.get(call.<com.limelight.ui.PresentationMode>getArgument(0)));
        when(host.controller.setStereoDepth(any(), any())).thenAnswer(call -> {
            StereoDepth next = call.getArgument(1);
            return !java.util.Objects.equals(next, depths.put(call.getArgument(0), next));
        });
        float[] strength = {clientAi};
        when(host.controller.getStereoStrength()).thenAnswer(call -> strength[0]);
        when(host.controller.setStereoStrength(org.mockito.ArgumentMatchers.anyFloat(),
                org.mockito.ArgumentMatchers.anyFloat())).thenAnswer(call -> {
                    float previous = strength[0];
                    strength[0] = call.getArgument(0);
                    return strength[0] != previous;
                });
        when(host.controller.commitStereoStrength(any())).thenReturn(true);
    }

    private static java.util.List<String> sentTo(int source) {
        return com.limelight.shadows.ShadowMoonBridge.getHostSbsDepthCalls(source);
    }

    private static int sentCount() {
        return com.limelight.shadows.ShadowMoonBridge.getHostSbsDepthCallCount();
    }

    private void advance(long millis) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
    }

    @Test public void connectionStartSendsBothSavedHostValuesEachUnderItsOwnSource() {
        stubStereoStrengths(depth(63, 17), null, 2.5f);

        coordinator.onConnectionStarted(HOST_TOTAL);

        assertEquals(java.util.Collections.singletonList("63/17"), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Collections.singletonList("50/0"), sentTo(SOURCE_GAME));
        assertEquals(2, sentCount());
        assertEquals(HOST_TOTAL, coordinator.hostDepthTotal());
        // The Client AI 3D value never goes to the host.
        assertTrue(host.clientStrengths.isEmpty());
    }

    @Test public void aWiderScreenSendsWhatItAllowsAndLeavesTheSavedValue() {
        stubStereoStrengths(depth(40, 17), null, 2.5f);
        coordinator.controlActionListener().onScreenWidthChanged(356);
        coordinator.onConnectionStarted(HOST_TOTAL);
        advance(1_000L);

        coordinator.controlActionListener().onScreenWidthChanged(712);

        assertEquals(java.util.Arrays.asList("40/17", "40/8"), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Arrays.asList("50/0", "25/0"), sentTo(SOURCE_GAME));
        advance(1_000L);
        coordinator.controlActionListener().onScreenWidthChanged(356);
        assertEquals(java.util.Arrays.asList("40/17", "40/8", "40/17"), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Arrays.asList("50/0", "25/0", "50/0"), sentTo(SOURCE_GAME));
        advance(5_000L);
        verify(host.controller, never()).commitStereoStrength(any());
    }

    @Test public void depthForNewGeometryPrecedesTheRequestAndDoesNotChangeTheOtherMode() {
        stubStereoStrengths(depth(40, 17), null, 2.5f);
        XrStreamPresenter.ControlActionListener listener = coordinator.controlActionListener();
        coordinator.onConnectionStarted(HOST_TOTAL);
        // A pending drag would normally wait for the 22 ms coalescing interval.
        listener.onStereoDepthSelected(HOST_AI, depth(41, 17));
        assertTrue(listener.onPendingDepthWidth(HOST_AI, 474));
        assertEquals(java.util.Arrays.asList("40/17", "41/13"), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Collections.singletonList("50/0"), sentTo(SOURCE_GAME));
        advance(50);
        listener.onScreenWidthChanged(474);
        listener.onPendingDepthWidth(HOST_AI, 0);
        advance(50);
        assertEquals(2, sentTo(SOURCE_HOST_AI).size());
        assertEquals(depth(41, 17), host.controller.getStereoDepth(HOST_AI));
        assertEquals(java.util.Arrays.asList("50/0", "38/0"), sentTo(SOURCE_GAME));
    }

    @Test public void abandonDepthForARefusedModeRestoresTheActualScreenImmediately() {
        stubStereoStrengths(null, depth(40, 17), 2.5f);
        XrStreamPresenter.ControlActionListener listener = coordinator.controlActionListener();
        coordinator.onConnectionStarted(HOST_TOTAL);
        assertTrue(listener.onPendingDepthWidth(GAME, 474));
        assertTrue(listener.onPendingDepthWidth(GAME, 0));
        assertEquals(java.util.Arrays.asList("40/17", "40/13", "40/17"), sentTo(SOURCE_GAME));
        com.limelight.shadows.ShadowMoonBridge.setHostSbsDepthResult(0);
        assertFalse(listener.onPendingDepthWidth(GAME, 474));
        listener.onPendingDepthWidth(GAME, 0);
        advance(50);
        assertEquals(4, sentTo(SOURCE_GAME).size());
        assertEquals(depth(40, 17), host.controller.getStereoDepth(GAME));
    }

    @Test public void wideningTheQuadDuringASwitchTightensThePendingLimit() {
        stubStereoStrengths(depth(40, 17), null, 2.5f);
        XrStreamPresenter.ControlActionListener listener = coordinator.controlActionListener();
        coordinator.onConnectionStarted(HOST_TOTAL);
        assertTrue(listener.onPendingDepthWidth(HOST_AI, 474));
        listener.onScreenWidthChanged(533);
        advance(50);
        assertEquals(java.util.Arrays.asList("40/17", "40/13", "40/11"), sentTo(SOURCE_HOST_AI));
        listener.onScreenWidthChanged(356);
        advance(50);
        assertEquals(3, sentTo(SOURCE_HOST_AI).size());
        assertTrue(listener.onPendingDepthWidth(HOST_AI, 0));
        assertEquals(java.util.Arrays.asList("40/17", "40/13", "40/11", "40/17"), sentTo(SOURCE_HOST_AI));
    }

    @Test public void anUnsupportedHostNeverReceivesADepth() {
        stubStereoStrengths(null, null, 2.5f);

        coordinator.onConnectionStarted(StereoStrengthModel.HOST_TAKES_NONE);
        assertTrue(coordinator.controlActionListener().onStereoDepthSelected(HOST_AI, depth(42, 0)));
        assertTrue(coordinator.controlActionListener().onStereoDepthSelected(GAME, depth(42, 0)));
        coordinator.controlActionListener().onScreenWidthChanged(712);
        coordinator.controlActionListener().onPresentationModeCommitted(HOST_AI);
        coordinator.controlActionListener().onPresentationModeCommitted(GAME);
        advance(5_000L);

        assertEquals(0, sentCount());
        assertEquals(StereoStrengthModel.HOST_TAKES_NONE, coordinator.hostDepthTotal());
        // The values are still kept and saved, for a host that supports them later.
        verify(host.controller).commitStereoStrength(HOST_AI);
        verify(host.controller).commitStereoStrength(GAME);
    }

    @Test public void movingOneControlSendsOnlyItsSourceAndCoalescesTheDrag() {
        stubStereoStrengths(null, null, 1.75f);
        coordinator.onConnectionStarted(HOST_TOTAL);
        advance(1_000L);

        for (int front = 51; front <= 60; front++) {
            assertTrue(coordinator.controlActionListener().onStereoDepthSelected(GAME, depth(front, 0)));
        }
        // The first step went out at once; the rest wait for one message.
        assertEquals(java.util.Arrays.asList("50/0", "51/0"), sentTo(SOURCE_GAME));

        advance(com.limelight.ui.xrcontrols.StereoDepthSender.MIN_SEND_INTERVAL_MS);

        assertEquals(java.util.Arrays.asList("50/0", "51/0", "60/0"), sentTo(SOURCE_GAME));
        assertEquals(java.util.Collections.singletonList("50/0"), sentTo(SOURCE_HOST_AI));
        advance(5_000L);
        assertEquals(4, sentCount());
        // Back to the default, which is no number of its own.
        assertTrue(coordinator.controlActionListener().onStereoDepthSelected(GAME, null));
        assertEquals("50/0", sentTo(SOURCE_GAME).get(3));
    }

    @Test public void enteringAModeResendsOnlyAValueTheHostDoesNotHold() {
        stubStereoStrengths(depth(40, 0), depth(30, 0), 1.75f);
        com.limelight.shadows.ShadowMoonBridge.setHostSbsDepthResult(0);
        coordinator.onConnectionStarted(HOST_TOTAL);
        assertEquals(2, sentCount());

        // Both first sends failed and nothing retries them on a timer.
        advance(1_000L);
        assertEquals(2, sentCount());
        // Entering Host AI 3D repairs its value and no other.
        com.limelight.shadows.ShadowMoonBridge.setHostSbsDepthResult(1);
        coordinator.controlActionListener().onPresentationModeCommitted(HOST_AI);
        assertEquals(java.util.Arrays.asList("40/0", "40/0"), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Collections.singletonList("30/0"), sentTo(SOURCE_GAME));

        // Held now: entering again, or entering a mode without a host depth, sends nothing.
        coordinator.controlActionListener().onPresentationModeCommitted(HOST_AI);
        coordinator.controlActionListener().onPresentationModeCommitted(CLIENT_AI);
        coordinator.controlActionListener().onPresentationModeCommitted(
                com.limelight.ui.PresentationMode.MOVIE_3D);
        assertEquals(3, sentCount());

        coordinator.controlActionListener().onPresentationModeCommitted(GAME);
        assertEquals(java.util.Arrays.asList("30/0", "30/0"), sentTo(SOURCE_GAME));
        assertEquals(4, sentCount());
    }

    @Test public void modeEntrySendsTheDepthEvenWhileASettingsTransactionIsPending() {
        stubStereoStrengths(null, null, 1.75f);
        com.limelight.shadows.ShadowMoonBridge.setHostSbsDepthResult(0);
        coordinator.onConnectionStarted(HOST_TOTAL);
        advance(1_000L);
        com.limelight.shadows.ShadowMoonBridge.setHostSbsDepthResult(1);
        coordinator.liveQualityPending = true;

        coordinator.controlActionListener().onPresentationModeCommitted(HOST_AI);

        assertEquals(java.util.Arrays.asList("50/0", "50/0"), sentTo(SOURCE_HOST_AI));
        verify(host.controller, never()).selectPresentationMode(any());
    }

    @Test public void clientStrengthGoesToTheRendererAtOnceAndNeverToTheHost() {
        stubStereoStrengths(null, null, 1.75f);
        coordinator.onConnectionStarted(HOST_TOTAL);
        int afterStart = sentCount();

        assertTrue(coordinator.controlActionListener().onClientStereoStrengthSelected(2.0f, 0f));
        assertTrue(coordinator.controlActionListener().onClientStereoStrengthSelected(2.05f, 0f));

        assertEquals(java.util.Arrays.asList(2.0f, 2.05f), host.clientStrengths);
        assertEquals(afterStart, sentCount());
        advance(5_000L);
        verify(host.controller).commitStereoStrength(CLIENT_AI);
    }

    @Test public void clientStrengthWorksWithoutAnyConnectionCapability() {
        stubStereoStrengths(null, null, 1.75f);

        assertTrue(coordinator.controlActionListener().onClientStereoStrengthSelected(2.3f, 0f));

        assertEquals(java.util.Collections.singletonList(2.3f), host.clientStrengths);
        assertEquals(0, sentCount());
    }

    @Test public void anUnchangedOrInvalidSelectionDoesNothing() {
        stubStereoStrengths(depth(40, 0), null, 1.75f);
        coordinator.onConnectionStarted(HOST_TOTAL);
        int afterStart = sentCount();

        assertTrue(coordinator.controlActionListener().onStereoDepthSelected(HOST_AI, depth(40, 0)));
        assertTrue(coordinator.controlActionListener().onStereoDepthSelected(GAME, null));
        assertFalse(coordinator.controlActionListener().onStereoDepthSelected(CLIENT_AI, depth(40, 0)));
        assertFalse(coordinator.controlActionListener().onStereoDepthSelected(
                com.limelight.ui.PresentationMode.MOVIE_3D, depth(40, 0)));
        assertTrue(coordinator.controlActionListener().onClientStereoStrengthSelected(1.75f, 0f));
        assertFalse(coordinator.controlActionListener().onClientStereoStrengthSelected(Float.NaN, 0f));
        assertFalse(coordinator.controlActionListener().onClientStereoStrengthSelected(2f, Float.NaN));
        advance(5_000L);

        assertEquals(afterStart, sentCount());
        assertTrue(host.clientStrengths.isEmpty());
        verify(host.controller, never()).commitStereoStrength(any());
    }

    @Test public void strengthIsSavedOnceAfterTheControlRestsAndNeverStagesAReconnect() {
        stubStereoStrengths(null, null, 1.75f);
        coordinator.onConnectionStarted(HOST_TOTAL);

        coordinator.controlActionListener().onStereoDepthSelected(HOST_AI, depth(51, 0));
        advance(XrSettingsApplyCoordinator.STEREO_STRENGTH_SAVE_DELAY_MS - 1);
        coordinator.controlActionListener().onStereoDepthSelected(HOST_AI, depth(52, 0));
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
        stubStereoStrengths(null, null, 1.75f);
        coordinator.onConnectionStarted(HOST_TOTAL);
        coordinator.controlActionListener().onStereoDepthSelected(GAME, depth(51, 0));
        coordinator.controlActionListener().onStereoDepthSelected(GAME, depth(52, 0));
        int beforeStop = sentCount();

        coordinator.onConnectionStopping();

        verify(host.controller).commitStereoStrength(GAME);
        // Unknown again, so a reconnect does not call a capable host incapable.
        assertEquals(StereoStrengthModel.HOST_UNKNOWN, coordinator.hostDepthTotal());
        coordinator.controlActionListener().onStereoDepthSelected(GAME, depth(53, 0));
        coordinator.controlActionListener().onPresentationModeCommitted(GAME);
        advance(5_000L);
        assertEquals(beforeStop, sentCount());
    }

    @Test public void anOlderHostLimitsWhatIsSentToItAndNeverWhatIsSaved() {
        stubStereoStrengths(depth(120, 0), depth(81, 0), 1.75f);
        for (int hostTotal : new int[] {80, HOST_TOTAL, 80}) {
            coordinator.onConnectionStarted(hostTotal);
            // Neither a wider screen nor a change of geometry goes beyond the host either.
            coordinator.controlActionListener().onScreenWidthChanged(712);
            assertTrue(coordinator.controlActionListener().onPendingDepthWidth(GAME, 474));
            assertTrue(coordinator.controlActionListener().onPendingDepthWidth(GAME, 0));
            coordinator.controlActionListener().onPresentationModeCommitted(HOST_AI);
            advance(5_000L);
            coordinator.onConnectionStopping();
        }

        assertEquals(java.util.Arrays.asList("80/0", "120/0", "80/0"), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Arrays.asList("80/0", "81/0", "80/0"), sentTo(SOURCE_GAME));
        assertEquals(depth(120, 0), host.controller.getStereoDepth(HOST_AI));
        assertEquals(depth(81, 0), host.controller.getStereoDepth(GAME));
        verify(host.controller, never()).setStereoDepth(any(), any());
        verify(host.controller, never()).commitStereoStrength(any());
    }

    @Test public void aNewConnectionSendsBothValuesAgain() {
        stubStereoStrengths(depth(40, 0), depth(30, 0), 1.75f);
        coordinator.onConnectionStarted(HOST_TOTAL);
        coordinator.onConnectionStopping();

        coordinator.onConnectionStarted(HOST_TOTAL);

        assertEquals(java.util.Arrays.asList("40/0", "40/0"), sentTo(SOURCE_HOST_AI));
        assertEquals(java.util.Arrays.asList("30/0", "30/0"), sentTo(SOURCE_GAME));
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
