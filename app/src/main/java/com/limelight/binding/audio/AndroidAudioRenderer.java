package com.limelight.binding.audio;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.SystemClock;
import android.os.Process;

import com.limelight.LimeLog;
import com.limelight.binding.PlaybackThreadPriority;
import com.limelight.nvstream.av.audio.AudioRenderer;
import com.limelight.nvstream.jni.MoonBridge;

public class AndroidAudioRenderer implements AudioRenderer {
    private static final long DROP_LOG_INTERVAL_MS = 5_000;
    private static final int INITIAL_RECOVERY_DELAY_MS = 100;
    private static final int MAX_RECOVERY_DELAY_MS = 2_000;
    private static final int MAX_WRITE_WAIT_MS = AudioBacklogPolicy.MAX_PENDING_AUDIO_MS;

    private final int audioBoostDb;
    private final AudioManager audioManager;
    private final Object stateLock = new Object();
    private volatile AudioTrack track;
    // Written only by the single native AudioDec callback owner. Never follows a replacement.
    private AudioTrack writingTrack;
    private long writingGeneration;
    private volatile long playbackGeneration;
    private volatile boolean started;
    private volatile boolean hasAudioFocus;
    // Guarded by stateLock. Focus ownership does not start an empty MODE_STREAM track.
    private boolean trackPlaying;
    private int primedShortCount;
    private int startThresholdShortCount;
    private final PlaybackThreadPriority playbackPriority =
            new PlaybackThreadPriority(Process.THREAD_PRIORITY_AUDIO);
    private final PcmBacklogSmoother backlogSmoother = new PcmBacklogSmoother();
    private final AudioManager.OnAudioFocusChangeListener audioFocusChangeListener =
            this::handleAudioFocusChange;
    private final PcmWriter trackWriter = (audioData, offset, shortCount) -> {
        synchronized (stateLock) {
            if (!started || !hasAudioFocus || track != writingTrack || writingTrack == null
                    || playbackGeneration != writingGeneration) {
                return 0;
            }
            // A nonblocking write keeps stop/focus callbacks and overload recovery independent
            // of a stalled mixer. The lock covers only the immediate write, never a retry wait.
            int written = writingTrack.write(audioData, offset, shortCount, AudioTrack.WRITE_NON_BLOCKING);
            if (written < 0 || written > shortCount || written % this.selectedChannelCount != 0
                    || !started || !hasAudioFocus
                    || track != writingTrack || playbackGeneration != writingGeneration) {
                return written;
            }
            if (written > 0) {
                // Only this prefix reached the route. The rest may still be dropped mid-write.
                backlogSmoother.accepted(audioData, offset + written, this.selectedChannelCount);
            }
            if (!trackPlaying) {
                primedShortCount = (int)Math.min(Integer.MAX_VALUE, (long)primedShortCount + written);
                // A short nonblocking transfer also proves the current route's buffer is full.
                // This avoids waiting forever if a route change reduced the configured capacity.
                if (primedShortCount > 0 && (primedShortCount >= startThresholdShortCount
                        || written < shortCount)) {
                    try {
                        writingTrack.play();
                        trackPlaying = true;
                    } catch (IllegalStateException e) {
                        LimeLog.warning("Unable to start primed AudioTrack: " + e.getMessage());
                        return AudioTrack.ERROR_INVALID_OPERATION;
                    }
                }
            }
            return written;
        }
    };
    private final WriteControl writeControl = new WriteControl() {
        @Override public boolean canContinue() {
            // A mid-write overload must keep recovery active for subsequent callbacks too.
            return started && hasAudioFocus && writingTrack != null && track == writingTrack
                    && playbackGeneration == writingGeneration
                    && !backlogPolicy.shouldDrop(MoonBridge.getPendingAudioDuration());
        }
        @Override public long nowMs() { return SystemClock.uptimeMillis(); }
        @Override public void awaitRetry() throws InterruptedException { Thread.sleep(1L); }
    };

    private AudioFocusRequest audioFocusRequest;
    // Guarded by stateLock. True while this renderer holds focus or waits for a delayed grant;
    // false before the first request, after a refused request, and after a permanent loss.
    private boolean audioFocusRequested;

