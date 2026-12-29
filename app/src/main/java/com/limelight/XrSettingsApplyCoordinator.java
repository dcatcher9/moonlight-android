package com.limelight;

import android.os.Handler;

import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.XrSessionSettingsController;
import com.limelight.ui.PresentationMode;
import com.limelight.ui.XrStreamPresenter;
import com.limelight.ui.xrcontrols.ModeStreamQualityModel;
import com.limelight.ui.xrcontrols.SessionSettingsModel;
import com.limelight.ui.xrcontrols.StereoDepth;
import com.limelight.ui.xrcontrols.StereoDepthSender;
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
 * {@link StereoDepthSender} (Host AI 3D and Game 3D), and is saved a moment after the
 * control rests.</p>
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

    /** How long the control rests before its value is written to the session record. */
    static final long STEREO_STRENGTH_SAVE_DELAY_MS = 400L;

    private final Host host;
    private final Handler handler;
    boolean autoApplyQueued;
    private boolean gammaChangeQueued;
    boolean liveQualityPending;
    boolean forcedReconnect;
    private final Runnable autoApplyRunnable = this::process;
    private Runnable gammaTimeoutRunnable;
    /** One sender for each mode whose depth the host applies; the host keeps them apart. */
    private final EnumMap<PresentationMode, StereoDepthSender> hostSbsDepth =
            new EnumMap<>(PresentationMode.class);
    /** How far the connected host takes them ({@link StereoStrengthModel#hostTotal}). */
    private int hostDepthTotal = StereoStrengthModel.HOST_UNKNOWN;
    /** How wide the picture stands in front of the viewer; it limits what a depth gives. */
    private int screenWidthCentimetres = StereoDepth.REFERENCE_WIDTH_CENTIMETRES;
    // Only the requested host mode uses the future quad. The UI still shows the current one.
    private PresentationMode pendingDepthMode;
    private int pendingDepthWidth;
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
        public boolean onStereoDepthSelected(PresentationMode mode, StereoDepth depth) {
            XrSessionSettingsController controller = host.settingsController();
            if (controller == null || !StereoDepth.appliesTo(mode)) {
                return false;
            }
            if (controller.setStereoDepth(mode, depth)) {
                hostSbsDepth.get(mode).onDepthChanged(depthOnScreen(controller, mode));
                queueStereoStrengthSave(mode);
            }
            return true;
        }

        @Override
        public void onScreenWidthChanged(int centimetres) {
            screenWidthCentimetres = centimetres;
            if (pendingDepthMode != null) {
                // A resize can exceed the prediction before the decoder confirms the new frame.
                pendingDepthWidth = Math.max(pendingDepthWidth, centimetres);
            }
            XrSessionSettingsController controller = host.settingsController();
            if (controller != null) {
                hostSbsDepth.forEach((mode, sender) ->
                        sender.onDepthChanged(depthOnScreen(controller, mode)));
            }
        }

        @Override
        public boolean onPendingDepthWidth(PresentationMode mode, int centimetres) {
            if (centimetres == 0 && pendingDepthMode != mode) {
                return true;
            }
            pendingDepthMode = centimetres == 0 ? null : mode;
            pendingDepthWidth = centimetres;
            XrSessionSettingsController controller = host.settingsController();
            return controller == null || hostSbsDepth.get(mode).prepareForVideoMode(
                    depthOnScreen(controller, mode));
        }

        @Override
        public boolean onClientStereoStrengthSelected(float strength, float zero) {
            XrSessionSettingsController controller = host.settingsController();
            if (controller == null || !Float.isFinite(strength) || !Float.isFinite(zero)) {
                return false;
            }
            if (!controller.setStereoStrength(strength, zero)) {
                return true;
            }
            host.applyClientStereoStrength(controller.getStereoStrength(),
                    controller.getZeroAdjustment());
            queueStereoStrengthSave(PresentationMode.CLIENT_SBS_AI);
            return true;
        }

        @Override
        public void onPresentationModeCommitted(PresentationMode selected) {
            StereoDepthSender depthSender = hostSbsDepth.get(selected);
            if (depthSender != null) {
                // Not a settings transaction: the host keeps the depth apart from the mode.
                depthSender.onModeEntered();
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
        StereoDepthSender.Scheduler scheduler = new StereoDepthSender.Scheduler() {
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
        addHostSbsDepthSender(PresentationMode.HOST_SBS_AI,
                MoonBridge.HOST_SBS_DEPTH_SOURCE_HOST_AI, scheduler);
        addHostSbsDepthSender(PresentationMode.GAME_3D,
                MoonBridge.HOST_SBS_DEPTH_SOURCE_GAME, scheduler);
    }

    private void addHostSbsDepthSender(PresentationMode mode, int source,
                                       StereoDepthSender.Scheduler scheduler) {
        hostSbsDepth.put(mode, new StereoDepthSender((front, behind) ->
                MoonBridge.sendHostSbsDepth(source, front, behind) > 0, scheduler));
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
     * The control stream is up. A host that takes the depth message receives the saved Host
     * AI 3D and Game 3D values now, as far as {@code hostTotal} goes, so whichever of those modes
     * starts or is entered on this connection already has its value.
     */
    void onConnectionStarted(int hostTotal) {
        XrSessionSettingsController controller = host.settingsController();
        hostDepthTotal = hostTotal;
        hostSbsDepth.forEach((mode, sender) -> sender.onConnectionStarted(
                hostTotal > 0 && controller != null, depthOnScreen(controller, mode)));
    }

    /**
     * How far both ends of a Host AI 3D or Game 3D depth go together on the connected host; unknown
     * between connections, so a reconnect does not report a capable host as lacking it. It limits
     * what is shown and sent, never what is saved.
     */
    int hostDepthTotal() {
        return hostDepthTotal;
    }

    /** What the viewer's screen and the connected host allow of the depth saved for {@code mode}. */
    private StereoDepth depthOnScreen(XrSessionSettingsController controller, PresentationMode mode) {
        return StereoDepth.onScreen(controller != null ? controller.getStereoDepth(mode) : null,
                mode == pendingDepthMode ? pendingDepthWidth : screenWidthCentimetres,
                hostDepthTotal);
    }

    private void queueStereoStrengthSave(PresentationMode mode) {
        stereoStrengthSaveQueued.add(mode);
        handler.removeCallbacks(stereoStrengthSaveRunnable);
        handler.postDelayed(stereoStrengthSaveRunnable, STEREO_STRENGTH_SAVE_DELAY_MS);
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
        pendingDepthMode = null;
        pendingDepthWidth = 0;
        // The handler's callbacks may be cleared with the connection, so save the strength now.
        saveQueuedStereoStrengths();
        hostDepthTotal = StereoStrengthModel.HOST_UNKNOWN;
        for (StereoDepthSender sender : hostSbsDepth.values()) {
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
