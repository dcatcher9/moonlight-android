package com.limelight;

import android.os.Handler;

import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.XrSessionSettingsController;
import com.limelight.ui.PresentationMode;
import com.limelight.ui.XrStreamPresenter;
import com.limelight.ui.xrcontrols.HostSbsStrengthSender;
import com.limelight.ui.xrcontrols.ModeStreamQualityModel;
import com.limelight.ui.xrcontrols.SessionSettingsModel;
import com.limelight.ui.xrcontrols.StereoStrength;
import com.limelight.ui.xrcontrols.StereoStrengthModel;
import com.limelight.ui.xrcontrols.StreamQualityTuple;

import java.util.EnumMap;
import java.util.EnumSet;

/**
 * Receives the in-headset settings and presentation gestures from the presenter's control
 * listener, debounces them, and applies the staged result to the running stream: a reconnect,
 * a live stream-gamma request with its timeout, or a live stream-quality request.
 *
 * <p>The 3D strength of a mode takes none of those paths. A change goes straight to the
 * headset's renderer (Client AI 3D) or to the host through that mode's
 * {@link HostSbsStrengthSender} (Host AI 3D and Game 3D), and is saved a moment after the
 * slider rests.</p>
 *
 * <p>Main-thread only, including every {@link #controlActionListener()} callback. The handler
 * is {@link Game}'s reconnect handler, so the debounce and gamma-timeout callbacks posted here
 * are also removed when {@code Game} clears that handler.</p>
 */
final class XrSettingsApplyCoordinator {
    /** The {@link Game} state and actions this coordinator reads at the moment it needs them. */
    interface Host {
        boolean isConnected();

        boolean isConnectionUiActive();

        boolean isReconnectScheduled();

        /** The current controller; may be null and may be replaced between calls. */
        XrSessionSettingsController settingsController();

        XrStreamPresenter presenterOrNull();

        /** Whether this Activity still owns the established resume it would restart. */
        boolean canAutoRestartPendingSettings();

        void showStaleSettingsMessage();

        void scheduleSessionReconnect();

        void refreshSettingsModels();

        /** The host refused a live change that a reconnect can apply; commit and restart. */
        void scheduleReconnectForLiveVideoModeRefusal();

        /** The host's live tuple is unprovable; resynchronize by reconnecting. */
        void scheduleMandatoryReconnect(boolean commitStagedSettings);

        /** Records a live-committed presentation mode as this session's last successful mode. */
        void persistLastSuccessfulMode(PresentationMode mode);

        void disconnectFromControls();

        /** Hands the Client AI 3D strength to the headset's renderer. */
        void applyClientStereoStrength(float strength, float zero);
    }

    /** How long the slider rests before its value is written to the session record. */
    static final long STEREO_STRENGTH_SAVE_DELAY_MS = 400L;

    private final Host host;
    private final Handler handler;
    boolean autoApplyQueued;
    private boolean gammaChangeQueued;
    boolean liveQualityPending;
    boolean forcedReconnect;
    private final Runnable autoApplyRunnable = this::process;
    private Runnable gammaTimeoutRunnable;
    /** One sender for each mode whose strength the host applies; the host keeps them apart. */
    private final EnumMap<PresentationMode, HostSbsStrengthSender> hostSbsStrength =
            new EnumMap<>(PresentationMode.class);
    private StereoStrengthModel.HostSupport hostSbsStrengthSupport =
            StereoStrengthModel.HostSupport.UNKNOWN;
    /** Modes whose strength changed since it was last written to the session record. */
    private final EnumSet<PresentationMode> stereoStrengthSaveQueued =
            EnumSet.noneOf(PresentationMode.class);
    private final Runnable stereoStrengthSaveRunnable = this::saveQueuedStereoStrengths;