    private int selectedChannelConfig;
    private int selectedChannelCount;
    private int selectedSampleRate;
    private int selectedBufferSize;
    private boolean selectedLowLatency;
    private int pcmBytesPerFrame;
    // A positive delay marks a dead track awaiting a retry by the single AudioDec owner.
    private int recoveryDelayMs;
    private long retryTrackAtMs;
    private Pcm16AudioProcessor audioProcessor;
    private AudioBacklogPolicy backlogPolicy;

    private long droppedAudioBlocks;
    private long droppedAudioDurationMs;
    private long nextDropLogTimeMs;
    private boolean invalidShortCountLogged;

    public AndroidAudioRenderer(Context context, int audioBoostDb) {
        this.audioBoostDb = audioBoostDb;
        audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    }

    private AudioAttributes createPlaybackAttributes(boolean lowLatency) {
        AudioAttributes.Builder attributesBuilder = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                // XR uses the content type to distinguish an audiovisual soundtrack from a
                // positional sound effect, including when USAGE_GAME is retained for focus.
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O && lowLatency) {
            attributesBuilder.setFlags(AudioAttributes.FLAG_LOW_LATENCY);
        }
        return attributesBuilder.build();
    }

    AudioTrack createAudioTrack(int channelConfig, int sampleRate, int bufferSize,
                                boolean lowLatency) {
        AudioAttributes attributes = createPlaybackAttributes(lowLatency);
        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(channelConfig)
                .build();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioTrack.Builder trackBuilder = new AudioTrack.Builder()
                    .setAudioFormat(format)
                    .setAudioAttributes(attributes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(bufferSize);

            if (lowLatency) {
                trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }
            return trackBuilder.build();
        }
        else {
            return new AudioTrack(attributes, format, bufferSize, AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE);
        }
    }

    @Override
    public int setup(MoonBridge.AudioConfiguration audioConfiguration, int sampleRate,
                     int samplesPerFrame) {
        int channelConfig;

        switch (audioConfiguration.channelCount) {
            case 2:
                channelConfig = AudioFormat.CHANNEL_OUT_STEREO;
                break;
            case 4:
                channelConfig = AudioFormat.CHANNEL_OUT_QUAD;
                break;
            case 6:
                channelConfig = AudioFormat.CHANNEL_OUT_5POINT1;
                break;
            case 8:
                // CHANNEL_OUT_7POINT1_SURROUND was unavailable on the app's old minSdk.
                channelConfig = 0x000018fc;
                break;
            default:
                LimeLog.severe("Decoder returned unhandled channel count");
                return -1;
        }

        LimeLog.info("Audio channel config: " + String.format("0x%X", channelConfig));
        selectedChannelConfig = channelConfig;
        selectedChannelCount = audioConfiguration.channelCount;
        selectedSampleRate = sampleRate;
        pcmBytesPerFrame = audioConfiguration.channelCount * samplesPerFrame * 2;
        return openAudioTrack(false, playbackGeneration) ? 0 : -2;
    }

    private boolean canRecoverLocked(long generation) {
        return started && hasAudioFocus && playbackGeneration == generation
                && track == null && recoveryDelayMs > 0;
    }

    private boolean openAudioTrack(boolean recovering, long generation) {
        int sampleRate = selectedSampleRate;
        int channelConfig = selectedChannelConfig;
        int bytesPerFrame = pcmBytesPerFrame;
        // Re-evaluate the current output route, including the standard latency fallback.
        for (int i = 0; i < 4; i++) {
            if (recovering) {
                synchronized (stateLock) {
                    if (!canRecoverLocked(generation)) return false;
                }
            }
            boolean lowLatency = i < 2;
            AudioTrack candidate = null;
            try {
                if (lowLatency && AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) != sampleRate) {
                    continue;
                }
                int bufferSize = bytesPerFrame * 2;
                if (i % 2 != 0) {
                    int minBuffer = AudioTrack.getMinBufferSize(sampleRate, channelConfig,
                            AudioFormat.ENCODING_PCM_16BIT);
                    if (minBuffer <= bufferSize) continue; // same size just failed
                    bufferSize = ((minBuffer + bytesPerFrame - 1) / bytesPerFrame) * bytesPerFrame;
                }
                candidate = createAudioTrack(channelConfig, sampleRate, bufferSize, lowLatency);
                if (candidate.getState() != AudioTrack.STATE_INITIALIZED) {
                    throw new IllegalStateException("AudioTrack failed to initialize");
                }

                synchronized (stateLock) {
                    // The route may have taken time to open while focus or ownership changed.
                    if (recovering && !canRecoverLocked(generation)) return false;
                    selectedBufferSize = bufferSize;
                    selectedLowLatency = lowLatency;
                    int actualBufferFrames = preparePlaybackLocked(candidate);
                    audioProcessor = new Pcm16AudioProcessor(audioBoostDb);
                    backlogPolicy = new AudioBacklogPolicy((int) (actualBufferFrames * 1000L / sampleRate));
                    logAudioTrackConfiguration(candidate, actualBufferFrames);
                    recoveryDelayMs = 0;
                    playbackGeneration++;
                    track = candidate;
                    candidate = null; // ownership transferred
                }
                return true;
            }
            catch (Exception e) {
                LimeLog.warning("Audio track setup attempt failed: " + e.getMessage());
            }
            finally {
                if (candidate != null) {
                    try {
                        candidate.release();
                    }
                    catch (Exception ignored) {}
                }
            }
        }
        return false;
    }

    private void logAudioTrackConfiguration(AudioTrack audioTrack, int actualBufferFrames) {
        String grantedPerformanceMode = "unavailable";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                switch (audioTrack.getPerformanceMode()) {
                    case AudioTrack.PERFORMANCE_MODE_LOW_LATENCY:
                        grantedPerformanceMode = "LOW_LATENCY";
                        break;
                    case AudioTrack.PERFORMANCE_MODE_POWER_SAVING:
                        grantedPerformanceMode = "POWER_SAVING";
                        break;
                    case AudioTrack.PERFORMANCE_MODE_NONE:
                        grantedPerformanceMode = "NONE";
                        break;
                }
            } catch (IllegalStateException e) {
                // A route or track failure must not turn this one-time report into setup failure.
            }
        }
        LimeLog.info("Audio track configuration: requested buffer " + selectedBufferSize
                + " bytes, requested low latency " + selectedLowLatency
                + ", granted performance mode " + grantedPerformanceMode
                + ", actual buffer " + actualBufferFrames + " frames, start threshold "
                + startThresholdShortCount / selectedChannelCount + " frames"
                + ", client boost " + audioBoostDb + " dB");
    }

    @Override
    public void playDecodedAudio(short[] audioData, int validShortCount) {
        if (track == null) {
            // Don't retain PCM across a route change or block future callbacks in a retry loop.
            if (audioData != null && validShortCount > 0) retryDeadAudioTrack();
            return;
        }
        final AudioTrack failedTrack;
        final Pcm16AudioProcessor processor;
        final long generation;
        synchronized (stateLock) {
            if (!started || !hasAudioFocus || track == null || audioData == null
                    || selectedChannelCount <= 0 || audioProcessor == null || backlogPolicy == null) {
                return;
            }
            failedTrack = track;
            processor = audioProcessor;
            generation = playbackGeneration;
        }
        playbackPriority.apply();

        int boundedShortCount = Math.min(Math.max(validShortCount, 0), audioData.length);
        if (boundedShortCount != validShortCount && !invalidShortCountLogged) {
            invalidShortCountLogged = true;
            LimeLog.warning("Invalid decoded audio length " + validShortCount
                    + " for buffer of " + audioData.length + " shorts; clamping");
        }
        // Never submit a partial interleaved channel frame, including a malformed callback.
        boundedShortCount -= boundedShortCount % selectedChannelCount;
        if (boundedShortCount == 0) {
            return;
        }

        backlogSmoother.beginPacket(generation);
        int pendingDurationMs = MoonBridge.getPendingAudioDuration();
        if (backlogPolicy.shouldDrop(pendingDurationMs)) {
            recordDroppedAudio(boundedShortCount, pendingDurationMs);
            return;
        }
        processor.process(audioData, boundedShortCount);
        backlogSmoother.smooth(audioData, boundedShortCount, selectedChannelCount, selectedSampleRate);
        writingTrack = failedTrack;
        writingGeneration = generation;
        int writeResult;
        try {
            writeResult = writeFully(audioData, boundedShortCount, selectedChannelCount,
                    trackWriter, writeControl);
        } finally {
            writingTrack = null;
        }
        if (writeResult >= 0
                && started && hasAudioFocus && track == failedTrack
                && playbackGeneration == generation) {
            if (writeResult < boundedShortCount) {
                recordDroppedAudio(boundedShortCount - writeResult, MoonBridge.getPendingAudioDuration());
            }
            else {
                // Reaching the native queue target alone does not establish playback recovery:
                // an incomplete write can immediately begin another discard. Retain the episode
                // totals until this generation completes a PCM write, without another queue read.
                logBacklogRecoveryIfNeeded(pendingDurationMs);
            }
        }
        if (writeResult < 0) {
            LimeLog.warning("AudioTrack.write failed with " + writeResult
                    + "; dropping the unwritten remainder");
            if (writeResult == AudioTrack.ERROR_DEAD_OBJECT) {
                recoverDeadAudioTrack(failedTrack);
            }
        }
    }

    private void recordDroppedAudio(int shortCount, int pendingDurationMs) {
        backlogSmoother.dropped(shortCount / selectedChannelCount);
        long durationMs = Math.max(1L,
                shortCount * 1_000L / Math.max(1L,
                        (long) selectedSampleRate * selectedChannelCount));
        droppedAudioBlocks++;
        droppedAudioDurationMs += durationMs;

        long now = SystemClock.elapsedRealtime();
        if (nextDropLogTimeMs == 0) {
            nextDropLogTimeMs = now + DROP_LOG_INTERVAL_MS;
        }
        else if (now >= nextDropLogTimeMs) {
            LimeLog.warning("Audio backlog remains high (" + pendingDurationMs
                    + " ms); dropped " + droppedAudioBlocks + " blocks (~"
                    + droppedAudioDurationMs + " ms) so far");
            nextDropLogTimeMs = now + DROP_LOG_INTERVAL_MS;
        }
    }

    private void logBacklogRecoveryIfNeeded(int admissionPendingDurationMs) {
        if (droppedAudioBlocks == 0) {
            return;
        }
        LimeLog.warning("Audio backlog recovered after a complete PCM write; queue before write: "
                + admissionPendingDurationMs + " ms; dropped "
                + droppedAudioBlocks + " blocks (~" + droppedAudioDurationMs + " ms)"
                + " pcm_join=" + backlogSmoother.currentJoin());
        resetDropCounters();
    }

    private void resetDropCounters() {
        droppedAudioBlocks = 0;
        droppedAudioDurationMs = 0;
        nextDropLogTimeMs = 0;
    }

    @Override
    public void start() {
        synchronized (stateLock) {
            if (started || track == null) {
                return;
            }
            started = true;
        }

        requestAudioFocusIfNotHeld();
    }

    /**
     * Requests audio focus again after a permanent loss or a refused request. Android removes a
     * permanently displaced listener from its focus stack, so the stream stays silent until the
     * user returns to it and the owner calls this. Transient losses are restored by the framework
     * and need no call; this is a no-op while focus is held or a delayed grant is pending.
     * Safe to call from any thread.
     */
    public void reacquireAudioFocus() {
        requestAudioFocusIfNotHeld();
    }

    private void requestAudioFocusIfNotHeld() {
        synchronized (stateLock) {
            if (!started || audioFocusRequested) {
                return;
            }
            // Claim the request so a concurrent caller does not issue a second one.
            audioFocusRequested = true;
        }

        int focusResult = requestAudioFocus();
        boolean requestHeld = focusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                || focusResult == AudioManager.AUDIOFOCUS_REQUEST_DELAYED;
        boolean stoppedDuringRequest;
        synchronized (stateLock) {
            stoppedDuringRequest = !started;
            if (!requestHeld && !stoppedDuringRequest) {
                audioFocusRequested = false;
            }
        }

        if (stoppedDuringRequest) {
            // stop() may have abandoned focus before this request reached AudioManager.
            if (requestHeld) {
                abandonAudioFocus();
            }
        }
        else if (focusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            handleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        }
        else if (focusResult == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
            LimeLog.info("Audio focus delayed; playback will begin when focus is granted");
        }
        else {
            LimeLog.severe("Unable to acquire audio focus; local playback remains paused");
        }
    }

    private int requestAudioFocus() {
        if (audioManager == null) {
            return AudioManager.AUDIOFOCUS_REQUEST_FAILED;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            synchronized (stateLock) {
                if (audioFocusRequest == null) {
                    audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(createPlaybackAttributes(false))
                            .setAcceptsDelayedFocusGain(true)
                            .setWillPauseWhenDucked(true)
                            .setOnAudioFocusChangeListener(audioFocusChangeListener)
                            .build();
                }
                return audioManager.requestAudioFocus(audioFocusRequest);
            }
        }
        else {
            return audioManager.requestAudioFocus(audioFocusChangeListener,
                    AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
    }

    /** Prime the existing device-sized buffer; this never enlarges the track or queues silence. */
    private int preparePlaybackLocked(AudioTrack audioTrack) {
        int bufferFrames = Math.max(1, selectedBufferSize / Math.max(1, selectedChannelCount * 2));
        try {
            int actualFrames = audioTrack.getBufferSizeInFrames();
            if (actualFrames > 0) {
                bufferFrames = actualFrames;
            }
        } catch (IllegalStateException e) {
            LimeLog.warning("AudioTrack buffer size unavailable; using requested size: " + e.getMessage());
        }
        int thresholdFrames = bufferFrames;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                int actualThreshold = audioTrack.getStartThresholdInFrames();
                if (actualThreshold > 0) {
                    thresholdFrames = Math.min(bufferFrames, actualThreshold);
                }
            } catch (IllegalStateException e) {
                LimeLog.warning("AudioTrack start threshold unavailable; priming its buffer: " + e.getMessage());
            }
        }
        startThresholdShortCount = (int)Math.min(Integer.MAX_VALUE,
                (long)thresholdFrames * Math.max(1, selectedChannelCount));
        clearPlaybackPrimingLocked();
        return bufferFrames;
    }

    private void clearPlaybackPrimingLocked() {
        trackPlaying = false;
        primedShortCount = 0;
    }

    private void handleAudioFocusChange(int focusChange) {
        boolean gainedFocus = focusChange == AudioManager.AUDIOFOCUS_GAIN;
        synchronized (stateLock) {
            if (!started) {
                return;
            }
            hasAudioFocus = gainedFocus;
            if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                // A permanent loss ends this request; reacquireAudioFocus() issues a new one.
                audioFocusRequested = false;
            }
            if (track == null) {
                if (!gainedFocus) playbackGeneration++;
                return;
            }

            // Keep the state transition and AudioTrack operation under the same lock. Android
            // delivers focus callbacks on a different thread than Moonlight's stop path, so
            // releasing the lock here could let a stale gain callback restart playback after
            // stop() has already paused and flushed the track.
            if (gainedFocus) {
                // The native stream may still be in its initial resync/discard interval. Wait
                // for current-generation PCM before play(), including after pause/flush.
                LimeLog.info("Audio focus granted");
            }
            else {
                playbackGeneration++;
                pauseAndFlush(track);
                clearPlaybackPrimingLocked();
                if (backlogPolicy != null) {
                    backlogPolicy.reset();
                }
                LimeLog.info("Audio focus lost (" + focusChange + "); playback paused");
            }
        }
    }

    @Override
    public void stop() {
        boolean abandonFocus;
        synchronized (stateLock) {
            if (!started && !audioFocusRequested) {
                return;
            }
            started = false;
            hasAudioFocus = false;
            recoveryDelayMs = 0;
            playbackGeneration++;
            clearPlaybackPrimingLocked();
            if (backlogPolicy != null) {
                backlogPolicy.reset();
            }
            abandonFocus = audioFocusRequested;
            audioFocusRequested = false;
            if (track != null) {
                pauseAndFlush(track);
            }
        }
        if (abandonFocus) {
            abandonAudioFocus();
        }
        if (droppedAudioBlocks != 0) {
            LimeLog.warning("Audio stopped after dropping " + droppedAudioBlocks + " blocks (~"
                    + droppedAudioDurationMs + " ms) for backlog control");
            resetDropCounters();
        }
    }

    private void abandonAudioFocus() {
        if (audioManager == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest != null) {
            audioManager.abandonAudioFocusRequest(audioFocusRequest);
        }
        else {
            audioManager.abandonAudioFocus(audioFocusChangeListener);
        }
    }

    @Override
    public void cleanup() {
        stop();

        AudioTrack activeTrack;
        synchronized (stateLock) {
            activeTrack = track;
            playbackGeneration++;
            track = null;
            clearPlaybackPrimingLocked();
            audioProcessor = null;
        }
        if (activeTrack != null) {
            pauseAndFlush(activeTrack);
            try {
                activeTrack.release();
            }
            catch (Exception ignored) {}
        }
    }

    private void recoverDeadAudioTrack(AudioTrack failedTrack) {
        synchronized (stateLock) {
            if (failedTrack == null || track != failedTrack) {
                return;
            }
            playbackGeneration++;
            track = null;
            clearPlaybackPrimingLocked();
            recoveryDelayMs = started ? INITIAL_RECOVERY_DELAY_MS : 0;
            retryTrackAtMs = 0;
        }
        try {
            failedTrack.release();
        }
        catch (Exception ignored) {}
        retryDeadAudioTrack();
    }

    private void retryDeadAudioTrack() {
        long generation;
        synchronized (stateLock) {
            generation = playbackGeneration;
            if (!canRecoverLocked(generation) || SystemClock.elapsedRealtime() < retryTrackAtMs) return;
        }
        if (openAudioTrack(true, generation)) {
            LimeLog.info("Recovered dead AudioTrack");
            return;
        }
        synchronized (stateLock) {
            if (canRecoverLocked(generation)) {
                retryTrackAtMs = SystemClock.elapsedRealtime() + recoveryDelayMs;
                recoveryDelayMs = Math.min(MAX_RECOVERY_DELAY_MS, recoveryDelayMs * 2);
            }
        }
    }

    private static void pauseAndFlush(AudioTrack audioTrack) {
        try {
            audioTrack.pause();
        }
        catch (IllegalStateException ignored) {}
        try {
            audioTrack.flush();
        }
        catch (IllegalStateException ignored) {}
    }

    interface PcmWriter {
        int write(short[] audioData, int offset, int shortCount);
    }

    interface WriteControl {
        boolean canContinue();
        long nowMs();
        void awaitRetry() throws InterruptedException;
    }

    static int writeFully(short[] audioData, int validShortCount, int channelCount,
                          PcmWriter writer, WriteControl control) {
        if (channelCount <= 0 || validShortCount % channelCount != 0) {
            return AudioTrack.ERROR_BAD_VALUE;
        }
        int offset = 0;
        long startedAtMs = control.nowMs();
        while (offset < validShortCount) {
            if (!control.canContinue() || control.nowMs() - startedAtMs >= MAX_WRITE_WAIT_MS) {
                return offset;
            }
            int remaining = validShortCount - offset;
            int written = writer.write(audioData, offset, remaining);
            if (written > remaining || (written > 0 && written % channelCount != 0)) {
                return AudioTrack.ERROR_BAD_VALUE;
            }
            if (written > 0) {
                offset += written;
            }
            else if (written < 0) {
                return written;
            }
            else {
                try {
                    control.awaitRetry();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return offset;
                }
            }
        }
        return offset;
    }
}
