package com.limelight.preferences;

import com.limelight.ui.PresentationMode;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.limelight.preferences.session.SessionSettingsStore;
import com.limelight.ui.xrcontrols.ClientSbsModeSettingsModel;
import com.limelight.ui.xrcontrols.ModeStreamQualityModel;
import com.limelight.ui.xrcontrols.SessionSettingsModel;
import com.limelight.ui.xrcontrols.StereoDepth;
import com.limelight.ui.xrcontrols.StereoStrengthModel;
import com.limelight.ui.xrcontrols.StreamQualityTuple;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {33}, shadows = {
        com.limelight.shadows.ShadowMoonBridge.class,
        com.limelight.shadows.ShadowGameManager.class,
})
public final class XrSessionSettingsControllerTest {
    @Test
    public void automaticPreferencesIgnoreInactiveQualityAndInheritanceOnlyChanges() {
        XrSessionSettingsController controller = controller();
        assertTrue(controller.ownsCurrentSession());
        controller.selectModeQualitySetting(PresentationMode.MOVIE_3D, SessionSettingsModel.Key.BITRATE, "80000");
        assertTrue(controller.pendingChangesRequireReconnect());
        assertFalse(controller.autoChangesRequireReconnect());
        assertTrue(controller.commitPending());
        controller.markAutoPreferencesCommitted();
        controller.useGlobalModeDefaults(PresentationMode.MOVIE_3D);
        assertFalse(controller.autoChangesRequireReconnect());
        assertTrue(controller.commitPending());
        controller.markAutoPreferencesCommitted();
        assertFalse(controller.hasPendingChanges());
        assertTrue(store.startNewSession(pc, app, null, 5));
        assertFalse(controller.ownsCurrentSession());
    }

    @Test
    public void weakerIntentIdentityStillOwnsRecordHoldingStrongerIdentity() {
        // The stored record carries id, UUID and display name; a resume intent may carry less.
        SessionSettingsStore.AppIdentity idOnly =
                new SessionSettingsStore.AppIdentity("7", null, null);
        XrSessionSettingsController weak = new XrSessionSettingsController(
                store, pc, idOnly, globals, store.snapshot(pc, globals));
        assertTrue(weak.ownsCurrentSession());

        SessionSettingsStore.AppIdentity otherApp =
                new SessionSettingsStore.AppIdentity("8", null, null);
        XrSessionSettingsController other = new XrSessionSettingsController(
                store, pc, otherApp, globals, store.snapshot(pc, globals));
        assertFalse(other.ownsCurrentSession());
    }