    private final XrStreamPresenter.ControlActionListener controlActionListener =
            new XrStreamPresenter.ControlActionListener() {
        @Override
        public boolean onSharedSettingSelected(SessionSettingsModel.Key key,
                                               String choiceId,
                                               SessionSettingsModel current) {
            if (host.isReconnectScheduled() || transactionPending()) {
                return false;
            }
            try {
                host.settingsController().selectSharedSetting(key, choiceId);
            }
            catch (IllegalArgumentException e) {
                // A control update and a user gesture can cross on the main thread. Reject
                // the choice from the previous model instead of crashing the streaming
                // activity.
                LimeLog.warning("Rejected stale XR shared choice "
                        + key + "=" + choiceId + ": " + e.getMessage());
                host.refreshSettingsModels();
                return false;
            }
            host.refreshSettingsModels();
            scheduleAutoApply(key == SessionSettingsModel.Key.STREAM_GAMMA);
            return true;
        }

        @Override
        public void onUseGlobalDefaultsRequested(SessionSettingsModel current) {
            if (host.isReconnectScheduled() || transactionPending()) {
                return;
            }
            host.settingsController().useGlobalDefaults();
            host.refreshSettingsModels();
            scheduleAutoApply(true);
        }

        @Override
        public boolean onModeQualitySettingSelected(
                PresentationMode mode,
                SessionSettingsModel.Key key,
                String choiceId,
                ModeStreamQualityModel current) {
            if (host.isReconnectScheduled() || transactionPending()) {
                return false;
            }
            try {
                host.settingsController().selectModeQualitySetting(
                        mode, key, choiceId);
            }
            catch (IllegalArgumentException e) {
                // A control update and a user gesture can cross on the main thread. Reject a
                // choice from the previous model instead of allowing stale UI state to crash
                // the streaming activity.
                LimeLog.warning("Rejected stale XR mode-quality choice "
                        + key + "=" + choiceId + ": " + e.getMessage());
                host.refreshSettingsModels();
                return false;
            }
            host.refreshSettingsModels();
            scheduleAutoApply(false);
            return true;
        }

        @Override
        public void onUseSessionModeDefaultsRequested(
                PresentationMode mode,
                ModeStreamQualityModel current) {
            if (host.isReconnectScheduled() || transactionPending()) {
                return;
            }
            host.settingsController().useSessionModeDefaults(
                    mode);
            host.refreshSettingsModels();
            scheduleAutoApply(false);
        }

        @Override
        public void onLiveStreamQualityApplied(PresentationMode mode,
                                               StreamQualityTuple applied) {
            XrSessionSettingsController controller = host.settingsController();
            if (host.isReconnectScheduled() || controller == null
                    || applied == null) {
                return;
            }
            controller.notifyLiveStreamQualityApplied(
                    mode, applied);
            // Make the acknowledged geometry/FPS and requested total wire bitrate durable.
            // Apollo's lower post-audio/FEC encoder bitrate never enters this settings path.
            if (!controller.commitPending()) {
                LimeLog.warning("XR: live stream quality applied but not persisted");
            } else {
                controller.markAutoPreferencesCommitted();
            }
            liveQualityPending = false;
            host.refreshSettingsModels();
            process();
        }

        @Override
        public void onLiveStreamQualityFailed() {
            // Keep the requested tuple and last confirmed output; another gesture can retry.
            XrSettingsApplyCoordinator.this.onLiveStreamQualityFailed();
            host.refreshSettingsModels();
        }

        @Override
        public void onLiveStreamQualityNeedsReconnect() {
            host.scheduleReconnectForLiveVideoModeRefusal();
        }

        @Override
        public void onLiveStreamQualityResyncRequired(boolean commitStagedSettings) {
            host.scheduleMandatoryReconnect(commitStagedSettings);
        }

        @Override
        public boolean onStereoStrengthSelected(PresentationMode mode, float strength) {
            XrSessionSettingsController controller = host.settingsController();
            return controller != null && StereoStrength.appliesTo(mode)
                    && onStereoPadSelected(mode, strength, controller.getZeroAdjustment(mode));
        }

        @Override
        public boolean onStereoPadSelected(PresentationMode mode, float strength, float zero) {
            XrSessionSettingsController controller = host.settingsController();
            return controller != null && onStereoControlsSelected(mode, strength, zero, controller.getVolume(mode));
        }

        @Override
        public boolean onStereoControlsSelected(PresentationMode mode, float strength, float zero, int volume) {
            XrSessionSettingsController controller = host.settingsController();
            if (controller == null || !StereoStrength.appliesTo(mode)
                    || volume != StereoStrength.volume(volume)
                    || (volume != controller.getVolume(mode) && (!StereoStrength.isHostApplied(mode)
                        || hostSbsStrengthSupport != StereoStrengthModel.HostSupport.VOLUME))
                    || !Float.isFinite(strength) || !Float.isFinite(zero)) {
                return false;
            }
            if (!controller.setStereoControls(mode, strength, zero, volume)) {
                return true;
            }
            float selected = controller.getStereoStrength(mode);
            HostSbsStrengthSender sender = hostSbsStrength.get(mode);
            if (sender != null) {
                StreamQualityTuple live = controller.getLiveStreamQuality();
                sender.onStrengthChanged(selected, controller.getZeroAdjustment(mode),
                        live != null && is90Hz(live.frameRate) && (mode == PresentationMode.HOST_SBS_AI
                                || hostSbsStrengthSupport == StereoStrengthModel.HostSupport.VOLUME), volume);
            } else {
                host.applyClientStereoStrength(selected, controller.getZeroAdjustment(mode));
            }
            stereoStrengthSaveQueued.add(mode);
            handler.removeCallbacks(stereoStrengthSaveRunnable);
            handler.postDelayed(stereoStrengthSaveRunnable, STEREO_STRENGTH_SAVE_DELAY_MS);
            return true;
        }

        @Override
        public void onPresentationModeCommitted(PresentationMode selected) {
            HostSbsStrengthSender strengthSender = hostSbsStrength.get(selected);
            if (strengthSender != null) {
                // Not a settings transaction: the host keeps the strength apart from the mode.
                strengthSender.onModeEntered();
            }
            if (transactionPending()) return;
            forcedReconnect = false;
            selectPresentationMode(selected);
            if (host.settingsController().hasPendingChanges()) {
                scheduleAutoApply(false);
                return;
            }
            host.persistLastSuccessfulMode(selected);
        }

        @Override
        public void onPresentationModeNeedsReconnect(
                PresentationMode selected) {
            if (host.isReconnectScheduled() || host.settingsController() == null
                    || transactionPending()) {
                return;
            }
            forcedReconnect = true;
            selectPresentationMode(selected);
            scheduleAutoApply(false);
        }

        @Override
        public boolean onDisconnectRequested() {
            host.disconnectFromControls();
            return true;
        }
    };

