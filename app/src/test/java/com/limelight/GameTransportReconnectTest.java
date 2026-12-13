package com.limelight;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import androidx.test.core.app.ApplicationProvider;
import androidx.appcompat.app.AppCompatActivity;

import com.limelight.binding.input.ControllerHandler;
import com.limelight.binding.video.MediaCodecDecoderRenderer;
import com.limelight.nvstream.HostSessionLaunchRequest;
import com.limelight.nvstream.NvConnection;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.ui.StreamContainer;
import com.limelight.ui.XrStreamPresenter;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.util.ReflectionHelpers;

import java.time.Duration;

/** Exercise real recovery scheduling with independently held native-stop and surface-release gates. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 35, shadows = {
        com.limelight.shadows.ShadowMoonBridge.class,
        com.limelight.shadows.ShadowGameManager.class,
        GameTransportReconnectTest.ShadowAppCompatStop.class,
        GameTransportReconnectTest.ShadowFragmentPause.class,
})
public final class GameTransportReconnectTest {
    // These tests attach Game without starting its decoder/XR setup. Its real onStop logic runs;
    // only AndroidX's uninitialized base lifecycle is replaced, like the native platform shadows.
    @Implements(AppCompatActivity.class)
    public static final class ShadowAppCompatStop extends ShadowFragmentPause {
        @Implementation protected void onStart() { }
        @Implementation protected void onStop() { }
    }

    @Implements(androidx.fragment.app.FragmentActivity.class)
    public static class ShadowFragmentPause extends org.robolectric.shadows.ShadowActivity {
        @Implementation protected void onPause() { }
        @Implementation protected void onResume() { }
    }

    public static final class TestGame extends Game {
        Runnable nativeStopCompleted;
        int recreationCount;
        boolean interactive = true;
        @Override boolean isDeviceInteractive() { return interactive; }
        @Override public void runAfterConnectionStop(Runnable callback) {
            nativeStopCompleted = callback;
        }
        @Override public void recreate() { recreationCount++; }
    }

    private TestGame game;
    private StreamContainer container;
    private XrStreamPresenter presenter;
    private Runnable surfaceReleased;

    @Before public void setUp() {
        Intent intent = new Intent(ApplicationProvider.getApplicationContext(), TestGame.class)
                .putExtra(Game.EXTRA_LAUNCH_REQUEST,
                        HostSessionLaunchRequest.resume(7, "app-7", true, "exact-token"))
                .putExtra(Game.EXTRA_PC_UUID, "paired-pc")
                .putExtra(Game.EXTRA_SERVER_CERT, new byte[] {1, 2, 3});
        game = Robolectric.buildActivity(TestGame.class, intent).get();
        game.onStart();
        game.onResume();
        ReflectionHelpers.setField(game, "prefConfig", new PreferenceConfiguration());
        ReflectionHelpers.setField(game, "timerHandler", new Handler(Looper.getMainLooper()));
        ReflectionHelpers.setField(game, "controllerHandler", mock(ControllerHandler.class));
        ReflectionHelpers.setField(game, "decoderRenderer", mock(MediaCodecDecoderRenderer.class));
        ReflectionHelpers.setField(game, "tombstonePrefs",
                game.getSharedPreferences("reconnect-test", 0));
        game.conn = mock(NvConnection.class);
        game.connected = true;
        presenter = mock(XrStreamPresenter.class);
        doAnswer(invocation -> {
            Intent reconnect = invocation.getArgument(0);
            reconnect.putExtra("test-live-view", "pose-before-disconnect");
            return null;
        }).when(presenter).captureReconnectViewState(any(Intent.class));
        container = mock(StreamContainer.class);
        when(container.getXrPresenter()).thenReturn(presenter);
        doAnswer(invocation -> {
            surfaceReleased = invocation.getArgument(0);
            return null;
        }).when(container).onDestroy(any(Runnable.class));
        ReflectionHelpers.setField(game, "streamContainer", container);
    }

    @Test public void nativeStopThenBackoffThenSurfaceReleasePrecedeExactResume() {
        game.connectionTerminated(-1);
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(game.connected);
        assertNotNull(game.nativeStopCompleted);
        verify(presenter).onConnectionStopping();
        verify(container, never()).onDestroy(any(Runnable.class));

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5));
        assertEquals(0, game.recreationCount);
        game.nativeStopCompleted.run();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(999));
        assertNull(surfaceReleased);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1));
        assertNotNull(surfaceReleased);
        assertEquals(0, game.recreationCount);
        surfaceReleased.run();
        assertEquals(1, game.recreationCount);
        assertEquals("exact-token", Game.getHostSessionLaunchRequest(game.getIntent()).expectedToken);
        assertEquals(HostSessionLaunchRequest.Kind.RESUME,
                Game.getHostSessionLaunchRequest(game.getIntent()).kind);
        assertEquals(1, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
        assertEquals("pose-before-disconnect", game.getIntent().getStringExtra("test-live-view"));
        assertArrayEquals(new byte[] {1, 2, 3},
                game.getIntent().getByteArrayExtra(Game.EXTRA_SERVER_CERT));
        assertFalse((Boolean) ReflectionHelpers.getField(game, "quitOnStop"));
    }

    @Test public void explicitDisconnectWhileNativeStopPendingCannotRecreate() {
        startRecovery();
        game.disconnect();
        game.nativeStopCompleted.run();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        assertTrue(game.isFinishing());
        assertEquals(0, game.recreationCount);
        assertNull(surfaceReleased);
    }

    @Test public void explicitDisconnectDuringSurfaceReleaseRejectsLateCompletion() {
        startRecovery();
        game.nativeStopCompleted.run();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        assertNotNull(surfaceReleased);
        game.disconnect();
        surfaceReleased.run();
        assertEquals(0, game.recreationCount);
    }

    @Test public void backgroundDuringBackoffCancelsAndFinishesInsteadOfResuming() {
        startRecovery();
        game.nativeStopCompleted.run();
        game.onStop();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        assertTrue(game.isFinishing());
        assertEquals(0, game.recreationCount);
        assertNull(surfaceReleased);
    }

    @Test public void actualRecreationOnStopPreservesReplacement() {
        startRecovery();
        game.nativeStopCompleted.run();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        surfaceReleased.run();
        game.onStop();
        assertFalse(game.isFinishing());
        assertEquals(1, game.recreationCount);
    }

    @Test public void duplicateFailureCallbackDoesNotScheduleSecondAttempt() {
        startRecovery();
        game.connectionTerminated(-1);
        game.stageFailed("Virtual Display", 0, 503);
        shadowOf(Looper.getMainLooper()).idle();
        verify(presenter, times(1)).captureReconnectViewState(any(Intent.class));
    }

    @Test public void freshStartupAndSessionRefusalCannotCreateRecoveryAuthority() {
        game.connected = false;
        ReflectionHelpers.setField(game, "connecting", true);
        assertFalse(schedule(-1, false));
        assertFalse(schedule(503, true));
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 1);
        assertFalse(schedule(0, true));
        assertFalse(schedule(403, true));
        assertEquals("exact-token", Game.getHostSessionLaunchRequest(game.getIntent()).expectedToken);
        verify(presenter, never()).captureReconnectViewState(any(Intent.class));
    }

    @Test public void appScheduledReconnectRetriesARefusedResumeWithTheFirstBackoff() {
        game.connected = false;
        ReflectionHelpers.setField(game, "connecting", true);
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_APP_RECONNECT, true);
        assertFalse(schedule(403, true));
        game.stageFailed("Virtual Display", 0, 503);
        shadowOf(Looper.getMainLooper()).idle();
        game.nativeStopCompleted.run();
        assertNull(surfaceReleased);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        surfaceReleased.run();
        assertEquals(1, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
        assertEquals(1, game.recreationCount);
    }

    @Test public void resume503CarriesBudgetAndUsesSecondBackoff() {
        game.connected = false;
        ReflectionHelpers.setField(game, "connecting", true);
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 1);
        game.stageFailed("Virtual Display", 0, 503);
        shadowOf(Looper.getMainLooper()).idle();
        game.nativeStopCompleted.run();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        assertNull(surfaceReleased);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        surfaceReleased.run();
        assertEquals(2, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
    }

    @Test public void firstFrameNeedsStablePlaybackBeforeRetryBudgetResets() {
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 4);
        ReflectionHelpers.callInstanceMethod(game, "acknowledgeTransportRecoveryFrame");
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9));
        assertEquals(4, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        assertFalse(game.getIntent().hasExtra(TransportReconnectPolicy.EXTRA_ATTEMPT));
    }

    @Test public void oneFrameThenDropPreservesBudgetAndStaleSuccessCannotResetIt() {
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 4);
        ReflectionHelpers.callInstanceMethod(game, "acknowledgeTransportRecoveryFrame");
        startRecovery();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20));
        assertEquals(4, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
        game.nativeStopCompleted.run();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8));
        surfaceReleased.run();
        assertEquals(5, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
    }

    @Test public void settingsRestartOfARecoveredStreamStartsWithoutTheRecoveryBudget() {
        // A recovered stream restarts for a settings change before it reached stable playback.
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 2);
        ReflectionHelpers.callInstanceMethod(game, "scheduleXrSessionReconnect");
        game.nativeStopCompleted.run();
        assertNotNull(surfaceReleased);
        surfaceReleased.run();

        assertEquals(1, game.recreationCount);
        assertFalse(game.getIntent().hasExtra(TransportReconnectPolicy.EXTRA_ATTEMPT));
        assertTrue(game.getIntent().getBooleanExtra(TransportReconnectPolicy.EXTRA_APP_RECONNECT,
                false));
        assertEquals("exact-token", Game.getHostSessionLaunchRequest(game.getIntent()).expectedToken);
    }

    @Test public void networkLossEndsTransportAndHoldsRecoveryUntilNetworkReturns() {
        networkLost();
        assertFalse(game.connected);
        verify(presenter).onConnectionStopping();
        game.nativeStopCompleted.run();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        assertNull(surfaceReleased);
        verify(presenter).showTransientMessage(
                eq(game.getString(R.string.xr_session_network_lost)), anyLong());

        networkAvailable();
        assertNotNull(surfaceReleased);
        surfaceReleased.run();
        assertEquals(1, game.recreationCount);
        assertEquals(1, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
        assertEquals(HostSessionLaunchRequest.Kind.RESUME,
                Game.getHostSessionLaunchRequest(game.getIntent()).kind);
    }

    @Test public void currentNetworkReportWithoutLossLeavesStreamRunning() {
        networkAvailable();
        assertTrue(game.connected);
        assertNull(game.nativeStopCompleted);
    }

    @Test public void networkLossDuringBackoffHoldsUntilNetworkReturns() {
        startRecovery();
        game.nativeStopCompleted.run();
        networkLost();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        assertNull(surfaceReleased);
        networkAvailable();
        assertNotNull(surfaceReleased);
    }

    @Test public void disconnectWhileWaitingForNetworkCannotRecreate() {
        networkLost();
        game.nativeStopCompleted.run();
        game.disconnect();
        networkAvailable();
        assertTrue(game.isFinishing());
        assertNull(surfaceReleased);
        assertEquals(0, game.recreationCount);
    }

    @Test public void sleepStopsBeforeOnStopAndRejectsLateSurfaceAndTransportCallbacks() {
        game.interactive = false;
        game.onPause();
        assertFalse(game.connected);
        assertTrue(game.isFinishing());
        verify(presenter).onConnectionStopping();
        verify(game.conn, timeout(5000)).stop(any());
        game.onStreamSurfaceAvailable();
        game.connectionTerminated(-1);
        game.onStop();
        verify(game.conn, never()).start(any(), any(), any());
        verify(presenter, times(1)).onConnectionStopping();
        verify(presenter, never()).captureReconnectViewState(any());
        assertFalse((Boolean) ReflectionHelpers.getField(game, "quitOnStop"));
    }

    @Test public void pauseWhileInteractiveAndStaleScreenOffDoNotStopPlayback() {
        game.onPause();
        screenEvent(Intent.ACTION_SCREEN_OFF);
        game.onResume();
        assertTrue(game.connected);
        assertFalse(game.isFinishing());
        verify(presenter, never()).onConnectionStopping();
    }

    @Test public void screenOffAfterInteractivePauseStopsBeforeActivityStop() {
        game.onPause();
        assertTrue(game.connected);
        game.interactive = false;
        screenEvent(Intent.ACTION_SCREEN_OFF);
        assertFalse(game.connected);
        assertTrue(game.isFinishing());
        verify(presenter).onConnectionStopping();
    }

    @Test public void quickSleepAndResumeWithoutStopContinuesRecoveryOnlyOnce() {
        startRecovery();
        game.interactive = false;
        game.onPause();
        game.nativeStopCompleted.run();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20));
        assertNull(surfaceReleased);
        game.interactive = true;
        screenEvent(Intent.ACTION_SCREEN_ON);
        assertNull(surfaceReleased);
        game.onResume();
        screenEvent(Intent.ACTION_SCREEN_ON);
        verify(container, times(1)).onDestroy(any(Runnable.class));
        surfaceReleased.run();
        assertEquals(1, game.recreationCount);
        assertEquals(1, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
    }

    @Test public void returnOfNetworkCannotRestartWhileHeadsetIsAsleep() {
        networkLost();
        game.nativeStopCompleted.run();
        game.interactive = false;
        game.onPause();
        networkAvailable();
        assertNull(surfaceReleased);
        // The headset becomes interactive again just before Android delivers the old stop.
        game.interactive = true;
        game.onStop();
        assertFalse(game.isFinishing());
        game.onStart();
        assertNotNull(surfaceReleased);
        surfaceReleased.run();
        assertEquals(1, game.recreationCount);
    }

    @Test public void releaseDuringSleepWaitsForInteractiveWakeWithoutReleasingTwice() {
        startRecovery();
        game.nativeStopCompleted.run();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        game.interactive = false;
        game.onPause();
        surfaceReleased.run();
        game.onStop();
        game.onStart();
        game.onResume();
        assertEquals(0, game.recreationCount);
        game.interactive = true;
        screenEvent(Intent.ACTION_SCREEN_ON);
        assertEquals(1, game.recreationCount);
        verify(container, times(1)).onDestroy(any(Runnable.class));
    }

    @Test public void lateSessionAndFailureCallbacksDoNotReactivateInterruptedAttempt() {
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 1);
        game.getIntent().putExtra(Game.EXTRA_APP_ID, 7);
        game.interactive = false;
        game.onPause();
        assertFalse(game.connected);
        game.hostSessionEstablished("exact-token", true, true);
        game.hostSessionUnavailable(true);
        game.connectionStarted();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(game.isFinishing());
        assertFalse(game.connected);
        verify(presenter, never()).setHostControlExtensionsSupported(anyBoolean());
        assertNull(game.nativeStopCompleted);
        game.interactive = true;
        game.onResume();
        game.nativeStopCompleted.run();
        surfaceReleased.run();
        assertEquals(1, game.recreationCount);
        assertEquals(2, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
    }

    @Test public void expiredAutomaticResumeStopsAndReturnsToLibraryWithoutFreshLaunch() {
        game.connected = false;
        ReflectionHelpers.setField(game, "connecting", true);
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 1);
        game.hostSessionUnavailable(true);
        game.hostSessionUnavailable(false);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(game.isFinishing());
        assertFalse(game.isConnectionUiActive());
        assertEquals(0, game.recreationCount);
        assertFalse((Boolean) ReflectionHelpers.getField(game, "quitOnStop"));
        verify(presenter).onConnectionStopping();
        Intent next = shadowOf(game).getNextStartedActivity();
        assertEquals(AppView.class.getName(), next.getComponent().getClassName());
        assertEquals("paired-pc", next.getStringExtra(AppView.UUID_EXTRA));
        assertNull(shadowOf(game).getNextStartedActivity());
        assertEquals(game.getString(R.string.xr_session_ended),
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
    }

    @Test public void changedSessionOnManualResumeShowsSpecificErrorWithoutRetry() {
        game.connected = false;
        ReflectionHelpers.setField(game, "connecting", true);
        game.hostSessionUnavailable(false);
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(game.isFinishing());
        android.app.AlertDialog dialog = (android.app.AlertDialog)
                org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(game.getString(R.string.xr_session_replaced),
                shadowOf(dialog).getMessage().toString());
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(game.isFinishing());
        assertEquals(0, game.recreationCount);
    }

    private void screenEvent(String action) {
        game.sendBroadcast(new Intent(action));
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void sleepDuringBackoffHoldsRecoveryUntilHeadsetReturns() {
        startRecovery();
        game.nativeStopCompleted.run();
        game.interactive = false;
        game.onStop();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        assertFalse(game.isFinishing());
        assertNull(surfaceReleased);

        game.interactive = true;
        game.onStart();
        assertNotNull(surfaceReleased);
        surfaceReleased.run();
        assertEquals(1, game.recreationCount);
        assertEquals(1, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
    }

    @Test public void sleepInterruptsUnrenderedAttemptAndWakeSchedulesTheNextOne() {
        game.connected = false;
        ReflectionHelpers.setField(game, "connecting", true);
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 1);
        game.interactive = false;
        game.onStop();
        assertFalse(game.isFinishing());
        assertFalse((Boolean) ReflectionHelpers.getField(game, "connecting"));
        verify(presenter).onConnectionStopping();
        assertNull(game.nativeStopCompleted);

        game.interactive = true;
        game.onStart();
        assertNotNull(game.nativeStopCompleted);
        game.nativeStopCompleted.run();
        assertNotNull(surfaceReleased);
        surfaceReleased.run();
        assertEquals(1, game.recreationCount);
        assertEquals(2, game.getIntent().getIntExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 0));
        assertEquals("exact-token", Game.getHostSessionLaunchRequest(game.getIntent()).expectedToken);
    }

    @Test public void sleepAfterExhaustedBudgetReturnsToLibraryOnWake() {
        game.connected = false;
        ReflectionHelpers.setField(game, "connecting", true);
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT,
                TransportReconnectPolicy.MAX_ATTEMPTS);
        game.interactive = false;
        game.onStop();
        assertFalse(game.isFinishing());
        game.interactive = true;
        game.onStart();
        shadowOf(Looper.getMainLooper()).idle();

        // The user is told the stream ended before it returns to the library.
        android.app.AlertDialog dialog =
                (android.app.AlertDialog) org.robolectric.shadows.ShadowAlertDialog
                        .getLatestAlertDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        assertEquals(game.getString(R.string.conn_terminated_msg),
                shadowOf(dialog).getMessage().toString());
        assertFalse(game.isFinishing());
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(game.isFinishing());
        assertEquals(0, game.recreationCount);
    }

    @Test public void sleepAfterRecoveredFrameEndsStreamLikeOrdinaryStop() {
        game.getIntent().putExtra(TransportReconnectPolicy.EXTRA_ATTEMPT, 1);
        ReflectionHelpers.callInstanceMethod(game, "acknowledgeTransportRecoveryFrame");
        game.interactive = false;
        game.onStop();
        assertTrue(game.isFinishing());
    }

    @Test public void sleepDuringHealthyStreamEndsStreamLikeOrdinaryStop() {
        game.interactive = false;
        game.onStop();
        assertTrue(game.isFinishing());
    }

    // The monitor's main-thread entry points, as its ConnectivityManager callback delivers them.
    private void networkLost() {
        ((StreamNetworkMonitor) ReflectionHelpers.getField(game, "streamNetwork")).onLost();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void networkAvailable() {
        ((StreamNetworkMonitor) ReflectionHelpers.getField(game, "streamNetwork")).onAvailable();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void startRecovery() {
        game.connectionTerminated(-1);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private boolean schedule(int error, boolean startup) {
        return ReflectionHelpers.callInstanceMethod(game, "scheduleTransportReconnect",
                ReflectionHelpers.ClassParameter.from(int.class, error),
                ReflectionHelpers.ClassParameter.from(boolean.class, startup),
                ReflectionHelpers.ClassParameter.from(int.class, 0));
    }
}