    @Test
    public void gammaPreferenceCommitsWithoutSavingOtherStagedValuesAndWaitsForAck() {
        XrSessionSettingsController controller = controller();
        controller.getStreamGammaState().setSupported(true);
        controller.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.4");
        assertTrue(controller.hasPendingStreamGammaChange());
        assertFalse(controller.pendingChangesRequireReconnect());
        controller.selectSharedSetting(SessionSettingsModel.Key.HDR, "true");
        assertTrue(controller.commitStreamGammaPreference());
        controller.markStreamGammaPreferenceCommitted();
        SessionSettingsStore.Snapshot saved = store.snapshot(pc, globals);
        assertEquals("2.4", saved.sharedPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
        assertFalse(saved.sharedPreferences().getBoolean(
                PreferenceConfiguration.ENABLE_HDR_PREF_STRING, true));
        assertEquals("default", controller.getSessionModel()
                .get(SessionSettingsModel.Key.STREAM_GAMMA).appliedValue);
        int id = controller.getStreamGammaState().begin(com.limelight.nvstream.StreamGamma.GAMMA_24);
        assertTrue(controller.getStreamGammaState().acceptAck(0, 2, 2, id, 1, 203));
        assertEquals("2.4", controller.getSessionModel()
                .get(SessionSettingsModel.Key.STREAM_GAMMA).appliedValue);
    }

    @Test
    public void gammaGlobalDefaultAndSessionOverrideRestoreAsDesiredOnOldHosts() {
        assertTrue(globals.edit().putString(PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "2.2").commit());
        XrSessionSettingsController controller = controller();
        assertEquals("2.2", controller.getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
        controller.getStreamGammaState().setSupported(false);
        assertFalse(controller.getSessionModel().get(SessionSettingsModel.Key.STREAM_GAMMA).enabled);
        assertThrows(IllegalArgumentException.class, () ->
                controller.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.4"));
        assertFalse(controller.hasPendingChanges());
        controller.getStreamGammaState().setSupported(true);
        controller.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.4");
        assertTrue(controller.commitStreamGammaPreference());
        XrSessionSettingsController restored = controller();
        assertEquals("2.4", restored.getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
        assertEquals("default", restored.getSessionModel()
                .get(SessionSettingsModel.Key.STREAM_GAMMA).appliedValue);
    }

    @Test
    public void liveGammaChoiceSurvivesEndingAppButNeedsFreshHostAck() {
        XrSessionSettingsController controller = controller();
        controller.getStreamGammaState().setSupported(true);
        controller.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.4");
        assertTrue(controller.commitStreamGammaPreference());
        controller.markStreamGammaPreferenceCommitted();
        int requestId = controller.getStreamGammaState().begin(
                com.limelight.nvstream.StreamGamma.GAMMA_24);
        assertTrue(controller.getStreamGammaState().acceptAck(0, 2, 2, requestId, 1, 203));
        assertEquals("2.4", controller.getSharedSessionModel()
                .get(SessionSettingsModel.Key.STREAM_GAMMA).appliedValue);

        assertTrue(store.clearCurrentSession(pc));
        store = new SessionSettingsStore(context);
        assertTrue(store.startNewSession(pc, app, "new-host-session", 2L));
        XrSessionSettingsController fresh = controller();

        assertEquals("2.4", fresh.getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
        assertEquals("2.4", fresh.getSharedSessionModel()
                .get(SessionSettingsModel.Key.STREAM_GAMMA).selectedChoiceId);
        assertEquals("default", fresh.getSharedSessionModel()
                .get(SessionSettingsModel.Key.STREAM_GAMMA).appliedValue);
        assertFalse(fresh.getStreamGammaState().isConfirmed());
        fresh.getStreamGammaState().setSupported(true);
        assertFalse(fresh.getStreamGammaState().acceptAck(0, 0, 0, 0, 1, 203));
        assertTrue(fresh.getStreamGammaState().acceptAck(0, 2, 2, 0, 1, 203));
        assertEquals("2.4", fresh.getSharedSessionModel()
                .get(SessionSettingsModel.Key.STREAM_GAMMA).appliedValue);
    }

    @Test
    public void allSavedSharedAndModeSettingsRestoreAfterEndingSameApp() {
        XrSessionSettingsController controller = controller();
        controller.getStreamGammaState().setSupported(true);
        controller.selectSharedSetting(SessionSettingsModel.Key.HDR, "true");
        controller.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.4");
        controller.selectSharedSetting(SessionSettingsModel.Key.VIDEO_RANGE, "true");
        controller.selectSharedSetting(SessionSettingsModel.Key.CODEC, "forceh265");
        controller.selectSharedSetting(SessionSettingsModel.Key.FRAME_PACING, "balanced");
        controller.selectSharedSetting(SessionSettingsModel.Key.AUDIO_LAYOUT, "71");
        controller.selectSharedSetting(SessionSettingsModel.Key.PLAY_AUDIO_ON_PC, "true");
        stageQuality(controller, PresentationMode.NORMAL, "2560x1440", "90", "40000");
        stageQuality(controller, PresentationMode.GAME_3D, "3840x2160", "120", "60000");
        stageQuality(controller, PresentationMode.MOVIE_3D, "2560x1080", "30", "80000");
        stageQuality(controller, PresentationMode.HOST_SBS_AI, "1920x1080", "90", "100000");
        stageQuality(controller, PresentationMode.CLIENT_SBS_AI, "3840x2160", "60", "140000");
        controller.selectPresentationMode(PresentationMode.MOVIE_3D);
        assertTrue(controller.commitPending());
        SessionSettingsStore.SessionRecord saved = store.getCurrentSession(pc);

        assertTrue(store.clearCurrentSession(pc));
        store = new SessionSettingsStore(context);
        assertTrue(store.startNewSession(pc, app, "new-host-session", 2L));
        XrSessionSettingsController fresh = controller();
        SessionSettingsStore.SessionRecord restored = store.getCurrentSession(pc);

        assertEquals(saved.getSharedOverrides(), restored.getSharedOverrides());
        assertEquals(saved.getAllModeOverrides(), restored.getAllModeOverrides());
        assertEquals(PresentationMode.MOVIE_3D, fresh.getStartupMode());
        assertEquals(new StreamQualityTuple("2560x1080", "30", 80000),
                fresh.getLiveStreamQuality());
        assertEquals("true", fresh.getSharedSessionModel().get(SessionSettingsModel.Key.HDR)
                .selectedChoiceId);
        assertEquals("2.4", fresh.getSharedSessionModel().get(SessionSettingsModel.Key.STREAM_GAMMA)
                .selectedChoiceId);
        assertEquals("true", fresh.getSharedSessionModel().get(SessionSettingsModel.Key.VIDEO_RANGE)
                .selectedChoiceId);
        assertEquals("forceh265", fresh.getSharedSessionModel().get(SessionSettingsModel.Key.CODEC)
                .selectedChoiceId);
        assertEquals("balanced", fresh.getSharedSessionModel().get(SessionSettingsModel.Key.FRAME_PACING)
                .selectedChoiceId);
        assertEquals("71", fresh.getSharedSessionModel().get(SessionSettingsModel.Key.AUDIO_LAYOUT)
                .selectedChoiceId);
        assertEquals("true", fresh.getSharedSessionModel().get(SessionSettingsModel.Key.PLAY_AUDIO_ON_PC)
                .selectedChoiceId);
        for (PresentationMode mode : PresentationMode.values()) {
            assertEquals(controller.getModeStreamQualityModel(mode).pendingQuality,
                    fresh.getModeStreamQualityModel(mode).pendingQuality);
        }
    }

    @Test
    public void scopedGlobalResetsSurviveEndingAppAndKeepUnrelatedModeSettings() {
        XrSessionSettingsController controller = controller();
        controller.getStreamGammaState().setSupported(true);
        controller.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.4");
        controller.selectSharedSetting(SessionSettingsModel.Key.CODEC, "forceh265");
        stageQuality(controller, PresentationMode.MOVIE_3D, "3840x2160", "90", "80000");
        stageQuality(controller, PresentationMode.GAME_3D, "2560x1440", "90", "40000");
        assertTrue(controller.commitPending());

        controller = controller();
        controller.useGlobalSharedDefaults();
        controller.useGlobalModeDefaults(PresentationMode.MOVIE_3D);
        assertTrue(controller.commitPending());
        assertTrue(store.clearCurrentSession(pc));
        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "2.2")
                .putString(PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, "forceav1")
                .putString(PreferenceConfiguration.RESOLUTION_PREF_STRING, "2560x1080")
                .putString(PreferenceConfiguration.FPS_PREF_STRING, "120")
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 140000)
                .commit());
        store = new SessionSettingsStore(context);
        assertTrue(store.startNewSession(pc, app, null, 2L));
        XrSessionSettingsController fresh = controller();

        assertEquals("2.2", fresh.getSharedSessionModel().get(SessionSettingsModel.Key.STREAM_GAMMA)
                .selectedChoiceId);
        assertEquals("forceav1", fresh.getSharedSessionModel().get(SessionSettingsModel.Key.CODEC)
                .selectedChoiceId);
        assertEquals(new StreamQualityTuple("2560x1080", "120", 140000),
                fresh.getModeStreamQualityModel(PresentationMode.MOVIE_3D).pendingQuality);
        assertEquals(new StreamQualityTuple("2560x1440", "90", 40000),
                fresh.getModeStreamQualityModel(PresentationMode.GAME_3D).pendingQuality);
        SessionSettingsStore.Snapshot restored = store.snapshot(pc, globals);
        assertFalse(restored.isSharedOverridden(PreferenceConfiguration.STREAM_GAMMA_PREF_STRING));
        assertFalse(restored.isSharedOverridden(PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING));
        assertFalse(restored.isModeOverridden(PresentationMode.MOVIE_3D,
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
        assertTrue(restored.isModeOverridden(PresentationMode.GAME_3D,
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
    }

    @Test
    public void staleGammaAndFullCommitsCannotChangeSavedAppSettings() {
        XrSessionSettingsController seed = controller();
        seed.getStreamGammaState().setSupported(true);
        seed.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.4");
        seed.selectSharedSetting(SessionSettingsModel.Key.HDR, "true");
        stageQuality(seed, PresentationMode.MOVIE_3D, "3840x2160", "90", "40000");
        assertTrue(seed.commitPending());
        SessionSettingsStore.SessionRecord saved = store.getCurrentSession(pc);

        XrSessionSettingsController stale = controller();
        stale.getStreamGammaState().setSupported(true);
        stale.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.2");
        stale.selectSharedSetting(SessionSettingsModel.Key.HDR, "false");
        stageQuality(stale, PresentationMode.MOVIE_3D, "2560x1440", "60", "80000");
        assertTrue(store.clearCurrentSession(pc));
        assertFalse(stale.commitStreamGammaPreference());
        assertFalse(stale.commitPending());
        assertTrue(store.startNewSession(pc, app, null, 2L));
        assertFalse(stale.commitStreamGammaPreference());
        assertFalse(stale.commitPending());

        assertTrue(store.clearCurrentSession(pc));
        store = new SessionSettingsStore(context);
        assertTrue(store.startNewSession(pc, app, null, 3L));
        SessionSettingsStore.SessionRecord restored = store.getCurrentSession(pc);
        assertEquals(saved.getSharedOverrides(), restored.getSharedOverrides());
        assertEquals(saved.getAllModeOverrides(), restored.getAllModeOverrides());
        assertEquals("2.4", controller().getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
    }

    @Test
    public void savedAppSettingsAreIndependentAcrossAppsAndHosts() {
        XrSessionSettingsController original = controller();
        original.getStreamGammaState().setSupported(true);
        original.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.4");
        stageQuality(original, PresentationMode.MOVIE_3D, "3840x2160", "90", "40000");
        assertTrue(original.commitPending());
        assertTrue(store.clearCurrentSession(pc));

        SessionSettingsStore.AppIdentity otherApp =
                new SessionSettingsStore.AppIdentity("8", "app-8", "Other game");
        assertTrue(store.startNewSession(pc, otherApp, null, 2L));
        XrSessionSettingsController other = new XrSessionSettingsController(
                store, pc, otherApp, globals, store.snapshot(pc, globals));
        assertEquals("default", other.getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
        assertEquals(new StreamQualityTuple("1920x1080", "60", 200000),
                other.getModeStreamQualityModel(PresentationMode.MOVIE_3D).pendingQuality);
        other.getStreamGammaState().setSupported(true);
        other.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.2");
        stageQuality(other, PresentationMode.MOVIE_3D, "2560x1440", "120", "80000");
        assertTrue(other.commitPending());
        assertTrue(store.clearCurrentSession(pc));

        SessionSettingsStore.PcIdentity otherPc =
                new SessionSettingsStore.PcIdentity("pc-2", "192.0.2.2");
        assertTrue(store.startNewSession(otherPc, app, null, 3L));
        XrSessionSettingsController otherHost = new XrSessionSettingsController(
                store, otherPc, app, globals, store.snapshot(otherPc, globals));
        assertEquals("default", otherHost.getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
        otherHost.getStreamGammaState().setSupported(true);
        otherHost.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.2");
        assertTrue(otherHost.commitStreamGammaPreference());
        assertTrue(store.clearCurrentSession(otherPc));

        store = new SessionSettingsStore(context);
        assertTrue(store.startNewSession(pc, app, null, 4L));
        XrSessionSettingsController restored = controller();
        assertEquals("2.4", restored.getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
        assertEquals(new StreamQualityTuple("3840x2160", "90", 40000),
                restored.getModeStreamQualityModel(PresentationMode.MOVIE_3D).pendingQuality);
        assertTrue(store.clearCurrentSession(pc));
        assertTrue(store.startNewSession(pc, otherApp, null, 5L));
        other = new XrSessionSettingsController(
                store, pc, otherApp, globals, store.snapshot(pc, globals));
        assertEquals("2.2", other.getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
        assertEquals(new StreamQualityTuple("2560x1440", "120", 80000),
                other.getModeStreamQualityModel(PresentationMode.MOVIE_3D).pendingQuality);
    }

    @Test
    public void weakerActiveIdentityCannotCopySavedGammaToDistinctUuidWithSameAppId() {
        XrSessionSettingsController original = controller();
        original.getStreamGammaState().setSupported(true);
        original.selectSharedSetting(SessionSettingsModel.Key.STREAM_GAMMA, "2.4");
        assertTrue(original.commitStreamGammaPreference());
        assertTrue(store.clearCurrentSession(pc));

        SessionSettingsStore.AppIdentity idOnly =
                new SessionSettingsStore.AppIdentity("7", null, "Game");
        assertTrue(store.startNewSession(pc, idOnly, null, 2L));
        XrSessionSettingsController weak = new XrSessionSettingsController(
                store, pc, idOnly, globals, store.snapshot(pc, globals));
        assertEquals("2.4", weak.getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));

        SessionSettingsStore.AppIdentity differentUuid =
                new SessionSettingsStore.AppIdentity("7", "different-app", "Game");
        assertTrue(store.startNewSession(pc, differentUuid, null, 3L));
        XrSessionSettingsController different = new XrSessionSettingsController(
                store, pc, differentUuid, globals, store.snapshot(pc, globals));
        assertEquals("default", different.getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));

        assertTrue(store.clearCurrentSession(pc));
        store = new SessionSettingsStore(context);
        assertTrue(store.startNewSession(pc, app, null, 4L));
        assertEquals("2.4", controller().getStartupPreferences().getString(
                PreferenceConfiguration.STREAM_GAMMA_PREF_STRING, "default"));
    }

    private Context context;
    private SharedPreferences globals;
    private SessionSettingsStore store;
    private SessionSettingsStore.PcIdentity pc;
    private SessionSettingsStore.AppIdentity app;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        globals = PreferenceManager.getDefaultSharedPreferences(context);
        assertTrue(globals.edit().clear()
                .putString(PreferenceConfiguration.RESOLUTION_PREF_STRING, "1920x1080")
                .putString(PreferenceConfiguration.FPS_PREF_STRING, "60")
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 200000)
                .putBoolean(PreferenceConfiguration.ENABLE_HDR_PREF_STRING, false)
                .putBoolean(PreferenceConfiguration.FULL_RANGE_PREF_STRING, false)
                .putString(PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, "auto")
                .putString(PreferenceConfiguration.FRAME_PACING_PREF_STRING, "latency")
                .putString(PreferenceConfiguration.AUDIO_CONFIG_PREF_STRING, "2")
                .putBoolean(PreferenceConfiguration.HOST_AUDIO_PREF_STRING, false)
                .commit());
        assertTrue(context.getSharedPreferences(
                SessionSettingsStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
                .edit().clear().commit());
        store = new SessionSettingsStore(context);
        pc = new SessionSettingsStore.PcIdentity("pc-1", "192.0.2.1");
        app = new SessionSettingsStore.AppIdentity("7", "app-7", "Game");
        assertTrue(store.startNewSession(pc, app, null, 1L));
    }

    @Test
    public void sharedChangeStagesThenCommitsAsSessionOverride() {
        XrSessionSettingsController controller = controller();
        controller.cycle(SessionSettingsModel.Key.HDR);

        SessionSettingsModel.Value hdr = controller.getSessionModel()
                .get(SessionSettingsModel.Key.HDR);
        assertEquals("Off", hdr.appliedValue);
        assertEquals("On", hdr.pendingValue);
        assertTrue(controller.hasPendingChanges());
        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
        assertTrue(snapshot.sharedPreferences().getBoolean(
                PreferenceConfiguration.ENABLE_HDR_PREF_STRING, false));
        assertTrue(snapshot.isSharedOverridden(
                PreferenceConfiguration.ENABLE_HDR_PREF_STRING));
    }

    @Test
    public void gameAndMovieHaveIndependentOrdinaryQualityWithoutRawCodecPromotion() {
        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, "neverh265")
                .putString("list_raw_sbs_per_eye_resolution", "full")
                .commit());
        XrSessionSettingsController controller = withFullEnvelope(controller());
        stageQuality(controller, PresentationMode.GAME_3D, "3840x2160", "90", "80000");
        stageQuality(controller, PresentationMode.MOVIE_3D, "2560x1440", "60", "50000");
        controller.selectPresentationMode(PresentationMode.GAME_3D);
        assertFalse(controller.selectedModeRequiresReconnect());
        assertEquals("neverh265", controller.getSessionModel()
                .get(SessionSettingsModel.Key.CODEC).selectedChoiceId);
        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot saved = store.snapshot(pc, globals);
        assertQuality(saved, PresentationMode.GAME_3D, "3840x2160", "90", 80000);
        assertQuality(saved, PresentationMode.MOVIE_3D, "2560x1440", "60", 50000);
        XrSessionSettingsController restarted = withFullEnvelope(controller());
        assertEquals(PresentationMode.GAME_3D, restarted.getStartupMode());
        assertEquals(new StreamQualityTuple("3840x2160", "90", 80000),
                restarted.getLiveStreamQuality());
        assertEquals("neverh265", restarted.getStartupPreferences().getString(
                PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, null));
        restarted.selectPresentationMode(PresentationMode.MOVIE_3D);
        assertFalse(restarted.selectedModeRequiresReconnect());
        assertTrue(restarted.commitPending());
        assertEquals(PresentationMode.MOVIE_3D, controller().getStartupMode());
        assertEquals(new StreamQualityTuple("2560x1440", "60", 50000),
                controller().getLiveStreamQuality());
    }

    @Test
    public void newModeSelectionDoesNotCreateATransportBoundaryOrPackingPreference() {
        XrSessionSettingsController controller = controller();
        for (PresentationMode mode : new PresentationMode[] {
                PresentationMode.GAME_3D, PresentationMode.MOVIE_3D, PresentationMode.NORMAL}) {
            controller.selectPresentationMode(mode);
            assertFalse(controller.selectedModeRequiresReconnect());
            assertFalse(controller.getModeStreamQualityModel(mode).requiresApply());
        }
        controller.selectPresentationMode(PresentationMode.MOVIE_3D);
        assertTrue(controller.commitPending());
        assertFalse(store.getCurrentSession(pc).getModeOverrides(PresentationMode.MOVIE_3D)
                .containsKey("list_raw_sbs_per_eye_resolution"));
    }

    @Test
    public void explicitLegacyStartupOverrideAlsoFailsClosed() {
        XrSessionSettingsController controller = new XrSessionSettingsController(
                store, pc, app, globals, store.snapshot(pc, globals), PresentationMode.HOST_SBS_RAW);
        assertEquals(PresentationMode.NORMAL, controller.getStartupMode());
        assertEquals(PresentationMode.NORMAL, controller.getSelectedMode());
    }

    @Test
    public void fullVideoRangeStagesAndCommitsAsSessionOverride() {
        XrSessionSettingsController controller = controller();
        controller.cycle(SessionSettingsModel.Key.VIDEO_RANGE);

        SessionSettingsModel.Value range = controller.getSessionModel()
                .get(SessionSettingsModel.Key.VIDEO_RANGE);
        assertEquals("Limited", range.appliedValue);
        assertEquals("Full", range.pendingValue);
        assertTrue(controller.hasPendingChanges());
        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
        assertTrue(snapshot.sharedPreferences().getBoolean(
                PreferenceConfiguration.FULL_RANGE_PREF_STRING, false));
        assertTrue(snapshot.isSharedOverridden(
                PreferenceConfiguration.FULL_RANGE_PREF_STRING));
        for (PresentationMode mode
                : PresentationMode.values()) {
            assertTrue(snapshot.preferencesForMode(mode).getBoolean(
                    PreferenceConfiguration.FULL_RANGE_PREF_STRING, false));
        }
        assertTrue(PreferenceConfiguration.readPreferences(
                context, snapshot.sharedPreferences()).fullRange);
    }

    @Test
    public void playAudioOnPcRemainsAvailableAsASessionSetting() {
        XrSessionSettingsController controller = controller();
        controller.cycle(SessionSettingsModel.Key.PLAY_AUDIO_ON_PC);

        SessionSettingsModel.Value hostAudio = controller.getSessionModel()
                .get(SessionSettingsModel.Key.PLAY_AUDIO_ON_PC);
        assertEquals("Off", hostAudio.appliedValue);
        assertEquals("On", hostAudio.pendingValue);
        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
        assertTrue(snapshot.sharedPreferences().getBoolean(
                PreferenceConfiguration.HOST_AUDIO_PREF_STRING, false));
        assertTrue(snapshot.isSharedOverridden(
                PreferenceConfiguration.HOST_AUDIO_PREF_STRING));
        assertTrue(PreferenceConfiguration.readPreferences(
                context, snapshot.sharedPreferences()).playHostAudio);
    }

    @Test
    public void useGlobalDefaultsClearsStagedChanges() {
        XrSessionSettingsController controller = controller();
        controller.cycle(SessionSettingsModel.Key.RESOLUTION);
        controller.selectModeQualitySetting(
                PresentationMode.NORMAL,
                SessionSettingsModel.Key.BITRATE,
                "10000");
        controller.selectModeQualitySetting(
                PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.BITRATE,
                "10000");
        controller.selectModeQualitySetting(
                PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.BITRATE,
                "10000");
        assertTrue(controller.hasPendingChanges());

        controller.useGlobalDefaults();

        assertFalse(controller.hasPendingChanges());
        assertEquals("1080p", controller.getSessionModel()
                .get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("200000", controller.getModeStreamQualityModel(
                PresentationMode.NORMAL).get(
                SessionSettingsModel.Key.BITRATE).selectedChoiceId);
        assertEquals("200000", controller.getModeStreamQualityModel(
                PresentationMode.HOST_SBS_AI).get(
                SessionSettingsModel.Key.BITRATE).selectedChoiceId);
        assertEquals("200000", controller.getModeStreamQualityModel(
                PresentationMode.CLIENT_SBS_AI).get(
                SessionSettingsModel.Key.BITRATE).selectedChoiceId);
    }

    @Test
    public void clientModeUsesItsOwnDefaults() {
        XrSessionSettingsController controller = controller();

        ModeStreamQualityModel client = controller.getModeStreamQualityModel(
                PresentationMode.CLIENT_SBS_AI);
        assertEquals("1080p", client.get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("30", client.get(SessionSettingsModel.Key.FRAME_RATE).pendingValue);
        assertEquals("200 Mbps",
                client.get(SessionSettingsModel.Key.BITRATE).pendingValue);

        ClientSbsModeSettingsModel clientModel = controller.getClientSbsModel();
        assertEquals("672 x 384", clientModel.bucket);

        ModeStreamQualityModel normal = controller.getModeStreamQualityModel(
                PresentationMode.NORMAL);
        assertEquals("1080p", normal.get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("60", normal.get(SessionSettingsModel.Key.FRAME_RATE).pendingValue);
    }

    @Test
    public void normalAndBothHostSbsModesDefaultToThe60FpsCeiling() {
        assertTrue(globals.edit()
                .remove(PreferenceConfiguration.FPS_PREF_STRING)
                .commit());
        XrSessionSettingsController controller = controller();

        assertEquals("60", controller.getModeStreamQualityModel(
                PresentationMode.HOST_SBS_RAW)
                .get(SessionSettingsModel.Key.FRAME_RATE).pendingValue);
        assertEquals("60", controller.getModeStreamQualityModel(
                PresentationMode.HOST_SBS_AI)
                .get(SessionSettingsModel.Key.FRAME_RATE).pendingValue);
        assertEquals("60", controller.getModeStreamQualityModel(
                PresentationMode.NORMAL)
                .get(SessionSettingsModel.Key.FRAME_RATE).pendingValue);
    }

    @Test
    public void hostSbsKeepsAnExplicitRateInsteadOfTheDefault() {
        XrSessionSettingsController controller = controller();
        for (PresentationMode mode : new PresentationMode[] {
                PresentationMode.HOST_SBS_RAW,
                PresentationMode.HOST_SBS_AI}) {
            controller.selectModeQualitySetting(
                    mode, SessionSettingsModel.Key.FRAME_RATE, "90");
            assertEquals("90", controller.getModeStreamQualityModel(mode)
                    .get(SessionSettingsModel.Key.FRAME_RATE).pendingValue);
        }
    }

    @Test
    public void fixedZipDepthModelUsesItsThreeShort384Buckets() {
        XrSessionSettingsController controller = controller();

        ClientSbsModeSettingsModel model = controller.getClientSbsModel();
        assertEquals("672 x 384", model.bucket);

        controller.selectModeQualitySetting(PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, "3440x1440");
        assertEquals("928 x 384", controller.getClientSbsModel().bucket);

        controller.selectModeQualitySetting(PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, "2560x1080");
        assertEquals("896 x 384", controller.getClientSbsModel().bucket);
    }

    @Test
    public void unusableStoredClientResolutionShowsTheDefaultStreamsBucket() {
        // A zero axis has no Client SBS bucket; the model shows the default 16:9 stream's.
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.CLIENT_SBS_AI,
                        PreferenceConfiguration.RESOLUTION_PREF_STRING, "1920x0",
                        PreferenceConfiguration.DEFAULT_RESOLUTION)
                .commit());

        XrSessionSettingsController controller = controller();
        assertEquals("1920x0", controller.getModeStreamQualityModel(
                PresentationMode.CLIENT_SBS_AI).pendingQuality.resolution);
        assertEquals("672 x 384", controller.getClientSbsModel().bucket);
    }

    @Test
    public void retiredStoredClientModelCannotChangeTheFixedZipDepthPipeline() {
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.CLIENT_SBS_AI,
                        PreferenceConfiguration.CLIENT_SBS_DEPTH_MODEL_PREF_STRING,
                        "future-model-family",
                        RetiredClientSbsModelIds.MIDAS_V2)
                .commit());

        XrSessionSettingsController controller = withFullEnvelope(controller());
        assertEquals("672 x 384", controller.getClientSbsModel().bucket);

        controller.selectPresentationMode(PresentationMode.CLIENT_SBS_AI);
        controller.selectModeQualitySetting(PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");

        assertFalse(controller.selectedModeRequiresReconnect());
        assertTrue(controller.selectedModeHasLiveApplicableChange());
    }

    @Test
    public void storedRawOverridesSurviveCommitAndGlobalResetWhileResumeUsesMono() {
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.HOST_SBS_RAW,
                        PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "1280x720", "1920x1080")
                .setModeValue(PresentationMode.HOST_SBS_RAW,
                        PreferenceConfiguration.BITRATE_PREF_STRING, 80000, 200000)
                .setModeValue(PresentationMode.HOST_SBS_RAW, "list_raw_sbs_per_eye_resolution", "half", "full")
                .setLastSuccessfulMode(PresentationMode.HOST_SBS_RAW)
                .commit());
        java.util.Map<String, Object> stored = new java.util.HashMap<>(
                store.getCurrentSession(pc).getModeOverrides(PresentationMode.HOST_SBS_RAW));
        assertEquals(3, stored.size());

        XrSessionSettingsController resumed = controller();
        assertEquals(PresentationMode.NORMAL, resumed.getStartupMode());
        assertNull(resumed.getStartupPreferences().getString("list_raw_sbs_per_eye_resolution", null));
        assertFalse(resumed.selectedModeRequiresReconnect());
        assertFalse(resumed.hasPendingChanges());

        // A commit writes every selectable mode; the retired Raw map is left as stored,
        // including a resolution the selectable modes would migrate off the retired 720p rung.
        assertTrue(resumed.commitPending());
        assertEquals(stored,
                store.getCurrentSession(pc).getModeOverrides(PresentationMode.HOST_SBS_RAW));

        XrSessionSettingsController reset = controller();
        reset.useGlobalDefaults();
        assertTrue(reset.commitPending());
        assertEquals(stored,
                store.getCurrentSession(pc).getModeOverrides(PresentationMode.HOST_SBS_RAW));
        assertEquals(PresentationMode.NORMAL,
                store.getCurrentSession(pc).getLastSuccessfulMode());
    }

    @Test
    public void legacyPackingDoesNotChangeRestoredMonoTransport() {
        assertTrue(store.edit(pc, app)
                .setLastSuccessfulMode(PresentationMode.HOST_SBS_RAW)
                .commit());
        XrSessionSettingsController controller = controller();
        ModeStreamQualityModel quality = controller.getModeStreamQualityModel(
                PresentationMode.HOST_SBS_RAW);
        assertFalse(quality.hasPendingChanges());
        assertFalse(quality.requiresReconnect());
        assertFalse(controller.selectedModeRequiresReconnect());
        assertFalse(controller.hasPendingChanges());
    }

    @Test
    public void customBitrateCyclesToTheNextHigherXrPreset() {
        assertTrue(globals.edit()
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 113000)
                .commit());
        XrSessionSettingsController controller = controller();

        SessionSettingsModel.Value initial = controller.getSessionModel()
                .get(SessionSettingsModel.Key.BITRATE);
        assertEquals("113000", initial.selectedChoiceId);
        assertEquals("113 Mbps", choiceLabel(initial, "113000"));

        controller.cycle(SessionSettingsModel.Key.BITRATE);

        // 140 is the next rung above a custom 113 on the six-rung ladder; the old list had 120.
        assertEquals("140000", controller.getSessionModel()
                .get(SessionSettingsModel.Key.BITRATE).selectedChoiceId);
    }

    @Test
    public void offLadderBitrateKeepsItsTenthInTheSettingsLabel() {
        assertTrue(globals.edit()
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 187650)
                .commit());
        XrSessionSettingsController controller = controller();

        // 187.65 Mbps rounds half up to 187.7; a float "%.1f" of 187.65f printed 187.6.
        SessionSettingsModel.Value value = controller.getSessionModel()
                .get(SessionSettingsModel.Key.BITRATE);
        assertEquals("187.7 Mbps", value.pendingValue);
        assertEquals("187.7 Mbps", choiceLabel(value, "187650"));
    }

    @Test
    public void resolutionOrFpsChangesDoNotChangeBitrate() {
        assertTrue(globals.edit()
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 24000)
                .commit());
        XrSessionSettingsController controller = controller();

        controller.cycle(SessionSettingsModel.Key.RESOLUTION);

        assertEquals("1440p", controller.getSessionModel()
                .get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("24 Mbps", controller.getSessionModel()
                .get(SessionSettingsModel.Key.BITRATE).pendingValue);
        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
        assertEquals(24000, snapshot.preferencesForMode(
                PresentationMode.NORMAL).getInt(
                PreferenceConfiguration.BITRATE_PREF_STRING, 0));
        PreferenceConfiguration effective = PreferenceConfiguration.readPreferences(
                context, snapshot.preferencesForMode(
                        PresentationMode.NORMAL));
        assertEquals(24000, effective.bitrate);
    }

    @Test
    public void directSharedSelectionUsesStableIdsAndCompactLabels() {
        XrSessionSettingsController controller = controller();
        SessionSettingsModel.Value initialResolution = controller.getSessionModel()
                .get(SessionSettingsModel.Key.RESOLUTION);
        assertEquals("1920x1080", initialResolution.selectedChoiceId);
        assertEquals("1080p", initialResolution.pendingValue);
        assertEquals("4K", choiceLabel(initialResolution, "3840x2160"));

        controller.selectSharedSetting(SessionSettingsModel.Key.RESOLUTION, "3840x2160");
        controller.selectSharedSetting(SessionSettingsModel.Key.CODEC, "forceh265");
        SessionSettingsModel model = controller.getSessionModel();
        assertEquals("3840x2160", model.get(SessionSettingsModel.Key.RESOLUTION).selectedChoiceId);
        assertEquals("4K", model.get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("HEVC", model.get(SessionSettingsModel.Key.CODEC).pendingValue);
        assertEquals("forceh265", model.get(SessionSettingsModel.Key.CODEC).selectedChoiceId);
        assertEquals(200000, Integer.parseInt(
                model.get(SessionSettingsModel.Key.BITRATE).selectedChoiceId));

        assertTrue(controller.commitPending());
        SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
        SharedPreferences effective = snapshot.preferencesForMode(
                PresentationMode.NORMAL);
        assertEquals("3840x2160", effective.getString(
                PreferenceConfiguration.RESOLUTION_PREF_STRING, null));
        assertEquals("forceh265", effective.getString(
                PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, null));
        assertEquals(200000, effective.getInt(
                PreferenceConfiguration.BITRATE_PREF_STRING, 0));
        assertFalse(snapshot.isSharedOverridden(
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
        assertTrue(snapshot.isSharedOverridden(
                PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING));
    }

    @Test
    public void selectingCurrentResolutionDoesNotOverwriteCustomBitrate() {
        assertTrue(globals.edit()
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 25000)
                .commit());
        XrSessionSettingsController controller = controller();

        controller.selectSharedSetting(SessionSettingsModel.Key.RESOLUTION, "1920x1080");

        assertEquals("25 Mbps", controller.getSessionModel()
                .get(SessionSettingsModel.Key.BITRATE).pendingValue);
    }

    @Test
    public void chainedQualityChangesKeepExplicitBitrate() {
        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.RESOLUTION_PREF_STRING, "3840x2160")
                .putString(PreferenceConfiguration.FPS_PREF_STRING, "90")
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 130000)
                .commit());
        XrSessionSettingsController controller = controller();
        PresentationMode mode =
                PresentationMode.CLIENT_SBS_AI;

        controller.selectModeQualitySetting(mode,
                SessionSettingsModel.Key.RESOLUTION, "1920x1080");
        SessionSettingsModel.Value bitrate = controller.getModeStreamQualityModel(mode)
                .get(SessionSettingsModel.Key.BITRATE);
        assertEquals("130000", bitrate.selectedChoiceId);
        assertTrue(hasChoice(bitrate, "130000"));

        controller.selectModeQualitySetting(mode,
                SessionSettingsModel.Key.FRAME_RATE, "30");
        bitrate = controller.getModeStreamQualityModel(mode)
                .get(SessionSettingsModel.Key.BITRATE);
        assertEquals("130000", bitrate.selectedChoiceId);
        assertTrue(hasChoice(bitrate, "130000"));
        controller.selectModeQualitySetting(mode,
                SessionSettingsModel.Key.BITRATE, "24000");
        bitrate = controller.getModeStreamQualityModel(mode)
                .get(SessionSettingsModel.Key.BITRATE);
        assertEquals("24000", bitrate.selectedChoiceId);
        assertTrue(hasChoice(bitrate, "24000"));
    }

    @Test
    public void directSelectorsRejectUnknownIdsWithoutStagingChanges() {
        XrSessionSettingsController controller = controller();

        assertThrows(IllegalArgumentException.class, () -> controller.selectSharedSetting(
                SessionSettingsModel.Key.CODEC, "vp9"));

        assertFalse(controller.hasPendingChanges());
        assertEquals("auto", controller.getSessionModel()
                .get(SessionSettingsModel.Key.CODEC).selectedChoiceId);
        assertEquals("672 x 384", controller.getClientSbsModel().bucket);
    }

    @Test
    public void stalePanelCannotApplyToSameAppReplacementSession() {
        XrSessionSettingsController staleController = controller();
        staleController.cycle(SessionSettingsModel.Key.HDR);
        staleController.selectModeQualitySetting(
                PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");

        assertTrue(store.startNewSession(pc, app, null, 2L));

        assertFalse(staleController.commitPending());
        SessionSettingsStore.Snapshot replacement = store.snapshot(pc, globals);
        assertFalse(replacement.sharedPreferences().getBoolean(
                PreferenceConfiguration.ENABLE_HDR_PREF_STRING, false));
        assertEquals("1920x1080", replacement.preferencesForMode(
                PresentationMode.CLIENT_SBS_AI).getString(
                PreferenceConfiguration.RESOLUTION_PREF_STRING, null));
    }

    @Test
    public void useGlobalDefaultsCanClearOverrideThatNowEqualsGlobal() {
        assertTrue(store.edit(pc, app)
                .setSharedValue(PreferenceConfiguration.ENABLE_HDR_PREF_STRING, true, false)
                .commit());
        assertTrue(globals.edit()
                .putBoolean(PreferenceConfiguration.ENABLE_HDR_PREF_STRING, true)
                .commit());
        XrSessionSettingsController controller = controller();
        assertFalse(controller.hasPendingChanges());

        controller.useGlobalDefaults();

        assertTrue(controller.hasPendingChanges());
        assertTrue(controller.commitPending());
        assertFalse(store.snapshot(pc, globals).isSharedOverridden(
                PreferenceConfiguration.ENABLE_HDR_PREF_STRING));
    }

    @Test
    public void allFourModesPersistIndependentQualityWhileOtherSettingsStayShared() {
        XrSessionSettingsController controller = controller();
        stageQuality(controller, PresentationMode.NORMAL,
                "2560x1080", "30", "10000");
        stageQuality(controller, PresentationMode.MOVIE_3D,
                "2560x1440", "60", "40000");
        stageQuality(controller, PresentationMode.HOST_SBS_AI,
                "1920x1080", "90", "60000");
        stageQuality(controller, PresentationMode.CLIENT_SBS_AI,
                "3840x2160", "120", "100000");
        controller.selectSharedSetting(SessionSettingsModel.Key.CODEC, "forceh265");

        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
        assertQuality(snapshot, PresentationMode.NORMAL,
                "2560x1080", "30", 10000);
        assertQuality(snapshot, PresentationMode.MOVIE_3D,
                "2560x1440", "60", 40000);
        assertQuality(snapshot, PresentationMode.HOST_SBS_AI,
                "1920x1080", "90", 60000);
        assertQuality(snapshot, PresentationMode.CLIENT_SBS_AI,
                "3840x2160", "120", 100000);
        assertFalse(snapshot.isSharedOverridden(
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
        assertFalse(snapshot.isSharedOverridden(PreferenceConfiguration.FPS_PREF_STRING));
        assertFalse(snapshot.isSharedOverridden(PreferenceConfiguration.BITRATE_PREF_STRING));
        assertTrue(snapshot.isSharedOverridden(
                PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING));
        for (PresentationMode mode
                : PresentationMode.values()) {
            assertEquals("forceh265", snapshot.preferencesForMode(mode).getString(
                    PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, null));
        }
    }

    @Test
    public void selectedSavedQualityRequestsAutomaticReconnectAndRestartUsesIt() {
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.MOVIE_3D,
                        PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "3840x2160", "1920x1080")
                .setModeValue(PresentationMode.MOVIE_3D,
                        PreferenceConfiguration.BITRATE_PREF_STRING, 80000, 20000)
                .commit());
        XrSessionSettingsController controller = controller();

        controller.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        assertFalse(controller.getModeStreamQualityModel(
                PresentationMode.HOST_SBS_AI).requiresReconnect());
        assertFalse(controller.selectedModeRequiresReconnect());
        assertFalse(controller.hasPendingChanges());

        ModeStreamQualityModel raw = controller.getModeStreamQualityModel(
                PresentationMode.MOVIE_3D);
        assertFalse(raw.selected);
        assertFalse(raw.hasPendingChanges());
        assertFalse(raw.requiresReconnect());

        controller.selectPresentationMode(PresentationMode.MOVIE_3D);
        raw = controller.getModeStreamQualityModel(
                PresentationMode.MOVIE_3D);
        assertTrue(raw.selected);
        assertFalse(raw.hasPendingChanges());
        assertTrue(raw.requiresReconnect());
        assertTrue(controller.selectedModeRequiresReconnect());
        assertTrue(controller.hasPendingChanges());
        assertEquals(PresentationMode.NORMAL,
                store.getCurrentSession(pc).getLastSuccessfulMode());

        assertTrue(controller.commitPending());
        assertEquals(PresentationMode.MOVIE_3D,
                store.getCurrentSession(pc).getLastSuccessfulMode());
        XrSessionSettingsController restarted = controller();
        assertEquals(PresentationMode.MOVIE_3D,
                restarted.getStartupMode());
        // Resolution and bitrate were overridden for this mode; the frame rate was not, so it
        // retains the explicit global 60-FPS choice used by this fixture.
        assertEquals(new StreamQualityTuple("3840x2160", "60", 80000),
                restarted.getLiveStreamQuality());
    }

    @Test
    public void startupModeOverrideFailsClosedWithoutChangingDurableRecord() {
        assertTrue(store.edit(pc, app)
                .setLastSuccessfulMode(PresentationMode.HOST_SBS_RAW)
                .commit());
        XrSessionSettingsController controller = new XrSessionSettingsController(
                store, pc, app, globals, store.snapshot(pc, globals),
                PresentationMode.NORMAL);

        assertEquals(PresentationMode.NORMAL, controller.getStartupMode());
        assertEquals(PresentationMode.NORMAL,
                store.getCurrentSession(pc).getLastSuccessfulMode());
    }

    @Test
    public void legacyWideRawResumeUsesMonoWithoutPromotingH264() {
        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, "neverh265")
                .commit());
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.HOST_SBS_RAW,
                        PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "3840x2160", "1920x1080")
                .setLastSuccessfulMode(PresentationMode.HOST_SBS_RAW)
                .commit());

        XrSessionSettingsController controller = controller();

        assertEquals(PresentationMode.NORMAL, controller.getStartupMode());
        assertEquals("neverh265", controller.getStartupPreferences().getString(
                PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, null));
        assertTrue(controller.commitPending());
        assertEquals("neverh265", controller().getStartupPreferences().getString(
                PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, null));
    }

    @Test
    public void automaticModeReconnectCommitsEveryStagedSettingAtomically() {
        XrSessionSettingsController controller = controller();
        stageQuality(controller, PresentationMode.MOVIE_3D,
                "3840x2160", "90", "100000");
        stageQuality(controller, PresentationMode.NORMAL,
                "2560x1080", "30", "10000");
        controller.selectSharedSetting(SessionSettingsModel.Key.CODEC, "forceh265");
        controller.selectPresentationMode(PresentationMode.MOVIE_3D);

        assertTrue(controller.selectedModeRequiresReconnect());
        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
        assertQuality(snapshot, PresentationMode.MOVIE_3D,
                "3840x2160", "90", 100000);
        assertQuality(snapshot, PresentationMode.NORMAL,
                "2560x1080", "30", 10000);
        assertEquals("forceh265", snapshot.sharedPreferences().getString(
                PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, "auto"));
        assertEquals(PresentationMode.MOVIE_3D,
                snapshot.getRecord().getLastSuccessfulMode());
    }

    @Test
    public void automaticModeReconnectMigratesLegacySharedQualityWithoutChangingOtherModes() {
        assertTrue(store.edit(pc, app)
                .setSharedValue(PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "2560x1440", "1920x1080")
                .setSharedValue(PreferenceConfiguration.FPS_PREF_STRING, "90", "60")
                .setSharedValue(PreferenceConfiguration.BITRATE_PREF_STRING, 60000, 20000)
                .commit());
        XrSessionSettingsController controller = controller();
        stageQuality(controller, PresentationMode.MOVIE_3D,
                "3840x2160", "120", "100000");
        controller.selectPresentationMode(PresentationMode.MOVIE_3D);

        assertTrue(controller.selectedModeRequiresReconnect());
        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
        assertFalse(snapshot.isSharedOverridden(
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
        assertFalse(snapshot.isSharedOverridden(PreferenceConfiguration.FPS_PREF_STRING));
        assertFalse(snapshot.isSharedOverridden(PreferenceConfiguration.BITRATE_PREF_STRING));
        assertQuality(snapshot, PresentationMode.MOVIE_3D,
                "3840x2160", "120", 100000);
        assertQuality(snapshot, PresentationMode.NORMAL,
                "2560x1440", "90", 60000);
        assertQuality(snapshot, PresentationMode.HOST_SBS_AI,
                "2560x1440", "90", 60000);
        assertQuality(snapshot, PresentationMode.CLIENT_SBS_AI,
                "2560x1440", "90", 60000);
    }

    @Test
    public void startupUsesLastModeQualityAndFixedZipDepthBucket() {
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.HOST_SBS_AI,
                        PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "2560x1440", "1920x1080")
                .setModeValue(PresentationMode.HOST_SBS_AI,
                        PreferenceConfiguration.BITRATE_PREF_STRING, 40000, 20000)
                .setModeValue(PresentationMode.CLIENT_SBS_AI,
                        PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "3440x1440", "1920x1080")
                .setLastSuccessfulMode(PresentationMode.HOST_SBS_AI)
                .commit());

        XrSessionSettingsController controller = controller();
        SharedPreferences startup = controller.getStartupPreferences();
        assertEquals(PresentationMode.HOST_SBS_AI,
                controller.getStartupMode());
        assertEquals("2560x1440", startup.getString(
                PreferenceConfiguration.RESOLUTION_PREF_STRING, null));
        assertEquals(40000, startup.getInt(
                PreferenceConfiguration.BITRATE_PREF_STRING, 0));
        assertFalse(startup.contains(PreferenceConfiguration.CLIENT_SBS_DEPTH_MODEL_PREF_STRING));
        assertEquals("928 x 384", controller.getClientSbsModel().bucket);
    }

    @Test
    public void clientSbsSyntheticDefaultsDriveTheFirstStartupConnection() {
        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.RESOLUTION_PREF_STRING, "3840x2160")
                .putString(PreferenceConfiguration.FPS_PREF_STRING, "90")
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 200000)
                .commit());
        assertTrue(store.edit(pc, app)
                .setLastSuccessfulMode(PresentationMode.CLIENT_SBS_AI)
                .commit());

        XrSessionSettingsController controller = controller();
        StreamQualityTuple live = controller.getLiveStreamQuality();
        SharedPreferences startup = controller.getStartupPreferences();

        assertEquals(new StreamQualityTuple("1920x1080", "30", 200000), live);
        assertEquals(live.resolution, startup.getString(
                PreferenceConfiguration.RESOLUTION_PREF_STRING, null));
        assertEquals(live.frameRate, startup.getString(
                PreferenceConfiguration.FPS_PREF_STRING, null));
        assertEquals(live.bitrateKbps, startup.getInt(
                PreferenceConfiguration.BITRATE_PREF_STRING, 0));

        PreferenceConfiguration parsed = PreferenceConfiguration.readPreferences(
                context, startup);
        assertEquals(1920, parsed.width);
        assertEquals(1080, parsed.height);
        assertEquals(30.0f, parsed.fps, 0.0f);

        SessionSettingsStore.Snapshot unchanged = store.snapshot(pc, globals);
        assertFalse(unchanged.isModeOverridden(
                PresentationMode.CLIENT_SBS_AI,
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
        assertFalse(unchanged.isModeOverridden(
                PresentationMode.CLIENT_SBS_AI,
                PreferenceConfiguration.FPS_PREF_STRING));
    }

    @Test
    public void modeQualitySurvivesStoreRestartAndConfirmedResume() {
        assertTrue(store.startNewSession(pc, app, "host-session-1", 2L));
        XrSessionSettingsController controller = controller();
        stageQuality(controller, PresentationMode.MOVIE_3D,
                "3840x2160", "90", "100000");
        controller.selectPresentationMode(PresentationMode.MOVIE_3D);
        assertTrue(controller.commitPending());

        SessionSettingsStore restartedStore = new SessionSettingsStore(context);
        assertTrue(restartedStore.confirmHostResume(pc, app, "host-session-1", 3L) != null);
        SessionSettingsStore.Snapshot resumedSnapshot = restartedStore.snapshot(pc, globals);
        XrSessionSettingsController resumed = new XrSessionSettingsController(
                restartedStore, pc, app, globals, resumedSnapshot);

        assertEquals(PresentationMode.MOVIE_3D,
                resumed.getStartupMode());
        assertEquals(new StreamQualityTuple("3840x2160", "90", 100000),
                resumed.getLiveStreamQuality());
        assertQuality(resumedSnapshot, PresentationMode.MOVIE_3D,
                "3840x2160", "90", 100000);
    }

    @Test
    public void rawHalfDataSurvivesConfirmedResumeWithoutRestoringPacking() {
        assertTrue(store.startNewSession(pc, app, "host-session-raw-half", 2L));
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.HOST_SBS_RAW, "list_raw_sbs_per_eye_resolution", "half", "full")
                .setLastSuccessfulMode(PresentationMode.HOST_SBS_RAW)
                .commit());

        SessionSettingsStore restartedStore = new SessionSettingsStore(context);
        assertTrue(restartedStore.confirmHostResume(
                pc, app, "host-session-raw-half", 3L) != null);
        SessionSettingsStore.Snapshot resumedSnapshot =
                restartedStore.snapshot(pc, globals);
        XrSessionSettingsController resumed = new XrSessionSettingsController(
                restartedStore, pc, app, globals, resumedSnapshot);

        assertEquals(PresentationMode.NORMAL,
                resumed.getStartupMode());
        assertNull(resumed.getStartupPreferences().getString("list_raw_sbs_per_eye_resolution", null));
        assertTrue(resumedSnapshot.isModeOverridden(
                PresentationMode.HOST_SBS_RAW, "list_raw_sbs_per_eye_resolution"));
        assertFalse(resumed.selectedModeRequiresReconnect());
        assertFalse(resumed.hasPendingChanges());
    }

    @Test
    public void legacySharedQualityMigratesToAllModesOnNextAtomicApply() {
        assertTrue(store.edit(pc, app)
                .setSharedValue(PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "2560x1440", "1920x1080")
                .setSharedValue(PreferenceConfiguration.FPS_PREF_STRING, "90", "60")
                .setSharedValue(PreferenceConfiguration.BITRATE_PREF_STRING, 60000, 20000)
                .commit());
        XrSessionSettingsController controller = controller();
        for (PresentationMode mode
                : PresentationMode.values()) {
            ModeStreamQualityModel quality = controller.getModeStreamQualityModel(mode);
            assertEquals("1440p",
                    quality.get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
            assertEquals(SessionSettingsModel.Source.CURRENT_SESSION,
                    quality.get(SessionSettingsModel.Key.RESOLUTION).source);
        }

        controller.cycle(SessionSettingsModel.Key.HDR);
        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot migrated = store.snapshot(pc, globals);
        assertFalse(migrated.isSharedOverridden(
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
        assertFalse(migrated.isSharedOverridden(PreferenceConfiguration.FPS_PREF_STRING));
        assertFalse(migrated.isSharedOverridden(PreferenceConfiguration.BITRATE_PREF_STRING));
        for (PresentationMode mode
                : PresentationMode.values()) {
            if (mode == PresentationMode.HOST_SBS_RAW) {
                // Commits write only selectable modes; stored Raw data is left as it was.
                continue;
            }
            assertQuality(migrated, mode, "2560x1440", "90", 60000);
            assertTrue(migrated.isModeOverridden(mode,
                    PreferenceConfiguration.RESOLUTION_PREF_STRING));
        }
        assertTrue(migrated.sharedPreferences().getBoolean(
                PreferenceConfiguration.ENABLE_HDR_PREF_STRING, false));
    }

    @Test
    public void scopedDefaultsLeaveUnrelatedSharedAndModeOverridesIntact() {
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.NORMAL,
                        PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "2560x1080", "1920x1080")
                .setModeValue(PresentationMode.HOST_SBS_RAW,
                        PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "3840x2160", "1920x1080")
                .setSharedValue(PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING,
                        "forceh265", "auto")
                .commit());

        XrSessionSettingsController controller = controller();
        controller.useGlobalModeDefaults(PresentationMode.NORMAL);
        assertEquals("1080p", controller.getModeStreamQualityModel(
                PresentationMode.NORMAL)
                .get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("4K", controller.getModeStreamQualityModel(
                PresentationMode.HOST_SBS_RAW)
                .get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("HEVC", controller.getSharedSessionModel()
                .get(SessionSettingsModel.Key.CODEC).pendingValue);
        assertTrue(controller.commitPending());

        SessionSettingsStore.Snapshot afterModeReset = store.snapshot(pc, globals);
        assertFalse(afterModeReset.isModeOverridden(
                PresentationMode.NORMAL,
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
        assertTrue(afterModeReset.isModeOverridden(
                PresentationMode.HOST_SBS_RAW,
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
        assertTrue(afterModeReset.isSharedOverridden(
                PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING));

        controller = controller();
        controller.useGlobalSharedDefaults();
        assertTrue(controller.commitPending());
        SessionSettingsStore.Snapshot afterSharedReset = store.snapshot(pc, globals);
        assertFalse(afterSharedReset.isSharedOverridden(
                PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING));
        assertTrue(afterSharedReset.isModeOverridden(
                PresentationMode.HOST_SBS_RAW,
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
        assertTrue(afterSharedReset.isModeOverridden(
                PresentationMode.HOST_SBS_RAW,
                PreferenceConfiguration.RESOLUTION_PREF_STRING));
    }

    @Test
    public void useGlobalModeDefaultsUsesStoredSharedBitrateWhenResettingMode() {
        assertTrue(globals.edit()
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 200000)
                .commit());

        XrSessionSettingsController controller = controller();
        controller.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        stageQuality(controller, PresentationMode.HOST_SBS_AI,
                "2560x1080", "30", "10000");
        controller.selectModeQualitySetting(
                PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.BITRATE, "200000");

        controller.useGlobalModeDefaults(PresentationMode.HOST_SBS_AI);

        assertEquals("200000", controller.getModeStreamQualityModel(
                PresentationMode.HOST_SBS_AI)
                .get(SessionSettingsModel.Key.BITRATE).selectedChoiceId);
        assertTrue(controller.commitPending());

        // Host SBS uses the same durable ceiling as Normal. Only Client SBS has a lower
        // mode-specific frame-rate default.
        assertQuality(store.snapshot(pc, globals),
                PresentationMode.HOST_SBS_AI,
                "1920x1080", "60", 200000);
    }

    @Test
    public void useSessionModeDefaultsUsesOverriddenSharedSessionValues() {
        assertTrue(store.edit(pc, app)
                .setSharedValue(PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "2560x1440", "1920x1080")
                .setSharedValue(PreferenceConfiguration.FPS_PREF_STRING,
                        "120", "60")
                .setSharedValue(PreferenceConfiguration.BITRATE_PREF_STRING,
                        130000, 200000)
                .commit());

        XrSessionSettingsController controller = controller();
        controller.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        stageQuality(controller, PresentationMode.HOST_SBS_AI,
                "2560x1080", "30", "10000");

        controller.useSessionModeDefaults(PresentationMode.HOST_SBS_AI);

        ModeStreamQualityModel rawMode = controller.getModeStreamQualityModel(
                PresentationMode.HOST_SBS_AI);
        assertEquals("1440p", rawMode.get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("120", rawMode.get(SessionSettingsModel.Key.FRAME_RATE).pendingValue);
        assertEquals("130000", rawMode.get(SessionSettingsModel.Key.BITRATE).selectedChoiceId);
        assertEquals(SessionSettingsModel.Source.CURRENT_SESSION,
                rawMode.get(SessionSettingsModel.Key.BITRATE).source);
        assertTrue(controller.commitPending());

        assertQuality(store.snapshot(pc, globals),
                PresentationMode.HOST_SBS_AI,
                "2560x1440", "120", 130000);
    }

    @Test
    public void perModeQualityChangesDoNotDriveUseSessionDefaults() {
        assertTrue(store.edit(pc, app)
                .setSharedValue(PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "2560x1440", "1920x1080")
                .setSharedValue(PreferenceConfiguration.FPS_PREF_STRING,
                        "120", "60")
                .setSharedValue(PreferenceConfiguration.BITRATE_PREF_STRING,
                        130000, 200000)
                .commit());

        XrSessionSettingsController controller = controller();

        controller.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        stageQuality(controller, PresentationMode.HOST_SBS_AI,
                "2560x1080", "30", "100000");

        controller.useSessionModeDefaults(PresentationMode.HOST_SBS_AI);

        ModeStreamQualityModel host = controller.getModeStreamQualityModel(
                PresentationMode.HOST_SBS_AI);
        assertEquals("1440p", host.get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("120", host.get(SessionSettingsModel.Key.FRAME_RATE).pendingValue);
        assertEquals("130000", host.get(SessionSettingsModel.Key.BITRATE).selectedChoiceId);
        assertEquals(SessionSettingsModel.Source.CURRENT_SESSION,
                host.get(SessionSettingsModel.Key.BITRATE).source);

        assertTrue(controller.commitPending());
        assertQuality(store.snapshot(pc, globals),
                PresentationMode.HOST_SBS_AI,
                "2560x1440", "120", 130000);
    }

    @Test
    public void useSessionModeDefaultsIgnoresRetiredClientModel() {
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.CLIENT_SBS_AI,
                        PreferenceConfiguration.CLIENT_SBS_DEPTH_MODEL_PREF_STRING,
                        RetiredClientSbsModelIds.DA_V2_STATIC,
                        RetiredClientSbsModelIds.MIDAS_V2)
                .commit());
        XrSessionSettingsController controller = controller();

        controller.useSessionModeDefaults(PresentationMode.CLIENT_SBS_AI);

        assertEquals("672 x 384", controller.getClientSbsModel().bucket);
        assertFalse(controller.hasPendingChanges());
    }

    @Test
    public void useSessionModeDefaultsReadsSessionValuesCommittedAfterConstruction() {
        XrSessionSettingsController controller = controller();
        // Another writer (e.g. a confirmed mode-switch commit) updates the session record
        // after this settings panel was constructed.
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.NORMAL,
                        PreferenceConfiguration.BITRATE_PREF_STRING, 60000, 200000)
                .commit());
        stageQuality(controller, PresentationMode.NORMAL,
                "2560x1080", "30", "10000");

        controller.useSessionModeDefaults(PresentationMode.NORMAL);

        ModeStreamQualityModel normal = controller.getModeStreamQualityModel(
                PresentationMode.NORMAL);
        assertEquals("1080p", normal.get(SessionSettingsModel.Key.RESOLUTION).pendingValue);
        assertEquals("60", normal.get(SessionSettingsModel.Key.FRAME_RATE).selectedChoiceId);
        assertEquals("60000", normal.get(SessionSettingsModel.Key.BITRATE).selectedChoiceId);
    }

    // --- live video-mode change (0x3007) classification -----------------------------------

    /** A 4K-capable adaptive-playback envelope, as an HEVC decoder reports it at launch. */
    private static XrSessionSettingsController withFullEnvelope(
            XrSessionSettingsController controller) {
        controller.setLiveResolutionEnvelope(7680, 2160);
        return controller;
    }

    @Test
    public void bitrateOnlyDeltaAppliesLive() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.BITRATE, "80000");

        assertTrue(controller.hasPendingChanges());
        assertTrue(controller.selectedModeHasLiveApplicableChange());
        assertFalse(controller.selectedModeRequiresReconnect());
        assertFalse(controller.pendingChangesRequireReconnect());
        assertTrue(controller.getModeStreamQualityModel(
                PresentationMode.NORMAL).appliesLive());
    }

    @Test
    public void frameRateOnlyDeltaAppliesLive() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.FRAME_RATE, "90");

        assertTrue(controller.selectedModeHasLiveApplicableChange());
        assertFalse(controller.selectedModeRequiresReconnect());
        assertFalse(controller.pendingChangesRequireReconnect());
    }

    @Test
    public void standardHostReconnectsForEveryQualityDelta() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.setLiveVideoModeSupported(false);
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.BITRATE, "80000");

        assertFalse(controller.selectedModeHasLiveApplicableChange());
        assertTrue(controller.selectedModeRequiresReconnect());
        assertTrue(controller.pendingChangesRequireReconnect());
    }

    @Test
    public void resolutionDeltaInsideTheEnvelopeAppliesLive() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");

        assertTrue(controller.selectedModeHasLiveApplicableChange());
        assertFalse(controller.selectedModeRequiresReconnect());
    }

    @Test
    public void resolutionDeltaOutsideTheEnvelopeRequiresReconnect() {
        XrSessionSettingsController controller = controller();
        // A decoder configured only for the launch geometry cannot absorb 4K.
        controller.setLiveResolutionEnvelope(1920, 1080);
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");

        assertFalse(controller.selectedModeHasLiveApplicableChange());
        assertTrue(controller.selectedModeRequiresReconnect());
        assertTrue(controller.pendingChangesRequireReconnect());
    }

    @Test
    public void noAdaptiveEnvelopeMakesEveryResolutionDeltaReconnect() {
        XrSessionSettingsController controller = controller();
        controller.setLiveResolutionEnvelope(0, 0);
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.RESOLUTION, "2560x1080");

        assertTrue(controller.selectedModeRequiresReconnect());
        // Bitrate and frame rate stay live even without any envelope.
        XrSessionSettingsController other = controller();
        other.setLiveResolutionEnvelope(0, 0);
        other.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.BITRATE, "80000");
        assertTrue(other.selectedModeHasLiveApplicableChange());
    }

    @Test
    public void hostSbsAiResolutionDeltaIsCheckedAgainstThePackedWidth() {
        XrSessionSettingsController controller = controller();
        // 2 x 2560 = 5120 fits; 2 x 3840 = 7680 does not.
        controller.setLiveResolutionEnvelope(5120, 2160);
        controller.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        controller.selectModeQualitySetting(PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, "2560x1440");
        assertTrue(controller.selectedModeHasLiveApplicableChange());
        assertFalse(controller.selectedModeRequiresReconnect());

        controller.selectModeQualitySetting(PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");
        assertTrue(controller.selectedModeRequiresReconnect());
    }

    @Test
    public void game3dResolutionDeltaIsCheckedAgainstTheExactPackedWidth() {
        // Packed Game SBS is exactly 2W x H: 2 x 2560 = 5120 fits; 2 x 3840 = 7680 does not.
        XrSessionSettingsController controller = controller();
        controller.setLiveResolutionEnvelope(5120, 2160);
        controller.selectPresentationMode(PresentationMode.GAME_3D);
        controller.selectModeQualitySetting(PresentationMode.GAME_3D,
                SessionSettingsModel.Key.RESOLUTION, "2560x1440");
        assertTrue(controller.selectedModeHasLiveApplicableChange());
        assertFalse(controller.selectedModeRequiresReconnect());

        controller.selectModeQualitySetting(PresentationMode.GAME_3D,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");
        assertTrue(controller.selectedModeRequiresReconnect());
        assertFalse(controller.selectedModeHasLiveApplicableChange());

        // Movie 3D never widens the stream, so the same size stays a plain W x H check.
        XrSessionSettingsController movie = controller();
        movie.setLiveResolutionEnvelope(5120, 2160);
        movie.selectPresentationMode(PresentationMode.MOVIE_3D);
        movie.selectModeQualitySetting(PresentationMode.MOVIE_3D,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");
        assertFalse(movie.selectedModeRequiresReconnect());
    }

    @Test
    public void game3dWithForcedH264ReconnectsWhenThePackedRasterExceedsTheEnvelope() {
        // An H.264 decoder envelope is capped at 4096 wide; 2560x1440 packs to 5120.
        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, "neverh265")
                .commit());
        XrSessionSettingsController controller = controller();
        controller.setLiveResolutionEnvelope(4096, 2160);
        controller.selectPresentationMode(PresentationMode.GAME_3D);
        controller.selectModeQualitySetting(PresentationMode.GAME_3D,
                SessionSettingsModel.Key.RESOLUTION, "2560x1440");

        assertTrue(controller.selectedModeRequiresReconnect());
        assertFalse(controller.selectedModeHasLiveApplicableChange());
    }

    @Test
    public void game3dPackedRasterIsNotCodecFittedLikeHostSbsAi() {
        // Host AI fits 2 x 5120 into 8192 x 1728; authored Game stereo stays 10240 x 2160.
        XrSessionSettingsController hostAi = controller();
        hostAi.setLiveResolutionEnvelope(8192, 2160);
        hostAi.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        hostAi.selectModeQualitySetting(PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, PreferenceConfiguration.RES_5K2K);
        assertFalse(hostAi.selectedModeRequiresReconnect());

        XrSessionSettingsController game = controller();
        game.setLiveResolutionEnvelope(8192, 2160);
        game.selectPresentationMode(PresentationMode.GAME_3D);
        game.selectModeQualitySetting(PresentationMode.GAME_3D,
                SessionSettingsModel.Key.RESOLUTION, PreferenceConfiguration.RES_5K2K);
        assertTrue(game.selectedModeRequiresReconnect());
    }

    @Test
    public void attachedRendererTakesPrecedenceOverLaunchSettings() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        PresentationMode client = PresentationMode.CLIENT_SBS_AI;
        stageQuality(controller, client, "1920x1080", "60", "100000");
        assertFalse(controller.getModeStreamQualityModel(client).requiresReconnectIfSelected());
        controller.setClientSbsPipelineContract(
                XrLiveApplyClassifier.clientSbsPipelineFor("2560x1080"));
        assertTrue(controller.getModeStreamQualityModel(client).requiresReconnectIfSelected());
        stageQuality(controller, client, "2560x1080", "60", "100000");
        assertTrue(controller.getModeStreamQualityModel(client).appliesLiveIfSelected());
    }

    @Test
    public void directModeResizeDoesNotReplaceThePausedClientRenderer() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        PresentationMode client = PresentationMode.CLIENT_SBS_AI;
        stageQuality(controller, client, "2560x1080", "60", "100000");
        stageQuality(controller, PresentationMode.NORMAL, "2560x1080", "60", "100000");
        assertTrue(controller.selectedModeHasLiveApplicableChange());
        controller.notifyLiveStreamQualityApplied(controller.getSelectedModePendingQuality());
        assertTrue(controller.commitPending());
        controller.markAutoPreferencesCommitted();

        ModeStreamQualityModel target = controller.getModeStreamQualityModel(client);
        assertEquals(target.liveQuality, target.pendingQuality);
        assertTrue(target.requiresApplyIfSelected());
        assertTrue(target.requiresReconnectIfSelected());
        assertFalse(controller.autoChangesRequireReconnect());

        // Returning to the graph built at launch is still possible with one live request.
        stageQuality(controller, client, "1920x1080", "60", "100000");
        assertTrue(controller.getModeStreamQualityModel(client).appliesLiveIfSelected());
        // A new renderer launched at the saved ultrawide tuple can enter directly.
        XrSessionSettingsController restarted = withFullEnvelope(controller());
        assertFalse(restarted.getModeStreamQualityModel(client).requiresReconnectIfSelected());
        stageQuality(restarted, client, "1920x1080", "60", "100000");
        assertTrue(restarted.getModeStreamQualityModel(client).requiresReconnectIfSelected());
    }

    @Test
    public void clientSbsSameBucketResolutionDeltaAppliesLive() {
        // Every standard preset is 16:9, so a preset-to-preset change keeps the depth bucket and
        // needs no model change or shader regeneration — only the color targets are resized.
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectPresentationMode(PresentationMode.CLIENT_SBS_AI);
        controller.selectModeQualitySetting(PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, "2560x1440");

        assertFalse(controller.selectedModeRequiresReconnect());
        assertTrue(controller.selectedModeHasLiveApplicableChange());
    }

    @Test
    public void clientSbsChecksTheEnvelopeAgainstThePlainDecodedWidth() {
        // Client SBS decodes a plain W x H; its 2W x H packing is produced on-device for
        // SceneCore and is not decoder-constrained. 3840 fits a 3840-wide envelope.
        XrSessionSettingsController controller = controller();
        controller.setLiveResolutionEnvelope(3840, 2160);
        controller.selectPresentationMode(PresentationMode.CLIENT_SBS_AI);
        controller.selectModeQualitySetting(PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");

        assertTrue(controller.selectedModeHasLiveApplicableChange());
        assertFalse(controller.selectedModeRequiresReconnect());

        // The same size in Host SBS AI packs to 7680 and does not fit that envelope.
        XrSessionSettingsController hostAi = controller();
        hostAi.setLiveResolutionEnvelope(3840, 2160);
        hostAi.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        hostAi.selectModeQualitySetting(PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");
        assertTrue(hostAi.selectedModeRequiresReconnect());
    }

    private static boolean clientRendererAccepts(String rendererSize, String candidateSize) {
        return XrLiveApplyClassifier.clientSbsPipelineMatches(
                XrLiveApplyClassifier.clientSbsPipelineFor(rendererSize), candidateSize);
    }

    @Test
    public void clientSbsCrossBucketResolutionDeltaRequiresReconnect() {
        // 1920x1080 (16:9) -> 2560x1080 (21:9) selects a different ZipDepth graph and regenerates
        // the reprojection shader source, so it cannot be applied live.
        assertTrue(clientRendererAccepts("1920x1080", "2560x1440"));
        assertFalse(clientRendererAccepts("1920x1080", "2560x1080"));
        assertFalse(clientRendererAccepts("1920x1080", "1920x0"));
        assertFalse(clientRendererAccepts("unknown", "1920x1080"));
    }

    @Test
    public void clientSbsResizeUsesTheFixedZipDepthContract() {
        // ZipDepth's 896x384 bucket spans both and owns its shader probe interval.
        assertTrue(clientRendererAccepts("2050x1000", "2370x1000"));
        // Its first boundary sits between 2.01 and 2.03.
        assertFalse(clientRendererAccepts("2010x1000", "2030x1000"));
    }

    @Test
    public void twoDimensionalAspectChangeAppliesLiveWhenItFitsTheEnvelope() {
        // Nothing aspect-derived is expensive for 2D: the quad shape and cached aspect are
        // recomputed on the live path anyway. Only Client SBS is bucket-constrained.
        // Live 2560x1440 (16:9) -> staged 5120x2160 (21:9) is a genuine aspect change.
        XrSessionSettingsController seed = controller();
        seed.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.RESOLUTION, "2560x1440");
        assertTrue(seed.commitPending());

        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.RESOLUTION_PREF_STRING, "5120x2160")
                .commit());

        XrSessionSettingsController controller = withFullEnvelope(controller());
        assertEquals("2560x1440", controller.getLiveStreamQuality().resolution);
        controller.useGlobalModeDefaults(PresentationMode.NORMAL);

        assertEquals("5120x2160",
                controller.getSelectedModePendingQuality().resolution);
        // 5120 <= 7680 and 2160 <= 2160, so the envelope absorbs it despite the aspect change.
        assertFalse(controller.selectedModeRequiresReconnect());
        assertTrue(controller.selectedModeHasLiveApplicableChange());
    }

    @Test
    public void clientSbsFrameRateAndBitrateStayLive() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectPresentationMode(PresentationMode.CLIENT_SBS_AI);
        // Client SBS already defaults to a different frame rate/bitrate than the live tuple.
        assertTrue(controller.selectedModeHasLiveApplicableChange());
        assertFalse(controller.selectedModeRequiresReconnect());

        controller.selectModeQualitySetting(PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.BITRATE, "60000");
        assertTrue(controller.selectedModeHasLiveApplicableChange());
        assertFalse(controller.selectedModeRequiresReconnect());
    }

    @Test
    public void neitherLegacyRawPackingCanRestoreAWideTransport() {
        // Old packing choices remain saved, but both start an ordinary mono stream.
        for (String packing : new String[] {"full", "half"}) {
            assertTrue(context.getSharedPreferences(
                    SessionSettingsStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
                    .edit().clear().commit());
            assertTrue(store.startNewSession(pc, app, null, 1L));

            assertTrue(store.edit(pc, app)
                    .setModeValue(PresentationMode.HOST_SBS_RAW, "list_raw_sbs_per_eye_resolution", packing, "")
                    .setLastSuccessfulMode(PresentationMode.HOST_SBS_RAW)
                    .commit());

            XrSessionSettingsController live = withFullEnvelope(controller());
            assertEquals(PresentationMode.NORMAL, live.getStartupMode());
            live.selectPresentationMode(PresentationMode.NORMAL);

            assertFalse(live.selectedModeRequiresReconnect());
        }
    }

    @Test
    public void sharedSettingDeltaKeepsApplyAndReconnect() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.BITRATE, "80000");
        controller.cycle(SessionSettingsModel.Key.HDR);

        assertTrue(controller.selectedModeHasLiveApplicableChange());
        assertTrue(controller.pendingChangesRequireReconnect());
    }

    @Test
    public void anotherModesStagedTupleKeepsApplyAndReconnect() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.BITRATE, "80000");
        controller.selectModeQualitySetting(PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.BITRATE, "60000");

        assertTrue(controller.pendingChangesRequireReconnect());
    }

    @Test
    public void notifyLiveStreamQualityAppliedClearsPendingState() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.FRAME_RATE, "90");
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.BITRATE, "80000");
        assertTrue(controller.hasPendingChanges());

        StreamQualityTuple applied = controller.getSelectedModePendingQuality();
        assertEquals(new StreamQualityTuple("1920x1080", "90", 80000), applied);

        controller.notifyLiveStreamQualityApplied(applied);

        assertEquals(applied, controller.getLiveStreamQuality());
        assertFalse(controller.hasPendingChanges());
        assertFalse(controller.selectedModeHasLiveApplicableChange());
        assertFalse(controller.selectedModeRequiresReconnect());
        ModeStreamQualityModel model = controller.getModeStreamQualityModel(
                PresentationMode.NORMAL);
        assertFalse(model.hasPendingChanges());
        assertFalse(model.requiresApply());
    }

    @Test
    public void clampedLiveAckReplacesThePendingTupleBeforeCommit() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.RESOLUTION, "5120x2160");
        StreamQualityTuple requested = controller.getSelectedModePendingQuality();
        StreamQualityTuple clamped = new StreamQualityTuple(
                "4096x1728", requested.frameRate, requested.bitrateKbps);

        controller.notifyLiveStreamQualityApplied(
                PresentationMode.NORMAL, clamped);

        assertEquals(clamped, controller.getSelectedModePendingQuality());
        assertEquals(clamped, controller.getLiveStreamQuality());
        assertFalse(controller.hasPendingChanges());
        assertTrue(controller.commitPending());
        assertQuality(store.snapshot(pc, globals), PresentationMode.NORMAL,
                clamped.resolution, clamped.frameRate, clamped.bitrateKbps);
    }

    @Test
    public void refusalPublicationPersistsTheTupleStillInEffect() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        StreamQualityTuple stillInEffect = controller.getLiveStreamQuality();
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.FRAME_RATE, "90");
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.BITRATE, "80000");
        assertTrue(controller.hasPendingChanges());

        // A non-reconnect refusal is published through the same callback as a reconciled success,
        // but with the previous requested-wire tuple that the host reports is still active.
        controller.notifyLiveStreamQualityApplied(
                PresentationMode.NORMAL, stillInEffect);

        assertEquals(stillInEffect, controller.getSelectedModePendingQuality());
        assertFalse(controller.hasPendingChanges());
        assertTrue(controller.commitPending());
        assertQuality(store.snapshot(pc, globals), PresentationMode.NORMAL,
                stillInEffect.resolution, stillInEffect.frameRate,
                stillInEffect.bitrateKbps);
    }

    @Test
    public void notifyLiveStreamQualityAppliedMarksTheModeAsSessionScoped() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.BITRATE, "80000");
        controller.notifyLiveStreamQualityApplied(
                controller.getSelectedModePendingQuality());

        assertEquals(SessionSettingsModel.Source.CURRENT_SESSION,
                controller.getModeStreamQualityModel(PresentationMode.NORMAL)
                        .get(SessionSettingsModel.Key.BITRATE).source);
    }

    @Test
    public void repeatedLiveAcksPersistTheRequestedWireBitrate() {
        assertTrue(globals.edit()
                .putInt(PreferenceConfiguration.BITRATE_PREF_STRING, 130000)
                .commit());
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.FRAME_RATE, "90");

        StreamQualityTuple firstRequest = controller.getSelectedModePendingQuality();
        assertEquals(130000, firstRequest.bitrateKbps);
        // XrStreamPresenter reconciles Apollo's lower effective encoder bitrate back into a tuple
        // carrying this original wire budget before Game forwards it to the controller.
        controller.notifyLiveStreamQualityApplied(new StreamQualityTuple(
                firstRequest.resolution, firstRequest.frameRate, firstRequest.bitrateKbps));
        assertTrue(controller.commitPending());
        assertQuality(store.snapshot(pc, globals), PresentationMode.NORMAL,
                "1920x1080", "90", 130000);

        controller = withFullEnvelope(controller());
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.RESOLUTION, "3840x2160");
        StreamQualityTuple secondRequest = controller.getSelectedModePendingQuality();
        assertEquals("a prior effective encoder ACK must not become the next wire budget",
                130000, secondRequest.bitrateKbps);
        controller.notifyLiveStreamQualityApplied(new StreamQualityTuple(
                secondRequest.resolution, secondRequest.frameRate, secondRequest.bitrateKbps));
        assertTrue(controller.commitPending());
        assertQuality(store.snapshot(pc, globals), PresentationMode.NORMAL,
                "3840x2160", "90", 130000);
    }

    // --- retired 720p migration -----------------------------------------------------------

    @Test
    public void persistedGlobal720pMigratesToTheLadderFloor() {
        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.RESOLUTION_PREF_STRING, "1280x720")
                .commit());

        XrSessionSettingsController controller = controller();

        assertEquals(PreferenceConfiguration.RES_1080P,
                controller.getLiveStreamQuality().resolution);
        for (PresentationMode mode
                : PresentationMode.values()) {
            assertEquals("mode " + mode + " must not keep a retired resolution",
                    PreferenceConfiguration.RES_1080P,
                    controller.getModeStreamQualityModel(mode).pendingQuality.resolution);
        }
    }

    @Test
    public void persistedSessionRecord720pMigratesToTheLadderFloor() {
        assertTrue(store.edit(pc, app)
                .setModeValue(PresentationMode.NORMAL,
                        PreferenceConfiguration.RESOLUTION_PREF_STRING,
                        "1280x720", "1920x1080")
                .commit());

        XrSessionSettingsController controller = controller();

        assertEquals(PreferenceConfiguration.RES_1080P,
                controller.getModeStreamQualityModel(PresentationMode.NORMAL)
                        .pendingQuality.resolution);
    }

    @Test
    public void retiredResolutionMigrationLeavesEveryLadderEntryAlone() {
        assertEquals(PreferenceConfiguration.RES_1080P,
                PreferenceConfiguration.migrateRetiredResolution("1280x720"));
        for (XrResolutionOptions.Option option : XrResolutionOptions.standardOptions()) {
            assertEquals(option.id,
                    PreferenceConfiguration.migrateRetiredResolution(option.id));
        }
    }

    // --- new ladder classification --------------------------------------------------------

    @Test
    public void everyLadderEntryIsSelectableInEveryMode() {
        for (PresentationMode mode
                : PresentationMode.values()) {
            XrSessionSettingsController controller = withFullEnvelope(controller());
            assertEquals(XrResolutionOptions.standardOptions().size(),
                    controller.getModeStreamQualityModel(mode)
                            .get(SessionSettingsModel.Key.RESOLUTION).choices.size());
            for (XrResolutionOptions.Option option : XrResolutionOptions.standardOptions()) {
                controller.selectModeQualitySetting(mode,
                        SessionSettingsModel.Key.RESOLUTION, option.id);
                assertEquals(option.id, controller.getModeStreamQualityModel(mode)
                        .pendingQuality.resolution);
            }
        }
    }

    @Test
    public void portraitResolutionPersistsAsLiteralGeometryWithoutRotationPreference() {
        XrSessionSettingsController controller = controller();
        controller.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.RESOLUTION,
                XrResolutionOptions.RESOLUTION_4K_PORTRAIT);

        assertTrue(controller.commitPending());
        SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
        assertEquals(XrResolutionOptions.RESOLUTION_4K_PORTRAIT,
                snapshot.preferencesForMode(PresentationMode.NORMAL)
                        .getString(PreferenceConfiguration.RESOLUTION_PREF_STRING, null));
        assertFalse(globals.contains("checkbox_auto_invert_video_resolution"));

        XrSessionSettingsController restored =
                new XrSessionSettingsController(store, pc, app, globals, snapshot);
        assertEquals(XrResolutionOptions.RESOLUTION_4K_PORTRAIT,
                restored.getModeStreamQualityModel(PresentationMode.NORMAL)
                        .pendingQuality.resolution);
    }

    @Test
    public void landscapeToPortraitReconnectsButPortraitFamilyResizeCanStayLive() {
        XrSessionSettingsController landscape = controller();
        landscape.setLiveResolutionEnvelope(5120, 2160);
        landscape.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.RESOLUTION,
                XrResolutionOptions.RESOLUTION_1080P_PORTRAIT);
        assertTrue(landscape.selectedModeRequiresReconnect());
        assertFalse(landscape.selectedModeHasLiveApplicableChange());

        assertTrue(landscape.commitPending());
        XrSessionSettingsController portrait = new XrSessionSettingsController(
                store, pc, app, globals, store.snapshot(pc, globals));
        portrait.setLiveResolutionEnvelope(2160, 5120);
        portrait.selectModeQualitySetting(PresentationMode.NORMAL,
                SessionSettingsModel.Key.RESOLUTION,
                XrResolutionOptions.RESOLUTION_1440P_PORTRAIT);
        assertFalse(portrait.selectedModeRequiresReconnect());
        assertTrue(portrait.selectedModeHasLiveApplicableChange());
    }

    @Test
    public void phoneAndTabletPortraitSourcesPersistInEveryModeWithoutRotation() {
        String[] sources = {"1080x2400", "1536x2048"};
        for (PresentationMode mode
                : PresentationMode.values()) {
            if (mode == PresentationMode.HOST_SBS_RAW) {
                // Raw is not selectable and commits never write it.
                continue;
            }
            for (String source : sources) {
                XrSessionSettingsController controller = controller();
                controller.selectModeQualitySetting(mode,
                        SessionSettingsModel.Key.RESOLUTION, source);
                assertTrue(controller.commitPending());

                SessionSettingsStore.Snapshot snapshot = store.snapshot(pc, globals);
                assertEquals(source, snapshot.preferencesForMode(mode)
                        .getString(PreferenceConfiguration.RESOLUTION_PREF_STRING, null));
                XrSessionSettingsController restored =
                        new XrSessionSettingsController(store, pc, app, globals, snapshot);
                assertEquals(source, restored.getModeStreamQualityModel(mode)
                        .pendingQuality.resolution);
            }
        }
        assertFalse(globals.contains("checkbox_auto_invert_video_resolution"));
    }

    @Test
    public void clientSbsPortraitContractReconnectsOnOrientationButNotSameAspectResize() {
        assertFalse(clientRendererAccepts("1920x1080", "1080x1920"));
        assertTrue(clientRendererAccepts("1080x1920", "1440x2560"));
    }

    @Test
    public void clientSbsStaysLiveWithinEachZipDepthUltrawideBucket() {
        // 2560x1080 and 5120x2160 select the short-384 21:9 graph.
        assertTrue(clientRendererAccepts("2560x1080", "5120x2160"));
        // 3440x1440 and 3840x1600 select the widest short-384 graph.
        assertTrue(clientRendererAccepts("3440x1440", "3840x1600"));
    }

    @Test
    public void clientSbsCrossesABucketBetweenWidescreenAndUltrawide() {
        for (String widescreen : new String[] {"1920x1080", "2560x1440", "3840x2160"}) {
            for (String ultrawide : new String[] {"2560x1080", "5120x2160"}) {
                assertFalse(widescreen + " vs " + ultrawide,
                        clientRendererAccepts(widescreen, ultrawide));
            }
        }
    }

    @Test
    public void clientSbsUltrawideResolutionChangeIsLiveButFamilyChangeReconnects() {
        XrSessionSettingsController controller = withFullEnvelope(controller());
        controller.selectPresentationMode(PresentationMode.CLIENT_SBS_AI);
        // Live tuple is 16:9, so entering the ultrawide family must reconnect.
        controller.selectModeQualitySetting(PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, PreferenceConfiguration.RES_5K2K);
        assertTrue(controller.selectedModeRequiresReconnect());

        // Staying inside 16:9 remains live.
        controller.selectModeQualitySetting(PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, PreferenceConfiguration.RES_4K);
        assertFalse(controller.selectedModeRequiresReconnect());
        assertTrue(controller.selectedModeHasLiveApplicableChange());
    }

    @Test
    public void fiveKTwoKInHostSbsAiIsCheckedAgainstTheCodecFittedPackedRaster() {
        // 5120 packs to 10240, which the host fits to 8192x1728 for HEVC/AV1. That raster is
        // inside an 8192x2160 envelope, so the change applies live.
        XrSessionSettingsController controller = controller();
        controller.setLiveResolutionEnvelope(8192, 2160);
        controller.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        controller.selectModeQualitySetting(PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, PreferenceConfiguration.RES_5K2K);

        assertFalse(controller.selectedModeRequiresReconnect());
        assertTrue(controller.selectedModeHasLiveApplicableChange());

        // The fitted 8192-wide raster does not fit a 7680-wide envelope.
        XrSessionSettingsController narrow = controller();
        narrow.setLiveResolutionEnvelope(7680, 2160);
        narrow.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        narrow.selectModeQualitySetting(PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, PreferenceConfiguration.RES_5K2K);
        assertTrue(narrow.selectedModeRequiresReconnect());

        // Forced H.264 fits 2 x 3840 to 4096x1152, inside a 4096x2160 envelope.
        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, "neverh265")
                .commit());
        XrSessionSettingsController h264 = controller();
        h264.setLiveResolutionEnvelope(4096, 2160);
        h264.selectPresentationMode(PresentationMode.HOST_SBS_AI);
        h264.selectModeQualitySetting(PresentationMode.HOST_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, PreferenceConfiguration.RES_4K);
        assertFalse(h264.selectedModeRequiresReconnect());
        assertTrue(globals.edit()
                .putString(PreferenceConfiguration.VIDEO_FORMAT_PREF_STRING, "auto")
                .commit());

        // Client SBS decodes a plain 5120 wide, which fits the same envelope.
        XrSessionSettingsController client = controller();
        client.setLiveResolutionEnvelope(8192, 2160);
        client.selectPresentationMode(PresentationMode.CLIENT_SBS_AI);
        client.selectModeQualitySetting(PresentationMode.CLIENT_SBS_AI,
                SessionSettingsModel.Key.RESOLUTION, PreferenceConfiguration.RES_5K2K);
        // Still a bucket crossing from the 16:9 live tuple, so reconnect for that reason only.
        assertTrue(client.selectedModeRequiresReconnect());
    }

    private XrSessionSettingsController controller() {
        return new XrSessionSettingsController(store, pc, app, globals,
                store.snapshot(pc, globals));
    }

    @Test
    public void stereoStrengthIsSnappedToAStepAndClampedToTheRange() {
        XrSessionSettingsController controller = controller();
        assertEquals(2.0f, controller.getStereoStrength(), 0.0f);
        assertEquals(0f, controller.getZeroAdjustment(), 0f);
        assertTrue(controller.setStereoStrength(1.81f, 0f));
        assertEquals(1.8f, controller.getStereoStrength(), 0.0f);
        // The same step again is not a change.
        assertFalse(controller.setStereoStrength(1.79f, 0f));
        assertTrue(controller.setStereoStrength(9.0f, 0f));
        assertEquals(3.5f, controller.getStereoStrength(), 0.0f);
        assertTrue(controller.setStereoStrength(0.0f, 0f));
        assertEquals(1.5f, controller.getStereoStrength(), 0.0f);
        assertThrows(IllegalArgumentException.class,
                () -> controller.setStereoStrength(Float.NaN, 0f));
        assertEquals(1.5f, controller.getStereoStrength(), 0.0f);
    }

    @Test
    public void eachModeKeepsItsOwnStereoStrengthAcrossANewSessionOfTheSameApp() {
        XrSessionSettingsController controller = controller();
        assertNull(controller.getStereoDepth(PresentationMode.HOST_SBS_AI));
        assertTrue(controller.setStereoDepth(PresentationMode.HOST_SBS_AI, new StereoDepth(63, 17)));
        // The same pair again is not a change.
        assertFalse(controller.setStereoDepth(PresentationMode.HOST_SBS_AI, new StereoDepth(63, 17)));
        assertTrue(controller.setStereoDepth(PresentationMode.GAME_3D, new StereoDepth(0, 0)));
        assertTrue(controller.setStereoStrength(2.45f, .815f));
        for (PresentationMode mode : new PresentationMode[] {PresentationMode.HOST_SBS_AI,
                PresentationMode.GAME_3D, PresentationMode.CLIENT_SBS_AI}) {
            assertTrue(controller.commitStereoStrength(mode));
        }
        // Saving a strength is not a staged setting and leaves nothing to apply.
        assertFalse(controller.hasPendingChanges());
        assertFalse(controller.pendingChangesRequireReconnect());

        assertTrue(store.clearCurrentSession(pc));
        store = new SessionSettingsStore(context);
        assertTrue(store.startNewSession(pc, app, "new-host-session", 2L));
        XrSessionSettingsController fresh = controller();

        StereoStrengthModel model = fresh.getStereoStrengthModel(
                StereoStrengthModel.HostSupport.SUPPORTED);
        assertEquals(new StereoDepth(63, 17), model.depthFor(PresentationMode.HOST_SBS_AI));
        assertEquals(new StereoDepth(0, 0), model.depthFor(PresentationMode.GAME_3D));
        assertEquals(2.45f, model.clientStrength, 0.0f);
        assertEquals(.80f, model.clientZero, 0f);
        assertTrue(model.isAdjustable(PresentationMode.HOST_SBS_AI));
        assertFalse(fresh.getStereoStrengthModel(StereoStrengthModel.HostSupport.UNSUPPORTED)
                .isAdjustable(PresentationMode.HOST_SBS_AI));
    }

    @Test
    public void onlyTheTwoHostModesHaveADepth() {
        XrSessionSettingsController controller = controller();
        for (PresentationMode mode : new PresentationMode[] {PresentationMode.NORMAL,
                PresentationMode.MOVIE_3D, PresentationMode.CLIENT_SBS_AI}) {
            assertNull(controller.getStereoDepth(mode));
            assertThrows(IllegalArgumentException.class,
                    () -> controller.setStereoDepth(mode, new StereoDepth(40, 0)));
        }
    }

    @Test
    public void aSavedPairThatIsNoDepthGivesTheDefault() {
        for (Object[] pair : new Object[][] {{90, 0}, {40, 40}, {40, "17"}}) {
            assertTrue(store.edit(pc, app)
                    .setModeValue(PresentationMode.GAME_3D, StereoDepth.FRONT_KEY, pair[0], -1)
                    .setModeValue(PresentationMode.GAME_3D, StereoDepth.BEHIND_KEY, pair[1], -1)
                    .commit());
            assertNull(controller().getStereoDepth(PresentationMode.GAME_3D));
        }
    }

    @Test
    public void stereoStrengthSurvivesAQualityCommitAndAResetOfTheQualitySettings() {
        XrSessionSettingsController controller = controller();
        assertTrue(controller.setStereoStrength(2.2f, 0f));
        assertTrue(controller.commitStereoStrength(PresentationMode.CLIENT_SBS_AI));
        assertTrue(controller.setStereoDepth(PresentationMode.HOST_SBS_AI, new StereoDepth(42, 7)));
        assertTrue(controller.commitStereoStrength(PresentationMode.HOST_SBS_AI));

        stageQuality(controller, PresentationMode.CLIENT_SBS_AI, "1920x1080", "60", "40000");
        assertTrue(controller.commitPending());
        controller.useGlobalDefaults();
        assertTrue(controller.commitPending());

        assertEquals(2.2f, controller().getStereoStrength(), 0.0f);
        assertEquals(new StereoDepth(42, 7), controller().getStereoDepth(PresentationMode.HOST_SBS_AI));
    }

    @Test
    public void returningAStrengthToTheDefaultRemovesItsSavedOverride() {
        XrSessionSettingsController controller = controller();
        assertTrue(controller.setStereoStrength(1.75f, 0f));
        assertTrue(controller.commitStereoStrength(PresentationMode.CLIENT_SBS_AI));
        assertTrue(store.snapshot(pc, globals).isModeOverridden(PresentationMode.CLIENT_SBS_AI,
                com.limelight.ui.xrcontrols.StereoStrength.PREFERENCE_KEY));

        assertTrue(controller.setStereoStrength(2.0f, 0f));
        assertTrue(controller.commitStereoStrength(PresentationMode.CLIENT_SBS_AI));

        assertFalse(store.snapshot(pc, globals).isModeOverridden(PresentationMode.CLIENT_SBS_AI,
                com.limelight.ui.xrcontrols.StereoStrength.PREFERENCE_KEY));
        assertEquals(2.0f, controller().getStereoStrength(), 0.0f);

        assertTrue(controller.setStereoDepth(PresentationMode.GAME_3D, new StereoDepth(60, 5)));
        assertTrue(controller.commitStereoStrength(PresentationMode.GAME_3D));
        assertTrue(store.snapshot(pc, globals).isModeOverridden(PresentationMode.GAME_3D,
                StereoDepth.FRONT_KEY));
        assertTrue(controller.setStereoDepth(PresentationMode.GAME_3D, null));
        assertTrue(controller.commitStereoStrength(PresentationMode.GAME_3D));
        assertFalse(store.snapshot(pc, globals).isModeOverridden(PresentationMode.GAME_3D,
                StereoDepth.FRONT_KEY));
        assertFalse(store.snapshot(pc, globals).isModeOverridden(PresentationMode.GAME_3D,
                StereoDepth.BEHIND_KEY));
        assertNull(controller().getStereoDepth(PresentationMode.GAME_3D));
    }

    @Test
    public void anotherAppOnTheSamePcStartsFromTheDefaultStrength() {
        XrSessionSettingsController controller = controller();
        assertTrue(controller.setStereoStrength(2.3f, 0f));
        assertTrue(controller.commitStereoStrength(PresentationMode.CLIENT_SBS_AI));

        SessionSettingsStore.AppIdentity otherApp =
                new SessionSettingsStore.AppIdentity("8", "app-8", "Other game");
        assertTrue(store.startNewSession(pc, otherApp, null, 2L));
        XrSessionSettingsController other = new XrSessionSettingsController(
                store, pc, otherApp, globals, store.snapshot(pc, globals));

        assertEquals(2.0f, other.getStereoStrength(), 0.0f);
        // The first controller no longer owns the PC's session record, so it cannot write.
        assertTrue(controller.setStereoStrength(2.4f, 0f));
        assertFalse(controller.commitStereoStrength(PresentationMode.CLIENT_SBS_AI));
    }

    private static void stageQuality(XrSessionSettingsController controller,
                                     PresentationMode mode,
                                     String resolution, String fps, String bitrate) {
        controller.selectModeQualitySetting(mode, SessionSettingsModel.Key.RESOLUTION,
                resolution);
        controller.selectModeQualitySetting(mode, SessionSettingsModel.Key.FRAME_RATE, fps);
        controller.selectModeQualitySetting(mode, SessionSettingsModel.Key.BITRATE, bitrate);
    }

    private static void assertQuality(SessionSettingsStore.Snapshot snapshot,
                                      PresentationMode mode,
                                      String resolution, String fps, int bitrate) {
        SharedPreferences effective = snapshot.preferencesForMode(mode);
        assertEquals(resolution, effective.getString(
                PreferenceConfiguration.RESOLUTION_PREF_STRING, null));
        assertEquals(fps, effective.getString(PreferenceConfiguration.FPS_PREF_STRING, null));
        assertEquals(bitrate, effective.getInt(
                PreferenceConfiguration.BITRATE_PREF_STRING, 0));
    }

    private static String choiceLabel(SessionSettingsModel.Value value, String choiceId) {
        for (SessionSettingsModel.Choice choice : value.choices) {
            if (choice.id.equals(choiceId)) {
                return choice.label;
            }
        }
        throw new AssertionError("Missing choice: " + choiceId);
    }

    private static boolean hasChoice(SessionSettingsModel.Value value, String choiceId) {
        for (SessionSettingsModel.Choice choice : value.choices) {
            if (choice.id.equals(choiceId)) {
                return true;
            }
        }
        return false;
    }
}