    XrSettingsApplyCoordinator(Host host, Handler handler) {
        this.host = host;
        this.handler = handler;
        HostSbsStrengthSender.Scheduler scheduler = new HostSbsStrengthSender.Scheduler() {
            @Override
            public long uptimeMillis() {
                return android.os.SystemClock.uptimeMillis();
            }

            @Override
            public void postDelayed(Runnable action, long delayMillis) {
                handler.postDelayed(action, delayMillis);
            }

            @Override
            public void removeCallbacks(Runnable action) {
                handler.removeCallbacks(action);
            }
        };
        addHostSbsStrengthSender(PresentationMode.HOST_SBS_AI,
                MoonBridge.HOST_SBS_STRENGTH_SOURCE_HOST_AI, scheduler);
        addHostSbsStrengthSender(PresentationMode.GAME_3D,
                MoonBridge.HOST_SBS_STRENGTH_SOURCE_GAME, scheduler);
    }

    private void addHostSbsStrengthSender(PresentationMode mode, int source,
                                          HostSbsStrengthSender.Scheduler scheduler) {
        hostSbsStrength.put(mode, new HostSbsStrengthSender(
                (strength, zero, volume) -> hostSbsStrengthSupport == StereoStrengthModel.HostSupport.VOLUME
                        ? MoonBridge.sendHostSbsVolume(source, strength, zero, volume) > 0
                        : hostSbsStrengthSupport == StereoStrengthModel.HostSupport.DEPTH_PAD
                        ? MoonBridge.sendHostSbsDepthPad(source, strength, zero) > 0
                        : MoonBridge.sendHostSbsStrength(source, strength) > 0, scheduler));
    }

    /** The presenter's control listener; every callback runs on the main thread. */
    XrStreamPresenter.ControlActionListener controlActionListener() {
        return controlActionListener;
    }

    private void selectPresentationMode(PresentationMode selected) {
        host.settingsController().selectPresentationMode(selected);
        host.refreshSettingsModels();
    }

    /**
     * The control stream is up. A host that takes the strength message receives the saved Host
     * AI 3D and Game 3D values now, so whichever of those modes starts or is entered on this
     * connection already has its value.
     */
    void onConnectionStarted(boolean supported) {
        onConnectionStarted(supported, false);
    }

    void onConnectionStarted(boolean supported, boolean pad) {
        onConnectionStarted(supported, pad, false);
    }

    void onConnectionStarted(boolean supported, boolean pad, boolean volume) {
        XrSessionSettingsController controller = host.settingsController();
        hostSbsStrengthSupport = supported && pad && volume ? StereoStrengthModel.HostSupport.VOLUME
                : supported && pad ? StereoStrengthModel.HostSupport.DEPTH_PAD
                : supported ? StereoStrengthModel.HostSupport.SUPPORTED
                : StereoStrengthModel.HostSupport.UNSUPPORTED;
        for (java.util.Map.Entry<PresentationMode, HostSbsStrengthSender> entry
                : hostSbsStrength.entrySet()) {
            entry.getValue().onConnectionStarted(supported && controller != null,
                    controller != null ? controller.getStereoStrength(entry.getKey())
                            : StereoStrength.DEFAULT,
                    controller != null ? controller.getZeroAdjustment(entry.getKey()) : 0f, pad,
                    controller != null ? controller.getVolume(entry.getKey()) : 100);
        }
    }

    /**
     * Whether the connected host takes the Host AI 3D and Game 3D strengths; unknown between
     * connections, so a reconnect does not report a capable host as lacking it.
     */
    StereoStrengthModel.HostSupport hostSbsStrengthSupport() {
        return hostSbsStrengthSupport;
    }

    private static boolean is90Hz(String rate) {
        try {
            return Float.parseFloat(rate) == 90f;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private void saveQueuedStereoStrengths() {
        handler.removeCallbacks(stereoStrengthSaveRunnable);
        XrSessionSettingsController controller = host.settingsController();
        for (PresentationMode mode : stereoStrengthSaveQueued) {
            if (controller == null || !controller.commitStereoStrength(mode)) {
                // The record now belongs to another session; this stream keeps the value.
                LimeLog.warning("XR: 3D strength for " + mode + " was not saved");
            }
        }
        stereoStrengthSaveQueued.clear();
    }

    /** Drops every queued or pending settings step when the connection stops. */
    void onConnectionStopping() {
        // The handler's callbacks may be cleared with the connection, so save the strength now.
        saveQueuedStereoStrengths();
        hostSbsStrengthSupport = StereoStrengthModel.HostSupport.UNKNOWN;
        for (HostSbsStrengthSender sender : hostSbsStrength.values()) {
            sender.onConnectionStopped();
        }
        handler.removeCallbacks(autoApplyRunnable);
        cancelGammaTimeout();
        autoApplyQueued = false;
        gammaChangeQueued = false;
        liveQualityPending = false;
        forcedReconnect = false;
    }

    /** A live quality request failed; another gesture can retry, so no queued step survives. */
    void onLiveStreamQualityFailed() {
        liveQualityPending = false;
        autoApplyQueued = false;
        gammaChangeQueued = false;
    }

    void cancelGammaTimeout() {
        if (gammaTimeoutRunnable != null) {
            handler.removeCallbacks(gammaTimeoutRunnable);
            gammaTimeoutRunnable = null;
        }
    }

    boolean transactionPending() {
        return liveQualityPending || (host.settingsController() != null
                && host.settingsController().getStreamGammaState().isPending());
    }

    /** Coalesce slider and choice gestures into one latest target before touching the transport. */
    void scheduleAutoApply(boolean gammaChanged) {
        autoApplyQueued = true;
        gammaChangeQueued |= gammaChanged;
        handler.removeCallbacks(autoApplyRunnable);
        handler.postDelayed(autoApplyRunnable, 350);
    }

    /** Serialize user-authorized settings; a failed request needs another gesture, never a retry loop. */
    void process() {
        if (!autoApplyQueued || !host.isConnected() || !host.isConnectionUiActive()
                || host.isReconnectScheduled() || host.settingsController() == null) {
            return;
        }
        if (transactionPending()) {
            return;
        }
        XrStreamPresenter presenter = host.presenterOrNull();
        if (presenter == null) return;
        if (presenter.isStreamQualityTransactionBusy()) {
            handler.removeCallbacks(autoApplyRunnable);
            handler.postDelayed(autoApplyRunnable, 100);
            return;
        }
        autoApplyQueued = false;
        if (!forcedReconnect && !host.settingsController().hasPendingChanges()) return;
        if (!host.canAutoRestartPendingSettings()) {
            // The refused restart must not force a reconnect onto a later, live-applicable edit.
            if (forcedReconnect) {
                forcedReconnect = false;
                host.refreshSettingsModels();
            }
            host.showStaleSettingsMessage();
            return;
        }
        if (forcedReconnect || host.settingsController().autoChangesRequireReconnect()) {
            forcedReconnect = false;
            if (!host.settingsController().commitPending()) {
                host.showStaleSettingsMessage();
                return;
            }
            host.scheduleSessionReconnect();
            return;
        }
        if (gammaChangeQueued && host.settingsController().hasPendingStreamGammaChange()) {
            gammaChangeQueued = false;
            autoApplyQueued = true;
            applyLiveStreamGammaChange();
            return;
        }
        gammaChangeQueued = false;
        if (host.settingsController().selectedModeHasLiveApplicableChange()) {
            applyLiveStreamQualityChange();
            return;
        }
        if (host.settingsController().commitPending()) {
            host.settingsController().markAutoPreferencesCommitted();
            host.refreshSettingsModels();
        }
    }

    private void applyLiveStreamGammaChange() {
        if (!host.isConnected() || host.isReconnectScheduled() || host.settingsController() == null) return;
        com.limelight.ui.xrcontrols.StreamGammaState state =
                host.settingsController().getStreamGammaState();
        if (!state.isSupported() || state.isPending()) return;
        if (!host.settingsController().commitStreamGammaPreference()) {
            host.showStaleSettingsMessage();
            return;
        }
        int mode = host.settingsController().getPendingStreamGamma().wireValue;
        int requestId = state.begin(host.settingsController().getPendingStreamGamma());
        host.settingsController().markStreamGammaPreferenceCommitted();
        if (MoonBridge.sendStreamGamma(mode, requestId) <= 0) {
            state.sendFailed(requestId);
            host.refreshSettingsModels();
            process();
            return;
        }
        host.refreshSettingsModels();
        final XrSessionSettingsController requestedController = host.settingsController();
        if (gammaTimeoutRunnable != null) handler.removeCallbacks(gammaTimeoutRunnable);
        gammaTimeoutRunnable = () -> {
            if (!host.isConnected() || host.isReconnectScheduled() || host.settingsController() != requestedController
                    || !state.isPending()) return;
            state.requestTimedOut(requestId);
            host.refreshSettingsModels();
            process();
        };
        handler.postDelayed(gammaTimeoutRunnable, 5000);
    }

    private void applyLiveStreamQualityChange() {
        XrStreamPresenter presenter = host.presenterOrNull();
        if (presenter == null || host.isReconnectScheduled() || host.settingsController() == null) {
            return;
        }
        liveQualityPending = true;
        host.refreshSettingsModels();
        if (!presenter.applyLiveStreamQuality(host.settingsController().getSelectedModePendingQuality())) {
            liveQualityPending = false;
            host.refreshSettingsModels();
        }
    }
}
